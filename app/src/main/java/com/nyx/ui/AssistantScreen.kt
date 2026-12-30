package com.nyx.ui

import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Notes
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.rounded.AddComment
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.EditNote
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Inventory2
import androidx.compose.material.icons.rounded.LocalFireDepartment
import androidx.compose.material.icons.rounded.Psychology
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material.icons.rounded.SubdirectoryArrowRight
import androidx.compose.material.icons.rounded.Timer
import androidx.compose.material.icons.rounded.Today
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SuggestionChip
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nyx.assistant.AssistantNavigationTarget
import com.nyx.core.designsystem.components.NyxSurfaceCard
import com.nyx.core.designsystem.components.PriorityBadge
import com.nyx.core.designsystem.theme.NyxRadius
import com.nyx.core.designsystem.theme.rememberReducedMotion
import com.nyx.core.domain.model.AssistantConnectionMode
import com.nyx.core.domain.model.AssistantControlAction
import com.nyx.core.domain.model.AssistantMessage
import com.nyx.core.domain.model.AssistantMode
import com.nyx.core.domain.model.AssistantProposal
import com.nyx.core.domain.model.AssistantRole
import com.nyx.core.domain.model.AssistantSession
import com.nyx.core.domain.model.ProposalStatus
import com.nyx.core.domain.model.TaskPriority
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Hilt-backed entry point for the Nyx AI tab. Collects [AssistantViewModel], forwards navigation
 * events produced by executed control actions to the shell, and delegates all rendering to the
 * stateless [AssistantScreenContent].
 */
@Composable
internal fun AssistantScreen(
  modifier: Modifier = Modifier,
  onQuickAddTask: () -> Unit = {},
  onNavigateToPlan: (PlanView) -> Unit = {},
  onNavigateToFocus: (autoStart: Boolean) -> Unit = {},
  onNavigateToHabits: () -> Unit = {},
  onNavigateToCountdown: () -> Unit = {},
  onNavigateToAnalytics: () -> Unit = {},
  onNavigateToSearch: (query: String?) -> Unit = {},
  onNavigateToWidgets: () -> Unit = {},
  onOpenSettings: () -> Unit = {},
  viewModel: AssistantViewModel = hiltViewModel()
) {
  val state by viewModel.state.collectAsStateWithLifecycle()

  LaunchedEffect(viewModel) {
    viewModel.navigationEvents.collect { target ->
      when (target) {
        AssistantNavigationTarget.Tasks -> onNavigateToPlan(PlanView.TASKS)
        AssistantNavigationTarget.Calendar -> onNavigateToPlan(PlanView.CALENDAR)
        AssistantNavigationTarget.Matrix -> onNavigateToPlan(PlanView.MATRIX)
        is AssistantNavigationTarget.Focus -> onNavigateToFocus(target.autoStart)
        AssistantNavigationTarget.Habits -> onNavigateToHabits()
        AssistantNavigationTarget.Countdown -> onNavigateToCountdown()
        AssistantNavigationTarget.Analytics -> onNavigateToAnalytics()
        is AssistantNavigationTarget.Search -> onNavigateToSearch(target.query)
        AssistantNavigationTarget.Widgets -> onNavigateToWidgets()
        AssistantNavigationTarget.Settings -> onOpenSettings()
      }
    }
  }

  AssistantScreenContent(
    state = state,
    modifier = modifier,
    onOpenSettings = onOpenSettings,
    onQuickAddTask = onQuickAddTask,
    onQuickStartFocus = { viewModel.startQuickFocus() },
    onNewChat = viewModel::startNewSession,
    onOpenMemories = viewModel::openMemorySheet,
    onDismissMemories = viewModel::dismissMemorySheet,
    onAddMemory = viewModel::addMemory,
    onDeleteMemory = viewModel::deleteMemory,
    onShowHistory = { viewModel.setSessionDrawerVisible(true) },
    onHideHistory = { viewModel.setSessionDrawerVisible(false) },
    onSelectSession = viewModel::selectSession,
    onDeleteSession = viewModel::deleteSession,
    onQuickAction = viewModel::triggerQuickAction,
    onSelectMode = viewModel::selectMode,
    onComposerTextChange = viewModel::updateComposerText,
    onSend = { viewModel.sendMessage() },
    onApplySlashSuggestion = viewModel::applySlashSuggestion,
    onExecuteAction = viewModel::executeAction,
    onDismissAction = viewModel::dismissAction,
    onPulseTasksClick = { onNavigateToPlan(PlanView.TASKS) },
    onPulseFocusClick = { onNavigateToFocus(false) },
    onPulseHabitsClick = onNavigateToHabits,
    onPulseCountdownsClick = onNavigateToCountdown,
    onToggleFocusPauseResume = viewModel::toggleFocusPauseResume,
    onStopFocus = viewModel::stopFocus,
    onDismissError = viewModel::dismissError,
    onDismissStatus = viewModel::dismissStatus,
    onReviewProposal = viewModel::openReview,
    onApproveProposal = viewModel::approveProposal,
    onRejectProposal = viewModel::rejectProposal,
    onDismissReview = viewModel::dismissReview,
    onToggleProposalItem = viewModel::toggleProposalItem,
    onUpdateProposalItem = { tempId, title, notes, priority, pomodoros ->
      viewModel.updateProposalItem(tempId, title, notes, priority, pomodoros)
    },
    onAddProposalItem = viewModel::addCustomProposalItem,
    onRemoveProposalItem = viewModel::removeProposalItem,
    onSaveProposalEdits = viewModel::saveProposalEdits,
    onRequestRevision = viewModel::requestRevision
  )
}

