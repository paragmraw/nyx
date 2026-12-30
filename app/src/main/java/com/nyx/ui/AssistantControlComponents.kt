package com.nyx.ui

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
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material.icons.automirrored.rounded.Notes
import androidx.compose.material.icons.rounded.AddTask
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.CreateNewFolder
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Event
import androidx.compose.material.icons.rounded.HourglassTop
import androidx.compose.material.icons.rounded.Inventory2
import androidx.compose.material.icons.rounded.LocalFireDepartment
import androidx.compose.material.icons.rounded.Palette
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.Sync
import androidx.compose.material.icons.rounded.Timer
import androidx.compose.material.icons.rounded.Today
import androidx.compose.material.icons.rounded.ToggleOn
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.nyx.core.designsystem.theme.NyxRadius
import com.nyx.core.domain.model.ActionExecutionStatus
import com.nyx.core.domain.model.AssistantActionType
import com.nyx.core.domain.model.AssistantControlAction
import com.nyx.core.domain.model.AssistantMemoryItem
import com.nyx.core.domain.model.AssistantMode
import java.util.Locale

// ─────────────────────────────────────────────────────────────────────────────
// Workspace pulse
// ─────────────────────────────────────────────────────────────────────────────

/**
 * Compact, horizontally scrollable strip of live workspace metrics. Every pill is a shortcut into
 * the matching part of Nyx, and the focus pill doubles as a mini remote for a running timer.
 */
@Composable
fun WorkspacePulseBar(
  pulse: WorkspacePulse,
  onTasksClick: () -> Unit,
  onFocusClick: () -> Unit,
  onHabitsClick: () -> Unit,
  onCountdownsClick: () -> Unit,
  onToggleFocusPauseResume: () -> Unit,
  onStopFocus: () -> Unit,
  modifier: Modifier = Modifier
) {
  val live = pulse.liveFocus
  Row(
    modifier = modifier
      .fillMaxWidth()
      .horizontalScroll(rememberScrollState())
      .padding(horizontal = 16.dp, vertical = 2.dp)
      .testTag("assistant_workspace_pulse"),
    horizontalArrangement = Arrangement.spacedBy(8.dp),
    verticalAlignment = Alignment.CenterVertically
  ) {
    PulsePill(
      icon = Icons.Rounded.Today,
      text = "${pulse.todayTaskCount} today",
      accent = MaterialTheme.colorScheme.primary,
      onClick = onTasksClick,
      modifier = Modifier.testTag("pulse_tasks")
    )
    if (pulse.overdueTaskCount > 0) {
      PulsePill(
        icon = Icons.Rounded.Warning,
        text = "${pulse.overdueTaskCount} overdue",
        accent = MaterialTheme.colorScheme.error,
        onClick = onTasksClick,
        modifier = Modifier.testTag("pulse_overdue")
      )
    }

    if (live.isRunning) {
      PulsePill(
        icon = Icons.Rounded.Timer,
        text = formatPulseClock(live.remainingSeconds) + if (live.isPaused) " · paused" else "",
        accent = MaterialTheme.colorScheme.secondary,
        onClick = onFocusClick,
        modifier = Modifier.testTag("pulse_focus"),
        trailing = {
          IconButton(
            onClick = onToggleFocusPauseResume,
            modifier = Modifier
              // No .size() here: it overrides M3's 48dp minimum touch target.
              .testTag("pulse_focus_toggle")
          ) {
            Icon(
              imageVector = if (live.isPaused) Icons.Rounded.PlayArrow else Icons.Rounded.Pause,
              contentDescription = if (live.isPaused) "Resume focus" else "Pause focus",
              modifier = Modifier.size(18.dp)
            )
          }
          IconButton(
            onClick = onStopFocus,
            modifier = Modifier
              .testTag("pulse_focus_stop")
          ) {
            Icon(
              imageVector = Icons.Rounded.Stop,
              contentDescription = "Stop focus",
              modifier = Modifier.size(18.dp)
            )
          }
        }
      )
    } else {
      PulsePill(
        icon = Icons.Rounded.Timer,
        text = "${pulse.todayFocusMinutes}m focus",
        accent = MaterialTheme.colorScheme.secondary,
        onClick = onFocusClick,
        modifier = Modifier.testTag("pulse_focus")
      )
    }

    PulsePill(
      icon = Icons.Rounded.LocalFireDepartment,
      text = "${pulse.completedHabitsToday}/${pulse.totalHabits} habits",
      accent = MaterialTheme.colorScheme.tertiary,
      onClick = onHabitsClick,
      modifier = Modifier.testTag("pulse_habits")
    )
    PulsePill(
      icon = Icons.Rounded.HourglassTop,
      text = "${pulse.countdownCount} dates",
      accent = MaterialTheme.colorScheme.primary,
      onClick = onCountdownsClick,
      modifier = Modifier.testTag("pulse_countdowns")
    )
    if (pulse.pendingProposalCount > 0) {
      PulsePill(
        icon = Icons.Rounded.AutoAwesome,
        text = "${pulse.pendingProposalCount} pending",
        accent = MaterialTheme.colorScheme.tertiary,
        onClick = null,
        modifier = Modifier.testTag("pulse_pending_proposals")
      )
    }
  }
}

