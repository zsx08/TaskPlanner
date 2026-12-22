package dev.local.taskplanner.entry

import dev.local.taskplanner.entry.EntryField.*
import dev.local.taskplanner.task.ExecutionStatus
import dev.local.taskplanner.task.SchedulingStatus
import dev.local.taskplanner.task.TaskPriority
import java.util.Calendar

internal enum class EntryFilter(val label: String, val field: EntryField? = null) {
    ALL_TASKS("全部任务"),
    GLOBAL("全局搜索"),
    INBOX("收集箱"),
    IDEAS("想法库"),
    ACTIVE_PROJECTS("活跃项目"),
    NEXT_ACTIONS("下一步行动"),
    TODAY("今日任务"),
    THIS_WEEK("本周任务"),
    CALENDAR("日历视图"),
    DEADLINES("截止日期"),
    HIGH_VALUE("高价值任务"),
    URGENT("紧急任务"),
    DEEP_WORK("深度工作"),
    SHORT_TASKS("碎片时间"),
    LOW_ENERGY("低精力任务"),
    WAITING("等待清单"),
    CANDIDATES("候选构想"),
    PLANS("计划构想"),
    DECISIONS("待决策"),
    RESCHEDULE("待重新安排"),
    ROUTINES("例行事项"),
    AREA_VIEW("领域视图", AREA),
    HISTORY("历史归档"),
}

internal fun EntryFilter.applyTo(entries: List<PlannerEntry>, selectedValue: String, now: Long): List<PlannerEntry> {
    val day = PlannerDay.current(now)
    val week = Calendar.getInstance().apply {
        timeInMillis = day.start
        val daysSinceMonday = (get(Calendar.DAY_OF_WEEK) - Calendar.MONDAY + 7) % 7
        add(Calendar.DAY_OF_MONTH, -daysSinceMonday)
    }
    val weekStart = week.timeInMillis
    week.add(Calendar.DAY_OF_MONTH, 7)
    val weekEnd = week.timeInMillis
    val index = EntryIndex(entries)
    val hideHeld = this == EntryFilter.ACTIVE_PROJECTS || this == EntryFilter.NEXT_ACTIONS || this == EntryFilter.TODAY
    val matches = entries.available(now).filter { entry ->
        when (this) {
            EntryFilter.GLOBAL -> true
            EntryFilter.INBOX -> entry.inInbox
            EntryFilter.HISTORY -> !entry.inInbox && entry.isArchived
            else -> !entry.inInbox && !entry.isArchived &&
                (!hideHeld || !index.onHold(entry)) &&
                matchesActive(entry, selectedValue, now, day, weekStart, weekEnd)
        }
    }
    return when (this) {
        EntryFilter.CALENDAR -> matches.sortedBy {
            it.timeBlocks().minOfOrNull { block -> block.plannedStartAtEpochMillis } ?: Long.MAX_VALUE
        }
        EntryFilter.DEADLINES -> matches.sortedBy { it.properties[DEADLINE]?.toLongOrNull() }
        else -> matches
    }
}

