package com.nyx.feature.tasks

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.PushPin
import androidx.compose.material.icons.outlined.Repeat
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material.icons.outlined.Timer
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.CheckBox
import androidx.compose.material.icons.rounded.CheckBoxOutlineBlank
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SwipeToDismissBox
import androidx.compose.material3.SwipeToDismissBoxValue
import androidx.compose.material3.Text
import androidx.compose.material3.rememberSwipeToDismissBoxState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.nyx.core.designsystem.components.NyxCompletionCheckbox
import com.nyx.core.designsystem.components.NyxEmptyState
import com.nyx.core.designsystem.components.NyxSurfaceCard
import com.nyx.core.designsystem.components.PriorityBadge
import com.nyx.core.designsystem.theme.LocalNyxColors
import com.nyx.core.designsystem.theme.NyxMonoFont
import com.nyx.core.designsystem.theme.NyxMotion
import com.nyx.core.designsystem.theme.NyxRadius
import com.nyx.core.domain.engine.FilterEvaluator
import com.nyx.core.domain.model.TaskItem
import com.nyx.core.domain.model.TaskPriority
import com.nyx.core.domain.model.TaskSection
import com.nyx.core.domain.model.TaskStatus
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.delay

@OptIn(ExperimentalFoundationApi::class, ExperimentalLayoutApi::class)
@Composable
fun TaskListCard(
  task: TaskItem,
  isSelected: Boolean,
  inMultiSelectMode: Boolean,
  onToggleComplete: () -> Unit,
  onPostpone: () -> Unit,
  onOpenDetail: () -> Unit,
  onToggleSelect: () -> Unit,
  onStartFocus: () -> Unit,
  modifier: Modifier = Modifier
) {
  val semantic = LocalNyxColors.current
  // The row menu is remembered (saveable) per task rather than per list slot: before, it lived in
  // `remember` inside the LazyColumn item, so scrolling the row off screen reset it mid-interaction.
  var showRowMenu by rememberSaveable(task.id) { mutableStateOf(false) }
  val dismissState = rememberSwipeToDismissBoxState(
    confirmValueChange = { value ->
      when (value) {
        SwipeToDismissBoxValue.StartToEnd -> {
          onToggleComplete()
          false
        }
        SwipeToDismissBoxValue.EndToStart -> {
          onPostpone()
          false
        }
        SwipeToDismissBoxValue.Settled -> false
      }
    }
  )

  val dateFmt = remember { SimpleDateFormat("MMM d", Locale.getDefault()) }
  val timeFmt = remember { SimpleDateFormat("h:mm a", Locale.getDefault()) }

  SwipeToDismissBox(
    state = dismissState,
    backgroundContent = {
      val isCompleteSwipe = dismissState.targetValue == SwipeToDismissBoxValue.StartToEnd
      Box(
        modifier = Modifier
          .fillMaxSize()
          .clip(MaterialTheme.shapes.medium)
          .background(
            if (isCompleteSwipe) MaterialTheme.colorScheme.tertiary.copy(alpha = 0.2f)
            else MaterialTheme.colorScheme.secondary.copy(alpha = 0.2f)
          )
          .padding(horizontal = 20.dp),
        contentAlignment = if (isCompleteSwipe) Alignment.CenterStart else Alignment.CenterEnd
      ) {
        Text(
          text = if (isCompleteSwipe) "Complete" else "+1 Day",
          style = MaterialTheme.typography.labelLarge
        )
      }
    },
    modifier = modifier
  ) {
    NyxSurfaceCard(
      modifier = Modifier
        .fillMaxWidth()
        .combinedClickable(
          onClick = { if (inMultiSelectMode) onToggleSelect() else onOpenDetail() },
          onLongClick = onToggleSelect,
          // Without labels TalkBack read the row as a bare "double tap to activate" and had no
          // idea what a long press does. Swiping was also the only route to Complete/Postpone,
          // and a swipe does not exist for a screen-reader user, so both gestures are mirrored
          // as custom accessibility actions below.
          onClickLabel = if (inMultiSelectMode) "Select task" else "Open details",
          onLongClickLabel = if (inMultiSelectMode) "Select task" else "Select",
          role = Role.Button
        )
        .semantics {
          customActions = listOf(
            CustomAccessibilityAction("Postpone one day") { onPostpone(); true },
            CustomAccessibilityAction(
              if (task.status == TaskStatus.COMPLETED) "Mark not completed" else "Complete"
            ) { onToggleComplete(); true }
          )
        }
        .testTag("task_card_${task.id}"),
      contentPadding = PaddingValues(12.dp)
    ) {
      Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically
      ) {
        if (inMultiSelectMode) {
          IconButton(onClick = onToggleSelect) {
            Icon(
              imageVector = if (isSelected) Icons.Rounded.CheckBox else Icons.Rounded.CheckBoxOutlineBlank,
              contentDescription = "Select task",
              tint = MaterialTheme.colorScheme.primary
            )
          }
        } else if (task.isNote) {
          Icon(
            imageVector = Icons.Outlined.Description,
            contentDescription = "Note",
            tint = MaterialTheme.colorScheme.tertiary,
            modifier = Modifier.padding(horizontal = 10.dp).size(22.dp)
          )
        } else {
          NyxCompletionCheckbox(
            checked = task.status == TaskStatus.COMPLETED,
            onCheckedChange = { onToggleComplete() },
            modifier = Modifier
              .testTag("task_checkbox_${task.id}")
              // Without a name this was an unlabelled checkbox: TalkBack announced a control with
              // no idea which task it belonged to. This is the app's most-used control.
              .semantics {
                contentDescription = "Complete ${task.title}"
                stateDescription =
                  if (task.status == TaskStatus.COMPLETED) "Completed" else "Not completed"
              }
          )
        }

        // A completed row settles rather than switching state. The colour channel is dimmed,
        // which pairs with the strikethrough already on the title and gives the row a second,
        // non-colour signal that it is done. The dimming stops at 0.80: at 0.55 the metadata line
        // (already onSurfaceVariant) fell to roughly 2.6:1 and became unreadable, so the
        // strikethrough carries the state and the alpha only hints at it.
        val settled = task.status == TaskStatus.COMPLETED
        val contentAlpha by animateFloatAsState(
          targetValue = if (settled) 0.80f else 1f,
          animationSpec = NyxMotion.effects(),
          label = "taskRowSettled"
        )

        Column(modifier = Modifier.weight(1f).alpha(contentAlpha)) {
          Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            if (task.isPinned) {
              Icon(Icons.Outlined.PushPin, contentDescription = "Pinned", modifier = Modifier.size(14.dp), tint = MaterialTheme.colorScheme.primary)
            }
            Text(
              text = task.title,
              style = MaterialTheme.typography.titleMedium,
              textDecoration = if (task.status == TaskStatus.COMPLETED || task.status == TaskStatus.WONT_DO) TextDecoration.LineThrough else null,
              maxLines = 2,
              overflow = TextOverflow.Ellipsis
            )
          }

          // FlowRow, not Row: due date + recurrence + checklist + two tags is up to five chips in
          // a row that has already given up a checkbox and two buttons, so at 200% text the
          // trailing items were simply clipped off the card.
          FlowRow(
            modifier = Modifier.padding(top = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
          ) {
            if (task.dueMillis != null) {
              val isOverdue = task.status == TaskStatus.ACTIVE && task.dueMillis!! < System.currentTimeMillis()
              val dueLabel = if (task.isAllDay) dateFmt.format(Date(task.dueMillis!!))
              else "${dateFmt.format(Date(task.dueMillis!!))} ${timeFmt.format(Date(task.dueMillis!!))}"
              Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                Icon(
                  Icons.Outlined.Schedule,
                  contentDescription = null,
                  modifier = Modifier.size(13.dp),
                  tint = if (isOverdue) semantic.priorityHigh else MaterialTheme.colorScheme.onSurfaceVariant
                )
                Text(
                  text = dueLabel,
                  style = MaterialTheme.typography.labelSmall,
                  color = if (isOverdue) semantic.priorityHigh else MaterialTheme.colorScheme.onSurfaceVariant
                )
              }
            }
            if (task.recurrenceRule != null) {
              Icon(Icons.Outlined.Repeat, contentDescription = "Recurring", modifier = Modifier.size(13.dp), tint = MaterialTheme.colorScheme.primary)
            }
            if (task.checklist.isNotEmpty()) {
              Text(
                text = "${task.checklist.count { it.isChecked }}/${task.checklist.size}",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
              )
            }
            task.tags.take(2).forEach { tag ->
              Text(
                text = "#${tag.name}",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.secondary
              )
            }
          }
        }

        if (task.priority != TaskPriority.NONE) {
          PriorityBadge(
            priority = task.priority,
            // Capped rather than weighted. A weighted badge is given a fixed share of the row even
            // when its label is short (Row does not hand the unused part back to the title), which
            // left a hole beside the button and still halved the title. The cap bounds how much
            // the badge can take from the title at 200% text, and the badge's own two-line label
            // ellipsises inside it.
            modifier = Modifier.widthIn(max = 96.dp)
          )
        }
        if (!task.isNote) {
          // Focus used to sit here as its own 48dp IconButton. Together with the checkbox and an
          // unweighted PriorityBadge that left the title about 100dp at 200% text, so the action
          // moved into a per-row overflow menu alongside Complete and Postpone.
          Box {
            IconButton(onClick = { showRowMenu = true }) {
              Icon(Icons.Rounded.MoreVert, contentDescription = "More actions for ${task.title}")
            }
            DropdownMenu(expanded = showRowMenu, onDismissRequest = { showRowMenu = false }) {
              if (task.status == TaskStatus.ACTIVE) {
                DropdownMenuItem(
                  text = { Text("Start focus") },
                  leadingIcon = { Icon(Icons.Outlined.Timer, contentDescription = null) },
                  onClick = {
                    showRowMenu = false
                    onStartFocus()
                  }
                )
              }
              DropdownMenuItem(
                text = { Text("Postpone one day") },
                onClick = {
                  showRowMenu = false
                  onPostpone()
                }
              )
              DropdownMenuItem(
                text = {
                  Text(if (task.status == TaskStatus.COMPLETED) "Mark not completed" else "Complete")
                },
                onClick = {
                  showRowMenu = false
                  onToggleComplete()
                }
              )
            }
          }
        }
      }
    }
  }
}