@Composable
private fun PulsePill(
  icon: ImageVector,
  text: String,
  accent: Color,
  onClick: (() -> Unit)?,
  modifier: Modifier = Modifier,
  trailing: (@Composable () -> Unit)? = null
) {
  val content: @Composable () -> Unit = {
    Row(
      modifier = Modifier.padding(
        start = 10.dp,
        end = if (trailing != null) 4.dp else 10.dp,
        top = if (trailing != null) 2.dp else 6.dp,
        bottom = if (trailing != null) 2.dp else 6.dp
      ),
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
      Icon(icon, contentDescription = null, tint = accent, modifier = Modifier.size(16.dp))
      Text(
        text = text,
        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
        color = MaterialTheme.colorScheme.onSurface,
        maxLines = 2
      )
      trailing?.invoke()
    }
  }
  val shape = RoundedCornerShape(NyxRadius.chip)
  val border = BorderStroke(1.dp, accent.copy(alpha = 0.35f))
  // The pill carrying the focus timer's IconButtons was ~48dp while every other pill was ~32dp, so
  // the strip read as a ragged row. One minimum height lines them all up at any font scale.
  if (onClick != null) {
    Surface(
      onClick = onClick,
      modifier = modifier.heightIn(min = 40.dp),
      shape = shape,
      color = MaterialTheme.colorScheme.surfaceContainerHigh,
      border = border,
      content = content
    )
  } else {
    Surface(
      modifier = modifier.heightIn(min = 40.dp),
      shape = shape,
      color = MaterialTheme.colorScheme.surfaceContainerHigh,
      border = border,
      content = content
    )
  }
}

internal fun formatPulseClock(totalSeconds: Int): String {
  val safe = totalSeconds.coerceAtLeast(0)
  return String.format(Locale.US, "%02d:%02d", safe / 60, safe % 60)
}

// ─────────────────────────────────────────────────────────────────────────────
// Control action cards
// ─────────────────────────────────────────────────────────────────────────────

private data class ActionVisual(val icon: ImageVector, val accent: Color, val isDestructive: Boolean)

