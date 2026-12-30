package com.nyx.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Remove
import androidx.compose.material.icons.rounded.SubdirectoryArrowRight
import androidx.compose.material.icons.rounded.Timer
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.nyx.core.designsystem.theme.LocalNyxColors
import com.nyx.core.designsystem.theme.NyxRadius
import com.nyx.core.domain.model.AssistantProposal
import com.nyx.core.domain.model.ProposalStatus
import com.nyx.core.domain.model.ProposedTaskDraft
import com.nyx.core.domain.model.TaskPriority

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun AssistantReviewSheet(
  proposal: AssistantProposal,
  isBusy: Boolean,
  onDismiss: () -> Unit,
  onToggleItem: (String) -> Unit,
  onUpdateItem: (
    tempId: String,
    title: String?,
    notes: String?,
    priority: TaskPriority?,
    estimatedPomodoros: Int?
  ) -> Unit,
  onAddItem: (String) -> Unit,
  onRemoveItem: (String) -> Unit,
  onSaveEdits: () -> Unit,
  onApprove: (String) -> Unit,
  onReject: (String) -> Unit,
  onRequestRevision: (AssistantProposal, String) -> Unit
) {
  val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
  // The notes map is a SnapshotStateMap, which rememberSaveable cannot write to a Bundle, so it
  // stays a plain remember. The two text fields are Strings and survive sheet recreation.
  val expandedNotes = remember(proposal.id) { mutableStateMapOf<String, Boolean>() }
  var newTaskTitle by rememberSaveable(proposal.id) { mutableStateOf("") }
  var revisionFeedback by rememberSaveable(proposal.id) { mutableStateOf("") }

  val isPending = proposal.status == ProposalStatus.PENDING_REVIEW
  val selectedCount = proposal.items.count { it.isSelected }
  val totalCount = proposal.items.size
  val selectedIds = remember(proposal.items) {
    proposal.items.filter { it.isSelected }.map { it.tempId }.toSet()
  }
  val orderedItems = remember(proposal.items) { buildDisplayTreeOrder(proposal.items) }

  ModalBottomSheet(
    onDismissRequest = onDismiss,
    sheetState = sheetState,
    containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
    modifier = Modifier.testTag("review_sheet")
  ) {
    Column(
      modifier = Modifier
        .fillMaxWidth()
        // This sheet is its own window, so the shell's inset handling does not reach it: without
        // imePadding the keyboard covered the focused field and the sticky Approve footer.
        .navigationBarsPadding()
        .imePadding()
        .padding(horizontal = 16.dp)
    ) {
      // Sheet header
      Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.Top,
        horizontalArrangement = Arrangement.SpaceBetween
      ) {
        Column(modifier = Modifier.weight(1f)) {
          Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
          ) {
            ProposalStatusBadge(
              status = proposal.status,
              committedCount = proposal.committedTaskIds.size
            )
            Text(
              text = "$selectedCount of $totalCount selected",
              style = MaterialTheme.typography.labelMedium,
              color = MaterialTheme.colorScheme.onSurfaceVariant
            )
          }
          Spacer(Modifier.height(6.dp))
          Text(
            text = proposal.title,
            style = MaterialTheme.typography.titleLarge,
            color = MaterialTheme.colorScheme.onSurface
          )
          if (proposal.summary.isNotBlank()) {
            Spacer(Modifier.height(2.dp))
            Text(
              text = proposal.summary,
              style = MaterialTheme.typography.bodySmall,
              color = MaterialTheme.colorScheme.onSurfaceVariant
            )
          }
        }
        IconButton(onClick = onDismiss) {
          Icon(Icons.Rounded.Close, contentDescription = "Close review")
        }
      }

      Spacer(Modifier.height(10.dp))
      HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

      // Scrollable task list + add item + request revision
      LazyColumn(
        modifier = Modifier
          .fillMaxWidth()
          // fill = false let the list shrink to a single row while the sheet was still growing,
          // and the fixed 460dp cap then clipped it again at 200%. The list now takes the space
          // the sheet gives it and keeps a usable minimum.
          .weight(1f)
          .heightIn(min = 280.dp),
        contentPadding = PaddingValues(vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
      ) {
        items(items = orderedItems, key = { it.item.tempId }) { row ->
          val item = row.item
          val isChild = row.depth > 0
          val parentDeselected = isChild && item.parentTempId != null && item.parentTempId !in selectedIds

          ProposedTaskEditCard(
            item = item,
            depth = row.depth,
            parentDeselected = parentDeselected,
            editable = isPending && !isBusy,
            notesExpanded = expandedNotes[item.tempId] ?: false,
            onToggleNotes = {
              expandedNotes[item.tempId] = !(expandedNotes[item.tempId] ?: false)
            },
            onToggleSelected = { onToggleItem(item.tempId) },
            onTitleChange = { onUpdateItem(item.tempId, it, null, null, null) },
            onNotesChange = { onUpdateItem(item.tempId, null, it, null, null) },
            onPriorityChange = { onUpdateItem(item.tempId, null, null, it, null) },
            onPomodorosChange = { onUpdateItem(item.tempId, null, null, null, it) },
            onRemove = { onRemoveItem(item.tempId) }
          )
        }

        if (isPending) {
          item(key = "add_custom_task") {
            Row(
              modifier = Modifier
                .fillMaxWidth()
                .padding(top = 4.dp),
              verticalAlignment = Alignment.CenterVertically,
              horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
              OutlinedTextField(
                value = newTaskTitle,
                onValueChange = { newTaskTitle = it },
                label = { Text("Add another task") },
                singleLine = true,
                enabled = !isBusy,
                modifier = Modifier.weight(1f)
              )
              OutlinedButton(
                onClick = {
                  if (newTaskTitle.isNotBlank()) {
                    onAddItem(newTaskTitle)
                    newTaskTitle = ""
                  }
                },
                enabled = !isBusy && newTaskTitle.isNotBlank(),
                modifier = Modifier.testTag("review_add_item_button")
              ) {
                Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(4.dp))
                Text("Add task")
              }
            }
          }

          item(key = "request_revision") {
            Surface(
              modifier = Modifier
                .fillMaxWidth()
                .padding(top = 4.dp),
              shape = MaterialTheme.shapes.small,
              color = MaterialTheme.colorScheme.surfaceContainerHigh,
              border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
            ) {
              Column(
                modifier = Modifier.padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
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
                    text = "Request revision from Nyx AI",
                    style = MaterialTheme.typography.labelLarge
                  )
                }
                OutlinedTextField(
                  value = revisionFeedback,
                  onValueChange = { revisionFeedback = it },
                  placeholder = { Text("e.g. Split milestone 2 into smaller steps and lower priority") },
                  minLines = 2,
                  maxLines = 4,
                  enabled = !isBusy,
                  modifier = Modifier.fillMaxWidth()
                )
                Row(
                  modifier = Modifier.fillMaxWidth(),
                  horizontalArrangement = Arrangement.End
                ) {
                  TextButton(
                    onClick = {
                      val feedback = revisionFeedback.trim()
                      if (feedback.isNotEmpty()) {
                        revisionFeedback = ""
                        onRequestRevision(proposal, feedback)
                      }
                    },
                    enabled = !isBusy && revisionFeedback.isNotBlank()
                  ) {
                    Text("Ask Nyx AI to Revise")
                  }
                }
              }
            }
          }
        }
      }

      HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

      // Sticky footer actions
      if (isPending) {
        Column(
          modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 12.dp),
          verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
          // Three unweighted children in a plain Row meant the primary action was measured last
          // and clipped to "App…" at 200% font scale. A FlowRow lets Approve drop to its own line
          // and keep its full label instead.
          FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
            itemVerticalAlignment = Alignment.CenterVertically
          ) {
            TextButton(
              onClick = { onReject(proposal.id) },
              enabled = !isBusy,
              modifier = Modifier.testTag("review_reject_button")
            ) {
              Text(
                text = "Discard",
                color = MaterialTheme.colorScheme.error
              )
            }
            OutlinedButton(
              onClick = onSaveEdits,
              enabled = !isBusy,
              modifier = Modifier.testTag("review_save_button")
            ) {
              Text("Save Edits")
            }
            Button(
              onClick = { onApprove(proposal.id) },
              enabled = !isBusy && selectedCount > 0,
              modifier = Modifier.testTag("review_approve_button")
            ) {
              Icon(Icons.Rounded.Check, contentDescription = null, modifier = Modifier.size(18.dp))
              Spacer(Modifier.width(6.dp))
              Text("Approve ($selectedCount)")
            }
          }
        }
      } else {
        Row(
          modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 12.dp),
          horizontalArrangement = Arrangement.End
        ) {
          OutlinedButton(onClick = onDismiss) {
            Text("Close")
          }
        }
      }
    }
  }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ProposedTaskEditCard(
  item: ProposedTaskDraft,
  depth: Int,
  parentDeselected: Boolean,
  editable: Boolean,
  notesExpanded: Boolean,
  onToggleNotes: () -> Unit,
  onToggleSelected: () -> Unit,
  onTitleChange: (String) -> Unit,
  onNotesChange: (String) -> Unit,
  onPriorityChange: (TaskPriority) -> Unit,
  onPomodorosChange: (Int) -> Unit,
  onRemove: () -> Unit
) {
  val semantic = LocalNyxColors.current
  val startIndent = (depth.coerceAtMost(2) * 20).dp
  // At 200% font scale the checkbox plus the two icon buttons left the title field about a third
  // of the row, which is the only place the user can actually type. They drop to a second row
  // instead of squeezing it.
  val stackHeaderActions = LocalDensity.current.fontScale > 1.3f

  Row(
    modifier = Modifier
      .fillMaxWidth()
      .padding(start = startIndent),
    verticalAlignment = Alignment.Top
  ) {
    if (depth > 0) {
      Icon(
        imageVector = Icons.Rounded.SubdirectoryArrowRight,
        contentDescription = null,
        tint = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier
          .padding(top = 18.dp, end = 4.dp)
          .size(18.dp)
      )
    }

    Surface(
      modifier = Modifier.weight(1f),
      shape = MaterialTheme.shapes.small,
      color = if (item.isSelected) {
        semantic.cardSurface
      } else {
        MaterialTheme.colorScheme.surfaceContainerLowest.copy(alpha = 0.7f)
      },
      border = BorderStroke(
        width = 1.dp,
        color = if (item.isSelected) semantic.cardBorder else MaterialTheme.colorScheme.outlineVariant
      )
    ) {
      Column(
        modifier = Modifier.padding(10.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
      ) {
        Row(
          modifier = Modifier.fillMaxWidth(),
          verticalAlignment = Alignment.CenterVertically
        ) {
          Checkbox(
            checked = item.isSelected,
            onCheckedChange = { if (editable) onToggleSelected() },
            enabled = editable,
            modifier = Modifier.testTag("review_item_checkbox_${item.tempId}")
          )
          OutlinedTextField(
            value = item.title,
            onValueChange = onTitleChange,
            enabled = editable,
            label = { Text(if (depth > 0) "Subtask" else "Task") },
            maxLines = 2,
            modifier = Modifier.weight(1f)
          )
          if (!stackHeaderActions) {
            ProposedTaskActions(
              notesExpanded = notesExpanded,
              editable = editable,
              onToggleNotes = onToggleNotes,
              onRemove = onRemove
            )
          }
        }

        if (stackHeaderActions) {
          Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.End,
            verticalAlignment = Alignment.CenterVertically
          ) {
            ProposedTaskActions(
              notesExpanded = notesExpanded,
              editable = editable,
              onToggleNotes = onToggleNotes,
              onRemove = onRemove
            )
          }
        }

        if (parentDeselected) {
          Text(
            text = "Parent is unchecked — this will be added as a top-level task.",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.tertiary,
            modifier = Modifier.padding(start = 12.dp)
          )
        }

        AnimatedVisibility(visible = notesExpanded) {
          OutlinedTextField(
            value = item.notes,
            onValueChange = onNotesChange,
            enabled = editable,
            label = { Text("Notes") },
            minLines = 2,
            maxLines = 4,
            modifier = Modifier
              .fillMaxWidth()
              .padding(horizontal = 4.dp)
          )
        }

        FlowRow(
          modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 4.dp),
          horizontalArrangement = Arrangement.spacedBy(6.dp),
          verticalArrangement = Arrangement.spacedBy(6.dp),
          itemVerticalAlignment = Alignment.CenterVertically
        ) {
          val priorityChoices = listOf(
            TaskPriority.HIGH to "High",
            TaskPriority.MEDIUM to "Med",
            TaskPriority.LOW to "Low",
            TaskPriority.NONE to "None"
          )
          priorityChoices.forEach { (priority, label) ->
            FilterChip(
              selected = item.priority == priority,
              onClick = { if (editable) onPriorityChange(priority) },
              enabled = editable,
              label = { Text(label, style = MaterialTheme.typography.labelSmall) }
            )
          }

          Spacer(Modifier.width(4.dp))

          Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
              .clip(RoundedCornerShape(NyxRadius.chip))
              .background(MaterialTheme.colorScheme.surfaceContainerHigh)
              .padding(horizontal = 4.dp, vertical = 2.dp)
          ) {
            Icon(
              imageVector = Icons.Rounded.Timer,
              contentDescription = null,
              tint = MaterialTheme.colorScheme.onSurfaceVariant,
              modifier = Modifier
                .padding(start = 4.dp)
                .size(14.dp)
            )
            IconButton(
              onClick = { onPomodorosChange((item.estimatedPomodoros - 1).coerceAtLeast(0)) },
              enabled = editable && item.estimatedPomodoros > 0
            ) {
              Icon(Icons.Rounded.Remove, contentDescription = "Decrease pomodoros", modifier = Modifier.size(14.dp))
            }
            Text(
              text = "${item.estimatedPomodoros}",
              style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
              modifier = Modifier.padding(horizontal = 4.dp)
            )
            IconButton(
              onClick = { onPomodorosChange(item.estimatedPomodoros + 1) },
              enabled = editable,
            ) {
              Icon(Icons.Rounded.Add, contentDescription = "Increase pomodoros", modifier = Modifier.size(14.dp))
            }
          }
        }
      }
    }
  }
}

