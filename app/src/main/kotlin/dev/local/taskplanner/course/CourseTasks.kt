package dev.local.taskplanner.course

import dev.local.taskplanner.entry.*
import org.json.JSONArray
import java.time.LocalDate
import java.util.UUID

internal fun Timetable.issueCourseTasks(today: LocalDate, previous: Timetable = this): Pair<Timetable,List<PlannerEntry>> {
    val rules = courses.flatMap { c -> c.tasks.filterNot { it.isHomework }.map { c to it } }
    if (rules.isEmpty() && carried.isEmpty()) return this to emptyList()
    val metadata = extras.toMutableMap()
    // Older templates have no creation date. Recover yesterday and any older saved
    // work, without inventing a semester of assignments when adding a new rule.
    for ((course, task) in rules) {
        val key = "${course.id}/${task.id}/taskFrom"
        if (key in metadata) continue
        val legacy = previous.courses.firstOrNull { course.owns(it.id) }?.tasks?.find { it.id == task.id }
        val yesterday = today.minusDays(1).toString()
        metadata[key] = if (legacy == null) today.toString()
            else minOf(yesterday, legacy.deadline?.from ?: yesterday)
    }
    val tasks = mutableListOf<PlannerEntry>()
    val planKey = "dailyPlan/$today"
    val plan = extras[planKey]?.let { runCatching { JSONArray(it) }.getOrNull() }
    val initialized = if (metadata.size == extras.size) this else copy(extras=metadata.toMap())
    for (item in initialized.assignmentsOn(today, forTaskGeneration = true)) {
        if (!item.isCustomTask || item.key in completed) continue
        val owner = item.courseId ?: item.key.substringBefore('/')
        val taskId = item.key.substringAfterLast('/')
        val course = courses.firstOrNull { c ->
            if (owner == "weekly") c.tasks.any { it.id == taskId } else c.owns(owner)
        }
        val task = course?.tasks?.find { it.id == taskId }
        val state = WorkState.decode(work[item.key])
        val id = UUID.nameUUIDFromBytes("course-task/${item.key}".toByteArray())
        val parts = state.parts.mapIndexed { i, name ->
            i to if (i in state.checked) SubtaskProgress(status=SubtaskStatus.DONE, name=name)
                else SubtaskProgress(name=name)
        }.toMap()
        val fields = buildMap {
            if (course != null) put(EntryField.COURSE,course.id)
            put(EntryField.EARLIEST_START,item.date.atMinute((task?.startTime?.toSecondOfDay() ?: 0)/60).toString())
            item.deadline?.let { put(EntryField.DEADLINE,it.toString()) }
            put(EntryField.SUBTASK_PROGRESS,EntryProgress(parts.size.coerceAtLeast(1),parts).encode())
        }
        val name = task?.name?.takeIf(String::isNotBlank) ?: item.title.substringAfter(" · ")
        tasks += PlannerEntry(id,EntryType.TASK,name,state.title,fields,false)
        metadata["${item.key}/issued"] = id.toString()
        if (plan != null) for (i in 0 until plan.length()) {
            if (plan.optString(i) == item.key) plan.put(i,id.toString())
        }
    }
    if (plan != null && tasks.isNotEmpty()) metadata[planKey] = plan.toString()
    return (if (metadata == extras) this else copy(extras=metadata)) to tasks
}
