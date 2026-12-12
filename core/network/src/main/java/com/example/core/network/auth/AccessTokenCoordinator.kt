package com.example.core.network.auth

import com.example.core.network.CloudConfig
import com.example.core.network.api.AuthResponse
import com.example.core.network.api.AuthenticationRequiredException
import com.example.core.network.api.CloudApiException
import com.example.core.network.api.RefreshRequest
import com.example.core.network.api.SessionExpiredException
import io.ktor.client.HttpClient
import io.ktor.client.call.body
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.http.isSuccess
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import javax.inject.Inject
import javax.inject.Singleton

/** Proactive expiry checks and single-flight refresh shared by HTTP and realtime callers. */
@Singleton
class AccessTokenCoordinator @Inject internal constructor(
  private val client: HttpClient,
  private val config: CloudConfig,
  private val sessionStore: SessionStore
) {
  private val refreshMutex = Mutex()

  suspend fun validAccessToken(): String {
    val snapshot = sessionStore.readTokens() ?: throw AuthenticationRequiredException()
    if (!snapshot.isExpiring(System.currentTimeMillis())) return snapshot.accessToken
    return refreshMutex.withLock {
      val current = sessionStore.readTokens() ?: throw AuthenticationRequiredException()
      if (!current.isExpiring(System.currentTimeMillis())) current.accessToken else refresh(current).accessToken
    }
  }

  /** Refresh once after HTTP 401; concurrent callers reuse the already rotated token. */
  suspend fun afterUnauthorized(failedAccessToken: String): String = refreshMutex.withLock {
    val current = sessionStore.readTokens() ?: throw AuthenticationRequiredException()
    if (current.accessToken != failedAccessToken && !current.isExpiring(System.currentTimeMillis())) {
      return@withLock current.accessToken
    }
    refresh(current).accessToken
  }

  suspend fun currentRefreshToken(): String =
    sessionStore.readTokens()?.refreshToken ?: throw AuthenticationRequiredException()

  suspend fun invalidateSession() = sessionStore.clear()

  private suspend fun refresh(snapshot: StoredTokens): StoredTokens {
    val response: HttpResponse = client.post(config.endpoint("/v1/auth/refresh")) {
      contentType(ContentType.Application.Json)
      // No Authorization header: a stale access token must never be sent to refresh.
      setBody(RefreshRequest(snapshot.refreshToken))
    }
    if (response.status == HttpStatusCode.Unauthorized ||
      response.status == HttpStatusCode.BadRequest ||
      response.status == HttpStatusCode.Forbidden
    ) {
      sessionStore.clear()
      throw SessionExpiredException()
    }
    if (!response.status.isSuccess()) {
      throw CloudApiException(response.status.value, "Token refresh failed (HTTP ${response.status.value}).")
    }
    val auth = response.body<AuthResponse>()
    sessionStore.save(auth)
    return sessionStore.readTokens() ?: throw SessionExpiredException()
  }
}
