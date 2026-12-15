package dev.local.taskplanner.sync

import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.util.UUID
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream

internal interface ReplicaFiles {
    fun list(): Set<String>?
    fun create()
    fun read(name: String): String
    fun put(name: String, data: String)
    fun remove(name: String)
}

internal data class CloudCopy(
    val versions: Fields, val records: Records, val head: String?,
    val forks: List<Fork> = emptyList(),
    val edits: Map<String, Long> = emptyMap(),
)
internal data class Fork(val base: Records, val other: Records, val edits: Map<String, Long> = emptyMap())

internal const val maxCipherLength = 8 * 1024 * 1024
private const val maxClearLength = 32 * 1024 * 1024
internal val versionPattern = Regex("tp1-([a-f0-9]{32})-([1-9][0-9]{0,14})-([a-f0-9]{32})[.]bin")
private data class Version(val file: String) {
    private val parts = versionPattern.matchEntire(file)?.groupValues ?: throw SyncProblem("云端版本名异常")
    val author = parts[1]
    val number = parts[2].toLong()
}

private typealias Clock = Map<String, Version>
private fun Clock.head() = values.map { it.file }.sorted().joinToString(",").ifEmpty { null }
private fun clock(head: String?): Clock {
    if (head.isNullOrEmpty()) return emptyMap()
    val versions = head.split(',').map(::Version)
    return versions.associateBy { it.author }.also { require(it.size == versions.size) }
}

private fun Clock.includes(older: Clock): Boolean = older.all { (id, old) ->
    val current = this[id]
    current != null && (current.number > old.number || current == old)
}

private fun latest(names: Set<String>): Clock {
    val groups = names.map(::Version).groupBy { it.author }
    if (groups.size > 32) throw SyncProblem("同步设备数量异常，请检查云端目录")
    return groups.mapValues { (_, versions) ->
        val max = versions.maxOf { it.number }
        versions.singleOrNull { it.number == max } ?: throw SyncProblem("同一设备出现重复版本，已暂停同步")
    }
}

// Each file is immutable. The encrypted parent clock tracks what this writer actually observed.
// Store only changed old rows to reconstruct the common base after simultaneous writes.
private data class Snapshot(
    val version: Version, val parents: Clock, val records: Records, val deleted: Set<String>, val base: Records, val edits: Map<String, Long>,
) {
    val seen = parents + (version.author to version)
}

private fun pack(json: JSONObject): String {
    val plain = json.toString().toByteArray()
    if (plain.size > maxClearLength) throw SyncProblem("数据超出同步容量，已保留本机内容")
    val out = ByteArrayOutputStream()
    GZIPOutputStream(out).use { it.write(plain) }
    return out.toByteArray().encoded()
}

private fun unpack(text: String): JSONObject {
    val out = ByteArrayOutputStream()
    GZIPInputStream(text.decoded().inputStream()).use { stream ->
        val buffer = ByteArray(8192)
        while (true) {
            val n = stream.read(buffer)
            if (n < 0) break
            if (out.size() + n > maxClearLength) throw SyncProblem("云端数据量异常，已停止解压")
            out.write(buffer, 0, n)
        }
    }
    return JSONObject(out.toString("UTF-8"))
}

private fun JSONArray.strings() = (0 until length()).map { getString(it) }.toSet()