@Composable
private fun AssistantControlAction.visual(): ActionVisual {
  val scheme = MaterialTheme.colorScheme
  val destructiveType = type == AssistantActionType.DELETE_TASK ||
    type == AssistantActionType.ARCHIVE_HABIT ||
    type == AssistantActionType.DELETE_COUNTDOWN
  val destructive = requiresConfirmation || destructiveType
  val (icon, accent) = when (type) {
    AssistantActionType.COMPLETE_TASK -> Icons.Rounded.CheckCircle to scheme.primary
    AssistantActionType.UPDATE_TASK -> Icons.Rounded.Edit to scheme.primary
    AssistantActionType.DELETE_TASK -> Icons.Rounded.DeleteOutline to scheme.primary
    AssistantActionType.CREATE_LIST -> Icons.Rounded.CreateNewFolder to scheme.tertiary
    AssistantActionType.START_FOCUS -> Icons.Rounded.Timer to scheme.secondary
    AssistantActionType.PAUSE_FOCUS -> Icons.Rounded.Pause to scheme.secondary
    AssistantActionType.RESUME_FOCUS -> Icons.Rounded.PlayArrow to scheme.secondary
    AssistantActionType.STOP_FOCUS -> Icons.Rounded.Stop to scheme.secondary
    AssistantActionType.CREATE_HABIT -> Icons.Rounded.LocalFireDepartment to scheme.tertiary
    AssistantActionType.CHECK_IN_HABIT -> Icons.Rounded.Check to scheme.tertiary
    AssistantActionType.ARCHIVE_HABIT -> Icons.Rounded.Inventory2 to scheme.tertiary
    AssistantActionType.CREATE_COUNTDOWN -> Icons.Rounded.HourglassTop to scheme.primary
    AssistantActionType.DELETE_COUNTDOWN -> Icons.Rounded.DeleteOutline to scheme.primary
    AssistantActionType.UPDATE_PREFERENCE -> Icons.Rounded.Palette to scheme.secondary
    AssistantActionType.NAVIGATE -> Icons.AutoMirrored.Rounded.ArrowForward to scheme.primary
    AssistantActionType.SYNC_CALENDARS -> Icons.Rounded.Sync to scheme.secondary
    AssistantActionType.PROMOTE_EVENT_TO_TASK -> Icons.Rounded.AddTask to scheme.primary
    AssistantActionType.CREATE_CALENDAR_EVENT -> Icons.Rounded.Event to scheme.secondary
    AssistantActionType.TIME_BLOCK_TASK -> Icons.Rounded.Schedule to scheme.primary
    AssistantActionType.TOGGLE_CALENDAR_ACCOUNT -> Icons.Rounded.ToggleOn to scheme.tertiary
  }
  return ActionVisual(
    icon = if (destructive && !destructiveType) Icons.Rounded.Warning else icon,
    accent = if (destructive) scheme.error else accent,
    isDestructive = destructive
  )
}

