package dev.local.taskplanner.entry

import dev.local.taskplanner.navigation.AppDestination
import java.util.UUID
import dev.local.taskplanner.entry.EntryField.*

internal data class PlannerEntry(
    val id: UUID,
    val type: EntryType,
    val title: String,
    val description: String,
    val properties: Map<EntryField, String>,
    val inInbox: Boolean,
)

internal enum class EntryType(val label: String, val destination: AppDestination) {
    TASK("任务", AppDestination.Tasks),
    EVENT("日程", AppDestination.Schedule),
    IDEA("构想与规划", AppDestination.Ideas),
    GOAL("目标", AppDestination.Goals),
    PROJECT("项目", AppDestination.Projects),
    ROUTINE("例行事项", AppDestination.Routines),
}

internal val EntryType.childType: EntryType?
    get() = when (this) {
        EntryType.GOAL -> EntryType.PROJECT
        EntryType.PROJECT -> EntryType.TASK
        else -> null
    }

internal val EntryType.parentField: EntryField?
    get() = when (this) {
        EntryType.PROJECT -> EntryField.GOAL
        EntryType.TASK -> EntryField.PROJECT
        else -> null
    }

internal val PlannerEntry.returnAt get() = properties[RETURN_AT]?.toLongOrNull()
internal fun PlannerEntry.parked(now: Long) = !inInbox && !isArchived && (returnAt ?: Long.MIN_VALUE) > now
internal fun PlannerEntry.resumeEntry() = copy(properties = properties - RETURN_AT)
internal val PlannerEntry.willRank get() = when(properties[WILLINGNESS]) {
    "高" -> 3
    "中" -> 2
    "低" -> 1
    else -> 0
}

internal fun PlannerEntry.sequence(all: List<PlannerEntry>): List<PlannerEntry> {
    val order = properties[SEQUENCE] ?: return emptyList()
    val projects = directChildren(all).associateBy { it.id.toString() }
    return order.split(',').distinct().mapNotNull { projects[it] }
}

// Keep the whole tree for progress and storage. A hidden parent never promotes its children to roots.
internal fun List<PlannerEntry>.available(now: Long = System.currentTimeMillis()): List<PlannerEntry> {
    val hidden = filter { it.parked(now) }.mapTo(hashSetOf()) { it.id.toString() }
    for (goal in this) if (goal.type == EntryType.GOAL && !goal.isArchived && !goal.inInbox && SEQUENCE in goal.properties) {
        var waiting = false
        for (project in goal.sequence(this)) {
            if (waiting && !project.isArchived) hidden.add(project.id.toString())
            if (!project.success) waiting = true
        }
    }
    if (hidden.isEmpty()) return this
    for (project in this) if (project.type==EntryType.PROJECT && !project.isArchived && project.properties[GOAL] in hidden)
        hidden.add(project.id.toString())
    return filter { it.inInbox || it.isArchived || (it.id.toString() !in hidden && it.properties[PROJECT] !in hidden) }
}

// Existing, explicitly assigned areas stay local until the user links or opts back in.
internal fun PlannerEntry.withGoalArea(old: PlannerEntry?, goal: PlannerEntry?): PlannerEntry {
    if (type!=EntryType.PROJECT || isArchived) return this
    val mode = properties[AREA_MODE]
    val changed = properties[GOAL] != old?.properties?.get(GOAL)
    val fields = properties.toMutableMap()
    when {
        goal == null -> fields.remove(AREA_MODE)
        mode == "manual" -> return this
        changed || mode == "inherit" || AREA !in fields -> {
            fields[AREA_MODE]="inherit"
            val area=goal.properties[AREA]
            if (area == null) fields.remove(AREA) else fields[AREA]=area
        }
    }
    return if (fields==properties) this else copy(properties=fields)
}

internal class LibraryHierarchy(entries: List<PlannerEntry>) {
    val all = entries
    private val active = entries.available().filterNot { it.inInbox || it.isArchived }.ordered()
    private val byId = active.associateBy { it.id.toString() }
    private val groups = active.groupBy { parentOf(it)?.id }

    // A stale reference must never hide a live entry when its parent leaves the library.
    fun parentOf(entry: PlannerEntry): PlannerEntry? {
        val field = entry.type.parentField ?: return null
        val id = entry.properties[field] ?: return null
        return byId[id]?.takeIf { it.type.childType == entry.type }
    }

    fun rootOf(entry: PlannerEntry): PlannerEntry = parentOf(entry)?.let { rootOf(it) } ?: entry

    fun group(id: UUID?, destination: AppDestination): PlannerEntry? =
        id?.let { byId[it.toString()] }?.takeIf { it.type.childType != null && rootOf(it).type.destination == destination }

    fun childrenOf(parent: PlannerEntry) = groups[parent.id].orEmpty()

    fun roots(destination: AppDestination) = groups[null].orEmpty().filter { it.type.destination == destination }
}