internal class ReplicaStore(
    private val files: ReplicaFiles, private val key: DataKey, private val writer: String, private val owner: String,
    private val observed:(String,Long)->Unit={_,_->},
) {
    private fun purpose(file: String) = "planner-dav-v1/$owner/$file"

    private fun readPayload(version: Version): JSONObject =
        unpack(key.unlock(purpose(version.file), files.read(version.file)))

    private fun download(version: Version): Snapshot {
        val obj = readPayload(version)
        obj.optLong("published").takeIf { it>0 }?.let { observed(version.author,it) }
        val parents = clock(obj.getString("parents"))
        require((parents[version.author]?.number ?: 0L) + 1 == version.number)
        val now = if (obj.has("anchor")) {
            val anchor = Version(obj.getString("anchor"))
            require(anchor.author == version.author && anchor.number < version.number)
            val original = readPayload(anchor).getJSONObject("records").toString().decodeRecords()
            (original - obj.getJSONArray("removed").strings()) + obj.getJSONObject("delta").toString().decodeRecords()
        } else obj.getJSONObject("records").toString().decodeRecords()
        val deleted = obj.getJSONArray("deleted").strings()
        require(deleted.none { it in now })
        val old = obj.getJSONObject("replaced").toString().decodeRecords()
        val base = (now - obj.getJSONArray("added").strings()) + old
        now.toData()
        val stamps = obj.optJSONObject("edits")
        val edits = (now.keys + deleted).associateWith { id ->
            stamps?.optLong(id, 0L) ?: obj.optLong("published", 0L)
        }
        return Snapshot(version, parents, now, deleted, base, edits)
    }

    fun fetch(previous: CloudCopy): CloudCopy {
        val names = files.list().orEmpty()
        val current = latest(names)
        if (!current.includes(clock(previous.head)))
            throw SyncProblem("云端文件缺失或版本回退，已暂停同步并保留本机数据")
        if (current.head() == previous.head) return previous
        val snapshots = current.values.map { download(it) }
        if (snapshots.any { !current.includes(it.seen) })
            throw SyncProblem("云端版本尚未到齐，请稍后重试")
        val tips = snapshots.filter { item ->
            snapshots.none { other -> other !== item && other.seen.includes(item.seen) }
        }.sortedWith(compareBy { it.version.author })
        val main = tips.first()
        val forks = tips.drop(1).map { side ->
            // A shared parent gives an exact three-way merge. Without it, expose divergent
            // values as conflicts and use tombstones to distinguish deletions from new items.
            val base = if (main.parents == side.parents && main.base == side.base) main.base else buildMap {
                for (id in main.deleted + side.deleted) {
                    if (id in main.records || id in side.records) put(id, emptyMap())
                }
            }
            Fork(base, side.records, side.edits)
        }
        val tombstones = tips.flatMap { it.deleted }.associateWith { "-" }
        return CloudCopy(tombstones, main.records, current.head(), forks, main.edits)
    }

    fun publish(before: CloudCopy, next: Records, recheck: Boolean = false, edits: Map<String, Long> = emptyMap()): CloudCopy {
        val parents = clock(before.head)
        val changes = before.records != next || before.forks.isNotEmpty() || parents.isEmpty()
        if (!changes) {
            if (recheck && latest(files.list().orEmpty()) != parents)
                throw SyncProblem("云端已更新，请重新同步")
            return before
        }
        val number = (parents[writer]?.number ?: 0L) + 1
        val nonce = UUID.randomUUID().toString().replace("-", "")
        val version = Version("tp1-$writer-$number-$nonce.bin")
        val deleted = (before.versions.keys + before.records.keys + before.forks.flatMap { it.other.keys }) - next.keys
        val now = System.currentTimeMillis()
        val stamps = (next.keys + deleted).associateWith { id ->
            edits[id] ?: before.edits[id]?.takeIf { next[id] == before.records[id] } ?: now
        }
        val payload = JSONObject().put("edits", JSONObject(stamps)).put("parents", before.head.orEmpty()).put("records", JSONObject(next))
            .put("published",now)
            .put("deleted", JSONArray(deleted)).put("added", JSONArray(next.keys - before.records.keys))
            .put("replaced", JSONObject(before.records.filter { (id, row) -> next[id] != row }))
        // Delta files reference only this writer's full checkpoint, never another device's files.
        // Every twelfth write refreshes the checkpoint and bounds reconstruction to two reads.
        var anchor: Version? = null
        val prior = parents[writer]
        val full = pack(payload)
        var content = full
        if (prior != null && full.length >= 4096 && (number - 1) % 12L != 0L) {
            val previous = readPayload(prior)
            val ref = if (previous.has("anchor")) Version(previous.getString("anchor")) else prior
            require(ref.author == writer && ref.number <= prior.number)
            val source = if (ref == prior) previous else readPayload(ref)
            val original = source.getJSONObject("records").toString().decodeRecords()
            val patch = next.filter { (id, row) -> original[id] != row }
            if (patch.size < next.size) {
                payload.remove("records")
                payload.put("anchor",ref.file).put("removed",JSONArray(original.keys - next.keys))
                    .put("delta",JSONObject(patch))
                val compressed = pack(payload)
                if (compressed.length < full.length * .8) {
                    content = compressed
                    anchor = ref
                }
            }
        }
        val cipher = key.lock(purpose(version.file), content)
        if (cipher.length > maxCipherLength) throw SyncProblem("加密数据过大，已停止上传")
        var names = files.list()
        if (names == null && parents.isEmpty()) {
            files.create()
            names = files.list()
        }
        if (names == null || latest(names) != parents) throw SyncProblem("云端已变化，请重新同步")
        files.put(version.file, cipher)
        if (files.read(version.file) != cipher) throw SyncProblem("上传校验失败，本机数据未变，请重新同步")
        val nextClock = parents + (writer to version)
        // Keep the last two generations. Never delete an unverified file or another device's data.
        val candidates = names.map(::Version).filter { it.author == writer && it.number < number - 1 && it != anchor }
        val protected = if (candidates.isNotEmpty() && prior != null) runCatching {
            readPayload(prior).optString("anchor")
        }.getOrNull() else ""
        val stale = candidates.filter { protected != null && it.file != protected }
        for (old in stale.take(2)) {
            try {
                readPayload(old)
                files.remove(old.file)
            } catch (_: Exception) { break } // Cleanup is optional. The new version was verified.
        }
        return CloudCopy(deleted.associateWith { "-" }, next, nextClock.head(), edits = stamps)
    }
}