/** A single tool-queued action the user can run, confirm, or dismiss. */
@Composable
fun ControlActionCard(
  action: AssistantControlAction,
  isExecuting: Boolean,
  onExecute: () -> Unit,
  onDismiss: () -> Unit,
  modifier: Modifier = Modifier
) {
  val visual = action.visual()
  val accent = visual.accent
  val runLabel = if (visual.isDestructive) "Confirm" else "Run"
  val resolved = action.status == ActionExecutionStatus.EXECUTED ||
    action.status == ActionExecutionStatus.DISMISSED
  val isDismissed = action.status == ActionExecutionStatus.DISMISSED
  // A long model-written description used to be cut at three lines with no way back. Four lines
  // plus an explicit expander keeps the card scannable without losing the rest of the text.
  var descriptionExpanded by remember(action.id) { mutableStateOf(false) }
  var descriptionOverflows by remember(action.id) { mutableStateOf(false) }

  Surface(
    modifier = modifier
      .fillMaxWidth()
      .testTag("action_card_${action.id}"),
    shape = MaterialTheme.shapes.medium,
    // A 60% alpha over the whole card dropped the label to roughly 3:1 and was the only sign the
    // action had been dismissed. The text now stays at full opacity and only the surface and
    // border step back, leaving StatusBadge("Dismissed") to carry the state.
    color = when {
      isDismissed -> MaterialTheme.colorScheme.surfaceContainerLow
      visual.isDestructive -> MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.3f)
      else -> MaterialTheme.colorScheme.surfaceContainerHigh
    },
    border = BorderStroke(
      1.dp,
      accent.copy(alpha = if (isDismissed) 0.14f else if (resolved) 0.2f else 0.45f)
    )
  ) {
    Column(
      modifier = Modifier.padding(12.dp),
      verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
      Row(
        verticalAlignment = Alignment.Top,
        horizontalArrangement = Arrangement.spacedBy(10.dp)
      ) {
        Box(
          modifier = Modifier
            .size(32.dp)
            .clip(CircleShape)
            .background(accent.copy(alpha = 0.15f)),
          contentAlignment = Alignment.Center
        ) {
          Icon(visual.icon, contentDescription = null, tint = accent, modifier = Modifier.size(18.dp))
        }
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
          Text(
            text = action.label,
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.onSurface
          )
          if (action.description.isNotBlank()) {
            Text(
              text = action.description,
              style = MaterialTheme.typography.bodySmall,
              color = MaterialTheme.colorScheme.onSurfaceVariant,
              maxLines = if (descriptionExpanded) Int.MAX_VALUE else 4,
              overflow = TextOverflow.Ellipsis,
              onTextLayout = { result ->
                if (!descriptionExpanded) descriptionOverflows = result.hasVisualOverflow
              }
            )
            if (descriptionOverflows || descriptionExpanded) {
              TextButton(
                onClick = { descriptionExpanded = !descriptionExpanded },
                contentPadding = PaddingValues(horizontal = 4.dp, vertical = 0.dp),
                modifier = Modifier.testTag("action_description_toggle_${action.id}")
              ) {
                Text(
                  text = if (descriptionExpanded) "Show less" else "Show more",
                  style = MaterialTheme.typography.labelMedium
                )
              }
            }
          }
        }
      }

      when (action.status) {
        ActionExecutionStatus.PENDING -> ActionButtons(
          runLabel = runLabel,
          actionId = action.id,
          isDestructive = visual.isDestructive,
          isExecuting = isExecuting,
          onExecute = onExecute,
          onDismiss = onDismiss
        )

        ActionExecutionStatus.EXECUTED -> {
          Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
          ) {
            Icon(
              Icons.Rounded.CheckCircle,
              contentDescription = null,
              tint = MaterialTheme.colorScheme.primary,
              modifier = Modifier.size(16.dp)
            )
            StatusBadge("Executed", MaterialTheme.colorScheme.primary)
            action.resultMessage?.takeIf { it.isNotBlank() }?.let {
              Text(
                text = it,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                // Model-written result text: clamping it cut off the answer to "did it work?".
                modifier = Modifier.weight(1f)
              )
            }
          }
        }

        ActionExecutionStatus.DISMISSED -> {
          StatusBadge("Dismissed", MaterialTheme.colorScheme.onSurfaceVariant)
        }

        ActionExecutionStatus.FAILED -> {
          Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
          ) {
            Icon(
              Icons.Rounded.ErrorOutline,
              contentDescription = null,
              tint = MaterialTheme.colorScheme.error,
              modifier = Modifier.size(16.dp)
            )
            StatusBadge("Failed", MaterialTheme.colorScheme.error)
            action.resultMessage?.takeIf { it.isNotBlank() }?.let {
              Text(
                text = it,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
                // Failure reasons are the one message the user must be able to read in full.
                modifier = Modifier.weight(1f)
              )
            }
          }
          ActionButtons(
            runLabel = "Run",
            actionId = action.id,
            isDestructive = visual.isDestructive,
            isExecuting = isExecuting,
            onExecute = onExecute,
            onDismiss = onDismiss
          )
        }
      }
    }
  }
}

