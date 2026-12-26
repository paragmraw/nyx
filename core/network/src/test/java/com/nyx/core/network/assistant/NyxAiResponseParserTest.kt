package com.nyx.core.network.assistant

import com.nyx.core.domain.model.AssistantArtifactTone
import com.nyx.core.domain.model.AssistantArtifactType
import com.nyx.core.domain.model.TaskPriority
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar
import java.util.TimeZone

class NyxAiResponseParserTest {
  @Test
  fun `strips think blocks and parses fenced json proposal with subtasks`() {
    val raw = """
      <THINK>
      Let me plan this carefully.
      Step 1: create parent task.
      </think>
      Here is the plan:
      ```json
      {
        "reply": "I prepared a launch checklist for your review.",
        "proposal": {
          "title": "App Launch",
          "summary": "Core tasks to ship v1",
          "items": [
            {
              "tempId": "p1",
              "parentTempId": null,
              "title": "Prepare release",
              "notes": "Coordinate QA and store assets",
              "priority": "high",
              "dueDateIso": "2026-12-31",
              "estimatedPomodoros": 3,
              "listName": "Work",
              "tags": ["launch", "v1"]
            },
            {
              "tempId": "p2",
              "parentTempId": "p1",
              "title": "Upload screenshots",
              "priority": "Medium",
              "dueDateIso": "2026-12-30",
              "estimatedPomodoros": 1,
              "tags": []
            }
          ]
        }
      }
      ```
    """.trimIndent()

    val parsed = NyxAiResponseParser.parse(raw)

    assertEquals("I prepared a launch checklist for your review.", parsed.reply)
    val proposal = parsed.proposal
    assertNotNull(proposal)
    assertEquals("App Launch", proposal!!.title)
    assertEquals("Core tasks to ship v1", proposal.summary)
    assertEquals(2, proposal.items.size)

    val parent = proposal.items[0]
    assertEquals("p1", parent.tempId)
    assertNull(parent.parentTempId)
    assertEquals(TaskPriority.HIGH, parent.priority)
    assertEquals(3, parent.estimatedPomodoros)
    assertEquals("Work", parent.listName)
    assertEquals(listOf("launch", "v1"), parent.tags)
    assertTrue(parent.isSelected)

    val expectedDue = Calendar.getInstance(TimeZone.getTimeZone("UTC")).apply {
      clear()
      set(2026, Calendar.DECEMBER, 31, 0, 0, 0)
    }.timeInMillis
    assertEquals(expectedDue, parent.dueMillis)

    val child = proposal.items[1]
    assertEquals("p2", child.tempId)
    assertEquals("p1", child.parentTempId)
    assertEquals(TaskPriority.MEDIUM, child.priority)
  }

  @Test
  fun `cleans dangling, self-referencing, and cyclic parentTempId links`() {
    val raw = """
      {
        "reply": "Drafted tasks",
        "proposal": {
          "title": "Cleanup test",
          "summary": "Check graph cleanup",
          "items": [
            {"tempId": "dangling", "parentTempId": "missing", "title": "Dangling child"},
            {"tempId": "self", "parentTempId": "self", "title": "Self parent"},
            {"tempId": "a", "parentTempId": "b", "title": "Cycle A"},
            {"tempId": "b", "parentTempId": "c", "title": "Cycle B"},
            {"tempId": "c", "parentTempId": "a", "title": "Cycle C"}
          ]
        }
      }
    """.trimIndent()

    val parsed = NyxAiResponseParser.parse(raw)
    val itemsById = parsed.proposal!!.items.associateBy { it.tempId }

    assertNull(itemsById.getValue("dangling").parentTempId)
    assertNull(itemsById.getValue("self").parentTempId)
    // At least one link in the 3-node cycle must be broken so no cycle remains.
    val brokenLinks = listOf("a", "b", "c").count { itemsById.getValue(it).parentTempId == null }
    assertTrue("Expected cycle to be broken, got $itemsById", brokenLinks >= 1)
  }

  @Test
  fun `normalizes invalid priority, invalid dates, and negative pomodoros safely`() {
    val raw = """
      {
        "reply": "Ok",
        "proposal": {
          "title": "Sanitize",
          "summary": "",
          "items": [
            {
              "tempId": "x1",
              "title": "Check defaults",
              "priority": "URGENT",
              "dueDateIso": "2026-02-30",
              "estimatedPomodoros": -4
            },
            {
              "tempId": "x2",
              "title": "Bad date format",
              "priority": "low",
              "dueDateIso": "12/31/2026"
            }
          ]
        }
      }
    """.trimIndent()

    val parsed = NyxAiResponseParser.parse(raw)
    val first = parsed.proposal!!.items[0]
    assertEquals(TaskPriority.NONE, first.priority)
    assertNull(first.dueMillis)
    assertEquals(0, first.estimatedPomodoros)

    val second = parsed.proposal!!.items[1]
    assertEquals(TaskPriority.LOW, second.priority)
    assertNull(second.dueMillis)
  }

