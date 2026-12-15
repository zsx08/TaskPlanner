package dev.local.taskplanner.sync

import dev.local.taskplanner.course.Timetable
import dev.local.taskplanner.entry.EntryType
import dev.local.taskplanner.entry.PlannerEntry
import org.junit.Assert.*
import org.junit.Test
import okhttp3.OkHttpClient
import okhttp3.Response
import okhttp3.Protocol
import okhttp3.ResponseBody.Companion.toResponseBody
import java.io.IOException
import java.util.UUID

class ReplicaStoreTest {
    private class MemoryFiles : ReplicaFiles {
        val data = mutableMapOf<String, String>()
        var made = false
        var atPut: (() -> Unit)? = null
        var loseResponse = false
        override fun list() = if (made) data.keys.toSet() else null
        override fun create() { made = true }
        override fun read(name: String) = data.getValue(name)
        override fun put(name: String, data: String) {
            val callback = atPut
            atPut = null
            callback?.invoke()
            check(name !in this.data)
            this.data[name] = data
            if (loseResponse) throw IOException()
        }
        override fun remove(name: String) { data.remove(name) }
    }

    private val files = MemoryFiles()
    private val key = DataKey.generate()
    private val phoneId = "f".repeat(32)
    private val pad = ReplicaStore(files, key, "a".repeat(32), "owner")
    private val phone = ReplicaStore(files, DataKey.fromCode(key.code()), phoneId, "owner")
    private val task = PlannerEntry(UUID.randomUUID(), EntryType.TASK, "阅读课件", "", emptyMap(), false)
    private val id = "entry/${task.id}"
    private val initial = PlannerData(listOf(task), emptyList(), Timetable()).records()
    private fun edit(field: String, value: String) = initial + (id to (initial.getValue(id) + (field to value)))

    @Test fun latestEditWinsRegardlessOfUploadOrder() {
        val first = phone.publish(EmptyCloud, initial, edits = mapOf(id to 1L))
        val cloud = pad.publish(first, edit("title", "pad"), edits = mapOf(id to 20L))
        val here = edit("title", "phone")
        val plan = Preview(here, first, phone.fetch(first))
        for (time in listOf(10L, 20L)) assertEquals(cloud.records, plan.automatic(mapOf(id to time)).first)
        val (rows,dates) = plan.automatic(mapOf(id to 30L))
        assertEquals(here, rows)
        phone.publish(cloud, rows, edits = dates)
        assertEquals(30L, pad.fetch(cloud).edits[id])
    }

    @Test fun deletionAndFirstSyncRespectNewerEdits() {
        val first = phone.publish(EmptyCloud, initial)
        val removed = pad.publish(first, initial - id, edits = mapOf(id to 20L))
        for (base in listOf(first, EmptyCloud)) {
            val plan = Preview(edit("title", "local"), base, removed)
            assertFalse(id in plan.automatic(mapOf(id to 10L)).first)
            assertTrue(id in plan.automatic(mapOf(id to 30L)).first)
        }
    }

    @Test fun concurrentUploadsConvergeWithoutChoices() {
        val first = pad.publish(EmptyCloud, initial)
        files.atPut = { phone.publish(first, edit("title", "phone"), edits = mapOf(id to 40L)) }
        val second = pad.publish(first, edit("title", "pad"), edits = mapOf(id to 30L))
        val both = pad.fetch(second)
        val plan = Preview(second.records, second, both)
        val (rows,dates) = plan.automatic(emptyMap())
        assertEquals("phone", rows[id]?.get("title"))
        assertEquals(pad.publish(both, rows, edits = dates), phone.fetch(EmptyCloud))
    }

    @Test fun desktopOfflineChangesAndAndroidDeltasRoundTrip() {
        val dll=java.io.File("../windows/dist/Planner.dll")
        org.junit.Assume.assumeTrue("Build the desktop peer first",dll.isFile && System.getProperty("os.name").orEmpty().startsWith("Windows"))
        val owner=java.security.MessageDigest.getInstance("SHA-256").digest("sample@example.invalid".toByteArray()).encoded()
        val android=ReplicaStore(files,key,phoneId,owner)
        val before=initial+(1..115).associate {
            ("entry/"+UUID.randomUUID()) to (initial.getValue(id)+("desc" to UUID.randomUUID().toString()))
        }
        val v1=android.publish(EmptyCloud,before)
        val edited=before+(id to (initial.getValue(id)+("title" to "安卓离线修改")))
        val v2=android.publish(v1,edited, edits = mapOf(id to 12345L))
        val peer=ProcessBuilder("dotnet",dll.absolutePath,"--interop-test").start()
        try {
            peer.outputStream.bufferedWriter().use {
                it.appendLine(key.code())
                it.appendLine("TP1:"+key.lock("backup-v1",before.encode()))
                it.appendLine(org.json.JSONObject(files.data).toString())
            }
            val output=peer.inputStream.bufferedReader().readLines()
            assertTrue(peer.waitFor(30,java.util.concurrent.TimeUnit.SECONDS))
            assertEquals(peer.errorStream.bufferedReader().readText(),0,peer.exitValue())
            assertEquals(2,output.size)
            val versions=org.json.JSONObject(output[0])
            for(file in versions.keys()) files.data[file]=versions.getString(file)
            val fetched=android.fetch(v2)
            assertTrue(fetched.forks.isEmpty())
            assertEquals(12345L, fetched.edits[id])
            assertTrue(fetched.edits.getValue("entry/00000000-0000-0000-0000-000000000009") > 0L)
            assertEquals(edited.size+1,fetched.records.size)
            assertEquals("安卓离线修改",fetched.records.getValue(id)["title"])
            assertTrue(fetched.records.toData().entries.any { it.title=="桌面离线新建" && it.inInbox })
            assertEquals(fetched.records,key.unlock("backup-v1",output[1].removePrefix("TP1:")).decodeRecords())
        } finally { peer.destroy() }
    }

