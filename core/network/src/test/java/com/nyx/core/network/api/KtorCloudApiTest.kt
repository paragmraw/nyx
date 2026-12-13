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

  @Test
  fun `concurrent 401 responses share one refresh and retry`() = runTest {
    val refreshCalls = AtomicInteger(0)
    val oldAccessCalls = AtomicInteger(0)
    // Hold the first 401 open until both requests have read the old token, so the
    // shared-refresh assertion does not depend on coroutine scheduling.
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
  fun `login posts the username and password to the login endpoint`() = runTest {
    val engine = MockEngine { request ->
      assertEquals("/v1/auth/login", request.url.encodedPath)
      val body = Json.decodeFromString<LoginRequest>((request.body as TextContent).text)
      assertEquals("nyx-user", body.username)
      assertEquals("correct horse battery", body.password)
      jsonResponse(Json.encodeToString(authResponse))
    }
    val store = FakeSessionStore(null)

    val response = api(engine, store).login("nyx-user", "correct horse battery")

    assertEquals("new-access", response.accessToken)
    assertEquals("nyx-user", response.user.username)
  }

  @Test
  fun `registration retries a serverless cold start 502`() = runTest {
    val calls = AtomicInteger(0)
    val engine = MockEngine { request ->
      when (request.url.encodedPath) {
        "/v1/auth/register" -> {
          if (calls.incrementAndGet() == 1) {
            respond("", HttpStatusCode.BadGateway)
          } else {
            jsonResponse(Json.encodeToString(authResponse))
          }
        }
        else -> respond("", HttpStatusCode.NotFound)
      }
    }
    val store = FakeSessionStore(null)

    val response = api(engine, store).register("nyx-user", "correct horse battery")

    assertEquals("new-access", response.accessToken)
    assertEquals(2, calls.get())
  }

  @Test
  fun `taken username surfaces the 409 status for the repository to explain`() = runTest {
    val engine = MockEngine { request ->
      assertEquals("/v1/auth/register", request.url.encodedPath)
      respond("", HttpStatusCode.Conflict)
    }

    val error = runCatching {
      api(engine, FakeSessionStore(null)).register("nyx-user", "correct horse battery")
    }.exceptionOrNull()

    assertEquals(409, (error as CloudApiException).httpStatus)
  }

  @Test
  fun `recovery posts the username, code and new password`() = runTest {
    val engine = MockEngine { request ->
      assertEquals("/v1/auth/recover", request.url.encodedPath)
      val body = Json.decodeFromString<RecoverRequest>((request.body as TextContent).text)
      assertEquals("nyx-user", body.username)
      assertEquals("K7QM-3ZP4-AAAA-BBBB", body.recoveryCode)
      assertEquals("brand new password", body.newPassword)
      jsonResponse(Json.encodeToString(authResponse.copy(recoveryCode = "ZZZZ-YYYY-XXXX-WWWW")))
    }

    val response = api(engine, FakeSessionStore(null))
      .recover("nyx-user", "K7QM-3ZP4-AAAA-BBBB", "brand new password")

    assertEquals("ZZZZ-YYYY-XXXX-WWWW", response.recoveryCode)
  }

  @Test
  fun `password change sends an authorized request and accepts 204`() = runTest {
    val engine = MockEngine { request ->
      assertEquals("/v1/auth/password", request.url.encodedPath)
      assertEquals("Bearer access", request.headers[HttpHeaders.Authorization])
      val body = Json.decodeFromString<ChangePasswordRequest>((request.body as TextContent).text)
      assertEquals("correct horse battery", body.currentPassword)
      assertEquals("brand new password", body.newPassword)
      respond("", HttpStatusCode.NoContent)
    }
    val store = FakeSessionStore(StoredTokens("access", "refresh", farFuture(), user))

    api(engine, store).changePassword("correct horse battery", "brand new password")
  }

  @Test
  fun `password change surfaces a rejected current password as 401`() = runTest {
    val engine = MockEngine { request ->
      when (request.url.encodedPath) {
        "/v1/auth/password" -> respond("", HttpStatusCode.Unauthorized)
        // The coordinator retries once after a refresh; keep that path failing too.
        "/v1/auth/refresh" -> respond("", HttpStatusCode.Unauthorized)
        else -> respond("", HttpStatusCode.NotFound)
      }
    }
    val store = FakeSessionStore(StoredTokens("access", "refresh", farFuture(), user))

    val error = runCatching {
      api(engine, store).changePassword("wrong", "brand new password")
    }.exceptionOrNull()

    // A dead refresh token means the session is over, so the caller sees the expired-session type.
    assertTrue(error is SessionExpiredException || (error as? CloudApiException)?.httpStatus == 401)
  }

  @Test
  fun `recovery code rotation returns the issued code`() = runTest {
    val engine = MockEngine { request ->
      assertEquals("/v1/auth/recovery-code", request.url.encodedPath)
      assertEquals("Bearer access", request.headers[HttpHeaders.Authorization])
      jsonResponse("""{"recoveryCode":"ZZZZ-YYYY-XXXX-WWWW"}""")
    }
    val store = FakeSessionStore(StoredTokens("access", "refresh", farFuture(), user))

    assertEquals("ZZZZ-YYYY-XXXX-WWWW", api(engine, store).rotateRecoveryCode())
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

  private fun io.ktor.client.engine.mock.MockRequestHandleScope.jsonResponse(body: String) = respond(
    body,
    HttpStatusCode.OK,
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
