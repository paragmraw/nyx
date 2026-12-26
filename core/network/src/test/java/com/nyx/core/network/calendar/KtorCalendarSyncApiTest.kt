package com.nyx.core.network.calendar

import com.nyx.core.network.CloudConfig
import com.nyx.core.network.api.AuthResponse
import com.nyx.core.network.api.CloudUser
import com.nyx.core.network.assistant.WorkspaceContextSnapshotDto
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
                providerCounts = mapOf("GOOGLE_CALENDAR" to 1, "OUTLOOK" to 1)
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
        syncedAtMillis = 999L
      )
    )
    assertEquals(1, pushResp.acceptedAccounts)
    assertEquals(1, pushResp.acceptedEvents)

    val statusResp = calendarApi.status()
    assertEquals(2, statusResp.accountCount)
    assertEquals(12, statusResp.eventCount)
    assertEquals(1, statusResp.providerCounts["OUTLOOK"])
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
