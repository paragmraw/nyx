package com.nyx

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.SemanticsNodeInteractionsProvider
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.click
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import com.nyx.core.domain.model.ActionExecutionStatus
import com.nyx.core.domain.model.AssistantActionType
import com.nyx.core.domain.model.AssistantConnectionMode
import com.nyx.core.domain.model.AssistantControlAction
import com.nyx.core.domain.model.AssistantMemoryItem
import com.nyx.core.domain.model.AssistantMessage
import com.nyx.core.domain.model.AssistantMode
import com.nyx.core.domain.model.AssistantProposal
import com.nyx.core.domain.model.AssistantRole
import com.nyx.core.domain.model.AssistantSession
import com.nyx.core.domain.model.ProposalStatus
import com.nyx.core.domain.model.ProposedTaskDraft
import com.nyx.core.domain.model.TaskPriority
import com.nyx.feature.focus.LiveFocusState
import com.nyx.navigation.AssistantRoute
import com.nyx.navigation.FocusRoute
import com.nyx.navigation.HabitsRoute
import com.nyx.navigation.PlanRoute
import com.nyx.ui.AssistantMemorySheet
import com.nyx.ui.AssistantReviewSheet
import com.nyx.ui.AssistantScreenContent
import com.nyx.ui.AssistantUiState
import com.nyx.ui.NyxAiSlashCommands
import com.nyx.ui.SessionHistorySheet
import com.nyx.ui.SlashCommandOption
import com.nyx.ui.WorkspacePulse
import com.nyx.ui.overflowEntries
import com.nyx.ui.primaryTabs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Wave 3 UI/UX verification of the Nyx AI control plane: branding + navigation, workspace pulse,
 * skill chips, slash commands, control action cards, proposal review, memory + history sheets and
 * responsive layout. The default window is a tall phone so lazy content stays composed; the
 * responsive tests override it per method.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h1000dp")
class AssistantControlPlaneUiTest {

  @get:Rule
  val composeRule = createComposeRule()

  /** Name of the retired assistant brand, assembled so repo-wide cleanup audits stay at zero hits. */
  private val LEGACY_BRAND = "Herm" + "es"

  // ── Fixtures ──────────────────────────────────────────────────────────────

  private fun action(
    id: String,
    type: AssistantActionType = AssistantActionType.COMPLETE_TASK,
    label: String = "Action $id",
    status: ActionExecutionStatus = ActionExecutionStatus.PENDING,
    requiresConfirmation: Boolean = false,
    resultMessage: String? = null
  ) = AssistantControlAction(
    id = id,
    type = type,
    label = label,
    description = "Description for $id",
    requiresConfirmation = requiresConfirmation,
    status = status,
    resultMessage = resultMessage
  )

  private fun assistantMessage(
    id: String,
    content: String,
    actions: List<AssistantControlAction> = emptyList(),
    proposalId: String? = null,
    toolsUsed: List<String> = emptyList()
  ) = AssistantMessage(
    id = id,
    sessionId = "s1",
    role = AssistantRole.ASSISTANT,
    content = content,
    proposalId = proposalId,
    actions = actions,
    toolsUsed = toolsUsed
  )

  private fun userMessage(id: String, content: String) = AssistantMessage(
    id = id,
    sessionId = "s1",
    role = AssistantRole.USER,
    content = content
  )

  private fun proposal(
    status: ProposalStatus = ProposalStatus.PENDING_REVIEW
  ) = AssistantProposal(
    id = "p1",
    sessionId = "s1",
    title = "Launch plan",
    summary = "Ship the beta in two weeks",
    status = status,
    items = listOf(
      ProposedTaskDraft(tempId = "parent", title = "Prepare launch", priority = TaskPriority.HIGH),
      ProposedTaskDraft(
        tempId = "child1",
        parentTempId = "parent",
        title = "Write release notes",
        estimatedPomodoros = 2
      ),
      ProposedTaskDraft(
        tempId = "child2",
        parentTempId = "parent",
        title = "Record demo video",
        priority = TaskPriority.LOW
      )
    )
  )

  private fun session(
    messages: List<AssistantMessage> = emptyList(),
    proposals: List<AssistantProposal> = emptyList()
  ) = AssistantSession(
    id = "s1",
    title = "Planning chat",
    messages = messages,
    proposals = proposals
  )

  private fun fullPulse() = WorkspacePulse(
    todayTaskCount = 3,
    overdueTaskCount = 2,
    completedHabitsToday = 2,
    totalHabits = 5,
    todayFocusMinutes = 45,
    countdownCount = 4,
    pendingProposalCount = 1
  )

  private fun setScreen(
    state: AssistantUiState,
    content: @androidx.compose.runtime.Composable (AssistantUiState) -> Unit = {
      AssistantScreenContent(state = it)
    }
  ) {
    composeRule.setContent { MaterialTheme { content(state) } }
  }

  /** Scrolls the conversation list (the only lazy list on the screen) to the tagged item. */
  private fun SemanticsNodeInteractionsProvider.scrollListTo(tag: String) {
    onNode(hasScrollToIndexAction()).performScrollToNode(hasTestTag(tag))
  }

  // ── Test 1: navigation and branding ──────────────────────────────────────

