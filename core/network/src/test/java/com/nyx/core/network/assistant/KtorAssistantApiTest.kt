package com.nyx.core.network.assistant

import com.nyx.core.network.CloudConfig
import com.nyx.core.network.api.AuthResponse
import com.nyx.core.network.api.CloudApiException
import com.nyx.core.network.api.CloudUser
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
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

class KtorAssistantApiTest {
  private val json = Json {
    ignoreUnknownKeys = true
    explicitNulls = false
    encodeDefaults = true
  }
  private val user = CloudUser("user-1", "nyx-user", "User")
  private val authResponse = AuthResponse("refreshed-access", "new-refresh", "bearer", 3600, user)

  @Test
  fun `sendMessage sends bearer auth without client ollama override headers`() = runTest {
    val engine = MockEngine { request ->
      assertEquals(HttpMethod.Post, request.method)
      assertEquals("/v1/assistant/sessions/sess-1/messages", request.url.encodedPath)
      assertEquals("Bearer access-token", request.headers[HttpHeaders.Authorization])
      assertNull(request.headers["X-Ollama-Api-Key"])
      assertNull(request.headers["X-Ollama-Model"])
      assertNull(request.headers["X-Ollama-Base-Url"])

      val sent = json.decodeFromString<SendMessageRequestDto>((request.body as TextContent).text)
      assertEquals("Plan my sprint", sent.content)
      assertEquals("break_down_project", sent.mode)

      jsonResponse(
        json.encodeToString(
          SendMessageResponseDto(
            userMessage = AssistantMessageDto("m1", "sess-1", "user", "Plan my sprint"),
            assistantMessage = AssistantMessageDto("m2", "sess-1", "assistant", "Done", "prop-1"),
            proposal = AssistantProposalDto("prop-1", "sess-1", "Sprint plan"),
            actions = listOf(
              AssistantControlActionDto(
                id = "act-1",
                type = "START_FOCUS",
                label = "Start 25m focus",
                description = "Kick off sprint planning",
                payload = mapOf("durationMinutes" to "25"),
                requiresConfirmation = false
              )
            ),
            toolsUsed = listOf("list_active_tasks", "queue_control_action")
          )
        )
      )
    }
    val response = api(engine).sendMessage(
      "sess-1",
      SendMessageRequestDto(content = "Plan my sprint", mode = "break_down_project")
    )

    assertEquals("m2", response.assistantMessage.id)
    assertEquals("prop-1", response.proposal?.id)
    assertEquals(1, response.actions.size)
    assertEquals("START_FOCUS", response.actions.single().type)
    assertEquals(mapOf("durationMinutes" to "25"), response.actions.single().payload)
    assertEquals(listOf("list_active_tasks", "queue_control_action"), response.toolsUsed)
  }

  @Test
  fun `sendMessage deserializes camelCase assistant message artifacts`() = runTest {
    val engine = MockEngine { request ->
      assertEquals(HttpMethod.Post, request.method)
      jsonResponse(
        """
        {
          "userMessage": {
            "id": "m1",
            "sessionId": "sess-1",
            "role": "user",
            "content": "Review my week"
          },
          "assistantMessage": {
            "id": "m2",
            "sessionId": "sess-1",
            "role": "assistant",
            "content": "Here is your weekly snapshot.",
            "artifacts": [
              {
                "id": "art-1",
                "type": "metric_grid",
                "title": "Weekly Metrics",
                "subtitle": "Last 7 days",
                "tone": "accent",
                "items": [
                  {
                    "label": "Completed",
                    "value": "12",
                    "subtitle": "Tasks finished",
                    "badge": "+20%",
                    "checked": false,
                    "tone": "positive",
                    "isHighlighted": true
                  }
                ]
              },
              {
                "id": "art-2",
                "type": "table",
                "title": "Focus Breakdown",
                "headers": ["Day", "Minutes"],
                "rows": [["Mon", "90"], ["Tue", "45"]]
              }
            ]
          },
          "proposal": null,
          "actions": [],
          "toolsUsed": ["focus_summary"]
        }
        """.trimIndent()
      )
    }

    val response = api(engine).sendMessage(
      "sess-1",
      SendMessageRequestDto(content = "Review my week", mode = "weekly_review")
    )

    val artifacts = response.assistantMessage.artifacts
    assertEquals(2, artifacts.size)
    assertEquals("art-1", artifacts[0].id)
    assertEquals("metric_grid", artifacts[0].type)
    assertEquals("accent", artifacts[0].tone)
    assertEquals(1, artifacts[0].items.size)
    assertTrue(artifacts[0].items[0].isHighlighted)
    assertEquals("positive", artifacts[0].items[0].tone)
    assertEquals("+20%", artifacts[0].items[0].badge)

    assertEquals("table", artifacts[1].type)
    assertEquals(listOf("Day", "Minutes"), artifacts[1].headers)
    assertEquals(listOf(listOf("Mon", "90"), listOf("Tue", "45")), artifacts[1].rows)
  }