private fun EntryFilter.matchesActive(
    entry: PlannerEntry,
    selectedValue: String,
    now: Long,
    day: PlannerDay,
    weekStart: Long,
    weekEnd: Long,
): Boolean {
    val properties = entry.properties
    val isTask = entry.type == EntryType.TASK
    val isAction = isTask || entry.type == EntryType.ROUTINE
    return when (this) {
        EntryFilter.ALL_TASKS -> isTask
        EntryFilter.IDEAS -> entry.type == EntryType.IDEA
        EntryFilter.CANDIDATES -> entry.type == EntryType.IDEA && entry.stage == IdeaStage.CANDIDATE
        EntryFilter.PLANS -> entry.type == EntryType.IDEA && entry.stage == IdeaStage.PLAN
        EntryFilter.DECISIONS -> entry.returned
        EntryFilter.ACTIVE_PROJECTS -> entry.type == EntryType.PROJECT && entry.hasUnfinishedWork(day)
        EntryFilter.NEXT_ACTIONS -> isAction && entry.hasUnfinishedWork(day) && !entry.isWaiting(day)
            && (properties[READY] == "是" || properties[START_CONDITION].isNullOrBlank() && properties[READY] != "否")
            && (!entry.isDaily || Routine(properties).due(day.start.localDate()))
        EntryFilter.TODAY -> isTask && !entry.isCompleted(day) && entry.plannedIn(day.start, day.end)
        EntryFilter.THIS_WEEK -> isTask && entry.plannedIn(weekStart, weekEnd)
        EntryFilter.CALENDAR -> entry.timeBlocks().isNotEmpty() || properties[TIME_KIND] == "固定时间"
        EntryFilter.DEADLINES -> properties[DEADLINE]?.toLongOrNull() != null
        EntryFilter.HIGH_VALUE -> isTask && (properties[PRIORITY] == TaskPriority.P1.name ||
            (properties[PRIORITY] == null && properties[IMPORTANCE] == "高" && properties[URGENCY] in setOf("中", "低")))
        EntryFilter.URGENT -> isTask && properties[URGENCY] == "高"
        EntryFilter.DEEP_WORK -> isAction && properties[ENERGY] in setOf("高", "极高")
        EntryFilter.SHORT_TASKS -> isTask && (properties[QUICK] == "是" ||
            properties[QUICK] == null && properties[ESTIMATED_MINUTES]?.toIntOrNull()?.let { it in 0..15 } == true)
        EntryFilter.LOW_ENERGY -> isAction && properties[ENERGY] in setOf("极低", "低")
        EntryFilter.WAITING -> isAction && entry.hasUnfinishedWork(day) && entry.isWaiting(day)
        EntryFilter.RESCHEDULE -> isAction && !(entry.isDaily && properties[INTEREST]=="是") && entry.hasUnfinishedWork(day) &&
            (properties[SCHEDULING] == SchedulingStatus.NEEDS_RESCHEDULING.name ||
                readSchedule(properties[TIME_BLOCKS]).let { blocks -> blocks.isNotEmpty() &&
                    blocks.all { it.result.isNotBlank() || (it.end ?: it.start ?: Long.MAX_VALUE)<=now } &&
                    blocks.any { it.result!="完成" } })
        EntryFilter.ROUTINES -> entry.type == EntryType.ROUTINE
        EntryFilter.AREA_VIEW -> selectedValue.isNotEmpty() && properties[this.field] == selectedValue
        EntryFilter.INBOX, EntryFilter.HISTORY, EntryFilter.GLOBAL -> false
    }
}

private fun PlannerEntry.plannedIn(start: Long, end: Long): Boolean =
    properties[PLAN_DATE]?.let { it >= start.localDate().toString() && it < end.localDate().toString() } == true ||
    properties[DEADLINE]?.toLongOrNull()?.let { it >= start && it < end } == true ||
        timeBlocks().any { it.plannedStartAtEpochMillis < end && (it.plannedEndAtEpochMillis?.let { t -> t > start } ?: (it.plannedStartAtEpochMillis >= start)) }

private fun PlannerEntry.isCompleted(day: PlannerDay): Boolean {
    if (properties[EXECUTION] == ExecutionStatus.COMPLETED.name) return true
    if (!type.hasProgress || type == EntryType.ROUTINE) return false
    val states = progress(day)
    return states.finished || states.partial || states.stopped
}

internal fun PlannerEntry.hasUnfinishedWork(day: PlannerDay): Boolean {
    if (properties[EXECUTION] == ExecutionStatus.COMPLETED.name) return false
    val states = progress(day)
    return states.count==0 || states.marked.size < states.count ||
        states.marked.values.any { it.status == SubtaskStatus.OPEN || it.status == SubtaskStatus.WAITING }
}

internal fun PlannerEntry.isWaiting(day: PlannerDay): Boolean =
    progress(day).let { state -> state.marked.size == state.count &&
        state.marked.values.any { it.status == SubtaskStatus.WAITING } &&
        state.marked.values.none { it.status == SubtaskStatus.OPEN } }
