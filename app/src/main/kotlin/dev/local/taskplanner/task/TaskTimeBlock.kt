package dev.local.taskplanner.task

import java.util.UUID

data class TaskTimeBlock(
    val id: UUID,
    val taskId: UUID,
    val plannedStartAtEpochMillis: Long,
    val plannedEndAtEpochMillis: Long?,
    val status: TimeBlockStatus = TimeBlockStatus.PLANNED,
) {
    val endOrStart get() = plannedEndAtEpochMillis ?: plannedStartAtEpochMillis

    init {
        require(plannedEndAtEpochMillis == null || plannedEndAtEpochMillis > plannedStartAtEpochMillis) {
            "A time block must end after it starts."
        }
    }
}

enum class TimeBlockStatus {
    PLANNED,
    INVALIDATED,
}
