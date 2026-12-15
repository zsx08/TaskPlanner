package dev.local.taskplanner.entry

import dev.local.taskplanner.entry.EntryField.*
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID

internal enum class IdeaStage(val label: String) {
    IDEA("想法"), CANDIDATE("候选"), PLAN("计划"),
}

internal val PlannerEntry.activeIdea get() = type == EntryType.IDEA && !inInbox && !isArchived
internal val PlannerEntry.planTime get() = properties[EXPECTED_START]?.toLongOrNull()

// Older records used the commitment field and had no separate plan stage.
internal val PlannerEntry.stage: IdeaStage
    get() = when (properties[COMMITMENT]) {
        "COMMITTED" -> if (planTime != null) IdeaStage.PLAN else IdeaStage.CANDIDATE
        "PLAN" -> IdeaStage.PLAN
        "CANDIDATE" -> IdeaStage.CANDIDATE
        else -> IdeaStage.IDEA
    }

internal val PlannerEntry.returned get() = activeIdea && properties.containsKey(PLAN_DUE)

internal fun Long.ideaTime() = SimpleDateFormat("yyyy/M/d HH:mm", Locale.CHINA).format(Date(this))

internal fun PlannerEntry.moveTo(next: IdeaStage, time: Long? = null): PlannerEntry {
    val fields = properties.toMutableMap()
    fields[COMMITMENT] = next.name
    fields.remove(PLAN_DUE)
    if (next == IdeaStage.PLAN) fields[EXPECTED_START] = requireNotNull(time).toString()
    else fields.remove(EXPECTED_START)
    return copy(properties = fields)
}

internal fun PlannerEntry.archiveAs(reason: String, result: UUID? = null): PlannerEntry {
    val fields = properties.toMutableMap()
    fields[ARCHIVED_AT] = System.currentTimeMillis().toString()
    fields[ARCHIVE_REASON] = reason
    if (result != null) fields[RESULT_ID] = result.toString()
    return copy(properties = fields)
}

internal fun PlannerEntry.conversionDraft(target: EntryType): PlannerEntry {
    val fields = properties.filterKeys { it in target.fields() }.toMutableMap()
    if (properties[READY] == "是") fields.remove(START_CONDITION)
    fields[SOURCE_ID] = id.toString()
    return PlannerEntry(UUID.randomUUID(), target, title, description, fields, inInbox = false)
}

internal fun PlannerEntry.asCandidate(entries: List<PlannerEntry>): PlannerEntry {
    val origin = entries.firstOrNull { it.id.toString() == properties[SOURCE_ID] && it.type == EntryType.IDEA }
    val fields = EntryType.IDEA.fields()
    val inherited = origin?.properties.orEmpty().filterKeys { it in fields } + properties.filterKeys { it in fields }
    val candidate = PlannerEntry(UUID.randomUUID(), EntryType.IDEA, title, description,
        inherited + (SOURCE_ID to id.toString()), inInbox = false)
    return candidate.moveTo(IdeaStage.CANDIDATE)
}