/**
 * Stateless Nyx AI surface. Everything it needs arrives as [state] plus lambdas, so it can be
 * rendered directly in Robolectric Compose tests without Hilt.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun AssistantScreenContent(
  state: AssistantUiState,
  modifier: Modifier = Modifier,
  onOpenSettings: () -> Unit = {},
  onQuickAddTask: () -> Unit = {},
  onQuickStartFocus: () -> Unit = {},
  onNewChat: () -> Unit = {},
  onOpenMemories: () -> Unit = {},
  onDismissMemories: () -> Unit = {},
  onAddMemory: (key: String, content: String, category: String) -> Unit = { _, _, _ -> },
  onDeleteMemory: (String) -> Unit = {},
  onShowHistory: () -> Unit = {},
  onHideHistory: () -> Unit = {},
  onSelectSession: (String) -> Unit = {},
  onDeleteSession: (String) -> Unit = {},
  onQuickAction: (AssistantMode) -> Unit = {},
  onSelectMode: (AssistantMode) -> Unit = {},
  onComposerTextChange: (String) -> Unit = {},
  onSend: () -> Unit = {},
  onApplySlashSuggestion: (SlashCommandOption) -> Unit = {},
  onExecuteAction: (messageId: String, action: AssistantControlAction) -> Unit = { _, _ -> },
  onDismissAction: (messageId: String, action: AssistantControlAction) -> Unit = { _, _ -> },
  onPulseTasksClick: () -> Unit = {},
  onPulseFocusClick: () -> Unit = {},
  onPulseHabitsClick: () -> Unit = {},
  onPulseCountdownsClick: () -> Unit = {},
  onToggleFocusPauseResume: () -> Unit = {},
  onStopFocus: () -> Unit = {},
  onDismissError: () -> Unit = {},
  onDismissStatus: () -> Unit = {},
  onReviewProposal: (AssistantProposal) -> Unit = {},
  onApproveProposal: (String) -> Unit = {},
  onRejectProposal: (String) -> Unit = {},
  onDismissReview: () -> Unit = {},
  onToggleProposalItem: (String) -> Unit = {},
  onUpdateProposalItem: (
    tempId: String,
    title: String?,
    notes: String?,
    priority: TaskPriority?,
    estimatedPomodoros: Int?
  ) -> Unit = { _, _, _, _, _ -> },
  onAddProposalItem: (String) -> Unit = {},
  onRemoveProposalItem: (String) -> Unit = {},
  onSaveProposalEdits: () -> Unit = {},
  onRequestRevision: (AssistantProposal, String) -> Unit = { _, _ -> }
) {
  val activeSession = state.activeSession
  val messages = activeSession?.messages.orEmpty()
  val proposalsById = remember(activeSession?.proposals) {
    activeSession?.proposals.orEmpty().associateBy { it.id }
  }
  val attachedProposalIds = remember(messages) {
    messages.mapNotNull { it.proposalId }.toSet()
  }
  val orphanProposals = remember(activeSession?.proposals, attachedProposalIds) {
    activeSession?.proposals.orEmpty().filter { it.id !in attachedProposalIds }
  }
  val listState = rememberLazyListState()
  val showEmptyState = messages.isEmpty() && orphanProposals.isEmpty() && !state.isThinking

  LaunchedEffect(messages.size, state.isThinking) {
    val totalItems = messages.size + orphanProposals.size + if (state.isThinking) 1 else 0
    if (totalItems > 0) {
      listState.animateScrollToItem(totalItems - 1)
    }
  }

  Column(
    modifier = modifier
      .fillMaxSize()
      .wrapContentWidth(Alignment.CenterHorizontally)
      .widthIn(max = 760.dp)
      .testTag("assistant_screen")
  ) {
    // Single sleek control bar — TopAppBar already owns the "Nyx AI" title.
    Column(
      modifier = Modifier
        .fillMaxWidth()
        .padding(start = 16.dp, end = 8.dp, top = 4.dp, bottom = 2.dp),
      verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
      Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
      ) {
        Row(
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.spacedBy(6.dp),
          modifier = Modifier.weight(1f)
        ) {
          ConnectionModeBadge(mode = state.connectionMode)
          if (state.connectionMode != AssistantConnectionMode.CLOUD_BACKEND) {
            TextButton(
              onClick = onOpenSettings,
              contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
              modifier = Modifier.testTag("assistant_sign_in_button")
            ) {
              Text("Sign in", style = MaterialTheme.typography.labelMedium)
            }
          }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
          IconButton(
            onClick = onNewChat,
            modifier = Modifier.testTag("assistant_new_chat_button")
          ) {
            Icon(Icons.Rounded.AddComment, contentDescription = "New chat")
          }
          IconButton(
            onClick = onOpenMemories,
            modifier = Modifier.testTag("assistant_memories_button")
          ) {
            Icon(Icons.Rounded.Psychology, contentDescription = "Memories")
          }
          IconButton(
            onClick = onShowHistory,
            modifier = Modifier.testTag("assistant_history_button")
          ) {
            Icon(Icons.Rounded.History, contentDescription = "Chat history")
          }
        }
      }

      // Status / Error banners
      state.errorMessage?.let { error ->
        Surface(
          modifier = Modifier.fillMaxWidth(),
          shape = MaterialTheme.shapes.small,
          color = MaterialTheme.colorScheme.errorContainer
        ) {
          Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
          ) {
            Icon(
              Icons.Rounded.ErrorOutline,
              contentDescription = null,
              tint = MaterialTheme.colorScheme.onErrorContainer,
              modifier = Modifier.size(18.dp)
            )
            Text(
              text = error,
              style = MaterialTheme.typography.bodySmall,
              color = MaterialTheme.colorScheme.onErrorContainer,
              // Announce failures: without a live region TalkBack said nothing when an action failed.
              modifier = Modifier
                .weight(1f)
                .semantics { liveRegion = LiveRegionMode.Assertive }
            )
            IconButton(onClick = onDismissError) {
              Icon(
                Icons.Rounded.Close,
                contentDescription = "Dismiss error",
                tint = MaterialTheme.colorScheme.onErrorContainer,
                modifier = Modifier.size(16.dp)
              )
            }
          }
        }
      }

      state.statusMessage?.let { status ->
        Surface(
          modifier = Modifier.fillMaxWidth(),
          shape = MaterialTheme.shapes.small,
          color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.7f)
        ) {
          Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
          ) {
            Icon(
              Icons.Rounded.CheckCircle,
              contentDescription = null,
              tint = MaterialTheme.colorScheme.onPrimaryContainer,
              modifier = Modifier.size(18.dp)
            )
            Text(
              text = status,
              style = MaterialTheme.typography.bodySmall,
              color = MaterialTheme.colorScheme.onPrimaryContainer,
              modifier = Modifier
                .weight(1f)
                .semantics { liveRegion = LiveRegionMode.Polite }
            )
            IconButton(onClick = onDismissStatus) {
              Icon(
                Icons.Rounded.Close,
                contentDescription = "Dismiss status",
                tint = MaterialTheme.colorScheme.onPrimaryContainer,
                modifier = Modifier.size(16.dp)
              )
            }
          }
        }
      }
    }

    if (state.showWorkspacePulse) {
      WorkspacePulseBar(
        pulse = state.workspacePulse,
        onTasksClick = onPulseTasksClick,
        onFocusClick = onPulseFocusClick,
        onHabitsClick = onPulseHabitsClick,
        onCountdownsClick = onPulseCountdownsClick,
        onToggleFocusPauseResume = onToggleFocusPauseResume,
        onStopFocus = onStopFocus
      )
    }

    // Quick-action skill chips. A scrolling Row (rather than a LazyRow) keeps all seven chips in
    // the composition so they stay reachable by accessibility services and UI tests, while the
    // strip stays a single compact line on a 360dp phone.
    Row(
      modifier = Modifier
        .fillMaxWidth()
        .horizontalScroll(rememberScrollState())
        .padding(horizontal = 16.dp, vertical = 4.dp)
        .testTag("assistant_skill_row"),
      horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
      SkillChip("Plan My Day", Icons.Rounded.Schedule, "assistant_skill_plan_day", !state.isThinking) {
        onQuickAction(AssistantMode.PLAN_DAY)
      }
      SkillChip("Focus Sprint", Icons.Rounded.Timer, "assistant_skill_focus_sprint", !state.isThinking) {
        onQuickAction(AssistantMode.FOCUS_SPRINT)
      }
      SkillChip("Break Down", Icons.Rounded.AutoAwesome, "assistant_skill_breakdown", !state.isThinking) {
        onQuickAction(AssistantMode.BREAK_DOWN_PROJECT)
      }
      SkillChip("Brain Dump", Icons.AutoMirrored.Rounded.Notes, "assistant_skill_brain_dump", !state.isThinking) {
        onQuickAction(AssistantMode.BRAIN_DUMP)
      }
      SkillChip("Backlog Audit", Icons.Rounded.Inventory2, "assistant_skill_backlog_audit", !state.isThinking) {
        onQuickAction(AssistantMode.BACKLOG_AUDIT)
      }
      SkillChip("Habit Coach", Icons.Rounded.LocalFireDepartment, "assistant_skill_habit_coach", !state.isThinking) {
        onQuickAction(AssistantMode.HABIT_COACH)
      }
      SkillChip("Weekly Review", Icons.Rounded.Today, "assistant_skill_weekly_review", !state.isThinking) {
        onQuickAction(AssistantMode.WEEKLY_REVIEW)
      }
    }

    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

    // Conversation timeline
    LazyColumn(
      state = listState,
      modifier = Modifier
        .fillMaxWidth()
        .weight(1f),
      contentPadding = PaddingValues(16.dp),
      verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
      if (showEmptyState) {
        item(key = "welcome_empty_state") {
          QuickActionsEmptyState(
            liveFocusRunning = state.workspacePulse.liveFocus.isRunning && !state.workspacePulse.liveFocus.isPaused,
            onQuickAddTask = onQuickAddTask,
            onQuickStartFocus = onQuickStartFocus,
            onQuickAction = onQuickAction,
            onOpenHabits = onPulseHabitsClick,
            onOpenCountdowns = onPulseCountdownsClick
          )
        }
      }

      items(items = messages, key = { it.id }) { message ->
        val attachedProposal = message.proposalId?.let { proposalsById[it] }
        ChatMessageItem(
          message = message,
          proposal = attachedProposal,
          isMutatingProposal = state.isMutatingProposal,
          executingActionId = state.executingActionId,
          onReviewProposal = onReviewProposal,
          onApproveProposal = onApproveProposal,
          onRejectProposal = onRejectProposal,
          onToggleProposalItem = onToggleProposalItem,
          onExecuteAction = { action -> onExecuteAction(message.id, action) },
          onDismissAction = { action -> onDismissAction(message.id, action) }
        )
      }

      items(items = orphanProposals, key = { "orphan_${it.id}" }) { proposal ->
        StagedProposalCard(
          proposal = proposal,
          isBusy = state.isMutatingProposal,
          onToggleItem = onToggleProposalItem,
          onReview = { onReviewProposal(proposal) },
          onApprove = { onApproveProposal(proposal.id) },
          onReject = { onRejectProposal(proposal.id) }
        )
      }

      if (state.isThinking) {
        item(key = "nyx_ai_thinking_indicator") {
          ThinkingIndicatorBubble()
        }
      }
    }

    // Composer
    Surface(
      modifier = Modifier.fillMaxWidth(),
      color = MaterialTheme.colorScheme.surfaceContainerLow,
      tonalElevation = 1.dp,
      border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
    ) {
      Column(
        modifier = Modifier
          .fillMaxWidth()
          // The shell already consumed the navigation bar inset for its content, so the composer
          // only has to clear the keyboard — without imePadding the keyboard sat on top of the
          // field and the Send button.
          .imePadding()
          .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
      ) {
        if (state.slashSuggestions.isNotEmpty()) {
          SlashCommandSuggestionsBar(
            suggestions = state.slashSuggestions,
            onSelect = onApplySlashSuggestion
          )
        }
        if (state.selectedMode != AssistantMode.CHAT) {
          FilterChip(
            selected = true,
            onClick = { onSelectMode(AssistantMode.CHAT) },
            label = { Text("Skill: ${state.selectedMode.displayLabel()}") },
            trailingIcon = {
              Icon(
                Icons.Rounded.Close,
                contentDescription = "Clear skill mode",
                modifier = Modifier.size(16.dp)
              )
            }
          )
        }
        Row(
          modifier = Modifier.fillMaxWidth(),
          verticalAlignment = Alignment.Bottom,
          horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
          OutlinedTextField(
            value = state.composerText,
            onValueChange = onComposerTextChange,
            placeholder = { Text(state.selectedMode.composerPlaceholder()) },
            maxLines = 4,
            enabled = !state.isThinking,
            modifier = Modifier
              .weight(1f)
              .testTag("assistant_composer_input")
          )
          FilledIconButton(
            onClick = onSend,
            enabled = !state.isThinking && state.composerText.isNotBlank(),
            modifier = Modifier
              .size(48.dp)
              .testTag("assistant_send_button")
          ) {
            Icon(Icons.AutoMirrored.Rounded.Send, contentDescription = "Send message")
          }
        }
      }
    }
  }

  if (state.showSessionDrawer) {
    SessionHistorySheet(
      sessions = state.sessions,
      activeSessionId = activeSession?.id,
      isLoading = state.isLoadingSessions,
      onDismiss = onHideHistory,
      onNewSession = onNewChat,
      onSelectSession = onSelectSession,
      onDeleteSession = onDeleteSession
    )
  }

  if (state.showMemorySheet) {
    AssistantMemorySheet(
      memories = state.memories,
      isLoading = state.isLoadingMemories,
      onDismiss = onDismissMemories,
      onAddMemory = onAddMemory,
      onDeleteMemory = onDeleteMemory
    )
  }

  state.reviewingProposal?.let { proposal ->
    AssistantReviewSheet(
      proposal = proposal,
      isBusy = state.isMutatingProposal,
      onDismiss = onDismissReview,
      onToggleItem = onToggleProposalItem,
      onUpdateItem = onUpdateProposalItem,
      onAddItem = onAddProposalItem,
      onRemoveItem = onRemoveProposalItem,
      onSaveEdits = onSaveProposalEdits,
      onApprove = onApproveProposal,
      onReject = onRejectProposal,
      onRequestRevision = onRequestRevision
    )
  }
}

@Composable
private fun SkillChip(
  label: String,
  icon: ImageVector,
  tag: String,
  enabled: Boolean,
  onClick: () -> Unit
) {
  SuggestionChip(
    onClick = onClick,
    enabled = enabled,
    icon = { Icon(icon, contentDescription = null, modifier = Modifier.size(16.dp)) },
    // The strip scrolls horizontally, so an unconstrained chip had unlimited width and never
    // wrapped; at 200% the label was cut instead. A 220dp cap gives the second line room.
    label = { Text(label, maxLines = 2) },
    modifier = Modifier
      .widthIn(max = 220.dp)
      .testTag(tag)
  )
}

@Composable
private fun ConnectionModeBadge(mode: AssistantConnectionMode) {
  val (label, containerColor, contentColor) = when (mode) {
    AssistantConnectionMode.CLOUD_BACKEND -> Triple(
      "Cloud",
      MaterialTheme.colorScheme.primaryContainer,
      MaterialTheme.colorScheme.onPrimaryContainer
    )
    AssistantConnectionMode.OFFLINE_FALLBACK -> Triple(
      "Local",
      MaterialTheme.colorScheme.surfaceContainerHighest,
      MaterialTheme.colorScheme.onSurfaceVariant
    )
  }
  Row(
    modifier = Modifier
      .testTag("assistant_connection_badge")
      .clip(RoundedCornerShape(NyxRadius.chip))
      .background(containerColor)
      .padding(horizontal = 8.dp, vertical = 4.dp),
    verticalAlignment = Alignment.CenterVertically,
    horizontalArrangement = Arrangement.spacedBy(5.dp)
  ) {
    Box(
      modifier = Modifier
        .size(6.dp)
        .clip(CircleShape)
        .background(contentColor)
    )
    Text(
      text = label,
      style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
      color = contentColor
    )
  }
}

@Composable
private fun ChatMessageItem(
  message: AssistantMessage,
  proposal: AssistantProposal?,
  isMutatingProposal: Boolean,
  executingActionId: String?,
  onReviewProposal: (AssistantProposal) -> Unit,
  onApproveProposal: (String) -> Unit,
  onRejectProposal: (String) -> Unit,
  onToggleProposalItem: (String) -> Unit,
  onExecuteAction: (AssistantControlAction) -> Unit,
  onDismissAction: (AssistantControlAction) -> Unit
) {
  if (message.role == AssistantRole.USER) {
    Row(
      modifier = Modifier.fillMaxWidth(),
      horizontalArrangement = Arrangement.End
    ) {
      Surface(
        modifier = Modifier.widthIn(max = 520.dp),
        shape = RoundedCornerShape(
          topStart = NyxRadius.card,
          topEnd = 6.dp,
          bottomStart = NyxRadius.card,
          bottomEnd = NyxRadius.card
        ),
        color = MaterialTheme.colorScheme.primaryContainer,
        contentColor = MaterialTheme.colorScheme.onPrimaryContainer
      ) {
        Text(
          text = message.content,
          style = MaterialTheme.typography.bodyMedium,
          modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp)
        )
      }
    }
  } else {
    Column(
      modifier = Modifier.fillMaxWidth(),
      verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
      NyxSurfaceCard(
        modifier = Modifier.widthIn(max = 620.dp),
        contentPadding = PaddingValues(14.dp)
      ) {
        val clipboardManager = LocalClipboardManager.current
        var copied by remember(message.id) { mutableStateOf(false) }

        LaunchedEffect(copied) {
          if (copied) {
            delay(1500)
            copied = false
          }
        }

        Row(
          modifier = Modifier.fillMaxWidth(),
          horizontalArrangement = Arrangement.SpaceBetween,
          verticalAlignment = Alignment.CenterVertically
        ) {
          Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
          ) {
            Icon(
              imageVector = Icons.Rounded.AutoAwesome,
              contentDescription = null,
              tint = MaterialTheme.colorScheme.primary,
              modifier = Modifier.size(16.dp)
            )
            Text(
              text = "Nyx AI",
              style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
              color = MaterialTheme.colorScheme.primary
            )
          }

          IconButton(
            onClick = {
              clipboardManager.setText(AnnotatedString(message.content))
              copied = true
            },
            modifier = Modifier
              .testTag("assistant_copy_${message.id}")
          ) {
            Icon(
              imageVector = if (copied) Icons.Rounded.Check else Icons.Rounded.ContentCopy,
              contentDescription = "Copy response",
              tint = if (copied) {
                MaterialTheme.colorScheme.primary
              } else {
                MaterialTheme.colorScheme.onSurfaceVariant
              },
              modifier = Modifier.size(15.dp)
            )
          }
        }
        Spacer(Modifier.height(6.dp))
        AssistantMarkdownContent(
          markdown = message.content,
          textColor = MaterialTheme.colorScheme.onSurface
        )
        if (message.artifacts.isNotEmpty()) {
          Spacer(Modifier.height(10.dp))
          AssistantArtifactList(artifacts = message.artifacts)
        }
        if (message.toolsUsed.isNotEmpty()) {
          Spacer(Modifier.height(8.dp))
          ToolActivityRow(toolsUsed = message.toolsUsed)
        }
      }

      message.actions.forEach { action ->
        ControlActionCard(
          action = action,
          isExecuting = executingActionId == action.id,
          onExecute = { onExecuteAction(action) },
          onDismiss = { onDismissAction(action) },
          modifier = Modifier.widthIn(max = 620.dp)
        )
      }

      if (proposal != null) {
        StagedProposalCard(
          proposal = proposal,
          isBusy = isMutatingProposal,
          onToggleItem = onToggleProposalItem,
          onReview = { onReviewProposal(proposal) },
          onApprove = { onApproveProposal(proposal.id) },
          onReject = { onRejectProposal(proposal.id) }
        )
      }
    }
  }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun StagedProposalCard(
  proposal: AssistantProposal,
  isBusy: Boolean,
  onToggleItem: (String) -> Unit,
  onReview: () -> Unit,
  onApprove: () -> Unit,
  onReject: () -> Unit
) {
  val treeRows = remember(proposal.items) { buildDisplayTreeOrder(proposal.items) }
  val selectedCount = proposal.items.count { it.isSelected }
  val isPending = proposal.status == ProposalStatus.PENDING_REVIEW

  NyxSurfaceCard(
    modifier = Modifier
      .fillMaxWidth()
      .widthIn(max = 620.dp)
      .testTag("proposal_card_${proposal.id}"),
    contentPadding = PaddingValues(14.dp)
  ) {
    // FlowRow instead of a fixed Row: the title used to be clamped to one line so the unweighted
    // status badge could keep its full width, and at 200% the badge still squeezed the title out.
    // Now the title can take two lines and the badge drops below when it no longer fits.
    FlowRow(
      modifier = Modifier.fillMaxWidth(),
      horizontalArrangement = Arrangement.spacedBy(8.dp),
      verticalArrangement = Arrangement.spacedBy(4.dp),
      itemVerticalAlignment = Alignment.CenterVertically
    ) {
      Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp)
      ) {
        Icon(
          imageVector = Icons.Rounded.EditNote,
          contentDescription = null,
          tint = MaterialTheme.colorScheme.primary,
          modifier = Modifier.size(18.dp)
        )
        Text(
          text = proposal.title,
          style = MaterialTheme.typography.titleSmall,
          maxLines = 2,
          overflow = TextOverflow.Ellipsis,
          modifier = Modifier.weight(1f, fill = false)
        )
      }
      ProposalStatusBadge(
        status = proposal.status,
        committedCount = proposal.committedTaskIds.size
      )
    }

    if (proposal.summary.isNotBlank()) {
      Spacer(Modifier.height(4.dp))
      Text(
        text = proposal.summary,
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant
      )
    }

    Spacer(Modifier.height(10.dp))

    // Task hierarchy preview
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
      treeRows.take(10).forEach { row ->
        val item = row.item
        Row(
          modifier = Modifier
            .fillMaxWidth()
            .padding(start = (row.depth.coerceAtMost(2) * 16).dp)
            // A 50% alpha over the whole row took the title to about 3.2:1 and was the only sign
            // the item was unchecked. The row is a real checkbox now, so the state is announced,
            // and an unchecked row stays at full contrast in the quieter tone token.
            .toggleable(
              value = item.isSelected,
              enabled = isPending && !isBusy,
              role = Role.Checkbox,
              onValueChange = { onToggleItem(item.tempId) }
            )
            .semantics {
              stateDescription = if (item.isSelected) "Selected" else "Not selected"
            },
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
          if (row.depth > 0) {
            Icon(
              imageVector = Icons.Rounded.SubdirectoryArrowRight,
              contentDescription = null,
              tint = MaterialTheme.colorScheme.onSurfaceVariant,
              modifier = Modifier.size(14.dp)
            )
          } else {
            Box(
              modifier = Modifier
                .size(6.dp)
                .clip(CircleShape)
                .background(MaterialTheme.colorScheme.primary)
            )
          }
          Text(
            text = item.title,
            style = MaterialTheme.typography.bodySmall,
            color = if (item.isSelected) {
              MaterialTheme.colorScheme.onSurface
            } else {
              MaterialTheme.colorScheme.onSurfaceVariant
            },
            modifier = Modifier.weight(1f),
            // One line cut most model-written task titles to a fragment beside the badge and
            // pomodoro chips.
            maxLines = 2,
            overflow = TextOverflow.Ellipsis
          )
          PriorityBadge(priority = item.priority)
          if (item.estimatedPomodoros > 0) {
            Row(
              verticalAlignment = Alignment.CenterVertically,
              horizontalArrangement = Arrangement.spacedBy(2.dp),
              modifier = Modifier
                .clip(RoundedCornerShape(NyxRadius.chip))
                .background(MaterialTheme.colorScheme.surfaceContainerHigh)
                .padding(horizontal = 6.dp, vertical = 2.dp)
            ) {
              Icon(
                Icons.Rounded.Timer,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(12.dp)
              )
              Text(
                text = "${item.estimatedPomodoros}",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
              )
            }
          }
        }
      }
      if (treeRows.size > 10) {
        Text(
          text = "+ ${treeRows.size - 10} more item(s) — open Review & Edit to see all",
          style = MaterialTheme.typography.labelSmall,
          color = MaterialTheme.colorScheme.onSurfaceVariant
        )
      }
    }

    if (isPending) {
      Spacer(Modifier.height(12.dp))
      FlowRow(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
      ) {
        Button(
          onClick = onReview,
          enabled = !isBusy
        ) {
          Text("Review & Edit")
        }
        OutlinedButton(
          onClick = onApprove,
          enabled = !isBusy && selectedCount > 0
        ) {
          Text("Approve & Add ($selectedCount)")
        }
        TextButton(
          onClick = onReject,
          enabled = !isBusy
        ) {
          Text("Discard", color = MaterialTheme.colorScheme.error)
        }
      }
    }
  }
}

@Composable
private fun ThinkingIndicatorBubble() {
  val reducedMotion = rememberReducedMotion()
  // The pulse used to sweep the whole row with an alpha, dragging the label down to 35% twice a
  // second — the text fell to roughly 2.5:1 contrast and the infinite transition ignored the
  // system's reduced-motion setting. Now only a decorative dot pulses, the text stays at full
  // opacity, and with reduced motion the dot is rendered static.
  val dotAlpha: State<Float> = if (reducedMotion) {
    remember { mutableFloatStateOf(1f) }
  } else {
    rememberInfiniteTransition(label = "nyxAiThinking").animateFloat(
      initialValue = 0.35f,
      targetValue = 1f,
      animationSpec = infiniteRepeatable(
        animation = tween(durationMillis = 700),
        repeatMode = RepeatMode.Reverse
      ),
      label = "nyxAiDotPulse"
    )
  }
  NyxSurfaceCard(
    modifier = Modifier.widthIn(max = 260.dp),
    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp)
  ) {
    Row(
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.spacedBy(8.dp),
      // Nothing was announced while a reply was in flight; the live region tells TalkBack the
      // assistant is thinking instead of leaving silence behind an animated shape.
      modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }
    ) {
      Box(
        modifier = Modifier
          .size(8.dp)
          .clip(CircleShape)
          .background(MaterialTheme.colorScheme.primary)
          // Read in the draw phase so the 700ms pulse recomposes nothing.
          .graphicsLayer { alpha = dotAlpha.value }
      )
      Icon(
        imageVector = Icons.Rounded.AutoAwesome,
        contentDescription = null,
        tint = MaterialTheme.colorScheme.primary,
        modifier = Modifier.size(16.dp)
      )
      Text(
        text = "Nyx AI is thinking...",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant
      )
    }
  }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SessionHistorySheet(
  sessions: List<AssistantSession>,
  activeSessionId: String?,
  isLoading: Boolean = false,
  onDismiss: () -> Unit,
  onNewSession: () -> Unit,
  onSelectSession: (String) -> Unit,
  onDeleteSession: (String) -> Unit
) {
  val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
  ModalBottomSheet(
    onDismissRequest = onDismiss,
    sheetState = sheetState,
    containerColor = MaterialTheme.colorScheme.surfaceContainerLow
  ) {
    Column(
      modifier = Modifier
        .fillMaxWidth()
        .navigationBarsPadding()
        .padding(horizontal = 16.dp, vertical = 8.dp)
    ) {
      Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically
      ) {
        // Without the weight the unweighted title was measured against the New chat button beside
        // it, so the button won the width and the heading wrapped or clipped at 200%.
        Text(
          text = "Planning Sessions",
          style = MaterialTheme.typography.titleLarge,
          modifier = Modifier.weight(1f)
        )
        TextButton(onClick = onNewSession) {
          Icon(Icons.Rounded.AddComment, contentDescription = null, modifier = Modifier.size(18.dp))
          Spacer(Modifier.width(4.dp))
          Text("New chat")
        }
      }
      Spacer(Modifier.height(8.dp))
      if (sessions.isEmpty()) {
        // While the list is still loading, claiming there is no history is wrong (and alarming).
        Text(
          text = if (isLoading) "Loading your sessions…" else "No saved sessions yet.",
          style = MaterialTheme.typography.bodyMedium,
          color = MaterialTheme.colorScheme.onSurfaceVariant,
          modifier = Modifier.padding(vertical = 24.dp)
        )
      } else {
        LazyColumn(
          modifier = Modifier
            .fillMaxWidth()
            // A three-row list collapsed the sheet to a shallow strip, and its height then jumped
            // as sessions came and went. 240dp keeps the sheet stable while 380dp still caps it.
            .heightIn(min = 240.dp, max = 380.dp),
          verticalArrangement = Arrangement.spacedBy(8.dp),
          contentPadding = PaddingValues(bottom = 16.dp)
        ) {
          items(items = sessions, key = { it.id }) { session ->
            val isActive = session.id == activeSessionId
            Surface(
              onClick = { onSelectSession(session.id) },
              modifier = Modifier
                .fillMaxWidth()
                // Surface(onClick) brings the ripple along; the role makes TalkBack announce a
                // button, which the old clip+clickable wrapper never did.
                .semantics { role = Role.Button },
              shape = MaterialTheme.shapes.small,
              color = if (isActive) {
                MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.5f)
              } else {
                MaterialTheme.colorScheme.surfaceContainerHigh
              },
              border = BorderStroke(
                1.dp,
                if (isActive) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant
              )
            ) {
              Row(
                modifier = Modifier
                  .fillMaxWidth()
                  .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically
              ) {
                Column(modifier = Modifier.weight(1f)) {
                  Text(
                    text = session.title,
                    style = MaterialTheme.typography.titleSmall,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                  )
                  Spacer(Modifier.height(2.dp))
                  Text(
                    text = formatSessionTimestamp(session.updatedAtMillis),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                  )
                }
                if (session.pendingProposalCount > 0) {
                  Box(
                    modifier = Modifier
                      .clip(RoundedCornerShape(NyxRadius.chip))
                      .background(MaterialTheme.colorScheme.tertiaryContainer)
                      .padding(horizontal = 8.dp, vertical = 2.dp)
                  ) {
                    Text(
                      text = "${session.pendingProposalCount} pending",
                      style = MaterialTheme.typography.labelSmall,
                      color = MaterialTheme.colorScheme.onTertiaryContainer
                    )
                  }
                  Spacer(Modifier.width(4.dp))
                }
                IconButton(onClick = { onDeleteSession(session.id) }) {
                  Icon(
                    imageVector = Icons.Rounded.DeleteOutline,
                    contentDescription = "Delete session",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                  )
                }
              }
            }
          }
        }
      }
    }
  }
}

private fun AssistantMode.displayLabel(): String = when (this) {
  AssistantMode.CHAT -> "Chat"
  AssistantMode.PLAN_DAY -> "Plan My Day"
  AssistantMode.BREAK_DOWN_PROJECT -> "Break Down Project"
  AssistantMode.BRAIN_DUMP -> "Brain Dump"
  AssistantMode.BACKLOG_AUDIT -> "Backlog Audit"
  AssistantMode.HABIT_COACH -> "Habit Coach"
  AssistantMode.FOCUS_SPRINT -> "Focus Sprint"
  AssistantMode.WEEKLY_REVIEW -> "Weekly Review"
}

private fun AssistantMode.composerPlaceholder(): String = when (this) {
  AssistantMode.CHAT -> "Ask Nyx AI, or type / for commands..."
  AssistantMode.PLAN_DAY -> "Add constraints for today (optional)..."
  AssistantMode.BREAK_DOWN_PROJECT -> "Describe your project or milestone..."
  AssistantMode.BRAIN_DUMP -> "Paste notes or voice transcript..."
  AssistantMode.BACKLOG_AUDIT -> "Focus the audit on a list or tag (optional)..."
  AssistantMode.HABIT_COACH -> "Tell Nyx AI which habit to focus on (optional)..."
  AssistantMode.FOCUS_SPRINT -> "Sprint length or task hint, e.g. 45m report..."
  AssistantMode.WEEKLY_REVIEW -> "Anything to highlight from this week (optional)..."
}

private fun formatSessionTimestamp(millis: Long): String {
  val formatter = SimpleDateFormat("MMM d, HH:mm", Locale.getDefault())
  return formatter.format(Date(millis))
}
