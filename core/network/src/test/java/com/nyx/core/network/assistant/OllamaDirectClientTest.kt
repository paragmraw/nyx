package com.nyx.core.network.assistant

import com.nyx.core.domain.model.AssistantMessage
import com.nyx.core.domain.model.AssistantMode
import com.nyx.core.domain.model.AssistantRole
import com.nyx.core.domain.model.TaskPriority
import com.nyx.core.network.CloudConfigurationException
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
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OllamaDirectClientTest {
  private val json = Json {
    ignoreUnknownKeys = true
    explicitNulls = false
    encodeDefaults = true
  }

  @Test
  fun `normalizes api and bare host endpoints`() {
    assertEquals(
      "https://ollama.com/api/chat",
      OllamaDirectClient.normalizeOllamaChatUrl("https://ollama.com/api")
    )
    assertEquals(
      "https://ollama.com/api/chat",
      OllamaDirectClient.normalizeOllamaChatUrl("https://ollama.com/api/")
    )
    assertEquals(
      "https://ollama.com/api/chat",
      OllamaDirectClient.normalizeOllamaChatUrl("https://ollama.com")
    )
    assertEquals(
      "http://localhost:11434/api/chat",
      OllamaDirectClient.normalizeOllamaChatUrl("http://localhost:11434")
    )
    assertEquals(
      "http://localhost:11434/api/chat",
      OllamaDirectClient.normalizeOllamaChatUrl("http://localhost:11434/api/")
    )
  }

  @Test
  fun `sends bearer header with deepseek model and parses proposal`() = runTest {
    val engine = MockEngine { request ->
      assertEquals("https://ollama.com/api/chat", request.url.toString())
      assertEquals("Bearer ollama-cloud-key-1234", request.headers[HttpHeaders.Authorization])

      val sent = json.decodeFromString<OllamaChatRequestDto>((request.body as TextContent).text)
      assertEquals("deepseek-v4.1-flash", sent.model)
      assertFalse(sent.stream)
      assertEquals("system", sent.messages.first().role)
      assertTrue(sent.messages.first().content.contains("Hermes"))
      assertTrue(sent.messages.first().content.contains("Ship v2"))
      assertEquals("assistant", sent.messages[1].role)
      assertEquals("user", sent.messages.last().role)
      assertTrue(sent.messages.last().content.contains("Focus my morning"))

      val ollamaBody = OllamaChatResponseDto(
        model = "deepseek-v4.1-flash",
        message = OllamaChatMessageDto(
          role = "assistant",
          content = """
            <think>Prioritizing deep work first.</think>
            ```json
            {
              "reply": "Start with the architecture spec.",
              "proposal": {
                "title": "Morning Focus",
                "summary": "2 deep work blocks",
                "items": [
                  {
                    "tempId": "p1",
                    "title": "Draft architecture spec",
                    "priority": "HIGH",
                    "estimatedPomodoros": 2
                  }
                ]
              }
            }
            ```
          """.trimIndent()
        )
      )
      respond(
        json.encodeToString(ollamaBody),
        HttpStatusCode.OK,
        headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString())
      )
    }

    val client = HttpClient(engine) {
      install(ContentNegotiation) { json(json) }
    }
    val directClient = OllamaDirectClient(
      client = client,
      credentialsStore = FakeOllamaCredentialsStore(
        apiKey = "ollama-cloud-key-1234",
        baseUrl = "https://ollama.com",
        model = "deepseek-v4.1-flash"
      )
    )

    val result = directClient.sendChat(
      userMessage = "Focus my morning",
      mode = AssistantMode.PLAN_DAY,
      history = listOf(
        AssistantMessage("m1", "s1", AssistantRole.ASSISTANT, "How can I help today?")
      ),
      workspaceContext = WorkspaceContextSnapshotDto(
        activeTasks = listOf(buildJsonObject { put("title", "Ship v2") }),
        recentFocusMinutes = 50
      )
    )

    assertEquals("Start with the architecture spec.", result.reply)
    assertNotNull(result.proposal)
    assertEquals("Morning Focus", result.proposal!!.title)
    assertEquals(TaskPriority.HIGH, result.proposal!!.items.single().priority)
  }

  @Test
  fun `fails clearly when api key is missing for ollama cloud host`() = runTest {
    val engine = MockEngine { respond("", HttpStatusCode.InternalServerError) }
    val client = HttpClient(engine) {
      install(ContentNegotiation) { json(json) }
    }
    val directClient = OllamaDirectClient(
      client = client,
      credentialsStore = FakeOllamaCredentialsStore(
        apiKey = null,
        baseUrl = "https://ollama.com/api"
      )
    )

    val error = runCatching { directClient.sendChat("Hello") }.exceptionOrNull()
    assertTrue(error is CloudConfigurationException)
  }
}