  @Test
  fun `memory CRUD calls expected endpoints`() = runTest {
    val calls = mutableListOf<String>()
    val engine = MockEngine { request ->
      calls.add("${request.method.value} ${request.url.encodedPath}")
      when {
        request.method == HttpMethod.Get && request.url.encodedPath == "/v1/assistant/memories" ->
          jsonResponse(
            json.encodeToString(
              listOf(
                AssistantMemoryDto(
                  id = "mem-1",
                  key = "work_hours",
                  content = "9am-5pm",
                  category = "preference"
                )
              )
            )
          )
        request.method == HttpMethod.Post && request.url.encodedPath == "/v1/assistant/memories" -> {
          val req = json.decodeFromString<UpsertMemoryRequestDto>((request.body as TextContent).text)
          assertEquals("peak_focus", req.key)
          assertEquals("Mornings", req.content)
          assertEquals("habit", req.category)
          jsonResponse(
            json.encodeToString(
              AssistantMemoryDto(
                id = "mem-2",
                key = req.key,
                content = req.content,
                category = req.category
              )
            ),
            HttpStatusCode.Created
          )
        }
        request.method == HttpMethod.Delete && request.url.encodedPath == "/v1/assistant/memories/mem-2" ->
          respond("", HttpStatusCode.NoContent)
        else -> respond("", HttpStatusCode.NotFound)
      }
    }

    val assistantApi = api(engine)
    val memories = assistantApi.listMemories()
    assertEquals(1, memories.size)
    assertEquals("work_hours", memories.single().key)

    val saved = assistantApi.upsertMemory(
      UpsertMemoryRequestDto(key = "peak_focus", content = "Mornings", category = "habit")
    )
    assertEquals("mem-2", saved.id)
    assertEquals("peak_focus", saved.key)

    assistantApi.deleteMemory("mem-2")
    assertEquals(
      listOf(
        "GET /v1/assistant/memories",
        "POST /v1/assistant/memories",
        "DELETE /v1/assistant/memories/mem-2"
      ),
      calls
    )
  }

