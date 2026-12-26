package com.nyx.core.network.api

import com.nyx.core.network.CloudConfig
import com.nyx.core.network.auth.AccessTokenCoordinator
import com.nyx.core.network.auth.CloudSession
import com.nyx.core.network.auth.SessionStore
import com.nyx.core.network.auth.StoredTokens
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.TextContent
import io.ktor.http.headersOf
import io.ktor.serialization.kotlinx.json.json
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

class KtorCloudApiTest {
  private val user = CloudUser("user-1", "nyx-user", "User")
  private val authResponse = AuthResponse("new-access", "new-refresh", "bearer", 3600, user)
  private val passkeySummary = PasskeyCredentialSummary(
    id = "pk-1",
    credentialId = "cred-id-1",
    deviceLabel = "Pixel 9",
    transports = listOf("internal"),
    createdAt = "2026-12-26T07:00:00Z"
  )

  @Test
  fun `concurrent 401 responses share one refresh and retry`() = runTest {
    val refreshCalls = AtomicInteger(0)
    val oldAccessCalls = AtomicInteger(0)
    val bothOldRequestsStarted = CompletableDeferred<Unit>()
    val engine = MockEngine { request ->
      when (request.url.encodedPath) {
        "/v1/auth/refresh" -> {
          refreshCalls.incrementAndGet()
          jsonResponse(Json.encodeToString(authResponse))
        }
        "/v1/sync/pull" -> {
          if (request.headers[HttpHeaders.Authorization] == "Bearer old-access") {
            if (oldAccessCalls.incrementAndGet() == 2) bothOldRequestsStarted.complete(Unit)
            withTimeout(5_000) { bothOldRequestsStarted.await() }
            respond("", HttpStatusCode.Unauthorized)
          } else {
            assertEquals("Bearer new-access", request.headers[HttpHeaders.Authorization])
            jsonResponse("""{"changes":[],"nextCursor":0,"hasMore":false}""")
          }
        }
        else -> respond("", HttpStatusCode.NotFound)
      }
    }
    val store = FakeSessionStore(StoredTokens("old-access", "old-refresh", farFuture(), user))
    val api = api(engine, store)

    val responses = listOf(
      async { api.pull(0) },
      async { api.pull(0) }
    ).awaitAll()

    assertEquals(2, responses.size)
    assertEquals(2, oldAccessCalls.get())
    assertEquals(1, refreshCalls.get())
    assertEquals("new-access", store.readTokens()?.accessToken)
  }

  @Test
  fun `rejected refresh clears only session and reports sign in required`() = runTest {
    val engine = MockEngine { request ->
      when (request.url.encodedPath) {
        "/v1/auth/refresh" -> respond("", HttpStatusCode.Unauthorized)
        "/v1/sync/pull" -> respond("", HttpStatusCode.Unauthorized)
        else -> respond("", HttpStatusCode.NotFound)
      }
    }
    val store = FakeSessionStore(StoredTokens("old-access", "old-refresh", farFuture(), user))
    val api = api(engine, store)

    val error = runCatching { api.pull(0) }.exceptionOrNull()

    assertTrue(error is SessionExpiredException)
    assertNull(store.session.value)
    assertNull(store.readTokens())
  }

  @Test
  fun `logout revokes only the current device refresh family`() = runTest {
    val engine = MockEngine { request ->
      assertEquals("/v1/auth/logout", request.url.encodedPath)
      val content = request.body as TextContent
      assertEquals("device-refresh", Json.decodeFromString<LogoutRequest>(content.text).refreshToken)
      respond("", HttpStatusCode.NoContent)
    }
    val store = FakeSessionStore(StoredTokens("device-access", "device-refresh", farFuture(), user))

    api(engine, store).logout()
  }

  @Test
  fun `transient 502 on pull is retried before surfacing failure`() = runTest {
    val calls = AtomicInteger(0)
    val engine = MockEngine { request ->
      when (request.url.encodedPath) {
        "/v1/sync/pull" -> {
          if (calls.incrementAndGet() == 1) {
            respond("", HttpStatusCode.BadGateway)
          } else {
            jsonResponse("""{"changes":[],"nextCursor":0,"hasMore":false}""")
          }
        }
        else -> respond("", HttpStatusCode.NotFound)
      }
    }
    val store = FakeSessionStore(StoredTokens("access", "refresh", farFuture(), user))

    val response = api(engine, store).pull(0)

    assertEquals(0, response.nextCursor)
    assertEquals(2, calls.get())
  }