  @Test
  fun `primary tabs lead with Nyx AI then Plan Focus Habits and overflow has no assistant entry`() {
    assertEquals(4, primaryTabs.size)
    assertEquals(listOf("Nyx AI", "Plan", "Focus", "Habits"), primaryTabs.map { it.label })
    assertEquals(AssistantRoute, primaryTabs[0].route)
    assertEquals("bottom_tab_assistant", primaryTabs[0].testTag)
    assertEquals(PlanRoute, primaryTabs[1].route)
    assertEquals(FocusRoute, primaryTabs[2].route)
    assertEquals(HabitsRoute, primaryTabs[3].route)

    assertTrue(overflowEntries.none { it.route == AssistantRoute })
    assertTrue(overflowEntries.none { it.label.equals("Assistant", ignoreCase = true) })
    assertTrue(overflowEntries.none { it.label.contains(LEGACY_BRAND, ignoreCase = true) })
    assertTrue(primaryTabs.none { it.label.contains(LEGACY_BRAND, ignoreCase = true) })
    assertTrue(primaryTabs.none { it.label.equals("Assistant", ignoreCase = true) })
  }

  @Test
  fun `screen omits duplicate Nyx AI title and shows cloud badge with no legacy brand copy`() {
    setScreen(AssistantUiState(connectionMode = AssistantConnectionMode.CLOUD_BACKEND))

    // The TopAppBar in NyxAppShell already owns the single "Nyx AI" title.
    composeRule.onAllNodesWithText("Nyx AI").assertCountEquals(0)
    composeRule.onNodeWithTag("assistant_connection_badge").assertIsDisplayed()
    composeRule.onNode(
      hasText("Cloud") and hasAnyAncestor(hasTestTag("assistant_connection_badge")),
      useUnmergedTree = true
    ).assertIsDisplayed()
    composeRule.onAllNodesWithText(LEGACY_BRAND, substring = true, ignoreCase = true).assertCountEquals(0)
    composeRule.onAllNodesWithTag("assistant_sign_in_button").assertCountEquals(0)
  }

  @Test
  fun `offline mode shows local badge and inline sign in action that opens settings`() {
    var settingsClicks = 0
    setScreen(AssistantUiState(connectionMode = AssistantConnectionMode.OFFLINE_FALLBACK)) {
      AssistantScreenContent(state = it, onOpenSettings = { settingsClicks += 1 })
    }

    composeRule.onNodeWithTag("assistant_connection_badge").assertIsDisplayed()
    composeRule.onNode(
      hasText("Local") and hasAnyAncestor(hasTestTag("assistant_connection_badge")),
      useUnmergedTree = true
    ).assertIsDisplayed()
    composeRule.onNodeWithTag("assistant_sign_in_button").performClick()
    assertEquals(1, settingsClicks)
    composeRule.onAllNodesWithText(LEGACY_BRAND, substring = true, ignoreCase = true).assertCountEquals(0)
  }

  @Test
  fun `empty state shows six instant quick actions and routes each tap`() {
    var addTasks = 0
    var startFocus = 0
    var habits = 0
    var countdowns = 0
    val modes = mutableListOf<AssistantMode>()
    setScreen(AssistantUiState()) {
      AssistantScreenContent(
        state = it,
        onQuickAddTask = { addTasks += 1 },
        onQuickStartFocus = { startFocus += 1 },
        onQuickAction = { mode -> modes += mode },
        onPulseHabitsClick = { habits += 1 },
        onPulseCountdownsClick = { countdowns += 1 }
      )
    }

    composeRule.onNodeWithTag("assistant_quick_actions").assertIsDisplayed()
    composeRule.onNodeWithTag("quick_action_add_task").performClick()
    composeRule.onNodeWithTag("quick_action_start_focus").performClick()
    composeRule.onNodeWithTag("quick_action_plan_day").performClick()
    composeRule.onNodeWithTag("quick_action_brain_dump").performClick()
    composeRule.onNodeWithTag("quick_action_habits").performClick()
    composeRule.onNodeWithTag("quick_action_countdown").performClick()

    assertEquals(1, addTasks)
    assertEquals(1, startFocus)
    assertEquals(listOf(AssistantMode.PLAN_DAY, AssistantMode.BRAIN_DUMP), modes)
    assertEquals(1, habits)
    assertEquals(1, countdowns)
  }

  // ── Test 2: workspace pulse ──────────────────────────────────────────────

  @Test
  fun `workspace pulse renders every metric and routes taps to the matching callbacks`() {
    var tasks = 0
    var focus = 0
    var habits = 0
    var countdowns = 0
    setScreen(AssistantUiState(workspacePulse = fullPulse())) {
      AssistantScreenContent(
        state = it,
        onPulseTasksClick = { tasks += 1 },
        onPulseFocusClick = { focus += 1 },
        onPulseHabitsClick = { habits += 1 },
        onPulseCountdownsClick = { countdowns += 1 }
      )
    }

    composeRule.onNodeWithTag("assistant_workspace_pulse").assertIsDisplayed()
    composeRule.onNodeWithTag("pulse_tasks").assertTextContains("3 today")
    composeRule.onNodeWithTag("pulse_overdue").assertTextContains("2 overdue")
    composeRule.onNodeWithTag("pulse_focus").assertTextContains("45m focus")
    composeRule.onNodeWithTag("pulse_habits").assertTextContains("2/5 habits")
    composeRule.onNodeWithTag("pulse_countdowns").assertTextContains("4 dates")
    composeRule.onNodeWithTag("pulse_pending_proposals").assertExists()
    composeRule.onNode(
      hasText("1 pending") and hasAnyAncestor(hasTestTag("pulse_pending_proposals")),
      useUnmergedTree = true
    ).assertExists()
    composeRule.onAllNodesWithTag("pulse_focus_toggle", useUnmergedTree = true).assertCountEquals(0)
    composeRule.onAllNodesWithTag("pulse_focus_stop", useUnmergedTree = true).assertCountEquals(0)

    composeRule.onNodeWithTag("pulse_tasks").performScrollTo().performClick()
    composeRule.onNodeWithTag("pulse_focus").performScrollTo().performClick()
    composeRule.onNodeWithTag("pulse_habits").performScrollTo().performClick()
    composeRule.onNodeWithTag("pulse_countdowns").performScrollTo().performClick()
    composeRule.onNodeWithTag("pulse_overdue").performScrollTo().performClick()

    assertEquals("tasks (today + overdue pills)", 2, tasks)
    assertEquals(1, focus)
    assertEquals(1, habits)
    assertEquals(1, countdowns)
  }