  @Test
  fun `session CRUD and proposal lifecycle call expected endpoints`() = runTest {
    val calls = mutableListOf<String>()
    val engine = MockEngine { request ->
      calls.add("${request.method.value} ${request.url.encodedPath}")
      when {
        request.method == HttpMethod.Get && request.url.encodedPath == "/v1/assistant/status" ->
          jsonResponse(json.encodeToString(AssistantStatusDto(configured = true)))
        request.method == HttpMethod.Get && request.url.encodedPath == "/v1/assistant/sessions" ->
          jsonResponse(
            json.encodeToString(
              listOf(AssistantSessionSummaryDto("s1", "Morning Plan", pendingProposalCount = 1))
            )
          )
        request.method == HttpMethod.Post && request.url.encodedPath == "/v1/assistant/sessions" ->
          jsonResponse(json.encodeToString(AssistantSessionDetailDto("s2", "New Plan")), HttpStatusCode.Created)
        request.method == HttpMethod.Get && request.url.encodedPath == "/v1/assistant/sessions/s1" ->
          jsonResponse(json.encodeToString(AssistantSessionDetailDto("s1", "Morning Plan")))
        request.method == HttpMethod.Patch && request.url.encodedPath == "/v1/assistant/proposals/p1" ->
          jsonResponse(json.encodeToString(AssistantProposalDto("p1", "s1", "Updated")))
        request.method == HttpMethod.Post && request.url.encodedPath == "/v1/assistant/proposals/p1/approve" ->
          jsonResponse(
            json.encodeToString(
              ApproveProposalResponseDto(
                proposal = AssistantProposalDto("p1", "s1", "Updated", status = "committed"),
                committedTaskIds = listOf("t1", "t2"),
                nextCursor = 42L
              )
            )
          )
        request.method == HttpMethod.Post && request.url.encodedPath == "/v1/assistant/proposals/p1/reject" ->
          jsonResponse(json.encodeToString(AssistantProposalDto("p1", "s1", "Updated", status = "rejected")))
        request.method == HttpMethod.Delete && request.url.encodedPath == "/v1/assistant/sessions/s2" ->
          respond("", HttpStatusCode.NoContent)
        else -> respond("", HttpStatusCode.NotFound)
      }
    }

    val assistantApi = api(engine)
    assertTrue(assistantApi.status().configured)
    assertEquals(1, assistantApi.listSessions().size)
    assertEquals("s2", assistantApi.createSession("New Plan").id)
    assertEquals("s1", assistantApi.getSession("s1").id)
    assertEquals(
      "Updated",
      assistantApi.updateProposal(
        "p1",
        UpdateProposalRequestDto(
          title = "Updated",
          items = listOf(ProposedTaskItemDto(tempId = "i1", title = "Task"))
        )
      ).title
    )
    val approved = assistantApi.approveProposal("p1")
    assertEquals(listOf("t1", "t2"), approved.committedTaskIds)
    assertEquals(42L, approved.nextCursor)
    assertEquals("rejected", assistantApi.rejectProposal("p1").status)
    assistantApi.deleteSession("s2")

    assertEquals(
      listOf(
        "GET /v1/assistant/status",
        "GET /v1/assistant/sessions",
        "POST /v1/assistant/sessions",
        "GET /v1/assistant/sessions/s1",
        "PATCH /v1/assistant/proposals/p1",
        "POST /v1/assistant/proposals/p1/approve",
        "POST /v1/assistant/proposals/p1/reject",
        "DELETE /v1/assistant/sessions/s2"
      ),
      calls
    )
  }

  @Test
  fun `retries once after 401 refresh and does not leak api key in errors`() = runTest {
    val attempts = AtomicInteger(0)
    val engine = MockEngine { request ->
      when (request.url.encodedPath) {
        "/v1/auth/refresh" -> jsonResponse(json.encodeToString(authResponse))
        "/v1/assistant/sessions/s1/messages" -> {
          if (attempts.incrementAndGet() == 1) {
            respond("", HttpStatusCode.Unauthorized)
          } else {
            assertEquals("Bearer refreshed-access", request.headers[HttpHeaders.Authorization])
            respond("upstream error", HttpStatusCode.BadGateway)
          }
        }
        else -> respond("", HttpStatusCode.NotFound)
      }
    }
    val error = runCatching {
      api(engine)
        .sendMessage("s1", SendMessageRequestDto(content = "Hi"))
    }.exceptionOrNull() as CloudApiException

    assertEquals(502, error.httpStatus)
    assertFalse(error.message.orEmpty().contains("access-token"))
    assertEquals(2, attempts.get())
  }

  private fun api(engine: MockEngine): KtorAssistantApi {
    val client = HttpClient(engine) {
      install(ContentNegotiation) { json(json) }
    }
    val config = CloudConfig("https://cloud.example.com")
    val sessionStore = FakeAssistantSessionStore(
      StoredTokens("access-token", "refresh-token", System.currentTimeMillis() + 3_600_000L, user)
    )
    return KtorAssistantApi(
      client = client,
      config = config,
      tokens = AccessTokenCoordinator(client, config, sessionStore)
    )
  }

  private fun io.ktor.client.engine.mock.MockRequestHandleScope.jsonResponse(
    body: String,
    status: HttpStatusCode = HttpStatusCode.OK
  ) = respond(
    body,
    status,
    headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString())
  )
}

private class FakeAssistantSessionStore(initial: StoredTokens?) : SessionStore {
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
