package dev.local.taskplanner.task

import java.util.UUID

data class Task(
    val id: UUID,
    val title: String,
    val completionCriteria: String? = null,
    val nextAction: String? = null,
    val areaId: UUID? = null,
    val projectId: UUID? = null,
    val priority: TaskPriority? = null,
    val estimatedMinutes: Int? = null,
    val remainingEstimatedMinutes: Int? = null,
    val earliestStartAtEpochMillis: Long? = null,
    val deadlineAtEpochMillis: Long? = null,
    val commitmentStatus: CommitmentStatus = CommitmentStatus.UNDECIDED,
    val executionStatus: ExecutionStatus = ExecutionStatus.NOT_STARTED,
    val schedulingStatus: SchedulingStatus = SchedulingStatus.UNSCHEDULED,
    val archive: TaskArchive? = null,
) {
    init {
        require(title.isNotBlank()) { "Task title must not be blank." }
        require(estimatedMinutes == null || estimatedMinutes >= 0) {
            "Estimated minutes must be non-negative."
        }
        require(remainingEstimatedMinutes == null || remainingEstimatedMinutes >= 0) {
            "Remaining estimated minutes must be non-negative."
        }
    }
}

enum class TaskPriority {
    P0,
    P1,
    P2,
    P3,
}

enum class CommitmentStatus {
    UNDECIDED,
    CANDIDATE,
    COMMITTED,
    WITHDRAWN,
}

enum class ExecutionStatus {
    NOT_STARTED,
    IN_PROGRESS,
    WAITING,
    COMPLETED,
}

enum class SchedulingStatus {
    UNSCHEDULED,
    SCHEDULED,

    /** Some remaining work needs a new time block, even if other blocks are still valid. */
    NEEDS_RESCHEDULING,
}

data class TaskArchive(
    val archivedAtEpochMillis: Long,
    val outcome: TaskArchiveOutcome,
    val note: String? = null,
)

enum class TaskArchiveOutcome {
    COMPLETED,
    CANCELLED,
}
