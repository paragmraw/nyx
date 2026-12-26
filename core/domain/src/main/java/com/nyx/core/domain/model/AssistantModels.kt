package com.nyx.core.domain.model

import kotlinx.serialization.Serializable

@Serializable
enum class AssistantMode {
  CHAT,
  PLAN_DAY,
  BREAK_DOWN_PROJECT,
  BRAIN_DUMP,
  BACKLOG_AUDIT,
  HABIT_COACH,
  FOCUS_SPRINT,
  WEEKLY_REVIEW
}

@Serializable
enum class AssistantActionType {
  COMPLETE_TASK,
  UPDATE_TASK,
  DELETE_TASK,
  CREATE_LIST,
  START_FOCUS,
  PAUSE_FOCUS,
  RESUME_FOCUS,
  STOP_FOCUS,
  CREATE_HABIT,
  CHECK_IN_HABIT,
  ARCHIVE_HABIT,
  CREATE_COUNTDOWN,
  DELETE_COUNTDOWN,
  UPDATE_PREFERENCE,
  NAVIGATE,
  SYNC_CALENDARS,
  PROMOTE_EVENT_TO_TASK,
  CREATE_CALENDAR_EVENT,
  TIME_BLOCK_TASK,
  TOGGLE_CALENDAR_ACCOUNT
}

@Serializable
enum class ActionExecutionStatus {
  PENDING,
  EXECUTED,
  DISMISSED,
  FAILED
}

@Serializable
data class AssistantControlAction(
  val id: String,
  val type: AssistantActionType,
  val label: String,
  val description: String = "",
  val payload: Map<String, String> = emptyMap(),
  val requiresConfirmation: Boolean = false,
  val status: ActionExecutionStatus = ActionExecutionStatus.PENDING,
  val resultMessage: String? = null
)

@Serializable
data class AssistantMemoryItem(
  val id: String,
  val key: String,
  val content: String,
  val category: String = "context",
  val updatedAtMillis: Long = System.currentTimeMillis()
)

@Serializable
enum class ProposalStatus {
  PENDING_REVIEW,
  COMMITTED,
  REJECTED
}

@Serializable
enum class AssistantRole {
  USER,
  ASSISTANT
}

@Serializable
enum class AssistantConnectionMode {
  CLOUD_BACKEND,
  OFFLINE_FALLBACK
}

@Serializable
enum class AssistantArtifactType {
  METRIC_GRID,
  TIMELINE,
  CHECKLIST,
  CALLOUT,
  KEY_VALUE,
  TABLE
}

@Serializable
enum class AssistantArtifactTone {
  NEUTRAL,
  ACCENT,
  POSITIVE,
  WARNING,
  DANGER,
  INFO
}

@Serializable
data class AssistantArtifactItem(
  val label: String,
  val value: String = "",
  val subtitle: String = "",
  val badge: String = "",
  val checked: Boolean = false,
  val tone: AssistantArtifactTone = AssistantArtifactTone.NEUTRAL,
  val isHighlighted: Boolean = false
)

@Serializable
data class AssistantArtifact(
  val id: String,
  val type: AssistantArtifactType,
  val title: String,
  val subtitle: String = "",
  val tone: AssistantArtifactTone = AssistantArtifactTone.NEUTRAL,
  val body: String = "",
  val items: List<AssistantArtifactItem> = emptyList(),
  val headers: List<String> = emptyList(),
  val rows: List<List<String>> = emptyList()
)

@Serializable
data class ProposedTaskDraft(
  val tempId: String,
  val parentTempId: String? = null,
  val title: String,
  val notes: String = "",
  val priority: TaskPriority = TaskPriority.NONE,
  val dueMillis: Long? = null,
  val estimatedPomodoros: Int = 0,
  val listName: String? = null,
  val tags: List<String> = emptyList(),
  val isSelected: Boolean = true
)

@Serializable
data class AssistantProposal(
  val id: String,
  val sessionId: String,
  val title: String,
  val summary: String,
  val status: ProposalStatus,
  val items: List<ProposedTaskDraft>,
  val committedTaskIds: List<String> = emptyList(),
  val createdAtMillis: Long = System.currentTimeMillis()
)

@Serializable
data class AssistantMessage(
  val id: String,
  val sessionId: String,
  val role: AssistantRole,
  val content: String,
  val proposalId: String? = null,
  val actions: List<AssistantControlAction> = emptyList(),
  val toolsUsed: List<String> = emptyList(),
  val artifacts: List<AssistantArtifact> = emptyList(),
  val createdAtMillis: Long = System.currentTimeMillis()
)

@Serializable
data class AssistantSession(
  val id: String,
  val title: String,
  val updatedAtMillis: Long = System.currentTimeMillis(),
  val messages: List<AssistantMessage> = emptyList(),
  val proposals: List<AssistantProposal> = emptyList(),
  val pendingProposalCount: Int = 0
)
