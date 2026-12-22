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
                assertEquals(0,projects.sumOf { it.groupPercent(all,day) })
            }
            measure("edit-$n") {
                val rows = reconcileTasks(all,listOf(edit),now)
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
}