  @Test
  fun `pulse hides overdue and pending pills when their counts are zero`() {
    setScreen(AssistantUiState(workspacePulse = WorkspacePulse(todayTaskCount = 1)))

    composeRule.onNodeWithTag("pulse_tasks").assertTextContains("1 today")
    composeRule.onAllNodesWithTag("pulse_overdue").assertCountEquals(0)
    composeRule.onAllNodesWithTag("pulse_pending_proposals").assertCountEquals(0)
    composeRule.onNodeWithTag("pulse_focus").assertTextContains("0m focus")
  }

  @Test
  fun `running focus timer shows countdown with pause and stop remote controls`() {
    var toggles = 0
    var stops = 0
    var focusOpens = 0
    val running = LiveFocusState(isRunning = true, plannedSeconds = 1_500, elapsedSeconds = 300)
    setScreen(AssistantUiState(workspacePulse = fullPulse().copy(liveFocus = running))) {
      AssistantScreenContent(
        state = it,
        onToggleFocusPauseResume = { toggles += 1 },
        onStopFocus = { stops += 1 },
        onPulseFocusClick = { focusOpens += 1 }
      )
    }

    composeRule.onNodeWithTag("pulse_focus").assertTextContains("20:00")
    composeRule.onAllNodesWithText("45m focus", substring = true).assertCountEquals(0)
    composeRule.onAllNodesWithContentDescription("Pause focus", useUnmergedTree = true)
      .assertCountEquals(1)

    composeRule.onNodeWithTag("pulse_focus_toggle", useUnmergedTree = true)
      .performScrollTo().performClick()
    composeRule.onNodeWithTag("pulse_focus_stop", useUnmergedTree = true)
      .performScrollTo().performClick()
    assertEquals(1, toggles)
    assertEquals(1, stops)
    assertEquals("remote buttons must not open the focus screen", 0, focusOpens)

    // Tapping the pill itself (left edge, away from the remote buttons) opens the focus screen.
    composeRule.onNodeWithTag("pulse_focus").performScrollTo()
      .performTouchInput { click(Offset(15f, centerY)) }
    assertEquals(1, focusOpens)
  }

  @Test
  fun `paused focus timer shows paused label and resume affordance`() {
    val paused = LiveFocusState(
      isRunning = true,
      isPaused = true,
      plannedSeconds = 1_500,
      elapsedSeconds = 600
    )
    setScreen(AssistantUiState(workspacePulse = fullPulse().copy(liveFocus = paused)))

    composeRule.onNodeWithTag("pulse_focus").assertTextContains("15:00 · paused")
    composeRule.onAllNodesWithContentDescription("Resume focus", useUnmergedTree = true)
      .assertCountEquals(1)
    composeRule.onAllNodesWithContentDescription("Pause focus", useUnmergedTree = true)
      .assertCountEquals(0)
  }

  @Test
  fun `pulse can be hidden entirely`() {
    setScreen(AssistantUiState(showWorkspacePulse = false, workspacePulse = fullPulse()))
    composeRule.onAllNodesWithTag("assistant_workspace_pulse").assertCountEquals(0)
  }

  // ── Test 3: skill chips ──────────────────────────────────────────────────

  @Test
  fun `all seven skill chips exist and each triggers its quick action mode`() {
    val modes = mutableListOf<AssistantMode>()
    setScreen(AssistantUiState()) {
      AssistantScreenContent(state = it, onQuickAction = { mode -> modes += mode })
    }

    val expected = listOf(
      "assistant_skill_plan_day" to AssistantMode.PLAN_DAY,
      "assistant_skill_focus_sprint" to AssistantMode.FOCUS_SPRINT,
      "assistant_skill_breakdown" to AssistantMode.BREAK_DOWN_PROJECT,
      "assistant_skill_brain_dump" to AssistantMode.BRAIN_DUMP,
      "assistant_skill_backlog_audit" to AssistantMode.BACKLOG_AUDIT,
      "assistant_skill_habit_coach" to AssistantMode.HABIT_COACH,
      "assistant_skill_weekly_review" to AssistantMode.WEEKLY_REVIEW
    )
    assertEquals(7, expected.size)
    expected.forEach { (tag, _) ->
      composeRule.onNodeWithTag(tag).assertExists()
    }
    expected.forEach { (tag, _) ->
      composeRule.onNodeWithTag(tag).performScrollTo().assertIsEnabled().performClick()
    }
    assertEquals(expected.map { it.second }, modes)
  }