  @Test
  fun `new-account passkey registration options and verify send unauthenticated requests and retry 502`() = runTest {
    val optionCalls = AtomicInteger(0)
    val regResponse = PasskeyRegistrationResponse(
      accessToken = "acc-1",
      refreshToken = "ref-1",
      expiresIn = 3600,
      user = user,
      passkey = passkeySummary
    )
    val engine = MockEngine { request ->
      when (request.url.encodedPath) {
        "/v1/auth/passkeys/register/options" -> {
          assertNull(request.headers[HttpHeaders.Authorization])
          val body = Json.decodeFromString<PasskeyRegisterOptionsRequest>((request.body as TextContent).text)
          assertEquals("nyx-user", body.username)
          assertEquals("Pixel 9", body.deviceLabel)
          if (optionCalls.incrementAndGet() == 1) {
            respond("", HttpStatusCode.BadGateway)
          } else {
            jsonResponse(Json.encodeToString(PasskeyOptionsResponse("chal-1", """{"challenge":"abc"}""", 300)))
          }
        }
        "/v1/auth/passkeys/register/verify" -> {
          assertNull(request.headers[HttpHeaders.Authorization])
          val body = Json.decodeFromString<PasskeyVerifyRequest>((request.body as TextContent).text)
          assertEquals("chal-1", body.challengeId)
          assertEquals("""{"id":"cred"}""", body.credentialJson)
          jsonResponse(Json.encodeToString(regResponse), HttpStatusCode.Created)
        }
        else -> respond("", HttpStatusCode.NotFound)
      }
    }
    val api = api(engine, FakeSessionStore(null))

    val opts = api.beginPasskeyRegistration("nyx-user", "User", "Pixel 9")
    assertEquals("chal-1", opts.challengeId)
    assertEquals(2, optionCalls.get())

    val verified = api.completePasskeyRegistration("chal-1", """{"id":"cred"}""", "Pixel 9", authenticated = false)
    assertEquals("acc-1", verified.accessToken)
    assertEquals("pk-1", verified.passkey?.id)
  }

  @Test
  fun `beginPasskeyFlow posts to passkeys begin endpoint`() = runTest {
    val engine = MockEngine { request ->
      assertEquals("/v1/auth/passkeys/begin", request.url.encodedPath)
      val body = Json.decodeFromString<PasskeyBeginRequest>((request.body as TextContent).text)
      assertEquals("alice", body.username)
      assertEquals("Pixel 9", body.deviceLabel)
      jsonResponse(
        Json.encodeToString(
          PasskeyBeginResponse("authenticate", "begin-chal", """{"rpId":"nyx.parag.tech"}""", 300)
        )
      )
    }
    val api = api(engine, FakeSessionStore(null))

    val resp = api.beginPasskeyFlow("alice", "Pixel 9")
    assertEquals("authenticate", resp.flow)
    assertEquals("begin-chal", resp.challengeId)
  }

  @Test
  fun `authenticated add-passkey options and verify attach bearer token`() = runTest {
    val engine = MockEngine { request ->
      assertEquals("Bearer access", request.headers[HttpHeaders.Authorization])
      when (request.url.encodedPath) {
        "/v1/auth/passkeys/register/options" -> {
          val body = Json.decodeFromString<PasskeyRegisterOptionsRequest>((request.body as TextContent).text)
          assertNull(body.username)
          assertEquals("Pixel Tablet", body.deviceLabel)
          jsonResponse(Json.encodeToString(PasskeyOptionsResponse("chal-2", """{"challenge":"def"}""", 300)))
        }
        "/v1/auth/passkeys/register/verify" -> {
          jsonResponse(
            Json.encodeToString(
              PasskeyRegistrationResponse("access", "refresh", "bearer", 3600, user, passkeySummary)
            ),
            HttpStatusCode.Created
          )
        }
        else -> respond("", HttpStatusCode.NotFound)
      }
    }
    val store = FakeSessionStore(StoredTokens("access", "refresh", farFuture(), user))
    val api = api(engine, store)

    val opts = api.beginPasskeyRegistration(username = null, displayName = null, deviceLabel = "Pixel Tablet")
    val verified = api.completePasskeyRegistration(opts.challengeId, """{"id":"cred2"}""", "Pixel Tablet", authenticated = true)
    assertEquals("pk-1", verified.passkey?.id)
  }

