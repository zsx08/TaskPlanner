package dev.local.taskplanner.entry

import dev.local.taskplanner.entry.EntryField.*
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter

internal val EntryProgress.finished get() = count>0 && marked.size == count && marked.values.all { it.status == SubtaskStatus.DONE }
internal val EntryProgress.stopped get() = count>0 && marked.size == count && marked.values.all { it.status == SubtaskStatus.STOPPED }
internal val EntryProgress.partial get() = count>0 && marked.size == count && !finished && !stopped &&
    marked.values.all { it.status == SubtaskStatus.STOPPED || it.status == SubtaskStatus.DONE }
internal val PlannerEntry.success get() = isArchived && properties[ARCHIVE_REASON] == "已完成"

internal fun PlannerEntry.afterDay(day: PlannerDay): PlannerEntry {
    if (inInbox || isArchived || !type.hasProgress || (type==EntryType.TASK && PROJECT in properties)) return this
    val state = progress(day)
    val stopped = state.stopped
    val partial = state.partial && type in listOf(EntryType.TASK,EntryType.EVENT)
    val date = when {
        stopped || partial -> state.stoppedOn ?: return copy(properties = properties +
            (SUBTASK_PROGRESS to state.normalized(state.count, day).encode()))
        type in listOf(EntryType.TASK, EntryType.EVENT) && state.finished ->
            state.marked.values.mapNotNull { it.completedOn }.maxOrNull() ?: return this
        else -> return this
    }
    if (date >= day.key) return this
    val midnight = LocalDate.parse(date.toString(), DateTimeFormatter.BASIC_ISO_DATE)
        .plusDays(1).atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli()
    return copy(properties = properties + mapOf(ARCHIVED_AT to midnight.toString(),
        ARCHIVE_REASON to if (stopped) "已停止" else if (partial) "部分完成" else "已完成"))
}

internal fun PlannerEntry.reopened(): PlannerEntry {
    val fields = properties.toMutableMap()
    val reason = fields[ARCHIVE_REASON] ?: "归档"
    val date = fields[ARCHIVED_AT]?.toLongOrNull()?.ideaTime().orEmpty()
    fields[HISTORY_LOG] = listOfNotNull(fields[HISTORY_LOG], "$date  $reason · 已恢复").joinToString("\n")
    for (key in listOf(ARCHIVED_AT, ARCHIVE_REASON, RESULT_ID, EXECUTION)) fields.remove(key)
    val state = EntryProgress.decode(fields[SUBTASK_PROGRESS])
    if (type.hasProgress && (state.finished || state.stopped || state.partial))
        fields[SUBTASK_PROGRESS] = state.reset().encode()
    val active = copy(properties = fields)
    return if (type == EntryType.IDEA) active.moveTo(IdeaStage.CANDIDATE) else active
}

internal val PlannerEntry.archiveGroup get() = when (properties[ARCHIVE_REASON]) {
    "已完成" -> "完成"
    "部分完成" -> "部分完成"
    "取消计划（失败）" -> "失败"
    "已取消", "已停止" -> "放弃"
    "退回候选" -> "转化"
    null -> if (EntryProgress.decode(properties[SUBTASK_PROGRESS]).stopped) "放弃" else "其他"
    else -> if (properties[ARCHIVE_REASON]?.startsWith("转为") == true) "转化" else "其他"
}

internal fun PlannerEntry.directChildren(entries: List<PlannerEntry>): List<PlannerEntry> {
    val kind = if (type==EntryType.TASK) EntryType.TASK else type.childType ?: return emptyList()
    return entries.filter { !it.inInbox && (it.type == kind || it.type == type) && it.ownerId == id.toString() && it.id != id }
}

internal fun PlannerEntry.descendants(entries:List<PlannerEntry>):List<PlannerEntry> {
    val byParent=entries.filterNot { it.inInbox || it.isArchived }.groupBy { it.ownerId }
    val seen=hashSetOf(id)
    val queue=ArrayDeque(listOf(this))
    return buildList {
        while(queue.isNotEmpty()) {
            val parent=queue.removeFirst()
            for(child in byParent[parent.id.toString()].orEmpty()) if(seen.add(child.id)) {
                add(child)
                queue.add(child)
            }
        }
    }
}

internal fun PlannerEntry.achieved(day: PlannerDay): Boolean = if (isArchived) success
    else type == EntryType.TASK && progress(day).finished

internal fun PlannerEntry.groupStatus(entries: List<PlannerEntry>, day: PlannerDay): String =
    statusFromChildren(directChildren(entries),day)

internal fun PlannerEntry.statusFromChildren(children: List<PlannerEntry>, day: PlannerDay): String {
    val done = children.count { it.achieved(day) }
    val closed = children.count { it.isArchived && !it.success }
    return (if(children.any { it.type==type }) "直属条目" else if(type==EntryType.PROJECT) "子任务" else "下属${type.childType?.label}") + "  $done/${children.size} 已完成" +
        (if (closed > 0) " · $closed 已终止" else "") +
        (if (children.isNotEmpty() && done == children.size) " · 可确认完成" else "")
}
