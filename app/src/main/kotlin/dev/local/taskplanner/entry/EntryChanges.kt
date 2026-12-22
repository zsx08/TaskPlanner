package dev.local.taskplanner.entry

import dev.local.taskplanner.entry.EntryField.*

internal data class EntryChanges(
    val entries: List<PlannerEntry>,
    val writes: List<PlannerEntry>,
    val due: List<PlannerEntry>,
)

// Rows arrive in database order (newest first). Preserve insert order for new descendants.
internal fun resolveEntryChanges(
    saved: List<PlannerEntry>, changes: List<PlannerEntry>, now: Long,
): EntryChanges {
    val due = mutableListOf<PlannerEntry>()
    val records = saved.asReversed().associateByTo(linkedMapOf()) { it.id }
    val writes = changes.associateByTo(linkedMapOf()) { it.id }
    val previous = records.toMap()
    records.putAll(writes)
    val goals = records.values.filter { it.type==EntryType.GOAL && !it.isArchived && !it.inInbox }.associateBy { it.id.toString() }
    for (record in records.values) {
        val linked = record.withGoalArea(previous[record.id],goals[record.properties[GOAL]])
        val updated = if ((linked.returnAt ?: Long.MAX_VALUE) <= now) linked.resumeEntry() else linked
        if (updated != record) writes[record.id] = updated
        if (!record.activeIdea || record.stage != IdeaStage.PLAN) continue
        val time = record.planTime ?: continue
        if (time > now) continue
        val candidate = record.moveTo(IdeaStage.CANDIDATE)
        val changed = candidate.copy(properties = candidate.properties + (PLAN_DUE to time.toString()))
        writes[record.id] = changed
        due.add(changed)
    }
    val resolved = if (changes.isEmpty()) reconcileTasks(previous.values.toList(),writes.values.toList(),now)
        else reconcileEditedBranches(previous,writes.values.toList(),now)
    for (item in resolved) {
        if (previous[item.id] != item) writes[item.id] = item else writes.remove(item.id)
        records[item.id] = item
    }
    return EntryChanges(records.values.toList().asReversed(),writes.values.toList(),due)
}
