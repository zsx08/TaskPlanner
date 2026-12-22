package dev.local.taskplanner.entry

import dev.local.taskplanner.entry.EntryField.PROJECT
import dev.local.taskplanner.entry.EntryField.PROJECT_HOLD

// Bound to a single immutable list. Progress includes archived children, unlike library navigation.
internal class EntryIndex(private val entries: List<PlannerEntry>) {
    val byId by lazy { entries.associateBy { it.id.toString() } }
    private val groups by lazy { entries.groupBy { it.ownerId } }

    fun children(parent: PlannerEntry) =
        parent.directChildren(groups[parent.id.toString()].orEmpty())

    fun percent(parent: PlannerEntry, day: PlannerDay) =
        parent.percentFromChildren(children(parent),day)

    fun onHold(item: PlannerEntry): Boolean {
        if (item.properties[PROJECT_HOLD] == "是") return true
        val parent = byId[item.properties[PROJECT]] ?: return false
        return !parent.isArchived && parent.properties[PROJECT_HOLD] == "是"
    }
}
