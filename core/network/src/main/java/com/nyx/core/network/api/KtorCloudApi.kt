package com.nyx.core.network.api

import com.nyx.core.network.CloudConfig
import com.nyx.core.network.auth.AccessTokenCoordinator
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
import kotlinx.coroutines.delay
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class KtorCloudApi @Inject constructor(
  private val client: HttpClient,
  private val config: CloudConfig,
  private val tokens: AccessTokenCoordinator
) : CloudApi {
  override suspend fun register(username: String, password: String): AuthResponse = withTransientRetry {
    val response = client.post(config.endpoint("/v1/auth/register")) {
      contentType(ContentType.Application.Json)
      setBody(RegisterRequest(username, password))
    }
    response.successBody<AuthResponse>()
  }

  override suspend fun login(username: String, password: String): AuthResponse = withTransientRetry {
    val response = client.post(config.endpoint("/v1/auth/login")) {
      contentType(ContentType.Application.Json)
      setBody(LoginRequest(username, password))
    }
    response.successBody<AuthResponse>()
  }

  override suspend fun recover(
    username: String,
    recoveryCode: String,
    newPassword: String
  ): AuthResponse = withTransientRetry {
    val response = client.post(config.endpoint("/v1/auth/recover")) {
      contentType(ContentType.Application.Json)
      setBody(RecoverRequest(username, recoveryCode, newPassword))
    }
    response.successBody<AuthResponse>()
  }

  override suspend fun changePassword(currentPassword: String, newPassword: String) {
    val response = authorizedResponse { token ->
      client.post(config.endpoint("/v1/auth/password")) {
        header(HttpHeaders.Authorization, "Bearer $token")
        contentType(ContentType.Application.Json)
        setBody(ChangePasswordRequest(currentPassword, newPassword))
      }
    }
    if (!response.status.isSuccess()) {
      throw CloudApiException(
        response.status.value,
        "Password change failed (HTTP ${response.status.value})."
      )
    }
    response.bodyAsText()
  }

  override suspend fun rotateRecoveryCode(): String = authorizedResponse { token ->
    client.post(config.endpoint("/v1/auth/recovery-code")) {
      header(HttpHeaders.Authorization, "Bearer $token")
    }
  }.successBody<RecoveryCodeResponse>().recoveryCode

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

  /**
   * Every authenticated request retries once after a coordinated refresh on 401.
   * Railway serverless cold starts can return 502/503/504 before the container
   * accepts traffic, so those statuses get two short retries. The refresh call is
   * never retried here; replaying a rotated refresh token would revoke the family.
   */
  private suspend fun authorizedResponse(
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
      if (response.status.value in TRANSIENT_STATUSES && transientRetries < 2) {
        response.bodyAsText()
        delay(1_000L shl transientRetries)
        transientRetries += 1
        token = tokens.validAccessToken()
        continue
      }
      return response
    }
  }

  /** Retries the credential exchange across a serverless cold-start gateway error. */
  private suspend fun <T> withTransientRetry(block: suspend () -> T): T {
    val delays = longArrayOf(1_000L, 2_000L, 4_000L)
    var last: Throwable? = null
    for (attempt in 0..delays.size) {
      try {
        return block()
      } catch (error: CloudApiException) {
        if (error.httpStatus !in TRANSIENT_STATUSES || attempt == delays.size) throw error
        last = error
      } catch (error: IOException) {
        if (attempt == delays.size) throw error
        last = error
      }
      delay(delays[attempt])
    }
    throw last ?: IllegalStateException("Cloud request retry exhausted.")
  }

  private suspend inline fun <reified T> HttpResponse.successBody(): T {
    if (!status.isSuccess()) {
      throw CloudApiException(status.value, "Cloud request failed (HTTP ${status.value}).")
    }
    return body()
  }

  private companion object {
    val TRANSIENT_STATUSES = setOf(502, 503, 504)
  }
}