@Composable
private fun ProposedTaskActions(
  notesExpanded: Boolean,
  editable: Boolean,
  onToggleNotes: () -> Unit,
  onRemove: () -> Unit
) {
  IconButton(onClick = onToggleNotes) {
    Icon(
      imageVector = if (notesExpanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
      contentDescription = if (notesExpanded) "Hide notes" else "Show notes"
    )
  }
  if (editable) {
    IconButton(onClick = onRemove) {
      Icon(
        imageVector = Icons.Rounded.DeleteOutline,
        contentDescription = "Remove item",
        tint = MaterialTheme.colorScheme.onSurfaceVariant
      )
    }
  }
}

@Composable
internal fun ProposalStatusBadge(
  status: ProposalStatus,
  committedCount: Int = 0,
  modifier: Modifier = Modifier
) {
  val (label, containerColor, contentColor) = when (status) {
    ProposalStatus.PENDING_REVIEW -> Triple(
      "Pending Review",
      MaterialTheme.colorScheme.tertiaryContainer,
      MaterialTheme.colorScheme.onTertiaryContainer
    )
    ProposalStatus.COMMITTED -> Triple(
      if (committedCount > 0) "Committed ($committedCount)" else "Committed",
      MaterialTheme.colorScheme.primaryContainer,
      MaterialTheme.colorScheme.onPrimaryContainer
    )
    ProposalStatus.REJECTED -> Triple(
      "Rejected",
      MaterialTheme.colorScheme.errorContainer,
      MaterialTheme.colorScheme.onErrorContainer
    )
  }
  Box(
    modifier = modifier
      .clip(RoundedCornerShape(NyxRadius.chip))
      .background(containerColor)
      .padding(horizontal = 8.dp, vertical = 3.dp)
  ) {
    Text(
      text = label,
      style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
      color = contentColor
    )
  }
}

internal data class DisplayTreeDraft(
  val item: ProposedTaskDraft,
  val depth: Int
)

internal fun buildDisplayTreeOrder(items: List<ProposedTaskDraft>): List<DisplayTreeDraft> {
  if (items.isEmpty()) return emptyList()
  val validIds = items.map { it.tempId }.toSet()
  val childrenByParent = LinkedHashMap<String?, MutableList<ProposedTaskDraft>>()
  items.forEach { item ->
    val key = item.parentTempId?.takeIf { it in validIds && it != item.tempId }
    childrenByParent.getOrPut(key) { mutableListOf() }.add(item)
  }
  val visited = HashSet<String>(items.size)
  val output = ArrayList<DisplayTreeDraft>(items.size)

  // Iterative walk: proposal trees come straight from the cloud API, and a deep parentTempId
  // chain used to blow the JVM stack while rendering or approving.
  fun walk(root: ProposedTaskDraft, startDepth: Int) {
    val stack = ArrayDeque<Pair<ProposedTaskDraft, Int>>()
    stack.addLast(root to startDepth)
    while (stack.isNotEmpty()) {
      val (node, depth) = stack.removeLast()
      if (!visited.add(node.tempId)) continue
      output.add(DisplayTreeDraft(node, depth))
      // Push children in reverse so they pop in their original order.
      val children = childrenByParent[node.tempId].orEmpty()
      for (index in children.indices.reversed()) {
        stack.addLast(children[index] to depth + 1)
      }
    }
  }

  childrenByParent[null].orEmpty().forEach { root -> walk(root, 0) }
  // Append any unreachable cyclic nodes safely at root depth.
  items.forEach { item ->
    if (item.tempId !in visited) walk(item, 0)
  }
  return output
}
