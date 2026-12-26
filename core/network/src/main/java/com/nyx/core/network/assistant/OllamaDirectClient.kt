package com.nyx.core.network.assistant

import com.nyx.core.domain.model.AssistantMessage
import com.nyx.core.domain.model.AssistantMode
import com.nyx.core.domain.model.AssistantRole
import com.nyx.core.domain.model.OllamaSettingsSummary
import com.nyx.core.network.CloudConfigurationException
import com.nyx.core.network.api.CloudApiException
import io.ktor.client.HttpClient
import io.ktor.client.call.body
import io.ktor.client.plugins.timeout
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.contentType
import io.ktor.http.isSuccess
import kotlinx.coroutines.CancellationException
import java.net.URI
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
open class OllamaDirectClient @Inject constructor(
  private val client: HttpClient,
  private val credentialsStore: OllamaCredentialsStore
) {
  open suspend fun sendChat(
    userMessage: String,
    mode: AssistantMode = AssistantMode.CHAT,
    history: List<AssistantMessage> = emptyList(),
    workspaceContext: WorkspaceContextSnapshotDto? = null
  ): ParsedHermesResponse {
    val settings = credentialsStore.settings.value
    val apiKey = credentialsStore.readApiKey()?.trim()?.takeIf { it.isNotEmpty() }
    val endpoint = normalizeOllamaChatUrl(settings.baseUrl)
    val model = settings.model.trim().ifBlank { OllamaSettingsSummary.DEFAULT_OLLAMA_MODEL }

    if (apiKey == null && isCloudOllamaHost(endpoint)) {
      throw CloudConfigurationException(
        "Ollama API key is not configured. Add your key in Assistant Settings to use direct Ollama."
      )
    }

    val messages = buildMessages(
      userMessage = userMessage,
      mode = mode,
      history = history,
      workspaceContext = workspaceContext
    )

    val response = try {
      client.post(endpoint) {
        contentType(ContentType.Application.Json)
        if (apiKey != null) {
          header(HttpHeaders.Authorization, "Bearer $apiKey")
        }
        timeout {
          requestTimeoutMillis = KtorAssistantApi.LLM_TIMEOUT_MILLIS
          socketTimeoutMillis = KtorAssistantApi.LLM_TIMEOUT_MILLIS
        }
        setBody(
          OllamaChatRequestDto(
            model = model,
            messages = messages,
            stream = false
          )
        )
      }
    } catch (cancelled: CancellationException) {
      throw cancelled
    } catch (error: Exception) {
      throw CloudApiException(
        0,
        redactSecret("Could not reach Ollama endpoint: ${error.message ?: "network error"}", apiKey)
      )
    }

    if (!response.status.isSuccess()) {
      runCatching { response.bodyAsText() }
      throw CloudApiException(
        response.status.value,
        "Ollama request failed (HTTP ${response.status.value})."
      )
    }

    val dto = try {
      response.body<OllamaChatResponseDto>()
    } catch (cancelled: CancellationException) {
      throw cancelled
    } catch (error: Exception) {
      throw CloudApiException(
        502,
        redactSecret("Malformed Ollama response: ${error.message ?: "invalid JSON"}", apiKey)
      )
    }

    val content = dto.message?.content ?: dto.response ?: ""
    if (content.isBlank()) {
      throw CloudApiException(502, "Ollama returned an empty response.")
    }
    return HermesResponseParser.parse(content)
  }

  private fun buildMessages(
    userMessage: String,
    mode: AssistantMode,
    history: List<AssistantMessage>,
    workspaceContext: WorkspaceContextSnapshotDto?
  ): List<OllamaChatMessageDto> {
    val result = mutableListOf<OllamaChatMessageDto>()
    val contextBlock = formatWorkspaceContext(workspaceContext)
    val systemPrompt = if (contextBlock.isNullOrBlank()) {
      HermesResponseParser.HERMES_SYSTEM_PROMPT.trim()
    } else {
      "${HermesResponseParser.HERMES_SYSTEM_PROMPT.trim()}\n\nCurrent workspace context:\n$contextBlock"
    }
    result.add(OllamaChatMessageDto(role = "system", content = systemPrompt))

    history.forEach { message ->
      val role = when (message.role) {
        AssistantRole.USER -> "user"
        AssistantRole.ASSISTANT -> "assistant"
      }
      if (message.content.isNotBlank()) {
        result.add(OllamaChatMessageDto(role = role, content = message.content))
      }
    }

    val instruction = modeInstruction(mode)
    val userContent = if (instruction.isBlank()) {
      userMessage
    } else {
      "[Mode: $instruction]\n$userMessage"
    }
    result.add(OllamaChatMessageDto(role = "user", content = userContent))
    return result
  }

  companion object {
    fun normalizeOllamaChatUrl(baseUrl: String): String {
      val trimmed = baseUrl.trim().trimEnd('/')
        .ifBlank { OllamaSettingsSummary.DEFAULT_OLLAMA_BASE_URL.trimEnd('/') }
      return if (trimmed.endsWith("/api", ignoreCase = true)) {
        "$trimmed/chat"
      } else {
        "$trimmed/api/chat"
      }
    }

    fun modeInstruction(mode: AssistantMode): String = when (mode) {
      AssistantMode.CHAT -> ""
      AssistantMode.PLAN_DAY -> "Plan the user's day with prioritized tasks and realistic pomodoro estimates."
      AssistantMode.BREAK_DOWN_PROJECT -> "Break down the project into a clear parent task and ordered subtasks using parentTempId."
      AssistantMode.BRAIN_DUMP -> "Extract structured, actionable tasks from the user's unstructured brain dump."
    }

    fun formatWorkspaceContext(context: WorkspaceContextSnapshotDto?): String? {
      if (context == null) return null
      val sections = mutableListOf<String>()
      if (context.lists.isNotEmpty()) {
        sections.add("Lists: ${context.lists.joinToString(", ") { it.toString() }}")
      }
      if (context.activeTasks.isNotEmpty()) {
        sections.add("Active tasks: ${context.activeTasks.joinToString(", ") { it.toString() }}")
      }
      if (context.habits.isNotEmpty()) {
        sections.add("Habits: ${context.habits.joinToString(", ") { it.toString() }}")
      }
      if (context.recentFocusMinutes > 0) {
        sections.add("Recent focus minutes: ${context.recentFocusMinutes}")
      }
      return sections.takeIf { it.isNotEmpty() }?.joinToString("\n")
    }

    private fun isCloudOllamaHost(url: String): Boolean {
      val host = runCatching { URI(url).host?.lowercase() }.getOrNull() ?: return true
      return host == "ollama.com" || host.endsWith(".ollama.com")
    }

    private fun redactSecret(message: String, secret: String?): String =
      if (!secret.isNullOrEmpty() && message.contains(secret)) {
        message.replace(secret, "[REDACTED]")
      } else {
        message
      }
  }
}
