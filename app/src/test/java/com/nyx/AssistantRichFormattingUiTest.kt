package com.nyx

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.SemanticsNodeInteractionsProvider
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.unit.dp
import com.nyx.core.domain.model.AssistantArtifact
import com.nyx.core.domain.model.AssistantArtifactItem
import com.nyx.core.domain.model.AssistantArtifactTone
import com.nyx.core.domain.model.AssistantArtifactType
import com.nyx.core.domain.model.AssistantMessage
import com.nyx.core.domain.model.AssistantRole
import com.nyx.core.domain.model.AssistantSession
import com.nyx.ui.AssistantScreenContent
import com.nyx.ui.AssistantUiState
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h1000dp")
class AssistantRichFormattingUiTest {

  @get:Rule
  val composeRule = createComposeRule()

  private fun setMessages(messages: List<AssistantMessage>) {
    val state = AssistantUiState(
      activeSession = AssistantSession(
        id = "s1",
        title = "Rich formatting",
        messages = messages
      )
    )
    composeRule.setContent {
      MaterialTheme {
        AssistantScreenContent(state = state)
      }
    }
  }

  private fun SemanticsNodeInteractionsProvider.scrollListTo(tag: String) {
    onNode(hasScrollToIndexAction()).performScrollToNode(hasTestTag(tag))
  }

  @Test
  fun `markdown blocks render formatted content without raw markers`() {
    val markdown = """
      ### Daily Plan Summary

      Focus on **deep work** with *calm cadence* and run `syncTasks()`.

      - Ship artifact cards
      - Polish Markdown parser

      1. Review backlog
      2. Start focus sprint

      > Protect your morning focus block.

      ```kotlin
      val focusMinutes = 45
      ```

      | Area | Status |
      | --- | --- |
      | UI | Ready |
      | Tests | Passing |
    """.trimIndent()

    setMessages(
      listOf(
        AssistantMessage(
          id = "m_md",
          sessionId = "s1",
          role = AssistantRole.ASSISTANT,
          content = markdown
        )
      )
    )

    composeRule.onNodeWithText("Daily Plan Summary").assertExists()
    composeRule.onNodeWithText("Focus on deep work with calm cadence and run syncTasks().")
      .assertExists()
    composeRule.onNodeWithText("Ship artifact cards").assertExists()
    composeRule.onNodeWithText("Review backlog").assertExists()
    composeRule.onNodeWithText("Protect your morning focus block.").assertExists()
    composeRule.onNodeWithText("kotlin").assertExists()
    composeRule.onNodeWithText("val focusMinutes = 45").assertExists()
    composeRule.onNodeWithContentDescription("Copy code").assertExists().performClick()
    composeRule.onNodeWithText("Area").assertExists()
    composeRule.onNodeWithText("Passing").assertExists()

    composeRule.onAllNodesWithText("###", substring = true).assertCountEquals(0)
    composeRule.onAllNodesWithText("**", substring = true).assertCountEquals(0)
  }

  @Test
  fun `all six artifact types render with expected tags and content`() {
    val msg1 = AssistantMessage(
      id = "m_art_1",
      sessionId = "s1",
      role = AssistantRole.ASSISTANT,
      content = "Workspace overview:",
      artifacts = listOf(
        AssistantArtifact(
          id = "metrics_1",
          type = AssistantArtifactType.METRIC_GRID,
          title = "Backlog Health",
          subtitle = "Live summary",
          tone = AssistantArtifactTone.ACCENT,
          items = listOf(
            AssistantArtifactItem(label = "Active", value = "12", tone = AssistantArtifactTone.NEUTRAL),
            AssistantArtifactItem(label = "Overdue", value = "2", tone = AssistantArtifactTone.DANGER, isHighlighted = true)
          )
        ),
        AssistantArtifact(
          id = "timeline_1",
          type = AssistantArtifactType.TIMELINE,
          title = "Today's Timeline",
          tone = AssistantArtifactTone.ACCENT,
          items = listOf(
            AssistantArtifactItem(
              label = "Design review",
              value = "09:30–10:15",
              subtitle = "Work • Google",
              badge = "Overlap",
              tone = AssistantArtifactTone.WARNING,
              isHighlighted = true
            ),
            AssistantArtifactItem(
              label = "Open focus window",
              value = "10:30–12:00",
              badge = "90m",
              tone = AssistantArtifactTone.POSITIVE
            )
          )
        ),
        AssistantArtifact(
          id = "checklist_1",
          type = AssistantArtifactType.CHECKLIST,
          title = "Top Priorities",
          items = listOf(
            AssistantArtifactItem(label = "Send release notes", badge = "High", checked = false),
            AssistantArtifactItem(label = "Update changelog", badge = "Done", checked = true)
          )
        )
      )
    )

    val msg2 = AssistantMessage(
      id = "m_art_2",
      sessionId = "s1",
      role = AssistantRole.ASSISTANT,
      content = "Additional breakdown:",
      artifacts = listOf(
        AssistantArtifact(
          id = "callout_1",
          type = AssistantArtifactType.CALLOUT,
          title = "Schedule overlap detected",
          tone = AssistantArtifactTone.WARNING,
          body = "Move **Design review** by 30 minutes."
        ),
        AssistantArtifact(
          id = "kv_1",
          type = AssistantArtifactType.KEY_VALUE,
          title = "Focus Target",
          tone = AssistantArtifactTone.INFO,
          items = listOf(
            AssistantArtifactItem(label = "Daily goal", value = "120m", badge = "On track", tone = AssistantArtifactTone.POSITIVE),
            AssistantArtifactItem(label = "Current streak", value = "6 days")
          )
        ),
        AssistantArtifact(
          id = "table_1",
          type = AssistantArtifactType.TABLE,
          title = "Habit Breakdown",
          headers = listOf("Habit", "Streak"),
          rows = listOf(
            listOf("Meditate", "14d"),
            listOf("Read 20m", "9d")
          )
        )
      )
    )

    setMessages(listOf(msg1, msg2))

    composeRule.scrollListTo("artifact_card_metrics_1")
    composeRule.onNodeWithTag("artifact_card_metrics_1").assertExists()
    composeRule.onNodeWithText("Backlog Health").assertExists()
    composeRule.onNodeWithText("12").assertExists()

    composeRule.scrollListTo("artifact_card_timeline_1")
    composeRule.onNodeWithTag("artifact_card_timeline_1").assertExists()
    composeRule.onNodeWithText("Design review").assertExists()
    composeRule.onNodeWithText("09:30–10:15").assertExists()

    composeRule.scrollListTo("artifact_card_checklist_1")
    composeRule.onNodeWithTag("artifact_card_checklist_1").assertExists()
    composeRule.onNodeWithText("Send release notes").assertExists()

    composeRule.scrollListTo("artifact_card_callout_1")
    composeRule.onNodeWithTag("artifact_card_callout_1").assertExists()
    composeRule.onNodeWithText("Schedule overlap detected").assertExists()
    composeRule.onNodeWithText("Move Design review by 30 minutes.").assertExists()

    composeRule.scrollListTo("artifact_card_kv_1")
    composeRule.onNodeWithTag("artifact_card_kv_1").assertExists()
    composeRule.onNodeWithText("Daily goal").assertExists()
    composeRule.onNodeWithText("120m").assertExists()

    composeRule.scrollListTo("artifact_card_table_1")
    composeRule.onNodeWithTag("artifact_card_table_1").assertExists()
    composeRule.onNodeWithText("Meditate").assertExists()
    composeRule.onNodeWithText("14d").assertExists()
  }