    @Test fun encryptedPairingAndBackupCompatibility() {
        assertNull(pad.fetch(EmptyCloud).head)
        assertFalse(files.made)
        val first = pad.publish(EmptyCloud, initial)
        assertTrue(files.data.values.none { "阅读课件" in it || task.id.toString() in it })
        assertEquals(first, phone.fetch(EmptyCloud))
        val backup = key.lock("backup-v1", initial.encode())
        assertEquals(initial, DataKey.fromCode(key.code().trimEnd('=')).unlock("backup-v1", backup).decodeRecords())
        assertEquals(first, phone.publish(first, initial))
        assertEquals(1, files.data.size)
    }

    @Test fun largeBooksUseBoundedDeltasAndRemainReadable() {
        val large = initial + (1..125).associate {
            ("entry/" + UUID.randomUUID()) to (initial.getValue(id) + ("desc" to UUID.randomUUID().toString()))
        }
        var state = phone.publish(EmptyCloud, large)
        val full = files.data.values.single().length
        repeat(15) { step ->
            val edit = large + (id to (initial.getValue(id) + ("title" to "第$step 次修改")))
            state = phone.publish(state,edit)
            if (step == 0) assertTrue(files.data.getValue(state.head!!).length < full / 2)
            assertEquals(edit, pad.fetch(EmptyCloud).records)
            assertTrue(files.data.size <= 3)
        }
    }

    @Test fun concurrentIndependentEditsConverge() {
        val v1 = pad.publish(EmptyCloud, initial)
        val phoneBefore = phone.fetch(EmptyCloud)
        val phoneEdit = edit("desc", "增加习题")
        val padEdit = edit("title", "阅读课本")
        var fromPhone = EmptyCloud
        files.atPut = { fromPhone = phone.publish(phoneBefore, phoneEdit) }
        val fromPad = pad.publish(v1, padEdit)
        val both = pad.fetch(fromPad)
        val merged = Preview(padEdit, fromPad, both).calculate(emptyMap())
        assertTrue(merged.conflicts.isEmpty())
        val result = pad.publish(both, merged.records)
        assertEquals("阅读课本", result.records[id]?.get("title"))
        assertEquals("增加习题", result.records[id]?.get("desc"))
        assertEquals(result, phone.fetch(fromPhone))
        assertEquals(result, phone.fetch(EmptyCloud))
    }

    @Test fun concurrentConflictNeedsChoice() {
        val v1 = pad.publish(EmptyCloud, initial)
        files.atPut = { phone.publish(v1, edit("title", "B")) }
        val v2 = pad.publish(v1, edit("title", "A"))
        val other = pad.fetch(v2)
        val preview = Preview(v2.records, v2, other)
        val diff = preview.calculate(emptyMap()).conflicts.single()
        assertEquals(1, diff.branch)
        val choice = preview.calculate(mapOf(diff to false))
        assertTrue(choice.conflicts.isEmpty())
        val committed = pad.publish(other, choice.records)
        assertEquals(edit("title", "B"), committed.records)
        assertEquals(committed, phone.fetch(EmptyCloud))
    }

    @Test fun deletionAndOfflineEditAreNotSilentlyMerged() {
        val v1 = pad.publish(EmptyCloud, initial)
        val v2 = phone.publish(v1, initial - id)
        val local = edit("desc", "离线内容")
        val plan = Preview(local, v1, pad.fetch(v1))
        val diff = plan.calculate(emptyMap()).conflicts.single()
        assertEquals(local, plan.calculate(mapOf(diff to true)).records)
        assertEquals(v2.records, plan.calculate(mapOf(diff to false)).records)
        assertEquals("-", v2.versions[id])
        assertTrue(Preview(initial, EmptyCloud, pad.fetch(EmptyCloud)).calculate(emptyMap()).conflicts.isNotEmpty())
    }

