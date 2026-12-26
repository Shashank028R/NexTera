package com.sarthi.app.agent

import kotlinx.serialization.Serializable

@Serializable
enum class SubtaskStatus {
    PENDING,
    IN_PROGRESS,
    DONE,
    FAILED,
}

@Serializable
data class SubtaskItem(
    val id: Int,
    val title: String,
    val successCheck: String,
    val status: SubtaskStatus = SubtaskStatus.PENDING,
    val summary: String? = null,
)

@Serializable
data class PersistedTask(
    val id: String,
    val goal: String,
    val subtasks: List<SubtaskItem>,
    val currentSubtaskIndex: Int = 0,
    val currentStep: Int = 0,
    val replanCount: Int = 0,
    val recoveryStage: Int = 0,
    val status: String = "PAUSED",
    val pauseReason: String? = null,
    val lastTargetApp: String? = null,
    val executedRiskyKeys: Set<String> = emptySet(),
    val updatedAtMs: Long = System.currentTimeMillis(),
)

@Serializable
data class TaskHistoryEntry(
    val id: String,
    val goal: String,
    val status: String,
    val summary: String,
    val steps: Int,
    val completedSubtasks: Int,
    val totalSubtasks: Int,
    val finishedAtMs: Long,
)

@Serializable
data class TaskPersistenceSnapshot(
    val activeTask: PersistedTask? = null,
    val history: List<TaskHistoryEntry> = emptyList(),
)

/**
 * Pure JVM helper that builds a compact prompt summary of completed subtasks
 * so multi-step long tasks keep token usage small.
 */
object SubtaskPromptFormatter {
    fun formatPlanSummary(task: PersistedTask): String {
        val completed = task.subtasks
            .filter { it.status == SubtaskStatus.DONE }
            .joinToString("; ") { sub ->
                val note = sub.summary?.take(80)?.let { " ($it)" }.orEmpty()
                "${sub.id}. ${sub.title}$note"
            }
        val current = task.subtasks.getOrNull(task.currentSubtaskIndex)
        val remaining = task.subtasks
            .drop(task.currentSubtaskIndex + 1)
            .joinToString(", ") { "${it.id}. ${it.title}" }

        return buildString {
            append("Overall goal: ${task.goal}\n")
            if (completed.isNotEmpty()) {
                append("Completed subtasks: $completed\n")
            }
            if (current != null) {
                append("Current subtask [${current.id}/${task.subtasks.size}]: ${current.title}\n")
                append("Success check: ${current.successCheck}\n")
            }
            if (remaining.isNotEmpty()) {
                append("Remaining: $remaining\n")
            }
            if (task.executedRiskyKeys.isNotEmpty()) {
                append("Already completed sensitive actions (DO NOT repeat): ${task.executedRiskyKeys.joinToString(", ")}\n")
            }
        }.trim()
    }
}
