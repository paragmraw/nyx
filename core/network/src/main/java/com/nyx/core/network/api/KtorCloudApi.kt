package com.nyx.core.network.api

import com.nyx.core.network.CloudConfig
import com.nyx.core.network.auth.AccessTokenCoordinator
import io.ktor.client.HttpClient
import io.ktor.client.call.body
import io.ktor.client.request.delete
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.parameter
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
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class KtorCloudApi @Inject constructor(
  private val client: HttpClient,
  private val config: CloudConfig,
  private val tokens: AccessTokenCoordinator
) : CloudApi {
  override suspend fun beginPasskeyFlow(
    username: String?,
    deviceLabel: String
  ): PasskeyBeginResponse = withTransientRetry {
    client.post(config.endpoint("/v1/auth/passkeys/begin")) {
      contentType(ContentType.Application.Json)
      setBody(PasskeyBeginRequest(username = username, deviceLabel = deviceLabel))
    }.successBody()
  }

  override suspend fun beginPasskeyRegistration(
    username: String?,
    displayName: String?,
    deviceLabel: String
  ): PasskeyOptionsResponse {
    val body = PasskeyRegisterOptionsRequest(
      username = username,
      displayName = displayName,
      deviceLabel = deviceLabel
    )
    return if (username == null) {
      authorizedResponse { token ->
        client.post(config.endpoint("/v1/auth/passkeys/register/options")) {
          header(HttpHeaders.Authorization, "Bearer $token")
          contentType(ContentType.Application.Json)
          setBody(body)
        }
      }.successBody()
    } else {
      withTransientRetry {
        client.post(config.endpoint("/v1/auth/passkeys/register/options")) {
          contentType(ContentType.Application.Json)
          setBody(body)
        }.successBody()
      }
    }
  }

  override suspend fun completePasskeyRegistration(
    challengeId: String,
    credentialJson: String,
    deviceLabel: String,
    authenticated: Boolean
  ): PasskeyRegistrationResponse {
    val body = PasskeyVerifyRequest(
      challengeId = challengeId,
      credentialJson = credentialJson,
      deviceLabel = deviceLabel
    )
    return if (authenticated) {
      authorizedResponse { token ->
        client.post(config.endpoint("/v1/auth/passkeys/register/verify")) {
          header(HttpHeaders.Authorization, "Bearer $token")
          contentType(ContentType.Application.Json)
          setBody(body)
        }
      }.successBody()
    } else {
      withTransientRetry {
        client.post(config.endpoint("/v1/auth/passkeys/register/verify")) {
          contentType(ContentType.Application.Json)
          setBody(body)
        }.successBody()
      }
    }
  }

  override suspend fun beginPasskeyAuthentication(username: String?): PasskeyOptionsResponse =
    withTransientRetry {
      client.post(config.endpoint("/v1/auth/passkeys/authenticate/options")) {
        contentType(ContentType.Application.Json)
        setBody(PasskeyAuthenticateOptionsRequest(username = username))
      }.successBody()
    }

  override suspend fun completePasskeyAuthentication(
    challengeId: String,
    credentialJson: String,
    deviceLabel: String
  ): AuthResponse = withTransientRetry {
    client.post(config.endpoint("/v1/auth/passkeys/authenticate/verify")) {
      contentType(ContentType.Application.Json)
      setBody(
        PasskeyVerifyRequest(
          challengeId = challengeId,
          credentialJson = credentialJson,
          deviceLabel = deviceLabel
        )
      )
    }.successBody()
  }

  override suspend fun listPasskeys(): List<PasskeyCredentialSummary> = authorizedResponse { token ->
    client.get(config.endpoint("/v1/auth/passkeys")) {
      header(HttpHeaders.Authorization, "Bearer $token")
    }
  }.successBody()

  override suspend fun deletePasskey(passkeyId: String) {
    val response = authorizedResponse { token ->
      client.delete(config.endpoint("/v1/auth/passkeys/${passkeyId.encodeURLPathPart()}")) {
        header(HttpHeaders.Authorization, "Bearer $token")
      }
    }
    response.requireSuccess("Delete passkey failed (HTTP ${response.status.value}).")
  }

  override suspend fun listDevices(): List<LinkedDeviceSummary> = authorizedResponse { token ->
    client.get(config.endpoint("/v1/auth/devices")) {
      header(HttpHeaders.Authorization, "Bearer $token")
    }
  }.successBody()

  override suspend fun revokeDevice(familyId: String) {
    val response = authorizedResponse { token ->
      client.delete(config.endpoint("/v1/auth/devices/${familyId.encodeURLPathPart()}")) {
        header(HttpHeaders.Authorization, "Bearer $token")
      }
    }
    response.requireSuccess("Revoke device failed (HTTP ${response.status.value}).")
  }

  override suspend fun createPairing(deviceLabel: String): PairingCreateResponse = withTransientRetry {
    client.post(config.endpoint("/v1/auth/pairing/create")) {
      contentType(ContentType.Application.Json)
      setBody(PairingCreateRequest(deviceLabel = deviceLabel))
    }.successBody()
  }

  override suspend fun lookupPairing(
    pairingId: String?,
    qrToken: String?,
    shortCode: String?
  ): PairingLookupResponse = authorizedResponse { token ->
    client.post(config.endpoint("/v1/auth/pairing/lookup")) {
      header(HttpHeaders.Authorization, "Bearer $token")
      contentType(ContentType.Application.Json)
      setBody(PairingLookupRequest(pairingId = pairingId, qrToken = qrToken, shortCode = shortCode))
    }
  }.successBody()

  override suspend fun approvePairing(
    pairingId: String?,
    qrToken: String?,
    shortCode: String?
  ): PairingApproveResponse = authorizedResponse { token ->
    client.post(config.endpoint("/v1/auth/pairing/approve")) {
      header(HttpHeaders.Authorization, "Bearer $token")
      contentType(ContentType.Application.Json)
      setBody(PairingLookupRequest(pairingId = pairingId, qrToken = qrToken, shortCode = shortCode))
    }
  }.successBody()

  override suspend fun pollPairingStatus(
    pairingId: String,
    pollToken: String
  ): PairingStatusResponse = client.get(
    config.endpoint("/v1/auth/pairing/${pairingId.encodeURLPathPart()}/status")
  ) {
    header(HEADER_PAIRING_POLL_TOKEN, pollToken)
  }.successBody()

  override suspend fun cancelPairing(pairingId: String, pollToken: String) {
    val response = client.post(
      config.endpoint("/v1/auth/pairing/${pairingId.encodeURLPathPart()}/cancel")
    ) {
      header(HEADER_PAIRING_POLL_TOKEN, pollToken)
    }
    response.requireSuccess("Cancel pairing failed (HTTP ${response.status.value}).")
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
    response.requireSuccess("Cloud sign-out failed (HTTP ${response.status.value}).")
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
      throw toCloudApiException("Cloud request failed (HTTP ${status.value}).")
    }
    return body()
  }

  private suspend fun HttpResponse.requireSuccess(fallbackMessage: String) {
    if (!status.isSuccess()) {
      throw toCloudApiException(fallbackMessage)
    }
    bodyAsText()
  }

  private suspend fun HttpResponse.toCloudApiException(fallbackMessage: String): CloudApiException {
    val rawBody = runCatching { bodyAsText() }.getOrNull().orEmpty()
    val detail = extractDetail(rawBody)
    val message = if (detail != null) "$fallbackMessage ($detail)" else fallbackMessage
    return CloudApiException(status.value, message, detail)
  }

  private fun extractDetail(rawBody: String): String? {
    if (rawBody.isBlank()) return null
    return runCatching {
      val element = DETAIL_JSON.parseToJsonElement(rawBody)
      val detail = element.jsonObject["detail"] ?: return@runCatching null
      (detail as? JsonPrimitive)?.takeIf { it.isString }?.content?.takeIf { it.isNotBlank() }
    }.getOrNull()
  }

  private companion object {
    const val HEADER_PAIRING_POLL_TOKEN = "X-Pairing-Poll-Token"
    val TRANSIENT_STATUSES = setOf(502, 503, 504)
    val DETAIL_JSON = Json { ignoreUnknownKeys = true }
  }
}
