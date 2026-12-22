package dev.local.taskplanner.sync

import dev.local.taskplanner.course.*
import dev.local.taskplanner.entry.*
import dev.local.taskplanner.entry.EntryField.*
import java.time.LocalDate
import java.util.UUID
import kotlin.system.measureNanoTime
import org.junit.Assert.*
import org.junit.Test

// Fixed fixtures, median times for local comparison. Correctness, never wall time, gates CI.
class PlannerPerformanceTest {
    @Test fun maintenanceReleasesOnFailureCancellationAndEarlyReturn() {
        fun interrupted() { Maintenance.trySync { return } }
        interrupted()
        assertFalse(Maintenance.isSyncing)
        for (error in listOf(IllegalStateException(),java.util.concurrent.CancellationException())) {
            val result = runCatching { Maintenance.trySync { throw error } }
            assertSame(error,result.exceptionOrNull())
            assertFalse(Maintenance.isSyncing)
        }
        assertTrue(Maintenance.trySync {
            assertTrue(Maintenance.isSyncing)
            assertFalse(Maintenance.trySync { fail("overlapping writer") })
        })
        assertFalse(Maintenance.isSyncing)
    }

    private val date = LocalDate.of(2026, 12, 7)
    private val now = date.atMinute(540)
    private val day = PlannerDay.current(now)
    private val open = EntryProgress().encode()
    private fun row(i: Int, type: EntryType, owner: UUID? = null): PlannerEntry {
        val fields = buildMap {
            if (owner != null) put(PROJECT, owner.toString())
            if (type == EntryType.TASK) put(SUBTASK_PROGRESS, open)
        }
        return PlannerEntry(UUID(1,i.toLong()),type,"item $i","",fields,false)
    }

    private fun measure(name: String, run: () -> Unit) {
        repeat(2) { run() }
        val ns = List(5) { measureNanoTime(run) }.sorted()[2]
        println("BENCH $name ${ns/1000} us")
    }

    @Test fun projectsAndTasks() {
        for (n in listOf(1000,5000,10000)) {
            val projects = List(n/10) { row(it,EntryType.PROJECT) }
            val raw = projects + List(n) { row(n+it,EntryType.TASK,projects[it/10].id) } +
                List(n/2) { row(n*2+it,EntryType.TASK).copy(properties=mapOf(ARCHIVED_AT to "1")) }
            val all = reconcileTasks(emptyList(),raw,now)
            val leaf = all.first { it.type == EntryType.TASK }
            val mark = EntryProgress().change(0,SubtaskProgress().toggleCompletion(now),day)
            val edit = leaf.copy(properties=leaf.properties+(SUBTASK_PROGRESS to mark.encode()))
            measure("percent-$n") {
                val index = EntryIndex(all)
                assertEquals(0,projects.sumOf { index.percent(it,day) })
            }
            measure("edit-$n") {
                val changes = reconcileEditedBranches(all.associateBy { it.id },listOf(edit),now).associateBy { it.id }
                val rows = all.map { changes[it.id] ?: it }
                assertEquals(all.size,rows.size)
                assertEquals(10,rows.first().groupPercent(rows,day))
            }
            val active = all.filterNot { it.isArchived }
            measure("board-$n") { assertEquals(n,active.boardTaskIds(day).size) }
        }
    }

    @Test fun deepChainAndRepeatedUpdates() {
        for (depth in listOf(100,500)) {
            val raw = List(depth) { i -> row(i,EntryType.TASK,if(i==0) null else UUID(1,i-1L)) }
            var rows = reconcileTasks(emptyList(),raw,now)
            measure("chain-$depth") {
                val last = rows.last()
                val mark = EntryProgress().change(0,SubtaskProgress().toggleCompletion(now),day)
                val edit = last.copy(properties=last.properties+(SUBTASK_PROGRESS to mark.encode()))
                val next = reconcileTasks(rows,listOf(edit),now)
                assertTrue(next.first().progress(day).finished)
                rows = reconcileTasks(next,listOf(last),now)
                assertFalse(rows.first().progress(day).finished)
            }
        }
    }

    @Test fun repeatedCourseRefresh() {
        val courses = List(70) { i ->
            Course(id="course$i",name="course$i",weekday=1+i%7,review=true,homework=true,
                tasks=listOf(CourseTask(id="work$i",name="prepare",offsetDays=-1)))
        }
        val initial = Timetable(date.minusWeeks(14),date.plusWeeks(2),courses)
        val (table, _) = initial.issueCourseTasks(date)
        measure("courses-70") {
            val (saved, tasks) = table.issueCourseTasks(date)
            assertEquals(table,saved)
            assertTrue(tasks.isEmpty())
        }
    }

    @Test fun localEditsMatchFullRepairAcrossMovesAndUndo() {
        val a = row(1,EntryType.PROJECT)
        val b = row(2,EntryType.PROJECT)
        val independent = row(3,EntryType.TASK)
        val child = row(4,EntryType.TASK,a.id)
        var all = reconcileTasks(emptyList(),listOf(a,b,independent,child),now)
        fun apply(item: PlannerEntry) {
            val expected = reconcileTasks(all,listOf(item),now)
            val result = resolveEntryChanges(all.asReversed(),listOf(item),now)
            assertEquals(expected,result.entries.asReversed())
            assertTrue(result.writes.none { it.id == independent.id })
            val index = EntryIndex(expected)
            for (group in expected.filter { it.type == EntryType.PROJECT }) {
                assertEquals(group.directChildren(expected),index.children(group))
                assertEquals(group.groupPercent(expected,day),index.percent(group,day))
            }
            all = expected
        }
        val moved = child.copy(properties=child.properties+(PROJECT to b.id.toString()))
        apply(moved)
        apply(child)
        apply(child.copy(properties=child.properties+(SUBTASK_PROGRESS to EntryProgress(3).encode())))
        val split = all.single { it.id == child.id }
        val mark = split.progress(day).marked.getValue(1).toggleCompletion(now)
        apply(split.copy(properties=split.properties+(SUBTASK_PROGRESS to split.progress(day).change(1,mark,day).encode())))
        apply(split)
        apply(child)
        assertTrue(resolveEntryChanges(all,listOf(independent),now).writes.isEmpty())
    }

    @Test fun cachedProgressStaysLocalToItsVersionAndDate() {
        val initial = row(1,EntryType.TASK)
        val checked = EntryProgress().change(0,SubtaskProgress().toggleCompletion(now),day)
        val saved = initial.copy(properties=mapOf(SUBTASK_PROGRESS to checked.encode()))
        val routine = saved.copy(type=EntryType.ROUTINE)
        val tomorrow = PlannerDay.current(day.end)
        assertFalse(initial.progress(day).finished)
        assertTrue(saved.progress(tomorrow).finished)
        assertTrue(routine.progress(day).finished)
        assertFalse(routine.progress(tomorrow).finished)
        assertTrue(routine.progress(day).finished)
    }

    @Test fun sortedConflictScanMatchesPairwiseOverlap() {
        val random = kotlin.random.Random(443)
        repeat(50) {
            val slots = List(100) { i ->
                val start = random.nextLong(200)
                ScheduledItem(i.toString(),start,start+random.nextLong(10),"","","")
            }.sortedBy { it.start }
            val expected = slots.filter { a -> slots.any { a.overlaps(it) } }.map { it.key }.toSet()
            assertEquals(expected,slots.conflictKeys())
        }
    }
}