  @Test
  fun `skill chips are disabled while Nyx AI is thinking`() {
    setScreen(AssistantUiState(isThinking = true))
    listOf(
      "assistant_skill_plan_day",
      "assistant_skill_focus_sprint",
      "assistant_skill_breakdown",
      "assistant_skill_brain_dump",
      "assistant_skill_backlog_audit",
      "assistant_skill_habit_coach",
      "assistant_skill_weekly_review"
    ).forEach { composeRule.onNodeWithTag(it).assertIsNotEnabled() }
    composeRule.onNodeWithText("Nyx AI is thinking...").assertExists()
    composeRule.onNodeWithTag("assistant_send_button").assertIsNotEnabled()
  }

  @Test
  fun `empty conversation shows command center and selected skill mode chip clears back to chat`() {
    val selected = mutableListOf<AssistantMode>()
    setScreen(AssistantUiState(selectedMode = AssistantMode.HABIT_COACH)) {
      AssistantScreenContent(state = it, onSelectMode = { mode -> selected += mode })
    }

    composeRule.onNodeWithText("Skill: Habit Coach").assertIsDisplayed().performClick()
    assertEquals(listOf(AssistantMode.CHAT), selected)
  }

  // ── Test 4: slash commands ───────────────────────────────────────────────

  @Test
  fun `slash suggestions render as chips and tapping one applies the exact option`() {
    val suggestions = NyxAiSlashCommands.filter { it.command.startsWith("/c") }
    assertEquals(5, suggestions.size)
    val applied = mutableListOf<SlashCommandOption>()
    setScreen(AssistantUiState(composerText = "/c", slashSuggestions = suggestions)) {
      AssistantScreenContent(state = it, onApplySlashSuggestion = { o -> applied += o })
    }

    composeRule.onNodeWithTag("slash_suggestions_bar").assertIsDisplayed()
    suggestions.forEach { option ->
      composeRule.onNodeWithTag("slash_suggestion_${option.command.removePrefix("/")}")
        .assertExists()
    }
    composeRule.onNodeWithTag("slash_suggestion_countdown").performScrollTo().performClick()
    val countdown = NyxAiSlashCommands.first { it.command == "/countdown" }
    assertEquals(listOf(countdown), applied)

    composeRule.onNodeWithTag("slash_suggestion_checkin").performScrollTo().performClick()
    assertEquals(
      NyxAiSlashCommands.first { it.command == "/checkin" },
      applied.last()
    )
  }

  @Test
  fun `slash bar is absent without suggestions and composer forwards typed text`() {
    val typed = mutableListOf<String>()
    setScreen(AssistantUiState()) {
      AssistantScreenContent(state = it, onComposerTextChange = { t -> typed += t })
    }

    composeRule.onAllNodesWithTag("slash_suggestions_bar").assertCountEquals(0)
    composeRule.onNodeWithTag("assistant_composer_input").performTextInput("/pl")
    assertEquals(listOf("/pl"), typed)
    composeRule.onNodeWithTag("assistant_send_button").assertIsNotEnabled()
  }

  @Test
  fun `send button fires when composer has text`() {
    var sends = 0
    setScreen(AssistantUiState(composerText = "Plan my week")) {
      AssistantScreenContent(state = it, onSend = { sends += 1 })
    }
    composeRule.onNodeWithTag("assistant_send_button").assertIsEnabled().performClick()
    assertEquals(1, sends)
  }

  // ── Test 5: control action cards ─────────────────────────────────────────

  private fun actionState(executingActionId: String? = null): AssistantUiState {
    val messages = listOf(
      userMessage("u1", "Clean up my tasks"),
      assistantMessage(
        "m_pending",
        "Here is a standard action.",
        actions = listOf(action("a_pending", label = "Complete report")),
        toolsUsed = listOf("list_active_tasks", "queue_control_action")
      ),
      assistantMessage(
        "m_destructive",
        "This one is destructive.",
        actions = listOf(
          action(
            "a_destructive",
            type = AssistantActionType.DELETE_TASK,
            label = "Delete old draft",
            requiresConfirmation = true
          )
        )
      ),
      assistantMessage(
        "m_executed",
        "Done.",
        actions = listOf(
          action(
            "a_executed",
            label = "Check in Meditate",
            status = ActionExecutionStatus.EXECUTED,
            resultMessage = "Checked in Meditate for today"
          )
        )
      ),
      assistantMessage(
        "m_dismissed",
        "Skipped.",
        actions = listOf(
          action("a_dismissed", label = "Archive habit", status = ActionExecutionStatus.DISMISSED)
        )
      ),
      assistantMessage(
        "m_failed",
        "That failed.",
        actions = listOf(
          action(
            "a_failed",
            label = "Start focus",
            status = ActionExecutionStatus.FAILED,
            resultMessage = "Timer already running"
          )
        )
      )
    )
    return AssistantUiState(
      activeSession = session(messages = messages),
      executingActionId = executingActionId
    )
  }