@Composable
private fun ActionButtons(
  runLabel: String,
  actionId: String,
  isDestructive: Boolean,
  isExecuting: Boolean,
  onExecute: () -> Unit,
  onDismiss: () -> Unit
) {
  Row(
    modifier = Modifier.fillMaxWidth(),
    horizontalArrangement = Arrangement.End,
    verticalAlignment = Alignment.CenterVertically
  ) {
    TextButton(
      onClick = onDismiss,
      enabled = !isExecuting,
      modifier = Modifier.testTag("action_dismiss_$actionId")
    ) {
      Text("Dismiss")
    }
    Spacer(Modifier.width(4.dp))
    Button(
      onClick = onExecute,
      enabled = !isExecuting,
      colors = if (isDestructive) {
        ButtonDefaults.buttonColors(
          containerColor = MaterialTheme.colorScheme.error,
          contentColor = MaterialTheme.colorScheme.onError
        )
      } else {
        ButtonDefaults.buttonColors()
      },
      contentPadding = PaddingValues(horizontal = 16.dp, vertical = 6.dp),
      modifier = Modifier.testTag("action_run_$actionId")
    ) {
      if (isExecuting) {
        CircularProgressIndicator(
          modifier = Modifier.size(16.dp),
          strokeWidth = 2.dp,
          color = LocalContentColor.current
        )
      } else {
        Text(runLabel)
      }
    }
  }
}

@Composable
private fun StatusBadge(text: String, color: Color) {
  Box(
    modifier = Modifier
      .clip(RoundedCornerShape(NyxRadius.chip))
      // A 14% tint of the text colour vanished for onSurfaceVariant, so the Dismissed badge had no
      // container at all. A neutral container holds the pill shape and the colour stays on the
      // text, which is where the contrast is actually read.
      .background(MaterialTheme.colorScheme.surfaceContainerHighest)
      .padding(horizontal = 8.dp, vertical = 2.dp)
  ) {
    Text(
      text = text,
      style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
      color = color
    )
  }
}

// ─────────────────────────────────────────────────────────────────────────────
// Tool activity
// ─────────────────────────────────────────────────────────────────────────────

internal fun toolDisplayLabel(tool: String): String = when (tool.trim().lowercase(Locale.US)) {
  "list_active_tasks" -> "Tasks"
  "list_habits" -> "Habits"
  "list_countdowns" -> "Countdowns"
  "list_focus_sessions", "list_focus" -> "Focus"
  "list_calendar_events" -> "Calendar"
  "find_free_slots" -> "Free time"
  "detect_conflicts" -> "Conflicts"
  "list_user_memories" -> "Memory"
  "save_user_memory", "save_memory" -> "Memory"
  "queue_control_action" -> "Action"
  "stage_task_proposal", "propose_tasks", "create_task_proposal" -> "Proposal"
  else -> tool.trim()
    .removePrefix("list_")
    .replace('_', ' ')
    .replaceFirstChar { it.titlecase(Locale.US) }
    .ifBlank { "Tool" }
}

