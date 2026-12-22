package dev.local.taskplanner.entry

import dev.local.taskplanner.course.Lesson
import dev.local.taskplanner.course.Timetable
import dev.local.taskplanner.task.TaskTimeBlock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter

internal fun Long.localDate(): LocalDate = Instant.ofEpochMilli(this).atZone(ZoneId.systemDefault()).toLocalDate()

internal fun TaskTimeBlock.overlaps(date: LocalDate): Boolean =
    if (plannedEndAtEpochMillis == null) plannedStartAtEpochMillis.localDate() == date
    else plannedStartAtEpochMillis.localDate() <= date && (plannedEndAtEpochMillis - 1).localDate() >= date

internal data class ScheduledItem(
    val key: String,
    val start: Long,
    val end: Long,
    val time: String,
    val title: String,
    val location: String,
    val entry: PlannerEntry? = null,
    val lesson: Lesson? = null,
) {
    val label get() = if (location.isBlank()) title else "$title · $location"
    fun overlaps(other: ScheduledItem) = key != other.key && start < end && other.start < other.end && start < other.end && end > other.start
}

// scheduleFor returns unique rows ordered by start time. The furthest end
// covers every earlier interval that could conflict with the next row.
internal fun List<ScheduledItem>.conflictKeys(): Set<String> = buildSet {
    var longest: ScheduledItem? = null
    for (row in this@conflictKeys) {
        if (row.end <= row.start) continue
        val prior = longest
        if (prior != null && row.overlaps(prior)) {
            add(row.key)
            add(prior.key)
        }
        if (prior == null || row.end > prior.end) longest = row
    }
}

private val clock = DateTimeFormatter.ofPattern("HH:mm")
private val datedClock = DateTimeFormatter.ofPattern("M/d HH:mm")

internal fun scheduleFor(date: LocalDate, entries: List<PlannerEntry>, timetable: Timetable?): List<ScheduledItem> {
    val zone = ZoneId.systemDefault()
    fun time(millis: Long): String {
        val local = Instant.ofEpochMilli(millis).atZone(zone)
        return local.format(if (local.toLocalDate() == date) clock else datedClock)
    }

    return buildList {
        for (entry in entries.available()) {
            if (entry.inInbox || !entry.type.hasSchedule) continue
            val archivedAt=entry.properties[EntryField.ARCHIVED_AT]?.toLongOrNull()
            val raw = entry.properties[EntryField.TIME_BLOCKS] ?: continue
            for (slot in readSchedule(raw)) {
                val block = slot.toTimeBlock(entry.id) ?: continue
                if(archivedAt!=null && block.plannedStartAtEpochMillis>=archivedAt) continue
                if (!block.overlaps(date)) continue
                val from = block.plannedStartAtEpochMillis
                val until = block.endOrStart
                add(ScheduledItem(block.id.toString(), from, until, if (from == until) time(from) else "${time(from)}–${time(until)}",
                    entry.title + slot.result.takeIf { it.isNotBlank() }?.let { " · $it" }.orEmpty(),
                    entry.properties[EntryField.LOCATION].orEmpty(), entry = entry))
            }
        }
        for (lesson in timetable?.lessonsOn(date).orEmpty()) {
            val course = lesson.course
            add(ScheduledItem(lesson.key, lesson.startMillis, date.atTime(course.end).atZone(zone).toInstant().toEpochMilli(), "${course.start}–${course.end}",
                course.name, course.location, lesson = lesson))
        }
    }.sortedBy { it.start }
}