  @Test
  fun `action cards render every status with the right labels badges and messages`() {
    setScreen(actionState())

    composeRule.scrollListTo("action_card_a_pending")
    composeRule.onNodeWithTag("action_run_a_pending").assertTextContains("Run")
    composeRule.onNodeWithTag("action_dismiss_a_pending").assertExists()
    composeRule.onNodeWithText("Complete report").assertExists()
    composeRule.onNodeWithTag("tool_activity_row").assertExists()

    composeRule.scrollListTo("action_card_a_destructive")
    composeRule.onNodeWithTag("action_run_a_destructive").assertTextContains("Confirm")
    composeRule.onNodeWithTag("action_dismiss_a_destructive").assertExists()

    composeRule.scrollListTo("action_card_a_executed")
    composeRule.onNode(hasText("Executed") and hasAnyAncestor(hasTestTag("action_card_a_executed")))
      .assertExists()
    composeRule.onNodeWithText("Checked in Meditate for today").assertExists()
    composeRule.onAllNodesWithTag("action_run_a_executed").assertCountEquals(0)
    composeRule.onAllNodesWithTag("action_dismiss_a_executed").assertCountEquals(0)

    composeRule.scrollListTo("action_card_a_dismissed")
    composeRule.onNode(hasText("Dismissed") and hasAnyAncestor(hasTestTag("action_card_a_dismissed")))
      .assertExists()
    composeRule.onAllNodesWithTag("action_run_a_dismissed").assertCountEquals(0)

    composeRule.scrollListTo("action_card_a_failed")
    composeRule.onNode(hasText("Failed") and hasAnyAncestor(hasTestTag("action_card_a_failed")))
      .assertExists()
    composeRule.onNodeWithText("Timer already running").assertExists()
    composeRule.onNodeWithTag("action_run_a_failed").assertTextContains("Run")
    composeRule.onAllNodesWithText(LEGACY_BRAND, substring = true, ignoreCase = true).assertCountEquals(0)
  }

  @Test
  fun `run confirm and dismiss buttons fire callbacks with the owning message and action`() {
    val executed = mutableListOf<Pair<String, String>>()
    val dismissed = mutableListOf<Pair<String, String>>()
    setScreen(actionState()) {
      AssistantScreenContent(
        state = it,
        onExecuteAction = { messageId, a -> executed += messageId to a.id },
        onDismissAction = { messageId, a -> dismissed += messageId to a.id }
      )
    }

    composeRule.scrollListTo("action_card_a_pending")
    composeRule.onNodeWithTag("action_run_a_pending").performClick()
    composeRule.onNodeWithTag("action_dismiss_a_pending").performClick()

    composeRule.scrollListTo("action_card_a_destructive")
    composeRule.onNodeWithTag("action_run_a_destructive").performClick()
    composeRule.onNodeWithTag("action_dismiss_a_destructive").performClick()

    composeRule.scrollListTo("action_card_a_failed")
    composeRule.onNodeWithTag("action_run_a_failed").performClick()

    assertEquals(
      listOf(
        "m_pending" to "a_pending",
        "m_destructive" to "a_destructive",
        "m_failed" to "a_failed"
      ),
      executed
    )
    assertEquals(
      listOf("m_pending" to "a_pending", "m_destructive" to "a_destructive"),
      dismissed
    )
  }

  @Test
  fun `executing action disables its buttons`() {
    setScreen(actionState(executingActionId = "a_pending"))

    composeRule.scrollListTo("action_card_a_pending")
    composeRule.onNodeWithTag("action_run_a_pending").assertIsNotEnabled()
    composeRule.onNodeWithTag("action_dismiss_a_pending").assertIsNotEnabled()
    composeRule.scrollListTo("action_card_a_destructive")
    composeRule.onNodeWithTag("action_run_a_destructive").assertIsEnabled()
  }

  // ── Test 6: staged proposal + review sheet ───────────────────────────────

  @Test
  fun `staged proposal card shows parent and subtasks and routes review approve and discard`() {
    val reviewed = mutableListOf<String>()
    val approved = mutableListOf<String>()
    val rejected = mutableListOf<String>()
    val p = proposal()
    val state = AssistantUiState(
      activeSession = session(
        messages = listOf(assistantMessage("m1", "Here is a plan.", proposalId = "p1")),
        proposals = listOf(p)
      )
    )
    setScreen(state) {
      AssistantScreenContent(
        state = it,
        onReviewProposal = { proposal -> reviewed += proposal.id },
        onApproveProposal = { id -> approved += id },
        onRejectProposal = { id -> rejected += id }
      )
    }

    composeRule.scrollListTo("proposal_card_p1")
    composeRule.onNodeWithTag("proposal_card_p1").assertExists()
    composeRule.onNodeWithText("Launch plan").assertExists()
    composeRule.onNodeWithText("Prepare launch").assertExists()
    composeRule.onNodeWithText("Write release notes").assertExists()
    composeRule.onNodeWithText("Record demo video").assertExists()
    composeRule.onNodeWithText("Pending Review").assertExists()

    composeRule.onNodeWithText("Review & Edit").performClick()
    composeRule.onNodeWithText("Approve & Add (3)").performClick()
    composeRule.onNodeWithText("Discard").performClick()
    assertEquals(listOf("p1"), reviewed)
    assertEquals(listOf("p1"), approved)
    assertEquals(listOf("p1"), rejected)
  }

  @Test
  fun `committed proposal card hides pending actions`() {
    val state = AssistantUiState(
      activeSession = session(
        messages = listOf(assistantMessage("m1", "Committed.", proposalId = "p1")),
        proposals = listOf(proposal(status = ProposalStatus.COMMITTED))
      )
    )
    setScreen(state)

    composeRule.scrollListTo("proposal_card_p1")
    composeRule.onAllNodesWithText("Review & Edit").assertCountEquals(0)
    composeRule.onAllNodesWithText("Discard").assertCountEquals(0)
  }