    @Test fun stalePreviewAndRollbackFailClosed() {
        val v1 = pad.publish(EmptyCloud, initial)
        val old = files.data.toMap()
        val v2 = phone.publish(v1, edit("desc", "new"))
        assertThrows(SyncProblem::class.java) { pad.publish(v1, edit("title", "stale")) }
        assertThrows(SyncProblem::class.java) { pad.publish(v1, v1.records, recheck = true) }
        files.data.keys.retainAll(old.keys)
        assertThrows(SyncProblem::class.java) { phone.fetch(v2) }
        files.data.clear()
        assertThrows(SyncProblem::class.java) { pad.fetch(v1) }
    }

    @Test fun authenticationAndFileBinding() {
        pad.publish(EmptyCloud, initial)
        val foreign = ReplicaStore(files, DataKey.generate(), phoneId, "owner")
        assertTrue(runCatching { foreign.fetch(EmptyCloud) }.isFailure)
        val name = files.data.keys.single()
        val encrypted = files.data.remove(name)!!
        files.data[name.replace("a".repeat(32), phoneId)] = encrypted
        assertTrue(runCatching { phone.fetch(EmptyCloud) }.isFailure)
    }

    @Test fun interruptedUploadRecoversAndRotatesOnlyOwnHistory() {
        val first = pad.publish(EmptyCloud, initial)
        files.loseResponse = true
        val local = edit("desc", "after")
        assertThrows(IOException::class.java) { phone.publish(first, local) }
        files.loseResponse = false
        var recovered = phone.fetch(first)
        assertEquals(local, recovered.records)
        repeat(5) { recovered = phone.publish(recovered, edit("title", "v$it")) }
        assertEquals(3, files.data.size)
        assertTrue(first.head in files.data)
        assertEquals(recovered, pad.fetch(first))
    }

    @Test fun httpClientUsesOnlyAppDirectoryAndRoundTripsEncryptedFiles() {
        val cloud = mutableMapOf<String, String>()
        var created = false
        val root = "/dav/我的坚果云/"
        val folder = root + "TaskPlanner-v1/"
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            assertTrue(request.isHttps)
            assertEquals("dav.jianguoyun.com", request.url.host)
            assertEquals("test-only", request.header("Authorization"))
            val path = request.url.toUri().path
            assertTrue(path == root || path.startsWith(folder))
            val name = path.removePrefix(folder)
            fun reply(code: Int, body: String = "") = Response.Builder().request(request)
                .message("fixture").protocol(Protocol.HTTP_1_1).code(code).body(body.toResponseBody()).build()
            when (request.method) {
                "PROPFIND" -> {
                    assertEquals(if (path == root) "0" else "1", request.header("Depth"))
                    if (path == folder && !created) reply(404) else {
                        val names = if (path == root) listOf(root) else listOf(folder) + cloud.keys.map { folder + it }
                        val rows = names.joinToString("") { "<d:response><d:href>$it</d:href></d:response>" }
                        reply(207, """<d:multistatus xmlns:d="DAV:">$rows</d:multistatus>""")
                    }
                }
                "MKCOL" -> { assertEquals(folder, path); created = true; reply(201) }
                "PUT" -> {
                    assertTrue(versionPattern.matches(name))
                    val buffer = okio.Buffer()
                    request.body!!.writeTo(buffer)
                    cloud[name] = buffer.readUtf8()
                    reply(201)
                }
                "GET" -> reply(200, cloud.getValue(name))
                "DELETE" -> { assertNotNull(cloud.remove(name)); reply(204) }
                else -> error("unexpected method")
            }
        }.build()
        val dav = NutstoreFiles("test-only", client)
        dav.checkAccount()
        assertFalse(created)
        val a = ReplicaStore(dav, key, phoneId, "owner")
        val b = ReplicaStore(dav, key, "b".repeat(32), "owner")
        val first = a.publish(a.fetch(EmptyCloud), initial)
        assertEquals(first, b.fetch(EmptyCloud))
        val second = a.publish(first, edit("desc", "v2"))
        val third = a.publish(second, edit("desc", "v3"))
        assertEquals(2, cloud.size)
        assertEquals(third, b.fetch(first))
    }

    @Test fun davListingUnderstandsEncodedDirectoriesAndRejectsUnsafeXml() {
        val path = "/dav/%E6%88%91/TaskPlanner-v1/"
        val xml = """<D:multistatus xmlns:D="DAV:">
            <D:response><D:href>$path</D:href></D:response>
            <D:response><D:href>${path}tp1-test.bin</D:href></D:response>
            <D:response><D:href>${path}notes.txt</D:href></D:response>
        </D:multistatus>"""
        assertEquals(setOf("tp1-test.bin"), parseDirectory(xml))
        assertThrows(SyncProblem::class.java) { parseDirectory("<!DOCTYPE foo>" + xml) }
        assertThrows(SyncProblem::class.java) { parseDirectory(xml.replace("TaskPlanner-v1", "other")) }
    }
}
