package com.nyx.core.network.assistant

import com.nyx.core.domain.model.OllamaSettingsSummary
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject

@Serializable
data class AssistantStatusDto(
  val configured: Boolean = false,
  val defaultModel: String = OllamaSettingsSummary.DEFAULT_OLLAMA_MODEL,
  val baseUrl: String = OllamaSettingsSummary.DEFAULT_OLLAMA_BASE_URL
)

@Serializable
data class ProposedTaskItemDto(
  val tempId: String,
  val parentTempId: String? = null,
  val title: String,
  val notes: String = "",
  val priority: String = "NONE",
  val dueMillis: Long? = null,
  val estimatedPomodoros: Int = 0,
  val listName: String? = null,
  val tags: List<String> = emptyList(),
  val selected: Boolean = true
)

@Serializable
data class AssistantProposalDto(
  val id: String,
  val sessionId: String,
  val title: String,
  val summary: String = "",
  val status: String = "pending_review",
  val items: List<ProposedTaskItemDto> = emptyList(),
  val committedEntityIds: List<String> = emptyList(),
  val createdAt: String = "",
  val updatedAt: String = "",
  val committedAt: String? = null
)

@Serializable
data class AssistantMessageDto(
  val id: String,
  val sessionId: String,
  val role: String,
  val content: String,
  val proposalId: String? = null,
  val createdAt: String = ""
)

@Serializable
data class AssistantSessionSummaryDto(
  val id: String,
  val title: String,
  val createdAt: String = "",
  val updatedAt: String = "",
  val pendingProposalCount: Int = 0
)

@Serializable
data class AssistantSessionDetailDto(
  val id: String,
  val title: String,
  val createdAt: String = "",
  val updatedAt: String = "",
  val messages: List<AssistantMessageDto> = emptyList(),
  val proposals: List<AssistantProposalDto> = emptyList()
)

@Serializable
data class CreateSessionRequestDto(
  val title: String? = null
)

@Serializable
data class WorkspaceContextSnapshotDto(
  val activeTasks: List<JsonObject> = emptyList(),
  val lists: List<JsonObject> = emptyList(),
  val habits: List<JsonObject> = emptyList(),
  val recentFocusMinutes: Int = 0
)

@Serializable
data class SendMessageRequestDto(
  val content: String,
  val mode: String = "chat",
  val workspaceContext: WorkspaceContextSnapshotDto? = null
)

@Serializable
data class SendMessageResponseDto(
  val userMessage: AssistantMessageDto,
  val assistantMessage: AssistantMessageDto,
  val proposal: AssistantProposalDto? = null
)

@Serializable
data class UpdateProposalRequestDto(
  val title: String? = null,
  val summary: String? = null,
  val items: List<ProposedTaskItemDto>
)

@Serializable
data class ApproveProposalResponseDto(
  val proposal: AssistantProposalDto,
  val committedTaskIds: List<String> = emptyList(),
  val nextCursor: Long = 0L
)

@Serializable
data class OllamaChatMessageDto(
  val role: String,
  val content: String
)

@Serializable
data class OllamaChatRequestDto(
  val model: String,
  val messages: List<OllamaChatMessageDto>,
  val stream: Boolean = false
)

@Serializable
data class OllamaChatResponseDto(
  val model: String? = null,
  val message: OllamaChatMessageDto? = null,
  val response: String? = null
)