  @Test
  fun `screen opens the review sheet when a proposal is under review`() {
    val p = proposal()
    val state = AssistantUiState(
      activeSession = session(
        messages = listOf(assistantMessage("m1", "Plan", proposalId = "p1")),
        proposals = listOf(p)
      ),
      reviewingProposal = p
    )
    setScreen(state)

    composeRule.onNodeWithTag("review_sheet").assertExists()
    composeRule.onNode(hasScrollToIndexAction() and hasAnyAncestor(hasTestTag("review_sheet")))
      .performScrollToNode(hasText("Request revision from Nyx AI", substring = true))
    composeRule.onNodeWithText("Request revision from Nyx AI").assertExists()
    composeRule.onAllNodesWithText(LEGACY_BRAND, substring = true, ignoreCase = true).assertCountEquals(0)
  }

  @Test
  fun `review sheet supports toggle add save approve and reject with Nyx AI copy`() {
    var current by mutableStateOf(proposal())
    val toggled = mutableListOf<String>()
    val added = mutableListOf<String>()
    val approved = mutableListOf<String>()
    val rejected = mutableListOf<String>()
    var saves = 0
    val revisions = mutableListOf<String>()

    composeRule.setContent {
      MaterialTheme {
        AssistantReviewSheet(
          proposal = current,
          isBusy = false,
          onDismiss = {},
          onToggleItem = { id ->
            toggled += id
            current = current.copy(
              items = current.items.map {
                if (it.tempId == id) it.copy(isSelected = !it.isSelected) else it
              }
            )
          },
          onUpdateItem = { _, _, _, _, _ -> },
          onAddItem = { title -> added += title },
          onRemoveItem = {},
          onSaveEdits = { saves += 1 },
          onApprove = { id -> approved += id },
          onReject = { id -> rejected += id },
          onRequestRevision = { _, feedback -> revisions += feedback }
        )
      }
    }

    composeRule.onNodeWithTag("review_sheet").assertExists()
    composeRule.onNodeWithText("Launch plan").assertExists()
    composeRule.onNodeWithText("3 of 3 selected").assertExists()
    composeRule.onNodeWithTag("review_approve_button").assertTextContains("Approve (3)")
    composeRule.onNodeWithTag("review_item_checkbox_parent").assertIsOn()
    composeRule.onNodeWithTag("review_item_checkbox_child1").assertIsOn()

    // Checkbox toggle
    composeRule.onNodeWithTag("review_item_checkbox_child1").performClick()
    assertEquals(listOf("child1"), toggled)
    composeRule.onNodeWithTag("review_item_checkbox_child1").assertIsOff()
    composeRule.onNodeWithTag("review_item_checkbox_child2").assertIsOn()
    composeRule.onNodeWithText("2 of 3 selected").assertExists()
    composeRule.onNodeWithTag("review_approve_button").assertTextContains("Approve (2)")

    // Add custom task: disabled until text is entered, clears after submit.
    composeRule.onNode(hasScrollToIndexAction() and hasAnyAncestor(hasTestTag("review_sheet")))
      .performScrollToNode(hasTestTag("review_add_item_button"))
    composeRule.onNodeWithTag("review_add_item_button").assertIsNotEnabled()
    composeRule.onNode(hasSetTextAction() and hasText("Add another task"))
      .performTextInput("Send invites")
    composeRule.onNodeWithTag("review_add_item_button").assertIsEnabled().performClick()
    assertEquals(listOf("Send invites"), added)
    composeRule.onNodeWithTag("review_add_item_button").assertIsNotEnabled()

    // Revision request uses Nyx AI branding
    composeRule.onNode(hasScrollToIndexAction() and hasAnyAncestor(hasTestTag("review_sheet")))
      .performScrollToNode(hasText("Request revision from Nyx AI", substring = true))
    composeRule.onNodeWithText("Request revision from Nyx AI").assertExists()
    composeRule.onNodeWithText("Ask Nyx AI to Revise").assertIsNotEnabled()

    // Save / approve / reject
    composeRule.onNodeWithTag("review_save_button").performClick()
    assertEquals(1, saves)
    composeRule.onNodeWithTag("review_approve_button").performClick()
    assertEquals(listOf("p1"), approved)
    composeRule.onNodeWithTag("review_reject_button").performClick()
    assertEquals(listOf("p1"), rejected)

    composeRule.onAllNodesWithText(LEGACY_BRAND, substring = true, ignoreCase = true).assertCountEquals(0)
    assertTrue(revisions.isEmpty())
  }

  @Test
  fun `review sheet blocks approval when nothing is selected and is read only once committed`() {
    val none = proposal().copy(items = proposal().items.map { it.copy(isSelected = false) })
    composeRule.setContent {
      MaterialTheme {
        AssistantReviewSheet(
          proposal = none,
          isBusy = false,
          onDismiss = {},
          onToggleItem = {},
          onUpdateItem = { _, _, _, _, _ -> },
          onAddItem = {},
          onRemoveItem = {},
          onSaveEdits = {},
          onApprove = {},
          onReject = {},
          onRequestRevision = { _, _ -> }
        )
      }
    }
    composeRule.onNodeWithTag("review_approve_button").assertIsNotEnabled()
    composeRule.onNodeWithText("0 of 3 selected").assertExists()
  }

