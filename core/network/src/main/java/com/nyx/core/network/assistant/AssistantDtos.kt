package com.nyx.core.network.assistant

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject

@Serializable
data class AssistantStatusDto(
  val configured: Boolean = false,
  val defaultModel: String = "deepseek-v4.1-flash",
  val baseUrl: String = "https://ollama.com/api"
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
data class AssistantArtifactItemDto(
  val label: String = "",
  val value: String = "",
  val subtitle: String = "",
  val badge: String = "",
  val checked: Boolean = false,
  val tone: String = "neutral",
  val isHighlighted: Boolean = false
)

@Serializable
data class AssistantArtifactDto(
  val id: String = "",
  val type: String = "",
  val title: String = "",
  val subtitle: String = "",
  val tone: String = "neutral",
  val body: String = "",
  val items: List<AssistantArtifactItemDto> = emptyList(),
  val headers: List<String> = emptyList(),
  val rows: List<List<String>> = emptyList()
)

@Serializable
data class AssistantMessageDto(
  val id: String,
  val sessionId: String,
  val role: String,
  val content: String,
  val proposalId: String? = null,
  val createdAt: String = "",
  val artifacts: List<AssistantArtifactDto> = emptyList()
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
data class AssistantControlActionDto(
  val id: String,
  val type: String,
  val label: String,
  val description: String = "",
  val payload: Map<String, String> = emptyMap(),
  val requiresConfirmation: Boolean = false
)

@Serializable
data class AssistantMemoryDto(
  val id: String,
  val key: String,
  val content: String,
  val category: String = "context",
  val createdAt: String = "",
  val updatedAt: String = ""
)

@Serializable
data class UpsertMemoryRequestDto(
  val key: String,
  val content: String,
  val category: String = "context"
)

@Serializable
data class WorkspaceContextSnapshotDto(
  val activeTasks: List<JsonObject> = emptyList(),
  val lists: List<JsonObject> = emptyList(),
  val habits: List<JsonObject> = emptyList(),
  val recentFocusMinutes: Int = 0,
  val countdowns: List<JsonObject> = emptyList(),
  val liveFocus: JsonObject? = null,
  val preferences: JsonObject? = null,
  val calendarEvents: List<JsonObject> = emptyList(),
  val calendarAccounts: List<JsonObject> = emptyList(),
  val calendarSummary: JsonObject? = null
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
  val proposal: AssistantProposalDto? = null,
  val actions: List<AssistantControlActionDto> = emptyList(),
  val toolsUsed: List<String> = emptyList()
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
