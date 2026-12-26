package com.nyx.core.network.assistant

import com.nyx.core.domain.model.TaskPriority
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar
import java.util.TimeZone

class HermesResponseParserTest {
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

    val parsed = HermesResponseParser.parse(raw)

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

    val parsed = HermesResponseParser.parse(raw)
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

    val parsed = HermesResponseParser.parse(raw)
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

    val parsed = HermesResponseParser.parse(raw)

    assertEquals("Focus on your top two priorities this morning.", parsed.reply)
    assertNull(parsed.proposal)
  }

  @Test
  fun `maskApiKey hides secret and never returns full short keys`() {
    assertEquals("", maskApiKey(""))
    assertEquals("", maskApiKey("   "))
    assertEquals("••••", maskApiKey("ab"))
    assertEquals("••••", maskApiKey("1234"))
    assertEquals("••••6789", maskApiKey("sk-test-123456789"))
  }
}