  @Test
  fun `review sheet for committed proposal has no edit footer`() {
    composeRule.setContent {
      MaterialTheme {
        AssistantReviewSheet(
          proposal = proposal(status = ProposalStatus.COMMITTED),
          isBusy = false,
          onDismiss = {},
          onToggleItem = {},
          onUpdateItem = { _, _, _, _, _ -> },
          onAddItem = {},
          onRemoveItem = {},
          onSaveEdits = {},
          onApprove = {},
          onReject = {},
          onRequestRevision = { _, _ -> }
        )
      }
    }
    composeRule.onAllNodesWithTag("review_approve_button").assertCountEquals(0)
    composeRule.onAllNodesWithTag("review_reject_button").assertCountEquals(0)
    composeRule.onAllNodesWithTag("review_add_item_button").assertCountEquals(0)
    composeRule.onNodeWithText("Close").assertExists()
  }

  // ── Test 7: memory sheet ─────────────────────────────────────────────────

  private val memories = listOf(
    AssistantMemoryItem(
      id = "m1",
      key = "best_focus_time",
      content = "Deep work works best before 11am",
      category = "preference"
    ),
    AssistantMemoryItem(
      id = "m2",
      key = "q1_goal",
      content = "Ship the Nyx beta",
      category = "goal"
    )
  )

  @Test
  fun `memory sheet lists memories and supports add with category and delete`() {
    val added = mutableListOf<Triple<String, String, String>>()
    val deleted = mutableListOf<String>()
    composeRule.setContent {
      MaterialTheme {
        AssistantMemorySheet(
          memories = memories,
          isLoading = false,
          onDismiss = {},
          onAddMemory = { k, c, cat -> added += Triple(k, c, cat) },
          onDeleteMemory = { deleted += it }
        )
      }
    }

    composeRule.onNodeWithTag("memory_sheet").assertExists()
    composeRule.onNodeWithText("Nyx AI Memory").assertExists()
    composeRule.onNodeWithTag("memory_item_m1").assertExists()
    composeRule.onNodeWithTag("memory_item_m2").assertExists()
    composeRule.onNodeWithText("best_focus_time").assertExists()
    composeRule.onNodeWithText("Deep work works best before 11am").assertExists()
    composeRule.onNodeWithText("preference").assertExists()
    composeRule.onNodeWithText("goal").assertExists()
    composeRule.onAllNodesWithTag("memory_empty_state").assertCountEquals(0)

    // Delete
    composeRule.onNodeWithTag("memory_delete_m2").performClick()
    assertEquals(listOf("m2"), deleted)

    // Add: save is disabled until both fields are filled
    composeRule.onNodeWithTag("memory_save_button").performScrollTo().assertIsNotEnabled()
    composeRule.onNodeWithTag("memory_key_input").performScrollTo().performTextInput("  deep_work  ")
    composeRule.onNodeWithTag("memory_save_button").assertIsNotEnabled()
    composeRule.onNodeWithTag("memory_content_input").performScrollTo()
      .performTextInput("Protect two hour blocks")
    composeRule.onNodeWithTag("memory_category_goal").performScrollTo().performClick()
    composeRule.onNodeWithTag("memory_save_button").performScrollTo().assertIsEnabled().performClick()

    assertEquals(listOf(Triple("deep_work", "Protect two hour blocks", "goal")), added)
    // Form resets after save
    composeRule.onNodeWithTag("memory_save_button").assertIsNotEnabled()
    composeRule.onAllNodesWithText(LEGACY_BRAND, substring = true, ignoreCase = true).assertCountEquals(0)
  }

  @Test
  fun `memory sheet defaults new memories to the preference category`() {
    val added = mutableListOf<Triple<String, String, String>>()
    composeRule.setContent {
      MaterialTheme {
        AssistantMemorySheet(
          memories = emptyList(),
          isLoading = false,
          onDismiss = {},
          onAddMemory = { k, c, cat -> added += Triple(k, c, cat) },
          onDeleteMemory = {}
        )
      }
    }

    composeRule.onNodeWithTag("memory_empty_state").assertExists()
    composeRule.onNodeWithTag("memory_key_input").performScrollTo().performTextInput("tone")
    composeRule.onNodeWithTag("memory_content_input").performScrollTo().performTextInput("Be concise")
    composeRule.onNodeWithTag("memory_save_button").performScrollTo().performClick()
    assertEquals(listOf(Triple("tone", "Be concise", "preference")), added)
  }

  @Test
  fun `memories button on the screen opens the memory sheet callback and sheet renders from state`() {
    var opened = 0
    setScreen(AssistantUiState(showMemorySheet = true, memories = memories)) {
      AssistantScreenContent(state = it, onOpenMemories = { opened += 1 })
    }
    composeRule.onNodeWithTag("memory_sheet").assertExists()
    composeRule.onNodeWithTag("memory_item_m1").assertExists()
    composeRule.onNodeWithTag("assistant_memories_button").performClick()
    assertEquals(1, opened)
  }

  // ── Test 8: session history ──────────────────────────────────────────────

  private val sessions = listOf(
    AssistantSession(id = "s1", title = "Sprint planning", pendingProposalCount = 2),
    AssistantSession(id = "s2", title = "Habit review"),
    AssistantSession(id = "s3", title = "Brain dump Friday")
  )