@Composable
fun TaskKanbanBoardView(
  sections: List<TaskSection>,
  tasks: List<TaskItem>,
  onMoveTask: (TaskItem, String?) -> Unit,
  onOpenDetail: (String) -> Unit,
  onQuickAddInSection: (String?) -> Unit,
  onAddSection: () -> Unit,
  modifier: Modifier = Modifier
) {
  val columns: List<Pair<String?, String>> = listOf(null to "Backlog") + sections.map { it.id to it.title }
  // A 276dp column is about twenty characters of titleMedium, so at 200% text the card titles and
  // the column header were down to a couple of glyphs. Let the column grow with the font scale,
  // capped so one column still leaves a sliver of the neighbour visible as a scroll affordance.
  val columnWidth = (276 * LocalDensity.current.fontScale.coerceAtMost(1.5f)).dp
  LazyRow(
    modifier = modifier.fillMaxSize(),
    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
    horizontalArrangement = Arrangement.spacedBy(12.dp)
  ) {
    items(columns, key = { it.first ?: "backlog" }) { (secId, title) ->
      val colTasks = tasks.filter { it.sectionId == secId }
      NyxSurfaceCard(
        modifier = Modifier.width(columnWidth),
        contentPadding = PaddingValues(12.dp)
      ) {
        Row(
          modifier = Modifier.fillMaxWidth(),
          verticalAlignment = Alignment.CenterVertically
        ) {
          // Weighted + single line: unweighted, the "Title (3)" header measured at its full
          // intrinsic width and pushed the add button off the 276dp card at large text sizes.
          Text(
            text = "$title (${colTasks.size})",
            style = MaterialTheme.typography.titleMedium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f)
          )
          IconButton(onClick = { onQuickAddInSection(secId) }) {
            Icon(Icons.Rounded.Add, contentDescription = "Add card to $title")
          }
        }
        Spacer(Modifier.height(8.dp))
        LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
          items(colTasks, key = { it.id }) { task ->
            // Saveable so rotation (and scrolling the column off screen) does not leave a menu
            // flagged as open with nothing showing.
            var showMoveMenu by rememberSaveable(task.id) { mutableStateOf(false) }
            NyxSurfaceCard(
              modifier = Modifier.fillMaxWidth(),
              contentPadding = PaddingValues(10.dp),
              onClick = { onOpenDetail(task.id) }
            ) {
              // `maxLines` without `overflow` clipped the second line mid-glyph.
              Text(
                task.title,
                style = MaterialTheme.typography.titleSmall,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
              )
              Spacer(Modifier.height(6.dp))
              Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
              ) {
                PriorityBadge(priority = task.priority)
                Box {
                  AssistChip(onClick = { showMoveMenu = true }, label = { Text("Move") })
                  DropdownMenu(expanded = showMoveMenu, onDismissRequest = { showMoveMenu = false }) {
                    columns.forEach { (targetId, targetName) ->
                      DropdownMenuItem(
                        text = { Text("Move to $targetName") },
                        onClick = {
                          onMoveTask(task, targetId)
                          showMoveMenu = false
                        }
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
    item {
      OutlinedButton(onClick = onAddSection, modifier = Modifier.padding(top = 8.dp)) {
        Icon(Icons.Rounded.Add, contentDescription = null)
        Spacer(Modifier.width(6.dp))
        Text("Add Section")
      }
    }
  }
}

@Composable
fun TaskTimelineGanttView(
  tasks: List<TaskItem>,
  onOpenDetail: (String) -> Unit,
  modifier: Modifier = Modifier
) {
  val todayStart = remember { FilterEvaluator.startOfDay(System.currentTimeMillis()) }
  val dayMillis = 86_400_000L
  val dayFmt = remember { SimpleDateFormat("EEE d", Locale.getDefault()) }
  val days = remember { (0..13).map { todayStart + it * dayMillis } }
  val semantic = LocalNyxColors.current
  // A fixed 132dp label column fits about twelve characters of bodySmall; at 200% text that was
  // one or two glyphs and an ellipsis, so the row had no identifiable name. The column widens with
  // the font scale, capped so the day grid still gets most of the width.
  val labelWidth = (132 * LocalDensity.current.fontScale.coerceAtMost(1.6f)).dp

  if (tasks.isEmpty()) {
    NyxEmptyState(
      icon = Icons.Outlined.CheckCircle,
      title = "No tasks on timeline",
      subtitle = "Add due dates to tasks to visualize horizontal Gantt duration bars across the next 14 days."
    )
    return
  }

  Column(
    modifier = modifier
      .fillMaxSize()
      // Both axes. Horizontal scrolling alone meant a board with more than about a screen of
      // tasks simply ran off the bottom: those rows could not be reached at all.
      .verticalScroll(rememberScrollState())
      .horizontalScroll(rememberScrollState())
      .padding(16.dp)
  ) {
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
      Spacer(Modifier.width(labelWidth))
      days.forEach { dayMs ->
        Text(
          text = dayFmt.format(Date(dayMs)),
          style = MaterialTheme.typography.labelSmall.copy(fontFamily = NyxMonoFont),
          modifier = Modifier.width(64.dp)
        )
      }
    }
    Spacer(Modifier.height(10.dp))
    tasks.forEach { task ->
      val startDayIdx = (((task.startMillis ?: task.dueMillis ?: todayStart) - todayStart) / dayMillis).toInt().coerceIn(0, 13)
      val spanDays = ((((task.durationMinutes ?: 1440) / 1440f)).toInt()).coerceIn(1, 14 - startDayIdx)
      val barColor = when (task.priority) {
        TaskPriority.HIGH -> semantic.priorityHigh
        TaskPriority.MEDIUM -> semantic.priorityMedium
        TaskPriority.LOW -> semantic.priorityLow
        TaskPriority.NONE -> MaterialTheme.colorScheme.primary
      }
      Row(
        modifier = Modifier.padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically
      ) {
        Text(
          text = task.title,
          style = MaterialTheme.typography.bodySmall,
          maxLines = 1,
          overflow = TextOverflow.Ellipsis,
          modifier = Modifier.width(labelWidth)
        )
        Spacer(Modifier.width((startDayIdx * 70).dp))
        Box(
          modifier = Modifier
            .width((spanDays * 68).dp)
            // `heightIn(min = …)`, not a fixed `height`: a labelSmall line at 200% text needs 32dp
            // and the fixed 28dp box clipped the label vertically right through the middle of it.
            .heightIn(min = 28.dp)
            .clip(RoundedCornerShape(NyxRadius.chip))
            .background(barColor.copy(alpha = 0.85f))
            .padding(horizontal = 8.dp),
          contentAlignment = Alignment.CenterStart
        ) {
          Text(
            text = task.title,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onPrimary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
          )
        }
      }
    }
  }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun TaskSummaryCard(
  markdownSummary: String,
  modifier: Modifier = Modifier
) {
  val context = LocalContext.current
  // Copying wrote to the clipboard silently: nothing on screen or in TalkBack confirmed it, so
  // there was no way to tell a successful copy from a missed tap. The label flips to "Copied" for
  // two seconds and the change is announced — a snackbar would need a host the card cannot assume.
  var justCopied by remember { mutableStateOf(false) }
  LaunchedEffect(justCopied) {
    if (justCopied) {
      delay(2.seconds)
      justCopied = false
    }
  }
  NyxSurfaceCard(modifier = modifier.fillMaxWidth()) {
    Text("Automated Completion Summary", style = MaterialTheme.typography.titleMedium)
    Spacer(Modifier.height(8.dp))
    Text(
      text = markdownSummary,
      style = MaterialTheme.typography.bodySmall.copy(fontFamily = NyxMonoFont)
    )
    Spacer(Modifier.height(12.dp))
    // FlowRow: "Copy Markdown" + "Export" as a plain Row clipped both labels at 200% text.
    FlowRow(
      horizontalArrangement = Arrangement.spacedBy(8.dp),
      verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
      OutlinedButton(
        onClick = {
          val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
          cm.setPrimaryClip(ClipData.newPlainText("Nyx Summary", markdownSummary))
          justCopied = true
        },
        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }
      ) {
        Icon(Icons.Outlined.ContentCopy, null, Modifier.size(16.dp))
        Spacer(Modifier.width(6.dp))
        Text(if (justCopied) "Copied" else "Copy Markdown")
      }
      Button(onClick = {
        val share = Intent(Intent.ACTION_SEND).apply {
          type = "text/plain"
          putExtra(Intent.EXTRA_TEXT, markdownSummary)
        }
        context.startActivity(Intent.createChooser(share, "Export summary"))
      }) {
        Icon(Icons.Outlined.Share, null, Modifier.size(16.dp))
        Spacer(Modifier.width(6.dp))
        Text("Export")
      }
    }
  }
}
