package dev.local.taskplanner.sync

import dev.local.taskplanner.course.*
import dev.local.taskplanner.entry.*
import org.junit.Assert.*
import org.junit.Test
import java.util.UUID

class SyncDataTest {
    @Test fun encryptionRejectsTamperingAndSwappedRecords() {
        val secret = javax.crypto.spec.SecretKeySpec(ByteArray(32) { it.toByte() }, "AES")
        val message = "同步数据".toByteArray()
        val cipher = encrypt(secret, "task", message)
        assertArrayEquals(message, decrypt(secret, "task", cipher))
        assertTrue(runCatching { decrypt(secret, "other", cipher) }.isFailure)
        cipher[14] = (cipher[14].toInt() xor 1).toByte()
        assertTrue(runCatching { decrypt(secret, "task", cipher) }.isFailure)
    }
    private val id = "entry/" + UUID.randomUUID()
    private val row = mapOf("type" to "TASK", "title" to "复习", "desc" to "", "inbox" to "false")
    private val base = mapOf(id to row)
    @Test fun restoredDeviceCannotSilentlyResurrectDeletedItem() {
        val preview = Preview(base, EmptyCloud, CloudCopy(mapOf(id to "-"), emptyMap(), "remote"))
        val diff = preview.calculate(emptyMap()).conflicts.single()
        assertTrue(preview.calculate(mapOf(diff to false)).records.isEmpty())
        assertEquals(base, preview.calculate(mapOf(diff to true)).records)
    }
    @Test fun twoDeviceOfflineRoundTrip() {
        val term = Timetable()
        val itemId = UUID.randomUUID()
        fun data(title: String, progress: EntryProgress): Records {
            val item = PlannerEntry(itemId, EntryType.TASK, title, "",
                mapOf(EntryField.SUBTASK_PROGRESS to progress.encode()), false)
            return PlannerData(listOf(item), emptyList(), term).records().encode().decodeRecords()
        }
        val original = data("练习", EntryProgress(3))
        val pad = data("周一练习", EntryProgress(3, mapOf(1 to SubtaskProgress(SubtaskStatus.WAITING, "等资料"))))
        val phone = data("练习", EntryProgress(3, mapOf(0 to SubtaskProgress(SubtaskStatus.DONE, completedOn = 20261212))))
        val result = merge(original, pad, phone)
        assertTrue(result.conflicts.isEmpty())
        val item = result.records.toData().entries.single()
        assertEquals("周一练习", item.title)
        val marks = item.progress(PlannerDay.current()).marked
        assertEquals(SubtaskStatus.DONE, marks[0]?.status)
        assertEquals("等资料", marks[1]?.condition)
        assertEquals(result.records, merge(original, phone, result.records).records)
    }

    @Test fun deletionDetachesOnlyDirectChildren() {
        val goal = "entry/g"
        val project = "entry/p"
        val previous = mapOf(goal to mapOf("type" to "GOAL"), project to mapOf("type" to "PROJECT", "GOAL" to "g"),
            id to row + ("PROJECT" to "p"))
        val merged = merge(previous, previous - goal, previous)
        assertFalse("GOAL" in merged.records.getValue(project))
        assertEquals("p", merged.records.getValue(id)["PROJECT"])
    }

    @Test fun termFromExistingDeviceSurvivesNewInstall() {
        val course = Course(name = "英语")
        val table = Timetable(courses = listOf(course))
        val pad = PlannerData(emptyList(), emptyList(), table).records()
        val phone = PlannerData(emptyList(), emptyList(), Timetable(start = table.start.plusWeeks(2))).records()
        val result = Preview(phone, EmptyCloud, CloudCopy(emptyMap(), pad, "h")).calculate(emptyMap())
        assertTrue(result.conflicts.isEmpty())
        assertEquals(table, result.records.toData().timetable)
    }
    @Test fun independentChanges() {
        val left = row + ("title" to "明天复习") + ("sub/0" to "done")
        val right = row + ("DEADLINE" to "123") + ("sub/1" to "waiting")
        val result = merge(base, mapOf(id to left), mapOf(id to right))
        assertTrue(result.conflicts.isEmpty())
        assertEquals(left + ("DEADLINE" to "123") + ("sub/1" to "waiting"), result.records[id])
    }
    @Test fun deleteAgainstEdit() {
        val changed = mapOf(id to row + ("desc" to "保留"))
        val conflict = merge(base, emptyMap(), changed).conflicts.single()
        assertEquals(changed, merge(base, emptyMap(), changed, mapOf(conflict to false)).records)
        assertTrue(merge(base, emptyMap(), changed, mapOf(conflict to true)).records.isEmpty())
        assertTrue(merge(base, base, emptyMap()).records.isEmpty())
    }
    @Test fun sameFieldConflictKeepsOtherEdits() {
        val local = mapOf(id to row + ("title" to "A") + ("desc" to "new"))
        val remote = mapOf(id to row + ("title" to "B"))
        val diff = merge(base, local, remote).conflicts.single()
        assertEquals("title", diff.field)
        assertEquals(row + ("title" to "B") + ("desc" to "new"), merge(base, local, remote, mapOf(diff to false)).records[id])
    }
    @Test fun roundTripAndDuplicateArea() {
        val c = Course(name = "微积分", tasks = listOf(CourseTask(name = "预习")))
        val t = Timetable(courses = listOf(c), completed = setOf("${c.id}/2026-12-13/homework"),
            adjustments = mapOf("${c.id}/2026-12-13" to LessonChange("补课","教室","13:30","15:05")))
        val area = ManagedOption.create(OptionKind.AREA, "生活")
        val p = EntryProgress(2, mapOf(0 to SubtaskProgress(SubtaskStatus.DONE))).encode()
        val task = PlannerEntry(UUID.randomUUID(), EntryType.TASK, "数学","", mapOf(
            EntryField.AREA to area.id, EntryField.SUBTASK_PROGRESS to p), false)
        val data = PlannerData(listOf(task), listOf(area), t)
        val local = data.records().encode().decodeRecords()
        assertEquals(data, local.toData())
        val other = ManagedOption.create(OptionKind.AREA, "生活")
        val merged = merge(emptyMap(), local, PlannerData(emptyList(), listOf(other), t).records()).records.toData()
        assertEquals(other, merged.options.single())
        assertEquals(other.id, merged.entries.single().properties[EntryField.AREA])
        assertEquals(t, merged.timetable)
    }
    @Test fun importedCourseAliasesAndMark() {
        val c = Course(name = "物理", source = "1/1/物理/全周")
        val twin = c.copy(id = UUID.randomUUID().toString())
        val t = Timetable(courses = listOf(c), completed = setOf("${c.id}/2026-12-14"))
        val merged = merge(emptyMap(), PlannerData(emptyList(), emptyList(), t).records(),
            PlannerData(emptyList(), emptyList(), Timetable(courses=listOf(twin))).records())
        assertEquals(setOf("${twin.id}/2026-12-14"), merged.records.toData().timetable.completed)
        assertEquals(twin, merged.records.toData().timetable.courses.single())
    }
}