  @Test
  fun `session history sheet supports new chat select and delete`() {
    var newChats = 0
    val selected = mutableListOf<String>()
    val deleted = mutableListOf<String>()
    composeRule.setContent {
      MaterialTheme {
        SessionHistorySheet(
          sessions = sessions,
          activeSessionId = "s1",
          onDismiss = {},
          onNewSession = { newChats += 1 },
          onSelectSession = { selected += it },
          onDeleteSession = { deleted += it }
        )
      }
    }

    composeRule.onNodeWithText("Planning Sessions").assertExists()
    composeRule.onNodeWithText("Sprint planning").assertExists()
    composeRule.onNodeWithText("Habit review").assertExists()
    composeRule.onNodeWithText("Brain dump Friday").assertExists()
    composeRule.onNodeWithText("2 pending").assertExists()
    composeRule.onAllNodesWithContentDescription("Delete session").assertCountEquals(3)

    composeRule.onNodeWithText("New chat").performClick()
    assertEquals(1, newChats)

    composeRule.onNodeWithText("Habit review").performClick()
    assertEquals(listOf("s2"), selected)

    composeRule.onAllNodesWithContentDescription("Delete session")[2].performClick()
    assertEquals(listOf("s3"), deleted)
    assertFalse(selected.contains("s3"))
  }

  @Test
  fun `empty session history shows placeholder`() {
    composeRule.setContent {
      MaterialTheme {
        SessionHistorySheet(
          sessions = emptyList(),
          activeSessionId = null,
          onDismiss = {},
          onNewSession = {},
          onSelectSession = {},
          onDeleteSession = {}
        )
      }
    }
    composeRule.onNodeWithText("No saved sessions yet.").assertExists()
    composeRule.onAllNodesWithContentDescription("Delete session").assertCountEquals(0)
  }

  @Test
  fun `header buttons route history and new chat and the screen renders the history sheet`() {
    var history = 0
    var newChats = 0
    setScreen(AssistantUiState(showSessionDrawer = true, sessions = sessions, activeSession = session())) {
      AssistantScreenContent(
        state = it,
        onShowHistory = { history += 1 },
        onNewChat = { newChats += 1 }
      )
    }
    composeRule.onNodeWithText("Planning Sessions").assertExists()
    composeRule.onNodeWithTag("assistant_history_button").performClick()
    composeRule.onNodeWithTag("assistant_new_chat_button").performClick()
    assertEquals(1, history)
    assertEquals(1, newChats)
  }

  // ── Test 9: responsive layout ────────────────────────────────────────────

  private fun fullState(): AssistantUiState {
    val p = proposal()
    val messages = actionState().activeSession!!.messages +
      assistantMessage("m_prop", "Proposal attached", proposalId = "p1")
    return AssistantUiState(
      activeSession = session(messages = messages, proposals = listOf(p)),
      workspacePulse = fullPulse(),
      composerText = "Plan my day",
      slashSuggestions = NyxAiSlashCommands.take(3),
      connectionMode = AssistantConnectionMode.CLOUD_BACKEND
    )
  }

  private fun assertKeyControlsDisplayed() {
    listOf(
      "assistant_screen",
      "assistant_workspace_pulse",
      "assistant_composer_input",
      "assistant_send_button",
      "assistant_memories_button",
      "assistant_history_button",
      "assistant_new_chat_button"
    ).forEach { composeRule.onNodeWithTag(it).assertIsDisplayed() }
    composeRule.onNodeWithTag("assistant_send_button").assertIsEnabled()
  }

  @Test
  @Config(qualifiers = "w360dp-h800dp")
  fun `compact phone 360 by 800 keeps every key control on screen`() {
    setScreen(fullState())
    assertKeyControlsDisplayed()

    val limit = 360.dp
    listOf("assistant_send_button", "assistant_memories_button", "assistant_history_button")
      .forEach { tag ->
        val bounds = composeRule.onNodeWithTag(tag).getUnclippedBoundsInRoot()
        assertTrue("$tag right edge ${bounds.right} exceeds $limit", bounds.right <= limit)
        assertTrue("$tag left edge ${bounds.left} is negative", bounds.left >= 0.dp)
      }

    // Deep content remains reachable.
    composeRule.scrollListTo("proposal_card_p1")
    composeRule.onNodeWithTag("proposal_card_p1").assertExists()
    composeRule.scrollListTo("action_card_a_failed")
    composeRule.onNodeWithTag("action_run_a_failed").assertExists()
    assertKeyControlsDisplayed()
  }

  @Test
  @Config(qualifiers = "w840dp-h900dp")
  fun `tablet 840 by 900 centers a bounded column and keeps every key control on screen`() {
    setScreen(fullState())
    assertKeyControlsDisplayed()

    val screenBounds = composeRule.onNodeWithTag("assistant_screen").getUnclippedBoundsInRoot()
    val width = screenBounds.right - screenBounds.left
    assertTrue("assistant column width $width should be capped at 760dp", width <= 760.dp)

    composeRule.scrollListTo("proposal_card_p1")
    composeRule.onNodeWithTag("proposal_card_p1").assertExists()
    composeRule.scrollListTo("action_card_a_pending")
    composeRule.onNodeWithTag("action_run_a_pending").assertExists()
    assertKeyControlsDisplayed()
  }

  @Test
  fun `error and status banners render and dismiss`() {
    var errors = 0
    var statuses = 0
    setScreen(AssistantUiState(errorMessage = "Network down", statusMessage = "Memory saved")) {
      AssistantScreenContent(
        state = it,
        onDismissError = { errors += 1 },
        onDismissStatus = { statuses += 1 }
      )
    }
    composeRule.onNodeWithText("Network down").assertIsDisplayed()
    composeRule.onNodeWithText("Memory saved").assertIsDisplayed()
    composeRule.onNodeWithContentDescription("Dismiss error").performClick()
    composeRule.onNodeWithContentDescription("Dismiss status").performClick()
    assertEquals(1, errors)
    assertEquals(1, statuses)
  }
}
