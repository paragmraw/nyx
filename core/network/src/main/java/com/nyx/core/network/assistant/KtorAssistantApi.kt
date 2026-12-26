package com.nyx.core.network.assistant

import com.nyx.core.domain.model.OllamaSettingsSummary
import com.nyx.core.network.CloudConfig
import com.nyx.core.network.api.CloudApiException
import com.nyx.core.network.api.SessionExpiredException
import com.nyx.core.network.auth.AccessTokenCoordinator
import io.ktor.client.HttpClient
import io.ktor.client.call.body
import io.ktor.client.plugins.timeout
import io.ktor.client.request.delete
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.patch
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.http.encodeURLPathPart
import io.ktor.http.isSuccess
import kotlinx.coroutines.delay
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class KtorAssistantApi @Inject constructor(
  private val client: HttpClient,
  private val config: CloudConfig,
  private val tokens: AccessTokenCoordinator,
  private val ollamaCredentials: OllamaCredentialsStore
) : AssistantApi {

  override suspend fun status(): AssistantStatusDto = authorizedResponse { token ->
    client.get(config.endpoint("/v1/assistant/status")) {
      header(HttpHeaders.Authorization, "Bearer $token")
    }
  }.successBody()

  override suspend fun listSessions(): List<AssistantSessionSummaryDto> = authorizedResponse { token ->
    client.get(config.endpoint("/v1/assistant/sessions")) {
      header(HttpHeaders.Authorization, "Bearer $token")
    }
  }.successBody()

  override suspend fun createSession(title: String?): AssistantSessionDetailDto =
    authorizedResponse(retryTransient = false) { token ->
      client.post(config.endpoint("/v1/assistant/sessions")) {
        header(HttpHeaders.Authorization, "Bearer $token")
        contentType(ContentType.Application.Json)
        setBody(CreateSessionRequestDto(title = title))
      }
    }.successBody()

  override suspend fun getSession(sessionId: String): AssistantSessionDetailDto = authorizedResponse { token ->
    client.get(config.endpoint("/v1/assistant/sessions/${sessionId.encodeURLPathPart()}")) {
      header(HttpHeaders.Authorization, "Bearer $token")
    }
  }.successBody()

  override suspend fun deleteSession(sessionId: String) {
    val response = authorizedResponse { token ->
      client.delete(config.endpoint("/v1/assistant/sessions/${sessionId.encodeURLPathPart()}")) {
        header(HttpHeaders.Authorization, "Bearer $token")
      }
    }
    if (!response.status.isSuccess()) {
      throw CloudApiException(
        response.status.value,
        "Assistant request failed (HTTP ${response.status.value})."
      )
    }
    response.bodyAsText()
  }

  override suspend fun sendMessage(
    sessionId: String,
    request: SendMessageRequestDto
  ): SendMessageResponseDto {
    val apiKey = ollamaCredentials.readApiKey()?.trim()?.takeIf { it.isNotEmpty() }
    val settings = ollamaCredentials.settings.value
    val model = settings.model.trim().takeIf { it.isNotEmpty() }
    val baseUrl = settings.baseUrl.trim().takeIf { it.isNotEmpty() }
    val hasCustomSettings = apiKey != null ||
      (model != null && model != OllamaSettingsSummary.DEFAULT_OLLAMA_MODEL) ||
      (baseUrl != null && baseUrl != OllamaSettingsSummary.DEFAULT_OLLAMA_BASE_URL)

    return authorizedResponse(retryTransient = false) { token ->
      client.post(config.endpoint("/v1/assistant/sessions/${sessionId.encodeURLPathPart()}/messages")) {
        header(HttpHeaders.Authorization, "Bearer $token")
        if (apiKey != null) {
          header(HEADER_OLLAMA_API_KEY, apiKey)
        }
        if (hasCustomSettings && model != null) {
          header(HEADER_OLLAMA_MODEL, model)
        }
        if (hasCustomSettings && baseUrl != null) {
          header(HEADER_OLLAMA_BASE_URL, baseUrl)
        }
        timeout {
          requestTimeoutMillis = LLM_TIMEOUT_MILLIS
          socketTimeoutMillis = LLM_TIMEOUT_MILLIS
        }
        contentType(ContentType.Application.Json)
        setBody(request)
      }
    }.successBody()
  }

  override suspend fun updateProposal(
    proposalId: String,
    request: UpdateProposalRequestDto
  ): AssistantProposalDto = authorizedResponse(retryTransient = false) { token ->
    client.patch(config.endpoint("/v1/assistant/proposals/${proposalId.encodeURLPathPart()}")) {
      header(HttpHeaders.Authorization, "Bearer $token")
      contentType(ContentType.Application.Json)
      setBody(request)
    }
  }.successBody()

  override suspend fun approveProposal(proposalId: String): ApproveProposalResponseDto =
    authorizedResponse(retryTransient = false) { token ->
      client.post(config.endpoint("/v1/assistant/proposals/${proposalId.encodeURLPathPart()}/approve")) {
        header(HttpHeaders.Authorization, "Bearer $token")
      }
    }.successBody()

  override suspend fun rejectProposal(proposalId: String): AssistantProposalDto =
    authorizedResponse(retryTransient = false) { token ->
      client.post(config.endpoint("/v1/assistant/proposals/${proposalId.encodeURLPathPart()}/reject")) {
        header(HttpHeaders.Authorization, "Bearer $token")
      }
    }.successBody()

  private suspend fun authorizedResponse(
    retryTransient: Boolean = true,
    request: suspend (accessToken: String) -> HttpResponse
  ): HttpResponse {
    var token = tokens.validAccessToken()
    var refreshedAfter401 = false
    var transientRetries = 0
    while (true) {
      val response = request(token)
      if (response.status == HttpStatusCode.Unauthorized) {
        response.bodyAsText()
        if (refreshedAfter401) {
          tokens.invalidateSession()
          throw SessionExpiredException()
        }
        token = tokens.afterUnauthorized(token)
        refreshedAfter401 = true
        continue
      }
      if (retryTransient && response.status.value in TRANSIENT_STATUSES && transientRetries < 2) {
        response.bodyAsText()
        delay(1_000L shl transientRetries)
        transientRetries += 1
        token = tokens.validAccessToken()
        continue
      }
      return response
    }
  }

  private suspend inline fun <reified T> HttpResponse.successBody(): T {
    if (!status.isSuccess()) {
      throw CloudApiException(status.value, "Assistant request failed (HTTP ${status.value}).")
    }
    return body()
  }

  companion object {
    const val HEADER_OLLAMA_API_KEY = "X-Ollama-Api-Key"
    const val HEADER_OLLAMA_MODEL = "X-Ollama-Model"
    const val HEADER_OLLAMA_BASE_URL = "X-Ollama-Base-Url"
    const val LLM_TIMEOUT_MILLIS = 90_000L
    private val TRANSIENT_STATUSES = setOf(502, 503, 504)
  }
}
