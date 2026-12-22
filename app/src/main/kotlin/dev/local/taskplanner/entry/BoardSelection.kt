package dev.local.taskplanner.entry

import dev.local.taskplanner.course.Timetable
import java.util.UUID

internal val PlannerEntry.earliestStart: Long?
    get() = properties[EntryField.EARLIEST_START]?.toLongOrNull()

internal fun List<PlannerEntry>.boardProjects(index: EntryIndex = EntryIndex(this)):List<PlannerEntry> {
    val projects=filter { it.type==EntryType.PROJECT && !it.inInbox && !it.isArchived }
    val parents=projects.filterNot { it.fromHeart }.mapTo(hashSetOf()) { it.id.toString() }
    return projects.filter { it.ownerId !in parents && !it.boardHidden && !index.onHold(it) }
}

// A deployed subtask and its project checkbox share a single task UUID.
internal fun projectPlanTasks(projects:List<PlannerEntry>,active:List<PlannerEntry>,day:PlannerDay,now:Long,
                              entries:EntryIndex=EntryIndex(active)):List<PlannerEntry> {
    val byId=entries.byId
    return buildList {
        for(project in projects) {
            if(project.boardHidden || entries.onHold(project)) continue
            if(project.fromHeart) {
                add(project)
                continue
            }
            val progress=project.todayProgress(day)
            for((index,part) in progress.marked.toSortedMap()) {
                if(part.status==SubtaskStatus.DONE || part.status==SubtaskStatus.STOPPED || !progress.prerequisitesDone(index)) continue
                val task=byId[part.taskId] ?: continue
                if(task.type==EntryType.TASK && task.ownerId==project.id.toString() &&
                    (task.earliestStart ?: Long.MIN_VALUE)<=now && !entries.onHold(task)) add(task)
            }
        }
    }
}

internal fun Timetable.planKeys(date:java.time.LocalDate):List<String> {
    val raw=extras["dailyPlan/$date"] ?: return emptyList()
    return runCatching {
        val array=org.json.JSONArray(raw)
        List(array.length()) { array.getString(it) }.distinct()
    }.getOrDefault(emptyList())
}

internal fun boardTasks(
    active: List<PlannerEntry>, day: PlannerDay, scheduledToday: Set<UUID>, now: Long,
    index: EntryIndex = EntryIndex(active),
): Pair<List<PlannerEntry>, List<PlannerEntry>> {
    val date = day.start.localDate().toString()
    val visible = active.boardTaskIds(day,index)
    return active.filter { entry ->
        entry.id in visible && (entry.earliestStart ?: Long.MIN_VALUE) <= now
    }.partition { entry ->
        entry.id in scheduledToday || entry.properties[EntryField.PLAN_DATE] == date ||
            entry.properties[EntryField.DEADLINE]?.toLongOrNull()?.let(day::contains) == true
    }
}
