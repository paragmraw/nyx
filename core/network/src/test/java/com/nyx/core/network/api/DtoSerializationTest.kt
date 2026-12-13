package com.nyx.core.network.api

import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class DtoSerializationTest {
  private val json = Json { ignoreUnknownKeys = true; explicitNulls = false }

  @Test
  fun `auth response follows backend wire names`() {
    val response = json.decodeFromString<AuthResponse>(
      """{"accessToken":"a","refreshToken":"r","tokenType":"bearer","expiresIn":3600,"user":{"id":"u1","username":"nyx-user","displayName":"Nyx User"}}"""
    )
    assertEquals("u1", response.user.id)
    assertEquals("nyx-user", response.user.username)
    assertEquals(3_600L, response.expiresIn)
    val encoded = json.encodeToString(response)
    assertFalse(encoded.contains("email"))
    assertFalse(encoded.contains("avatarUrl"))
  }

  @Test
  fun `sync envelopes preserve typed payload and lowercase statuses`() {
    val payload = JsonObject(
      mapOf("id" to JsonPrimitive("task-1"), "sortOrder" to JsonPrimitive(2), "isPinned" to JsonPrimitive(0))
    )
    val change = PushChange("tasks", "task-1", 4, 1234, false, payload)
    val request = PushRequest("device-1", listOf(change))
    val encoded = json.encodeToString(request)
    assertFalse(encoded.contains("\"sortOrder\":\"2\""))
    assertEquals(change, json.decodeFromString<PushRequest>(encoded).changes.single())

    val conflict = json.decodeFromString<PushResult>(
      """{"entityType":"tasks","entityId":"task-1","status":"conflict","version":5,"change":{"entityType":"tasks","entityId":"task-1","version":5,"updatedAtMillis":1300,"deleted":false,"payload":{"id":"task-1"}}}"""
    )
    assertEquals(PushStatus.CONFLICT, conflict.status)
    assertEquals(5L, conflict.change?.version)
  }

  @Test
  fun `realtime event contains invalidation metadata only`() {
    val event = json.decodeFromString<RealtimeSyncEvent>(
      """{"type":"sync","cursor":42,"originClientId":"device-2"}"""
    )
    assertEquals(42L, event.cursor)
    assertEquals("device-2", event.originClientId)
  }
}
