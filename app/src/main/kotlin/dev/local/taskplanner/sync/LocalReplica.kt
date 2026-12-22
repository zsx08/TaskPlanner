package dev.local.taskplanner.sync

import android.content.Context
import dev.local.taskplanner.course.CourseStore
import dev.local.taskplanner.course.toJson
import dev.local.taskplanner.entry.EntryStore
import dev.local.taskplanner.entry.IdeaReminders
import org.json.JSONObject

internal data class Preview(
    val local: Records,
    val previous: CloudCopy,
    val remote: CloudCopy,
    val uid: String? = null,
    val backup: Boolean = false,
) {
    // A single-sided edit wins by ancestry. Use wall clocks only for concurrent changes.
    fun automatic(pending: Map<String, Long>): Pair<Records, Map<String, Long>> {
        check(!backup)
        var joined = remote.records
        val times = remote.edits.toMutableMap()
        for (fork in remote.forks) {
            joined = merge(fork.base, joined, fork.other, newer = { id ->
                (times[id] ?: 0L) >= (fork.edits[id] ?: 0L)
            }).records
            fork.edits.forEach { (id, time) -> times[id] = maxOf(time, times[id] ?: 0L) }
        }
        val prior = previous.records
        val here = local.toMutableMap()
        fun newer(id: String): Boolean {
            val stamp = pending[id] ?: local[id]?.get("TOUCHED")?.toLongOrNull() ?: 0L
            return stamp > (times[id] ?: 0L)
        }
        if (prior.isEmpty() && joined.isNotEmpty()) {
            if (here.keys.none { it.startsWith("course/") } && "term" !in pending) here.remove("term")
            else if (joined.keys.none { it.startsWith("course/") } && here.keys.any { it.startsWith("course/") })
                joined = joined - "term"
        }
        for (id in remote.versions.keys) {
            if (id !in prior && id !in joined && !newer(id)) here.remove(id)
        }
        val result = merge(prior, here, joined, newer = ::newer).records
        for (id in result.keys + prior.keys + here.keys + times.keys) {
            if (result[id] != joined[id]) {
                val localTime = pending[id] ?: here[id]?.get("TOUCHED")?.toLongOrNull() ?: System.currentTimeMillis()
                times[id] = maxOf(times[id] ?: 0L, localTime)
            } else if (id in pending && here[id] == result[id]) {
                times[id] = maxOf(times[id] ?: 0L, pending.getValue(id))
            }
        }
        return result to times
    }

    fun calculate(answers: Map<Difference, Boolean>): Merge {
        val prior = previous.records
        var joined = remote.records
        val concurrent = mutableListOf<Difference>()
        for ((index, fork) in remote.forks.withIndex()) {
            val branch = index + 1
            val choices = answers.filterKeys { it.branch == branch }.mapKeys { it.key.copy(branch = 0) }
            val combined = merge(fork.base, joined, fork.other, choices)
            concurrent.addAll(combined.conflicts.map { it.copy(branch = branch) })
            joined = combined.records
        }
        val here = if (prior.isEmpty() && joined.isNotEmpty() && local.keys.none { it.startsWith("course/") })
            local - "term" else local
        val there = if (prior.isEmpty() && joined.keys.none { it.startsWith("course/") } &&
            local.keys.any { it.startsWith("course/") }) joined - "term" else joined
        // A device restored from an old backup may lack a baseline but still hold a deleted UUID.
        val checked = here.toMutableMap()
        val deleted = mutableListOf<Difference>()
        if (!backup) for ((id, fields) in here) {
            if (remote.versions[id] != "-" || id in prior || id in joined) continue
            val diff = Difference(id, null, fields["title"] ?: fields["name"] ?: fields["label"] ?: id,
                "恢复本机版本", "保持删除")
            when (answers[diff]) {
                null -> deleted.add(diff)
                false -> checked.remove(id)
                true -> Unit
            }
        }
        val merged = merge(prior, checked, there, answers)
        return merged.copy(conflicts = concurrent + deleted + merged.conflicts)
    }
}

internal val EmptyCloud = CloudCopy(emptyMap(), emptyMap(), null)

internal class LocalReplica(private val context: Context) {
    private val courseStore = CourseStore(context)
    private fun EntryStore.data() = PlannerData(entries(), options(), courseStore.read(this))
    private fun EntryStore.snapshot(): Records = data().records()
    fun current(): Records = EntryStore(context).use { store -> store.transaction { store.snapshot() } }

    fun plan(previous: CloudCopy, remote: CloudCopy, uid: String) = EntryStore(context).use { store ->
        store.transaction {
            val plan = Preview(store.snapshot(), previous, remote, uid)
            plan to plan.automatic(store.edits("pendingEdits"))
        }
    }

    private fun EntryStore.edits(name: String): Map<String, Long> {
        val dates = JSONObject(syncValue(name) ?: "{}")
        return dates.keys().asSequence().associateWith { dates.getLong(it) }
    }

    fun last(uid: String): CloudCopy = EntryStore(context).use { store ->
        val owner = store.syncValue("owner") ?: return EmptyCloud
        if (owner != uid) throw SyncProblem("这份本机数据已关联其他同步账号，请使用原账号登录")
        val manifest = JSONObject(requireNotNull(store.syncValue("versions")))
        val versions = manifest.keys().asSequence().associateWith { manifest.getString(it) }
        CloudCopy(versions, requireNotNull(store.syncValue("base")).decodeRecords(), store.syncValue("head"), edits = store.edits("baseEdits"))
    }

    fun apply(plan: Preview, next: CloudCopy, key: DataKey): PlannerData = synchronized(IdeaReminders) {
        val target = next.records.toData()
        EntryStore(context).use { store ->
            store.transaction {
                val current = store.data()
                if (current.records() != plan.local || (!plan.backup && store.syncValue("head") != plan.previous.head))
                    throw SyncProblem("同步期间本机数据有变化，请重新同步")
                if (plan.local != next.records) {
                    store.setSyncValue("safety", "L1:" + Vault.local(context).lock("backup-v1", plan.local.encode()))
                    if (plan.backup) store.markChanged((plan.local.keys + next.records.keys).filter {
                        plan.local[it] != next.records[it]
                    })
                    store.applySnapshot(target.entries, target.options, current.entries, current.options)
                    if (current.timetable != target.timetable)
                        store.setSyncValue("timetable", target.timetable.toJson().toString())
                }
                if (!plan.backup) {
                    store.setSyncValue("owner", requireNotNull(plan.uid))
                    store.setSyncValue("head", requireNotNull(next.head))
                    store.setSyncValue("versions", JSONObject(next.versions).toString())
                    store.setSyncValue("base", next.records.encode())
                    store.setSyncValue("baseEdits", JSONObject(next.edits).toString())
                    store.setSyncValue("pendingEdits", "{}")
                }
            }
            courseStore.refresh()
            val refreshed = IdeaReminders.sync(context)
            PlannerData(refreshed, store.options(), courseStore.read(store))
        }
    }
}