  @Test
  fun `checklist toggles item state and expands beyond five items`() {
    val items = (1..7).map { idx ->
      AssistantArtifactItem(
        label = "Checklist task $idx",
        badge = "P$idx",
        checked = idx == 2
      )
    }

    setMessages(
      listOf(
        AssistantMessage(
          id = "m_check",
          sessionId = "s1",
          role = AssistantRole.ASSISTANT,
          content = "Action items:",
          artifacts = listOf(
            AssistantArtifact(
              id = "cl_expand",
              type = AssistantArtifactType.CHECKLIST,
              title = "Audit Checklist",
              items = items
            )
          )
        )
      )
    )

    composeRule.onNodeWithTag("artifact_check_cl_expand_0").assertIsOff()
    composeRule.onNodeWithTag("artifact_check_cl_expand_1").assertIsOn()

    composeRule.onNodeWithTag("artifact_check_cl_expand_0").performClick()
    composeRule.onNodeWithTag("artifact_check_cl_expand_0").assertIsOn()

    // Items 6 and 7 are collapsed initially.
    composeRule.onAllNodesWithText("Checklist task 6").assertCountEquals(0)
    composeRule.onNodeWithText("Show all (7)").assertExists().performClick()

    composeRule.onNodeWithText("Checklist task 6").assertExists()
    composeRule.onNodeWithText("Checklist task 7").assertExists()
    composeRule.onNodeWithText("Show less").assertExists().performClick()
    composeRule.onAllNodesWithText("Checklist task 6").assertCountEquals(0)
  }

  @Test
  fun `assistant reply copy button is present and clickable`() {
    setMessages(
      listOf(
        AssistantMessage(
          id = "m_copy",
          sessionId = "s1",
          role = AssistantRole.ASSISTANT,
          content = "Ready to copy this **summary**."
        )
      )
    )

    composeRule.onNodeWithTag("assistant_copy_m_copy").assertIsDisplayed().performClick()
    composeRule.onNodeWithContentDescription("Copy response").assertExists()
  }

  @Test
  @Config(qualifiers = "w360dp-h800dp")
  fun `compact 360dp phone renders markdown and artifacts without horizontal overflow`() {
    setMessages(
      listOf(
        AssistantMessage(
          id = "m_compact",
          sessionId = "s1",
          role = AssistantRole.ASSISTANT,
          content = "### Compact Plan\n\n- Check **priorities**\n- Run `planDay()`",
          artifacts = listOf(
            AssistantArtifact(
              id = "compact_metrics",
              type = AssistantArtifactType.METRIC_GRID,
              title = "Today",
              items = listOf(
                AssistantArtifactItem(label = "Tasks", value = "5"),
                AssistantArtifactItem(label = "Focus", value = "60m", tone = AssistantArtifactTone.POSITIVE)
              )
            ),
            AssistantArtifact(
              id = "compact_table",
              type = AssistantArtifactType.TABLE,
              title = "Schedule",
              headers = listOf("Block", "Duration", "Focus Area"),
              rows = listOf(
                listOf("Morning", "90m", "Architecture"),
                listOf("Afternoon", "60m", "Code Review")
              )
            )
          )
        )
      )
    )

    val limit = 360.dp
    listOf("assistant_copy_m_compact", "artifact_card_compact_metrics", "artifact_card_compact_table")
      .forEach { tag ->
        composeRule.scrollListTo(tag)
        val bounds = composeRule.onNodeWithTag(tag).getUnclippedBoundsInRoot()
        assertTrue("$tag right edge ${bounds.right} exceeds $limit", bounds.right <= limit)
        assertTrue("$tag left edge ${bounds.left} is negative", bounds.left >= 0.dp)
      }
  }
}