  @Test
  fun `falls back gracefully to plain trimmed text when output is not json`() {
    val raw = "<think>Internal reasoning</think>\n  Focus on your top two priorities this morning.  "

    val parsed = NyxAiResponseParser.parse(raw)

    assertEquals("Focus on your top two priorities this morning.", parsed.reply)
    assertNull(parsed.proposal)
    assertTrue(parsed.artifacts.isEmpty())
  }

  @Test
  fun `parses artifacts with normalization, snake_case is_highlighted, and strict caps`() {
    val manyItems = (1..15).joinToString(",") { i ->
      """{"label":"Item $i","value":"$i","tone":"${if (i == 1) "POSITIVE" else "mystery"}","is_highlighted":${i == 1}}"""
    }
    val manyHeaders = (1..8).joinToString(",") { "\"H$it\"" }
    val manyRows = (1..12).joinToString(",") { r ->
      "[" + (1..8).joinToString(",") { c -> "\"R${r}C$c\"" } + "]"
    }
    val raw = """
      {
        "reply": "Here is your snapshot.",
        "artifacts": [
          {
            "id": "a1",
            "type": "metric_grid",
            "title": "${"T".repeat(150)}",
            "subtitle": "${"S".repeat(250)}",
            "tone": "ACCENT",
            "items": [$manyItems]
          },
          {
            "id": "a2",
            "type": "unknown_widget",
            "title": "Fallback With Items",
            "items": [{"label": "Key", "value": "Val", "isHighlighted": true}]
          },
          {
            "id": "a3",
            "type": "unknown_empty",
            "title": "Should Be Dropped"
          },
          {
            "id": "a4",
            "type": "table",
            "title": "Weekly Table",
            "headers": [$manyHeaders],
            "rows": [$manyRows]
          },
          {
            "id": "a5",
            "type": "callout",
            "title": "Warning",
            "tone": "warning",
            "body": "${"B".repeat(1200)}"
          },
          {
            "id": "a6",
            "type": "checklist",
            "title": "Over Limit",
            "items": [{"label": "Should be capped out"}]
          }
        ]
      }
    """.trimIndent()

    val parsed = NyxAiResponseParser.parse(raw)
    assertEquals("Here is your snapshot.", parsed.reply)
    assertEquals(4, parsed.artifacts.size)

    val metric = parsed.artifacts[0]
    assertEquals("a1", metric.id)
    assertEquals(AssistantArtifactType.METRIC_GRID, metric.type)
    assertEquals(AssistantArtifactTone.ACCENT, metric.tone)
    assertEquals(120, metric.title.length)
    assertEquals(200, metric.subtitle.length)
    assertEquals(12, metric.items.size)
    assertEquals(AssistantArtifactTone.POSITIVE, metric.items[0].tone)
    assertTrue(metric.items[0].isHighlighted)
    assertEquals(AssistantArtifactTone.NEUTRAL, metric.items[1].tone)

    val fallback = parsed.artifacts[1]
    assertEquals(AssistantArtifactType.KEY_VALUE, fallback.type)
    assertEquals(AssistantArtifactTone.NEUTRAL, fallback.tone)
    assertTrue(fallback.items[0].isHighlighted)

    val table = parsed.artifacts[2]
    assertEquals(AssistantArtifactType.TABLE, table.type)
    assertEquals(6, table.headers.size)
    assertEquals(10, table.rows.size)
    assertEquals(6, table.rows[0].size)

    val callout = parsed.artifacts[3]
    assertEquals(AssistantArtifactType.CALLOUT, callout.type)
    assertEquals(AssistantArtifactTone.WARNING, callout.tone)
    assertEquals(1000, callout.body.length)
  }

  @Test
  fun `normalizes artifact dtos with duplicate id protection and unknown fallback`() {
    val dtos = listOf(
      AssistantArtifactDto(
        id = "dup",
        type = "TIMELINE",
        title = "Morning",
        tone = "info",
        items = listOf(
          AssistantArtifactItemDto(label = "Standup", value = "09:30", badge = "Sync", tone = "accent", isHighlighted = true),
          AssistantArtifactItemDto(label = "   ", value = "Dropped blank")
        )
      ),
      AssistantArtifactDto(
        id = "dup",
        type = "future_type",
        title = "Details",
        tone = "invalid_tone",
        items = listOf(AssistantArtifactItemDto(label = "Target", value = "Ship v2"))
      ),
      AssistantArtifactDto(
        id = "drop-empty",
        type = "future_type",
        title = "Empty unknown"
      )
    )

    val normalized = NyxAiResponseParser.normalizeArtifacts(dtos)
    assertEquals(2, normalized.size)
    assertEquals("dup", normalized[0].id)
    assertEquals(AssistantArtifactType.TIMELINE, normalized[0].type)
    assertEquals(AssistantArtifactTone.INFO, normalized[0].tone)
    assertEquals(1, normalized[0].items.size)
    assertEquals(AssistantArtifactTone.ACCENT, normalized[0].items[0].tone)
    assertTrue(normalized[0].items[0].isHighlighted)

    assertEquals("dup_2", normalized[1].id)
    assertEquals(AssistantArtifactType.KEY_VALUE, normalized[1].type)
    assertEquals(AssistantArtifactTone.NEUTRAL, normalized[1].tone)
  }
}