  @Test
  fun `passkey authentication options and verify exchange assertion for session`() = runTest {
    val engine = MockEngine { request ->
      when (request.url.encodedPath) {
        "/v1/auth/passkeys/authenticate/options" -> {
          val body = Json.decodeFromString<PasskeyAuthenticateOptionsRequest>((request.body as TextContent).text)
          assertEquals("nyx-user", body.username)
          jsonResponse(Json.encodeToString(PasskeyOptionsResponse("auth-chal", """{"rpId":"nyx.parag.tech"}""", 300)))
        }
        "/v1/auth/passkeys/authenticate/verify" -> {
          val body = Json.decodeFromString<PasskeyVerifyRequest>((request.body as TextContent).text)
          assertEquals("auth-chal", body.challengeId)
          assertEquals("Pixel 9", body.deviceLabel)
          jsonResponse(Json.encodeToString(authResponse))
        }
        else -> respond("", HttpStatusCode.NotFound)
      }
    }
    val api = api(engine, FakeSessionStore(null))

    val opts = api.beginPasskeyAuthentication("nyx-user")
    val result = api.completePasskeyAuthentication(opts.challengeId, """{"id":"cred-1"}""", "Pixel 9")
    assertEquals("new-access", result.accessToken)
    assertEquals("nyx-user", result.user.username)
  }

  @Test
  fun `passkey and device management endpoints list and delete with bearer auth`() = runTest {
    val engine = MockEngine { request ->
      assertEquals("Bearer access", request.headers[HttpHeaders.Authorization])
      when {
        request.method == HttpMethod.Get && request.url.encodedPath == "/v1/auth/passkeys" ->
          jsonResponse(Json.encodeToString(listOf(passkeySummary)))
        request.method == HttpMethod.Delete && request.url.encodedPath == "/v1/auth/passkeys/pk%2F1" ->
          respond("", HttpStatusCode.NoContent)
        request.method == HttpMethod.Get && request.url.encodedPath == "/v1/auth/devices" ->
          jsonResponse(Json.encodeToString(listOf(LinkedDeviceSummary("fam-1", "Pixel 9", "2026-12-26T07:00:00Z"))))
        request.method == HttpMethod.Delete && request.url.encodedPath == "/v1/auth/devices/fam-1" ->
          respond("", HttpStatusCode.NoContent)
        else -> respond("", HttpStatusCode.NotFound)
      }
    }
    val store = FakeSessionStore(StoredTokens("access", "refresh", farFuture(), user))
    val api = api(engine, store)

    assertEquals(1, api.listPasskeys().size)
    api.deletePasskey("pk/1")
    assertEquals("fam-1", api.listDevices().single().id)
    api.revokeDevice("fam-1")
  }

  @Test
  fun `pairing endpoints cover create, lookup, approve, status poll header and cancel`() = runTest {
    val engine = MockEngine { request ->
      when (request.url.encodedPath) {
        "/v1/auth/pairing/create" -> {
          val body = Json.decodeFromString<PairingCreateRequest>((request.body as TextContent).text)
          assertEquals("Pixel Tablet", body.deviceLabel)
          jsonResponse(
            Json.encodeToString(
              PairingCreateResponse(
                pairingId = "pair-1",
                shortCode = "ABCD-EFGH",
                qrPayload = "nyx://pair?v=1&id=pair-1&token=qt-1&code=ABCDEFGH",
                pollToken = "poll-secret",
                expiresAt = "2026-12-26T07:02:30Z",
                expiresIn = 150
              )
            ),
            HttpStatusCode.Created
          )
        }
        "/v1/auth/pairing/lookup" -> {
          assertEquals("Bearer access", request.headers[HttpHeaders.Authorization])
          val body = Json.decodeFromString<PairingLookupRequest>((request.body as TextContent).text)
          assertEquals("ABCDEFGH", body.shortCode)
          jsonResponse(
            Json.encodeToString(
              PairingLookupResponse("pair-1", "Pixel Tablet", "ABCD-EFGH", "2026-12-26T07:02:30Z", 140)
            )
          )
        }
        "/v1/auth/pairing/approve" -> {
          assertEquals("Bearer access", request.headers[HttpHeaders.Authorization])
          jsonResponse(
            Json.encodeToString(PairingApproveResponse("pair-1", "approved", "Pixel Tablet", "fam-2"))
          )
        }
        "/v1/auth/pairing/pair-1/status" -> {
          assertEquals("poll-secret", request.headers["X-Pairing-Poll-Token"])
          jsonResponse(Json.encodeToString(PairingStatusResponse("approved", 0, authResponse)))
        }
        "/v1/auth/pairing/pair-1/cancel" -> {
          assertEquals("poll-secret", request.headers["X-Pairing-Poll-Token"])
          respond("", HttpStatusCode.NoContent)
        }
        else -> respond("", HttpStatusCode.NotFound)
      }
    }
    val store = FakeSessionStore(StoredTokens("access", "refresh", farFuture(), user))
    val api = api(engine, store)

    val created = api.createPairing("Pixel Tablet")
    assertEquals("pair-1", created.pairingId)

    val lookup = api.lookupPairing(null, null, "ABCDEFGH")
    assertEquals("Pixel Tablet", lookup.deviceLabel)

    val approved = api.approvePairing(null, null, "ABCDEFGH")
    assertEquals("fam-2", approved.familyId)

    val status = api.pollPairingStatus("pair-1", "poll-secret")
    assertEquals("approved", status.status)
    assertEquals("new-access", status.tokens?.accessToken)

    api.cancelPairing("pair-1", "poll-secret")
  }

