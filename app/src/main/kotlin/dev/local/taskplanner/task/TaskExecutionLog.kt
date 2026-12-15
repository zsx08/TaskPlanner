package dev.local.taskplanner.task

import java.util.UUID

data class TaskExecutionLog(
    val id: UUID,
    val taskId: UUID,
    val startedAtEpochMillis: Long,
    val endedAtEpochMillis: Long,
    val timeBlockId: UUID? = null,
    val result: String? = null,
) {
    init {
        require(endedAtEpochMillis >= startedAtEpochMillis) {
            "Execution cannot end before it starts."
        }
    }

    val durationMillis: Long
        get() = endedAtEpochMillis - startedAtEpochMillis
}
