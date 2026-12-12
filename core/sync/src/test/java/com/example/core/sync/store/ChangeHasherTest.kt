package com.example.core.sync.store

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

class ChangeHasherTest {
  @Test
  fun `hash is stable across JSON key insertion order`() {
    val first = JsonObject(linkedMapOf("title" to JsonPrimitive("Task"), "sortOrder" to JsonPrimitive(2)))
    val second = JsonObject(linkedMapOf("sortOrder" to JsonPrimitive(2), "title" to JsonPrimitive("Task")))
    assertEquals(ChangeHasher.hash(first), ChangeHasher.hash(second))
  }

  @Test
  fun `typed values and nested key order remain canonical`() {
    val number = JsonObject(mapOf("value" to JsonPrimitive(1)))
    val string = JsonObject(mapOf("value" to JsonPrimitive("1")))
    assertNotEquals(ChangeHasher.hash(number), ChangeHasher.hash(string))

    val nestedA = JsonObject(mapOf("b" to JsonPrimitive(2), "a" to JsonPrimitive(1)))
    val nestedB = JsonObject(mapOf("a" to JsonPrimitive(1), "b" to JsonPrimitive(2)))
    assertEquals(ChangeHasher.canonical(nestedA), ChangeHasher.canonical(nestedB))
  }

  @Test
  fun `composite crossref id is a collision safe JSON tuple`() {
    val descriptor = SyncTables.BY_TYPE.getValue("task_tag_cross_ref")
    val payload = JsonObject(mapOf("taskId" to JsonPrimitive("a:b"), "tagId" to JsonPrimitive("c")))
    assertEquals("[\"a:b\",\"c\"]", descriptor.entityId(payload))
  }
}
