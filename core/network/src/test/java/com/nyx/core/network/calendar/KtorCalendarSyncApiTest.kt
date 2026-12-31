package com.nyx.core.network.calendar

import com.nyx.core.network.CloudConfig
import com.nyx.core.network.api.AuthResponse
import com.nyx.core.network.api.CloudApiException
import com.nyx.core.network.api.CloudUser
import com.nyx.core.network.assistant.WorkspaceContextSnapshotDto
import com.nyx.core.network.auth.AccessTokenCoordinator
import com.nyx.core.network.auth.CloudSession
import com.nyx.core.network.auth.SessionStore
import com.nyx.core.network.auth.StoredTokens
import java.io.IOException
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
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class KtorCalendarSyncApiTest {
  private val json = Json {
    ignoreUnknownKeys = true
    explicitNulls = false
    encodeDefaults = true
  }
  private val user = CloudUser("user-1", "nyx-user", "User")

  @Test
  fun `pushSync and status call expected authenticated endpoints`() = runTest {
    val calls = mutableListOf<String>()
    val engine = MockEngine { request ->
      calls += "${request.method.value} ${request.url.encodedPath}"
      assertEquals("Bearer access-token", request.headers[HttpHeaders.Authorization])
      when {
        request.method == HttpMethod.Post && request.url.encodedPath == "/v1/calendars/sync/push" -> {
          val payload = json.decodeFromString<CalendarSyncPushRequestDto>((request.body as TextContent).text)
          assertEquals(1, payload.accounts.size)
          assertEquals(1, payload.events.size)
          assertEquals("GOOGLE_CALENDAR", payload.accounts.single().providerType)
          assertEquals("MEETING", payload.events.single().category)
          respond(
            json.encodeToString(CalendarSyncPushResponseDto(acceptedAccounts = 1, acceptedEvents = 1, syncedAtMillis = 999L)),
            HttpStatusCode.OK,
            headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString())
          )
        }
        request.method == HttpMethod.Get && request.url.encodedPath == "/v1/calendars/status" -> {
          respond(
            json.encodeToString(
              CalendarSyncStatusDto(
                accountCount = 2,
                eventCount = 12,
                lastSyncedAtMillis = 999L,
                providerCounts = mapOf("GOOGLE_CALENDAR" to 1, "ICAL_SUBSCRIPTION" to 1)
              )
            ),
            HttpStatusCode.OK,
            headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString())
          )
        }
        else -> respond("", HttpStatusCode.NotFound)
      }
    }

    val calendarApi = api(engine, MockEngine { respond("", HttpStatusCode.NotFound) })
    val pushResp = calendarApi.pushSync(
      CalendarSyncPushRequestDto(
        accounts = listOf(
          CalendarAccountSyncDto(
            id = "device_1",
            providerType = "GOOGLE_CALENDAR",
            displayName = "Work",
            accountIdentifier = "alice@gmail.com",
            accountEmail = "alice@gmail.com"
          )
        ),
        events = listOf(
          CalendarEventSyncDto(
            id = "evt_1",
            accountId = "device_1",
            externalEventId = "100",
            title = "Standup",
            startMillis = 1_000L,
            endMillis = 2_000L,
            category = "MEETING"
          )
        ),
        removeAccountIds = listOf("device_old_1"),
        syncedAtMillis = 999L
      )
    )
    assertEquals(1, pushResp.acceptedAccounts)
    assertEquals(1, pushResp.acceptedEvents)

    val statusResp = calendarApi.status()
    assertEquals(2, statusResp.accountCount)
    assertEquals(12, statusResp.eventCount)
    assertEquals(1, statusResp.providerCounts["ICAL_SUBSCRIPTION"])
    assertEquals(listOf("POST /v1/calendars/sync/push", "GET /v1/calendars/status"), calls)
  }

  @Test
  fun `fetchIcsFeed rejects non-https urls`() = runTest {
    val calendarApi = api(MockEngine { respond("", HttpStatusCode.OK) }, MockEngine { respond("ok", HttpStatusCode.OK) })
    assertTrue(calendarApi.fetchIcsFeed("http://example.com/cal.ics").isFailure)
    assertTrue(calendarApi.fetchIcsFeed("file:///etc/passwd").isFailure)
    assertTrue(calendarApi.fetchIcsFeed("").isFailure)
  }

  @Test
  fun `fetchIcsFeed blocks redirects to non-https urls`() = runTest {
    val icsEngine = MockEngine { request ->
      if (request.url.host == "example.com") {
        respond(
          "",
          HttpStatusCode.Found,
          headersOf(HttpHeaders.Location, "http://insecure.example.com/cal.ics")
        )
      } else {
        respond("BEGIN:VCALENDAR\nEND:VCALENDAR", HttpStatusCode.OK)
      }
    }
    val calendarApi = api(MockEngine { respond("", HttpStatusCode.OK) }, icsEngine)
    val result = calendarApi.fetchIcsFeed("https://example.com/cal.ics")
    assertTrue(result.isFailure)
    assertTrue(result.exceptionOrNull() is SecurityException)
  }

  @Test
  fun `fetchIcsFeed follows https redirect and enforces 2 MB cap`() = runTest {
    val body = "BEGIN:VCALENDAR\nPRODID:-//Test//Test//EN\nEND:VCALENDAR"
    val icsEngine = MockEngine { request ->
      when (request.url.host) {
        "redirect.example.com" -> respond(
          "",
          HttpStatusCode.MovedPermanently,
          headersOf(HttpHeaders.Location, "https://cdn.example.com/feed.ics")
        )
        "cdn.example.com" -> respond(body, HttpStatusCode.OK)
        "huge.example.com" -> respond("A".repeat(KtorCalendarSyncApi.MAX_ICS_BYTES + 1), HttpStatusCode.OK)
        else -> respond("", HttpStatusCode.NotFound)
      }
    }
    val calendarApi = api(MockEngine { respond("", HttpStatusCode.OK) }, icsEngine)

    val ok = calendarApi.fetchIcsFeed("https://redirect.example.com/start.ics")
    assertTrue(ok.isSuccess)
    assertEquals(body, ok.getOrThrow())

    val tooBig = calendarApi.fetchIcsFeed("https://huge.example.com/big.ics")
    assertTrue(tooBig.isFailure)
  }

  @Test
  fun `WorkspaceContextSnapshotDto serializes calendar fields with defaults`() {
    val snapshot = WorkspaceContextSnapshotDto(
      calendarEvents = listOf(JsonObject(mapOf("title" to JsonPrimitive("Sync")))),
      calendarAccounts = listOf(JsonObject(mapOf("provider" to JsonPrimitive("GOOGLE_CALENDAR")))),
      calendarSummary = JsonObject(mapOf("count" to JsonPrimitive(1)))
    )
    val encoded = json.encodeToString(snapshot)
    val decoded = json.decodeFromString<WorkspaceContextSnapshotDto>(encoded)
    assertEquals(1, decoded.calendarEvents.size)
    assertEquals(1, decoded.calendarAccounts.size)
    assertEquals(JsonPrimitive(1), decoded.calendarSummary?.get("count"))
  }

  @Test
  fun `pushSync deserializes backend field names and merge counts`() = runTest {
    val engine = MockEngine {
      respond(
        """{"accountCount":3,"eventCount":42,"syncedAtMillis":123456,"mergedEventCount":38,"duplicatesCancelled":4,"conflictsCount":1}""",
        HttpStatusCode.OK,
        headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString())
      )
    }

    val response = api(engine, MockEngine { respond("", HttpStatusCode.NotFound) })
      .pushSync(CalendarSyncPushRequestDto(syncedAtMillis = 123456L))

    assertEquals(3, response.acceptedAccounts)
    assertEquals(42, response.acceptedEvents)
    assertEquals(123456L, response.syncedAtMillis)
    assertEquals(38, response.mergedEventCount)
    assertEquals(4, response.duplicatesCancelled)
    assertEquals(1, response.conflictsCount)
  }

  @Test
  fun `pushSync retries transient 503 and succeeds`() = runTest {
    var attempts = 0
    val engine = MockEngine {
      attempts++
      if (attempts == 1) {
        respond("temporarily unavailable", HttpStatusCode.ServiceUnavailable)
      } else {
        respond(
          """{"accountCount":1,"eventCount":5,"syncedAtMillis":222}""",
          HttpStatusCode.OK,
          headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString())
        )
      }
    }

    val response = api(engine, MockEngine { respond("", HttpStatusCode.NotFound) })
      .pushSync(CalendarSyncPushRequestDto(syncedAtMillis = 222L))

    assertEquals(2, attempts)
    assertEquals(1, response.acceptedAccounts)
    assertEquals(5, response.acceptedEvents)
    assertEquals(222L, response.syncedAtMillis)
  }

  @Test
  fun `pushSync returns actionable message on HTTP 422`() = runTest {
    val engine = MockEngine {
      respond(
        "{\n  \"detail\": \"events[0].endMillis must be >= startMillis\"\n}",
        HttpStatusCode.UnprocessableEntity,
        headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString())
      )
    }

    val error = runCatching {
      api(engine, MockEngine { respond("", HttpStatusCode.NotFound) })
        .pushSync(CalendarSyncPushRequestDto(syncedAtMillis = 1L))
    }.exceptionOrNull() as CloudApiException

    assertEquals(422, error.httpStatus)
    val message = error.message.orEmpty()
    assertTrue(message.contains("422"))
    assertTrue(message.contains("validation", ignoreCase = true))
    assertTrue(message.contains("events[0].endMillis must be >= startMillis"))
    assertTrue(!message.contains('\n'))
  }

  @Test
  fun `fetchIcsFeed rejects HTML SSO login page and non-ICS text without retrying`() = runTest {
    var htmlAttempts = 0
    var plainAttempts = 0
    val icsEngine = MockEngine { request ->
      when (request.url.host) {
        "sso.example.com" -> {
          htmlAttempts++
          respond(
            "<html><body>Sign in to Microsoft 365</body></html>",
            HttpStatusCode.OK,
            headersOf(HttpHeaders.ContentType, "text/html; charset=utf-8")
          )
        }
        "plain.example.com" -> {
          plainAttempts++
          respond(
            "Organization login required",
            HttpStatusCode.OK,
            headersOf(HttpHeaders.ContentType, ContentType.Text.Plain.toString())
          )
        }
        else -> respond("", HttpStatusCode.NotFound)
      }
    }
    val calendarApi = api(MockEngine { respond("", HttpStatusCode.OK) }, icsEngine)

    val htmlResult = calendarApi.fetchIcsFeed("https://sso.example.com/calendar.ics")
    assertTrue(htmlResult.isFailure)
    val htmlError = htmlResult.exceptionOrNull()
    assertTrue(htmlError is IllegalStateException)
    assertTrue(htmlError?.message.orEmpty().contains("web/sign-in page"))
    assertEquals(1, htmlAttempts)

    val plainResult = calendarApi.fetchIcsFeed("https://plain.example.com/calendar.ics")
    assertTrue(plainResult.isFailure)
    val plainError = plainResult.exceptionOrNull()
    assertTrue(plainError is IllegalStateException)
    assertTrue(plainError?.message.orEmpty().contains("web/sign-in page"))
    assertEquals(1, plainAttempts)
  }

  @Test
  fun `fetchIcsFeed reports clear errors for 401 403 and 404 without retrying`() = runTest {
    val attempts = mutableMapOf<String, Int>()
    val icsEngine = MockEngine { request ->
      attempts[request.url.host] = (attempts[request.url.host] ?: 0) + 1
      when (request.url.host) {
        "unauth.example.com" -> respond("Unauthorized", HttpStatusCode.Unauthorized)
        "forbidden.example.com" -> respond("Forbidden", HttpStatusCode.Forbidden)
        "missing.example.com" -> respond("Not found", HttpStatusCode.NotFound)
        else -> respond("", HttpStatusCode.NotFound)
      }
    }
    val calendarApi = api(MockEngine { respond("", HttpStatusCode.OK) }, icsEngine)

    val res401 = calendarApi.fetchIcsFeed("https://unauth.example.com/cal.ics")
    val err401 = res401.exceptionOrNull() as CloudApiException
    assertEquals(401, err401.httpStatus)
    assertTrue(err401.message.orEmpty().contains("Access denied (HTTP 401)"))
    assertEquals(1, attempts["unauth.example.com"])

    val res403 = calendarApi.fetchIcsFeed("https://forbidden.example.com/cal.ics")
    val err403 = res403.exceptionOrNull() as CloudApiException
    assertEquals(403, err403.httpStatus)
    assertTrue(err403.message.orEmpty().contains("Access denied (HTTP 403)"))
    assertEquals(1, attempts["forbidden.example.com"])

    val res404 = calendarApi.fetchIcsFeed("https://missing.example.com/cal.ics")
    val err404 = res404.exceptionOrNull() as CloudApiException
    assertEquals(404, err404.httpStatus)
    assertTrue(err404.message.orEmpty().contains("Calendar feed not found (HTTP 404)"))
    assertEquals(1, attempts["missing.example.com"])
  }

  @Test
  fun `fetchIcsFeed retries transient 503 and succeeds`() = runTest {
    val body = "BEGIN:VCALENDAR\nPRODID:-//Test//Test//EN\nEND:VCALENDAR"
    var attempts = 0
    val icsEngine = MockEngine {
      attempts++
      if (attempts == 1) {
        respond("Service unavailable", HttpStatusCode.ServiceUnavailable)
      } else {
        respond(body, HttpStatusCode.OK, headersOf(HttpHeaders.ContentType, "text/calendar"))
      }
    }

    val result = api(MockEngine { respond("", HttpStatusCode.OK) }, icsEngine)
      .fetchIcsFeed("https://flaky.example.com/cal.ics")

    assertEquals(2, attempts)
    assertTrue(result.isSuccess)
    assertEquals(body, result.getOrThrow())
  }

  @Test
  fun `fetchIcsFeed retries transient IOException and 429 and succeeds`() = runTest {
    val body = "BEGIN:VCALENDAR\nPRODID:-//Test//Test//EN\nEND:VCALENDAR"
    var attempts = 0
    val icsEngine = MockEngine {
      attempts++
      when (attempts) {
        1 -> throw IOException("Connection reset")
        2 -> respond("Too many requests", HttpStatusCode.TooManyRequests)
        else -> respond(body, HttpStatusCode.OK, headersOf(HttpHeaders.ContentType, "text/calendar"))
      }
    }

    val result = api(MockEngine { respond("", HttpStatusCode.OK) }, icsEngine)
      .fetchIcsFeed("https://flaky.example.com/cal.ics")

    assertEquals(3, attempts)
    assertTrue(result.isSuccess)
    assertEquals(body, result.getOrThrow())
  }

  private fun api(cloudEngine: MockEngine, icsEngine: MockEngine): KtorCalendarSyncApi {
    val client = HttpClient(cloudEngine) {
      install(ContentNegotiation) { json(json) }
    }
    val icsClient = HttpClient(icsEngine) {
      expectSuccess = false
    }
    val config = CloudConfig("https://cloud.example.com")
    val sessionStore = FakeCalendarSessionStore(
      StoredTokens("access-token", "refresh-token", System.currentTimeMillis() + 3_600_000L, user)
    )
    return KtorCalendarSyncApi(
      client = client,
      icsClient = icsClient,
      config = config,
      tokens = AccessTokenCoordinator(client, config, sessionStore)
    )
  }
}

private class FakeCalendarSessionStore(initial: StoredTokens?) : SessionStore {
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