/** Subtle chips showing which workspace tools Nyx AI consulted for a reply. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ToolActivityRow(
  toolsUsed: List<String>,
  modifier: Modifier = Modifier
) {
  val labels = remember(toolsUsed) { toolsUsed.map(::toolDisplayLabel).distinct() }
  if (labels.isEmpty()) return
  FlowRow(
    modifier = modifier.testTag("tool_activity_row"),
    horizontalArrangement = Arrangement.spacedBy(6.dp),
    verticalArrangement = Arrangement.spacedBy(4.dp),
    itemVerticalAlignment = Alignment.CenterVertically
  ) {
    Text(
      text = "Used",
      style = MaterialTheme.typography.labelSmall,
      color = MaterialTheme.colorScheme.onSurfaceVariant
    )
    labels.forEach { label ->
      Row(
        modifier = Modifier
          .clip(RoundedCornerShape(NyxRadius.chip))
          .background(MaterialTheme.colorScheme.surfaceContainerHighest.copy(alpha = 0.7f))
          .padding(horizontal = 8.dp, vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp)
      ) {
        Box(
          modifier = Modifier
            .size(5.dp)
            .clip(CircleShape)
            .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.7f))
        )
        Text(
          text = label,
          style = MaterialTheme.typography.labelSmall,
          color = MaterialTheme.colorScheme.onSurfaceVariant
        )
      }
    }
  }
}

// ─────────────────────────────────────────────────────────────────────────────
// Slash commands
// ─────────────────────────────────────────────────────────────────────────────

@Composable
fun SlashCommandSuggestionsBar(
  suggestions: List<SlashCommandOption>,
  onSelect: (SlashCommandOption) -> Unit,
  modifier: Modifier = Modifier
) {
  if (suggestions.isEmpty()) return
  // Scrolling Row (not LazyRow) so every suggestion stays composed and reachable.
  Row(
    modifier = modifier
      .fillMaxWidth()
      .horizontalScroll(rememberScrollState())
      .testTag("slash_suggestions_bar"),
    horizontalArrangement = Arrangement.spacedBy(8.dp)
  ) {
    suggestions.forEach { option ->
      Surface(
        onClick = { onSelect(option) },
        shape = MaterialTheme.shapes.small,
        color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.6f),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        // The strip is a scrolling Row, so a suggestion had no width to wrap into and its label
        // clipped to a few characters at 200%. A 200dp cap gives the second line somewhere to go.
        modifier = Modifier
          .widthIn(max = 200.dp)
          .testTag("slash_suggestion_${option.command.removePrefix("/")}")
      ) {
        Column(
          modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
          verticalArrangement = Arrangement.spacedBy(1.dp)
        ) {
          Text(
            text = option.command,
            style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold),
            color = MaterialTheme.colorScheme.onSecondaryContainer
          )
          Text(
            text = option.label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSecondaryContainer.copy(alpha = 0.8f),
            maxLines = 2
          )
        }
      }
    }
  }
}

// ─────────────────────────────────────────────────────────────────────────────
// Memory sheet
// ─────────────────────────────────────────────────────────────────────────────

internal val MemoryCategories = listOf("preference", "goal", "context", "workflow")

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AssistantMemorySheet(
  memories: List<AssistantMemoryItem>,
  isLoading: Boolean,
  onDismiss: () -> Unit,
  onAddMemory: (key: String, content: String, category: String) -> Unit,
  onDeleteMemory: (String) -> Unit
) {
  val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
  // Half-typed memories were thrown away whenever the sheet was recreated (rotation, a fold).
  // All three fields are Strings, so they survive process death in a Bundle.
  var key by rememberSaveable { mutableStateOf("") }
  var content by rememberSaveable { mutableStateOf("") }
  var category by rememberSaveable { mutableStateOf(MemoryCategories.first()) }

  ModalBottomSheet(
    onDismissRequest = onDismiss,
    sheetState = sheetState,
    containerColor = MaterialTheme.colorScheme.surfaceContainerLow
  ) {
    LazyColumn(
      modifier = Modifier
        .fillMaxWidth()
        .navigationBarsPadding()
        .imePadding()
        .testTag("memory_sheet"),
      contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
      verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
      item(key = "memory_header") {
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
          Text("Nyx AI Memory", style = MaterialTheme.typography.titleLarge)
          Text(
            text = "Things Nyx AI remembers about you to plan better. You control every entry.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
          )
          if (isLoading) {
            Spacer(Modifier.height(6.dp))
            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
          }
        }
      }

      if (memories.isEmpty() && !isLoading) {
        item(key = "memory_empty") {
          Text(
            text = "No memories yet. Add a preference, goal, or workflow below.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier
              .padding(vertical = 12.dp)
              .testTag("memory_empty_state")
          )
        }
      }

      items(items = memories, key = { it.id }) { memory ->
        MemoryRow(memory = memory, onDelete = { onDeleteMemory(memory.id) })
      }

      item(key = "memory_form") {
        Surface(
          shape = MaterialTheme.shapes.medium,
          color = MaterialTheme.colorScheme.surfaceContainerHigh,
          border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
        ) {
          Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
          ) {
            Text("Add memory", style = MaterialTheme.typography.titleSmall)
            OutlinedTextField(
              value = key,
              onValueChange = { key = it.take(128) },
              label = { Text("Key") },
              placeholder = { Text("e.g. best_focus_time") },
              singleLine = true,
              modifier = Modifier
                .fillMaxWidth()
                .testTag("memory_key_input")
            )
            OutlinedTextField(
              value = content,
              onValueChange = { content = it.take(2_000) },
              label = { Text("What should Nyx AI remember?") },
              maxLines = 4,
              modifier = Modifier
                .fillMaxWidth()
                .testTag("memory_content_input")
            )
            Row(
              modifier = Modifier.horizontalScroll(rememberScrollState()),
              horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
              MemoryCategories.forEach { option ->
                FilterChip(
                  selected = category == option,
                  onClick = { category = option },
                  label = { Text(option.replaceFirstChar { it.titlecase(Locale.US) }) },
                  modifier = Modifier.testTag("memory_category_$option")
                )
              }
            }
            Button(
              onClick = {
                onAddMemory(key.trim(), content.trim(), category)
                key = ""
                content = ""
              },
              enabled = key.isNotBlank() && content.isNotBlank(),
              modifier = Modifier
                .fillMaxWidth()
                .testTag("memory_save_button")
            ) {
              Text("Save Memory")
            }
          }
        }
        Spacer(Modifier.height(8.dp))
      }
    }
  }
}

@Composable
private fun MemoryRow(memory: AssistantMemoryItem, onDelete: () -> Unit) {
  // The key was capped at one line and the content at four, which silently truncated the user's
  // own saved words with an ellipsis they could not get past. The row now toggles between that
  // compact form and the full text.
  var expanded by rememberSaveable(memory.id) { mutableStateOf(false) }
  val accent = when (memory.category.lowercase(Locale.US)) {
    "preference" -> MaterialTheme.colorScheme.primary
    "goal" -> MaterialTheme.colorScheme.tertiary
    "workflow" -> MaterialTheme.colorScheme.secondary
    else -> MaterialTheme.colorScheme.onSurfaceVariant
  }
  Surface(
    onClick = { expanded = !expanded },
    modifier = Modifier
      .fillMaxWidth()
      .testTag("memory_item_${memory.id}")
      .semantics { stateDescription = if (expanded) "Expanded" else "Collapsed" },
    shape = MaterialTheme.shapes.small,
    color = MaterialTheme.colorScheme.surfaceContainerHigh,
    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
  ) {
    Row(
      modifier = Modifier.padding(start = 12.dp, top = 8.dp, bottom = 8.dp, end = 4.dp),
      verticalAlignment = Alignment.CenterVertically
    ) {
      Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
        Row(
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
          StatusBadge(memory.category.lowercase(Locale.US), accent)
          Text(
            text = memory.key,
            style = MaterialTheme.typography.titleSmall,
            maxLines = if (expanded) Int.MAX_VALUE else 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f)
          )
        }
        Text(
          text = memory.content,
          style = MaterialTheme.typography.bodySmall,
          color = MaterialTheme.colorScheme.onSurfaceVariant,
          maxLines = if (expanded) Int.MAX_VALUE else 4,
          overflow = TextOverflow.Ellipsis
        )
      }
      IconButton(
        onClick = onDelete,
        modifier = Modifier.testTag("memory_delete_${memory.id}")
      ) {
        Icon(
          Icons.Rounded.Close,
          contentDescription = "Delete memory ${memory.key}",
          tint = MaterialTheme.colorScheme.onSurfaceVariant
        )
      }
    }
  }
}

// ─────────────────────────────────────────────────────────────────────────────
// Quick actions empty state
// ─────────────────────────────────────────────────────────────────────────────

private data class QuickActionItem(
  val tag: String,
  val label: String,
  val hint: String,
  val icon: ImageVector,
  val onClick: () -> Unit
)

@Composable
fun QuickActionsEmptyState(
  liveFocusRunning: Boolean,
  onQuickAddTask: () -> Unit,
  onQuickStartFocus: () -> Unit,
  onQuickAction: (AssistantMode) -> Unit,
  onOpenHabits: () -> Unit,
  onOpenCountdowns: () -> Unit,
  modifier: Modifier = Modifier
) {
  val items = listOf(
    QuickActionItem(
      tag = "quick_action_add_task",
      label = "Add task",
      hint = "Capture to your list",
      icon = Icons.Rounded.AddTask,
      onClick = onQuickAddTask
    ),
    QuickActionItem(
      tag = "quick_action_start_focus",
      label = if (liveFocusRunning) "Pause focus" else "25m focus",
      hint = if (liveFocusRunning) "Control live timer" else "Start a sprint now",
      icon = if (liveFocusRunning) Icons.Rounded.Pause else Icons.Rounded.Timer,
      onClick = onQuickStartFocus
    ),
    QuickActionItem(
      tag = "quick_action_plan_day",
      label = "Plan my day",
      hint = "Prioritize what matters",
      icon = Icons.Rounded.Schedule,
      onClick = { onQuickAction(AssistantMode.PLAN_DAY) }
    ),
    QuickActionItem(
      tag = "quick_action_brain_dump",
      label = "Brain dump",
      hint = "Turn notes into tasks",
      icon = Icons.AutoMirrored.Rounded.Notes,
      onClick = { onQuickAction(AssistantMode.BRAIN_DUMP) }
    ),
    QuickActionItem(
      tag = "quick_action_habits",
      label = "Habits",
      hint = "Check off today",
      icon = Icons.Rounded.LocalFireDepartment,
      onClick = onOpenHabits
    ),
    QuickActionItem(
      tag = "quick_action_countdown",
      label = "Countdowns",
      hint = "Track key dates",
      icon = Icons.Rounded.HourglassTop,
      onClick = onOpenCountdowns
    )
  )

  // Two columns could not hold an icon and two lines of scaled-up text; at 200% the cards turned
  // into a stack of ellipses, so the grid collapses to one column.
  val columns = if (LocalDensity.current.fontScale > 1.3f) 1 else 2

  Column(
    modifier = modifier
      .fillMaxWidth()
      .testTag("assistant_quick_actions"),
    verticalArrangement = Arrangement.spacedBy(10.dp)
  ) {
    Text(
      text = "Quick actions",
      style = MaterialTheme.typography.titleSmall,
      color = MaterialTheme.colorScheme.onSurfaceVariant,
      modifier = Modifier.padding(horizontal = 2.dp)
    )

    items.chunked(columns).forEach { rowItems ->
      Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(10.dp)
      ) {
        rowItems.forEach { item ->
          Surface(
            onClick = item.onClick,
            modifier = Modifier
              .weight(1f)
              .testTag(item.tag),
            shape = MaterialTheme.shapes.medium,
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
          ) {
            Row(
              modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 12.dp),
              verticalAlignment = Alignment.CenterVertically,
              horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
              Box(
                modifier = Modifier
                  .size(34.dp)
                  .clip(CircleShape)
                  .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.12f)),
                contentAlignment = Alignment.Center
              ) {
                Icon(
                  imageVector = item.icon,
                  contentDescription = null,
                  tint = MaterialTheme.colorScheme.primary,
                  modifier = Modifier.size(18.dp)
                )
              }
              // Without the weight the column was measured at its intrinsic width and the labels
              // clipped to "Capture to your…" even at 100% font scale.
              Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(1.dp)
              ) {
                Text(
                  text = item.label,
                  style = MaterialTheme.typography.titleSmall
                )
                Text(
                  text = item.hint,
                  style = MaterialTheme.typography.labelSmall,
                  color = MaterialTheme.colorScheme.onSurfaceVariant
                )
              }
            }
          }
        }
        // Only pad out an odd item in the two-column grid; in the single-column fallback every
        // row holds one card and a trailing spacer would halve it.
        if (rowItems.size == 1 && columns > 1) Spacer(Modifier.weight(1f))
      }
    }

    Text(
      text = "Ask anything below or type / for commands.",
      style = MaterialTheme.typography.bodySmall,
      color = MaterialTheme.colorScheme.onSurfaceVariant,
      modifier = Modifier.padding(horizontal = 2.dp, vertical = 2.dp)
    )
  }
}
