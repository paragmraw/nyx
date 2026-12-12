package com.example.core.network.api

import com.example.core.network.CloudConfig
import com.example.core.network.auth.AccessTokenCoordinator
import io.ktor.client.HttpClient
import io.ktor.client.call.body
import io.ktor.client.request.header
import io.ktor.client.request.parameter
import io.ktor.client.request.post
import io.ktor.client.request.get
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.http.isSuccess
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class KtorCloudApi @Inject constructor(
  private val client: HttpClient,
  private val config: CloudConfig,
  private val tokens: AccessTokenCoordinator
) : CloudApi {
  override suspend fun authenticateGoogle(idToken: String): AuthResponse {
    val response = client.post(config.endpoint("/v1/auth/google")) {
      contentType(ContentType.Application.Json)
      setBody(GoogleAuthRequest(idToken))
    }
    return response.successBody()
  }

  override suspend fun logout() {
    val response = authorizedResponse { token ->
      client.post(config.endpoint("/v1/auth/logout")) {
        header(HttpHeaders.Authorization, "Bearer $token")
        contentType(ContentType.Application.Json)
        // Revoke only this device's refresh family; other devices remain signed in.
        setBody(LogoutRequest(tokens.currentRefreshToken()))
      }
    }
    if (!response.status.isSuccess()) {
      throw CloudApiException(response.status.value, "Cloud sign-out failed (HTTP ${response.status.value}).")
    }
    response.bodyAsText()
  }

  override suspend fun pull(cursor: Long, limit: Int): PullResponse = authorizedResponse { token ->
    client.get(config.endpoint("/v1/sync/pull")) {
      header(HttpHeaders.Authorization, "Bearer $token")
      parameter("cursor", cursor)
      parameter("limit", limit.coerceIn(1, 200))
    }
  }.successBody()

  override suspend fun push(request: PushRequest): PushResponse = authorizedResponse { token ->
    client.post(config.endpoint("/v1/sync/push")) {
      header(HttpHeaders.Authorization, "Bearer $token")
      contentType(ContentType.Application.Json)
      setBody(request)
    }
  }.successBody()

  /** Every authenticated request retries once after a coordinated refresh on 401. */
  private suspend fun authorizedResponse(
    request: suspend (accessToken: String) -> HttpResponse
  ): HttpResponse {
    val initialToken = tokens.validAccessToken()
    var response = request(initialToken)
    if (response.status == HttpStatusCode.Unauthorized) {
      response.bodyAsText()
      val refreshed = tokens.afterUnauthorized(initialToken)
      response = request(refreshed)
      if (response.status == HttpStatusCode.Unauthorized) {
        response.bodyAsText()
        tokens.invalidateSession()
        throw SessionExpiredException()
      }
    }
    return response
  }

  private suspend inline fun <reified T> HttpResponse.successBody(): T {
    if (!status.isSuccess()) {
      throw CloudApiException(status.value, "Cloud request failed (HTTP ${status.value}).")
    }
    return body()
  }
}
