package com.nyx.core.domain.model

import kotlinx.serialization.Serializable

@Serializable
enum class AssistantMode {
  CHAT,
  PLAN_DAY,
  BREAK_DOWN_PROJECT,
  BRAIN_DUMP
}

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
  DIRECT_OLLAMA,
  OFFLINE_FALLBACK
}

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

@Serializable
data class OllamaSettingsSummary(
  val baseUrl: String = DEFAULT_OLLAMA_BASE_URL,
  val model: String = DEFAULT_OLLAMA_MODEL,
  val hasApiKey: Boolean = false,
  val maskedKey: String = ""
) {
  companion object {
    const val DEFAULT_OLLAMA_BASE_URL = "https://ollama.com/api"
    const val DEFAULT_OLLAMA_MODEL = "deepseek-v4.1-flash"
  }
}