  @Test
  fun `error responses extract detail field into CloudApiException`() = runTest {
    val engine = MockEngine { request ->
      when (request.url.encodedPath) {
        "/v1/auth/passkeys/register/options" -> respond(
          """{"detail":"username_taken"}""",
          HttpStatusCode.Conflict,
          headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString())
        )
        "/v1/auth/pairing/pair-1/status" -> respond(
          """{"detail":"pairing_expired"}""",
          HttpStatusCode.Gone,
          headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString())
        )
        else -> respond("", HttpStatusCode.NotFound)
      }
    }
    val api = api(engine, FakeSessionStore(null))

    val conflict = runCatching {
      api.beginPasskeyRegistration("alice", "Alice", "Pixel 9")
    }.exceptionOrNull() as CloudApiException
    assertEquals(409, conflict.httpStatus)
    assertEquals("username_taken", conflict.detail)
    assertTrue(conflict.message.orEmpty().contains("username_taken"))

    val gone = runCatching {
      api.pollPairingStatus("pair-1", "poll-secret")
    }.exceptionOrNull() as CloudApiException
    assertEquals(410, gone.httpStatus)
    assertEquals("pairing_expired", gone.detail)
  }

  @Test
  fun `token snapshot never exposes secrets through toString`() {
    val value = StoredTokens("secret-access", "secret-refresh", farFuture(), user).toString()
    assertFalse(value.contains("secret-access"))
    assertFalse(value.contains("secret-refresh"))
    assertTrue(value.contains("REDACTED"))
  }

  private fun api(engine: MockEngine, store: SessionStore): KtorCloudApi {
    val client = HttpClient(engine) {
      install(ContentNegotiation) { json(Json { ignoreUnknownKeys = true }) }
    }
    val config = CloudConfig("https://cloud.example.com")
    return KtorCloudApi(client, config, AccessTokenCoordinator(client, config, store))
  }

  private fun io.ktor.client.engine.mock.MockRequestHandleScope.jsonResponse(
    body: String,
    status: HttpStatusCode = HttpStatusCode.OK
  ) = respond(
    body,
    status,
    headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString())
  )

  private fun farFuture() = System.currentTimeMillis() + 3_600_000L
}

private class FakeSessionStore(initial: StoredTokens?) : SessionStore {
  private var tokens = initial
  private val mutableSession = MutableStateFlow(initial?.let { CloudSession(it.user, it.expiresAtMillis) })
  override val session: StateFlow<CloudSession?> = mutableSession

  override suspend fun readTokens(): StoredTokens? = tokens

  override suspend fun save(response: AuthResponse) {
    val expiry = System.currentTimeMillis() + response.expiresIn * 1000
    tokens = StoredTokens(response.accessToken, response.refreshToken, expiry, response.user)
    mutableSession.value = CloudSession(response.user, expiry)
  }

  override suspend fun clear() {
    tokens = null
    mutableSession.value = null
  }
}
