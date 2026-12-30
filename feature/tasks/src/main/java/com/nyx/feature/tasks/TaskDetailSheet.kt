package com.nyx.feature.tasks

import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AddAlert
import androidx.compose.material.icons.outlined.AttachFile
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.LocationOn
import androidx.compose.material.icons.outlined.PushPin
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.nyx.core.domain.engine.FilterEvaluator
import com.nyx.core.domain.model.AttachmentType
import com.nyx.core.domain.model.ChecklistItem
import com.nyx.core.domain.model.RecurrenceBasis
import com.nyx.core.domain.model.RecurrenceFrequency
import com.nyx.core.domain.model.RecurrenceRule
import com.nyx.core.domain.model.ReminderType
import com.nyx.core.domain.model.Tag
import com.nyx.core.domain.model.TaskComment
import com.nyx.core.domain.model.TaskItem
import com.nyx.core.domain.model.TaskPriority
import com.nyx.core.domain.model.TaskReminder
import com.nyx.core.domain.model.TaskStatus
import java.util.UUID
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json

// TaskItem is @Serializable but is not Parcelable, so a rotated sheet could not restore the draft
// with `remember` alone. Round-tripping the same JSON the repository uses gives it a Saver.
private val taskDraftJson = Json { ignoreUnknownKeys = true; encodeDefaults = true }

private val TaskDraftSaver = Saver<TaskItem, String>(
  save = { taskDraftJson.encodeToString(TaskItem.serializer(), it) },
  restore = { saved ->
    runCatching { taskDraftJson.decodeFromString(TaskItem.serializer(), saved) }.getOrNull()
  },
)

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun TaskDetailBottomSheet(
  task: TaskItem,
  subtasks: List<TaskItem>,
  comments: List<TaskComment>,
  allTags: List<Tag>,
  onDismiss: () -> Unit,
  onSave: (TaskItem) -> Unit,
  onToggleSubtask: (TaskItem) -> Unit,
  onAddSubtask: (String) -> Unit,
  onAddAttachment: (AttachmentType, String, String, String) -> Unit,
  onAddComment: (String) -> Unit,
  onDuplicate: () -> Unit,
  onSaveTemplate: () -> Unit,
  onAiBreakdown: () -> Unit,
  onDelete: () -> Unit
) {
  val context = LocalContext.current
  val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
  val scope = rememberCoroutineScope()
  // Saveable rather than plain `remember`: rotating the phone with the editor open used to throw
  // away every edit in progress. The draft survives as JSON because TaskItem is @Serializable.
  var draft by rememberSaveable(task.id, stateSaver = TaskDraftSaver) { mutableStateOf(task) }
  var newChecklistText by rememberSaveable { mutableStateOf("") }
  var newSubtaskText by rememberSaveable { mutableStateOf("") }
  var newCommentText by rememberSaveable { mutableStateOf("") }
  var showMarkdownPreview by rememberSaveable { mutableStateOf(false) }
  var showDeleteConfirm by rememberSaveable { mutableStateOf(false) }
  var showDiscardConfirm by rememberSaveable { mutableStateOf(false) }
  var showHeaderMenu by remember { mutableStateOf(false) }

  val photoPicker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
    if (uri != null) {
      onAddAttachment(AttachmentType.IMAGE, "Photo_${System.currentTimeMillis() % 10000}.jpg", uri.toString(), "image/*")
    }
  }
  val filePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
    if (uri != null) {
      onAddAttachment(AttachmentType.FILE, uri.lastPathSegment ?: "Document", uri.toString(), "*/*")
    }
  }

  // Swiping down or pressing back DISCARDS the draft. Editing only persists via the explicit
  // "Save Changes" button, so an accidental edit can never be committed — but it also used to
  // disappear without a word, which is a lot to lose to a stray back gesture. Unsaved edits now
  // ask first.
  fun requestDismiss() {
    if (draft != task) showDiscardConfirm = true else onDismiss()
  }

  ModalBottomSheet(
    onDismissRequest = { requestDismiss() },
    sheetState = sheetState
  ) {
    Column(
      modifier = Modifier
        .fillMaxWidth()
        // A modal sheet is its own window, so the app shell's inset handling never reaches it.
        // Without these the IME covered the focused field and the action row, and the last row
        // sat underneath the gesture bar. Nested inset padding is idempotent: whatever the sheet
        // has already consumed resolves to zero here.
        .imePadding()
        .navigationBarsPadding()
        .verticalScroll(rememberScrollState())
        .padding(horizontal = 20.dp, vertical = 8.dp),
      verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
      Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically
      ) {
        // Weighted: the title is the one thing in this row that can wrap, and the four trailing
        // IconButtons took a fixed 192dp that left it nothing at 200% text.
        Text(
          text = if (draft.isNote) "Note Editor" else "Task Details",
          style = MaterialTheme.typography.titleLarge,
          modifier = Modifier.weight(1f)
        )
        // Pin, Duplicate, Share and Delete moved behind one overflow button so the header is a
        // title plus a single 48dp target instead of five.
        Box {
          IconButton(onClick = { showHeaderMenu = true }) {
            Icon(Icons.Rounded.MoreVert, contentDescription = "More task actions")
          }
          DropdownMenu(expanded = showHeaderMenu, onDismissRequest = { showHeaderMenu = false }) {
            DropdownMenuItem(
              text = { Text(if (draft.isPinned) "Unpin" else "Pin") },
              leadingIcon = { Icon(Icons.Outlined.PushPin, contentDescription = null) },
              onClick = {
                showHeaderMenu = false
                draft = draft.copy(isPinned = !draft.isPinned)
              }
            )
            DropdownMenuItem(
              text = { Text("Duplicate") },
              leadingIcon = { Icon(Icons.Outlined.ContentCopy, contentDescription = null) },
              onClick = {
                showHeaderMenu = false
                onDuplicate()
              }
            )
            DropdownMenuItem(
              text = { Text("Share task") },
              leadingIcon = { Icon(Icons.Outlined.Share, contentDescription = null) },
              onClick = {
                showHeaderMenu = false
                val shareIntent = Intent(Intent.ACTION_SEND).apply {
                  type = "text/plain"
                  putExtra(Intent.EXTRA_SUBJECT, draft.title)
                  putExtra(Intent.EXTRA_TEXT, "Nyx Task: ${draft.title}\n${draft.markdownBody}")
                }
                context.startActivity(Intent.createChooser(shareIntent, "Share task / invite"))
              }
            )
            DropdownMenuItem(
              text = { Text("Delete task", color = MaterialTheme.colorScheme.error) },
              leadingIcon = {
                Icon(Icons.Outlined.Delete, contentDescription = null, tint = MaterialTheme.colorScheme.error)
              },
              onClick = {
                showHeaderMenu = false
                showDeleteConfirm = true
              }
            )
          }
        }
      }

      OutlinedTextField(
        value = draft.title,
        onValueChange = { draft = draft.copy(title = it) },
        label = { Text("Title") },
        modifier = Modifier.fillMaxWidth().testTag("detail_title_input")
      )

      // Priority & Note conversion
      FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        TaskPriority.entries.forEach { p ->
          FilterChip(
            selected = draft.priority == p,
            onClick = { draft = draft.copy(priority = p) },
            label = { Text(p.name) }
          )
        }
        AssistChip(
          onClick = { draft = draft.copy(isNote = !draft.isNote) },
          label = { Text(if (draft.isNote) "Convert to Task" else "Convert to Note") },
          leadingIcon = { Icon(Icons.Outlined.Description, null, Modifier.size(16.dp)) }
        )
      }

      // Schedule & Recurrence quick selectors
      Text("Schedule & Recurrence", style = MaterialTheme.typography.titleSmall)
      FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        val now = System.currentTimeMillis()
        AssistChip(
          onClick = { draft = draft.copy(dueMillis = FilterEvaluator.endOfDay(now)) },
          label = { Text("Today") }
        )
        AssistChip(
          onClick = { draft = draft.copy(dueMillis = FilterEvaluator.endOfDay(now) + 86_400_000L) },
          label = { Text("Tomorrow") }
        )
        AssistChip(
          onClick = { draft = draft.copy(dueMillis = FilterEvaluator.endOfDay(now) + 7 * 86_400_000L) },
          label = { Text("+7 Days") }
        )
        AssistChip(
          onClick = {
            draft = draft.copy(
              recurrenceRule = RecurrenceRule(
                frequency = RecurrenceFrequency.WEEKLY,
                daysOfWeek = setOf(1, 2, 3, 4, 5),
                basis = RecurrenceBasis.DUE_DATE,
                rruleRaw = "Every weekday"
              )
            )
          },
          label = { Text("Weekdays") }
        )
        AssistChip(
          onClick = {
            val cur = draft.recurrenceRule ?: RecurrenceRule(RecurrenceFrequency.DAILY, 1)
            val nextBasis = if (cur.basis == RecurrenceBasis.DUE_DATE) RecurrenceBasis.COMPLETION_DATE else RecurrenceBasis.DUE_DATE
            draft = draft.copy(recurrenceRule = cur.copy(basis = nextBasis))
          },
          label = {
            val basisLabel = when (draft.recurrenceRule?.basis) {
              RecurrenceBasis.DUE_DATE -> "Due date"
              RecurrenceBasis.COMPLETION_DATE -> "Completion date"
              null -> "Not repeating"
            }
            Text("Repeats from: $basisLabel")
          }
        )
      }

      // Markdown Description + Formatting Toolbar
      Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
      ) {
        Text("Markdown Notes", style = MaterialTheme.typography.titleSmall)
        TextButton(onClick = { showMarkdownPreview = !showMarkdownPreview }) {
          Text(if (showMarkdownPreview) "Edit Raw" else "Preview")
        }
      }
      FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        listOf("**bold**" to "B", "*italic*" to "I", "\n## Heading\n" to "H2", "==highlight==" to "Hi", "\n- " to "•", "[link](https://)" to "URL").forEach { (snippet, label) ->
          AssistChip(
            onClick = { draft = draft.copy(markdownBody = draft.markdownBody + snippet) },
            label = { Text(label) }
          )
        }
      }
      if (showMarkdownPreview) {
        Text(
          text = draft.markdownBody.ifBlank { "No notes yet." },
          style = MaterialTheme.typography.bodyMedium,
          modifier = Modifier.fillMaxWidth().padding(8.dp)
        )
      } else {
        OutlinedTextField(
          value = draft.markdownBody,
          onValueChange = { draft = draft.copy(markdownBody = it) },
          label = { Text("Supports Markdown headings, bold, italics, bullets, links") },
          minLines = 3,
          modifier = Modifier.fillMaxWidth()
        )
      }

      // Inline Checklist
      HorizontalDivider()
      Text("Inline Checklist (${draft.checklist.count { it.isChecked }}/${draft.checklist.size})", style = MaterialTheme.typography.titleSmall)
      draft.checklist.forEach { item ->
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
          Checkbox(
            checked = item.isChecked,
            onCheckedChange = { checked ->
              draft = draft.copy(checklist = draft.checklist.map { if (it.id == item.id) it.copy(isChecked = checked) else it })
            },
            // The title is a sibling node, so without this the checkbox was announced as an
            // unnamed "checked" control.
            modifier = Modifier.semantics { contentDescription = item.title }
          )
          Text(item.title, modifier = Modifier.weight(1f))
          IconButton(onClick = { draft = draft.copy(checklist = draft.checklist.filterNot { it.id == item.id }) }) {
            Icon(Icons.Rounded.Close, contentDescription = "Remove checklist item", modifier = Modifier.size(18.dp))
          }
        }
      }
      Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedTextField(
          value = newChecklistText,
          onValueChange = { newChecklistText = it },
          label = { Text("Add checklist item") },
          singleLine = true,
          modifier = Modifier.weight(1f)
        )
        IconButton(onClick = {
          if (newChecklistText.isNotBlank()) {
            draft = draft.copy(
              checklist = draft.checklist + ChecklistItem(
                id = UUID.randomUUID().toString(),
                taskId = draft.id,
                title = newChecklistText.trim(),
                sortOrder = draft.checklist.size
              )
            )
            newChecklistText = ""
          }
        }) { Icon(Icons.Rounded.Add, contentDescription = "Add checklist item") }
      }

      // Nested Subtasks + AI Breakdown
      HorizontalDivider()
      Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
      ) {
        Text("Nested Subtasks (${subtasks.size})", style = MaterialTheme.typography.titleSmall)
        AssistChip(
          onClick = onAiBreakdown,
          label = { Text("AI Breakdown") },
          leadingIcon = { Icon(Icons.Outlined.AutoAwesome, null, Modifier.size(16.dp)) }
        )
      }
      subtasks.forEach { sub ->
        Row(verticalAlignment = Alignment.CenterVertically) {
          Checkbox(
            checked = sub.status == TaskStatus.COMPLETED,
            onCheckedChange = { onToggleSubtask(sub) },
            modifier = Modifier.semantics { contentDescription = sub.title }
          )
          Text(sub.title, modifier = Modifier.weight(1f))
        }
      }
      Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedTextField(
          value = newSubtaskText,
          onValueChange = { newSubtaskText = it },
          label = { Text("Add nested subtask") },
          singleLine = true,
          modifier = Modifier.weight(1f)
        )
        IconButton(onClick = {
          if (newSubtaskText.isNotBlank()) {
            onAddSubtask(newSubtaskText)
            newSubtaskText = ""
          }
        }) { Icon(Icons.Rounded.Add, contentDescription = "Add subtask") }
      }

      // Multi-level Tags
      HorizontalDivider()
      Text("Tags", style = MaterialTheme.typography.titleSmall)
      FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        allTags.forEach { tag ->
          val selected = draft.tags.any { it.id == tag.id }
          FilterChip(
            selected = selected,
            onClick = {
              val next = if (selected) draft.tags.filterNot { it.id == tag.id } else draft.tags + tag
              draft = draft.copy(tags = next)
            },
            label = { Text("#${tag.name}") }
          )
        }
      }

      // Reminders (up to 5 per task: exact, relative, constant nagging, full-screen alarm)
      HorizontalDivider()
      Text("Reminders (${draft.reminders.size}/5)", style = MaterialTheme.typography.titleSmall)
      FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        if (draft.reminders.size < 5) {
          AssistChip(
            onClick = {
              draft = draft.copy(
                reminders = draft.reminders + TaskReminder(
                  id = UUID.randomUUID().toString(),
                  taskId = draft.id,
                  type = ReminderType.RELATIVE_OFFSET,
                  offsetMinutes = 15,
                  triggerAtMillis = (draft.dueMillis ?: (System.currentTimeMillis() + 3600_000L)) - 15 * 60_000L
                )
              )
            },
            label = { Text("+15m Prior") },
            leadingIcon = { Icon(Icons.Outlined.AddAlert, null, Modifier.size(16.dp)) }
          )
          AssistChip(
            onClick = {
              draft = draft.copy(
                reminders = draft.reminders + TaskReminder(
                  id = UUID.randomUUID().toString(),
                  taskId = draft.id,
                  type = ReminderType.EXACT,
                  triggerAtMillis = System.currentTimeMillis() + 5 * 60_000L,
                  isConstantNagging = true,
                  naggingIntervalMinutes = 5
                )
              )
            },
            label = { Text("+Nagging (5m)") }
          )
          AssistChip(
            onClick = {
              draft = draft.copy(
                reminders = draft.reminders + TaskReminder(
                  id = UUID.randomUUID().toString(),
                  taskId = draft.id,
                  type = ReminderType.EXACT,
                  triggerAtMillis = System.currentTimeMillis() + 10 * 60_000L,
                  isFullScreenAlarm = true
                )
              )
            },
            label = { Text("+Full-Screen Alarm") }
          )
        }
      }
      draft.reminders.forEach { r ->
        Row(
          modifier = Modifier.fillMaxWidth(),
          horizontalArrangement = Arrangement.SpaceBetween,
          verticalAlignment = Alignment.CenterVertically
        ) {
          Text(
            text = when {
              r.type == ReminderType.LOCATION_GEOFENCE -> "Location (${r.geofenceTransition?.name}): ${r.geofenceLocationName}"
              r.isFullScreenAlarm -> "Full-Screen Critical Alarm"
              r.isConstantNagging -> "Constant Nagging every ${r.naggingIntervalMinutes}m"
              r.offsetMinutes != null -> "${r.offsetMinutes}m before due time"
              else -> "Exact alarm"
            },
            style = MaterialTheme.typography.bodySmall,
            // Weighted: the description is long and wraps at 200% text, which pushed the remove
            // button off the end of the row.
            modifier = Modifier.weight(1f)
          )
          IconButton(onClick = { draft = draft.copy(reminders = draft.reminders.filterNot { it.id == r.id }) }) {
            Icon(Icons.Rounded.Close, contentDescription = "Remove reminder", modifier = Modifier.size(16.dp))
          }
        }
      }

      // Attachments (Zero-permission Photo Picker & Document SAF)
      HorizontalDivider()
      Text("Attachments (${draft.attachments.size})", style = MaterialTheme.typography.titleSmall)
      FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedButton(onClick = {
          photoPicker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
        }) {
          Icon(Icons.Outlined.Image, null, Modifier.size(18.dp))
          Spacer(Modifier.size(6.dp))
          Text("Photo")
        }
        OutlinedButton(onClick = { filePicker.launch(arrayOf("*/*")) }) {
          Icon(Icons.Outlined.AttachFile, null, Modifier.size(18.dp))
          Spacer(Modifier.size(6.dp))
          Text("File / Audio")
        }
      }
      draft.attachments.forEach { att ->
        Text("• [${att.type.name}] ${att.displayName}", style = MaterialTheme.typography.bodySmall)
      }

      // Collaboration Comments & Activity
      HorizontalDivider()
      Text("Comments & Activity (${comments.size})", style = MaterialTheme.typography.titleSmall)
      comments.takeLast(5).forEach { c ->
        Text(
          text = "${c.authorName}: ${c.body}",
          style = MaterialTheme.typography.bodySmall,
          fontWeight = if (c.isSystemActivity) FontWeight.Normal else FontWeight.Medium,
          color = if (c.isSystemActivity) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface
        )
      }
      Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedTextField(
          value = newCommentText,
          onValueChange = { newCommentText = it },
          label = { Text("Add comment") },
          singleLine = true,
          modifier = Modifier.weight(1f)
        )
        IconButton(onClick = {
          if (newCommentText.isNotBlank()) {
            onAddComment(newCommentText)
            newCommentText = ""
          }
        }) { Icon(Icons.Rounded.Add, contentDescription = "Post comment") }
      }

      // Bottom actions. Cancel discards the draft; Save commits it.
      //
      // Stacked full-width rather than three `weight(1f)` columns: each column was about 117dp,
      // which cannot hold "Save Changes" at 200% text, so the labels clipped. The bottom padding is
      // deliberately small — the Column's navigationBarsPadding() already clears the gesture bar.
      Column(
        modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
      ) {
        OutlinedButton(onClick = onSaveTemplate, modifier = Modifier.fillMaxWidth()) {
          Text("Save Template")
        }
        OutlinedButton(
          onClick = { requestDismiss() },
          modifier = Modifier.fillMaxWidth().testTag("detail_cancel_button")
        ) {
          Text("Cancel")
        }
        Button(
          onClick = {
            onSave(draft)
            onDismiss()
          },
          // A blank title used to save a task the list could not name.
          enabled = draft.title.isNotBlank(),
          modifier = Modifier.fillMaxWidth().testTag("detail_save_button")
        ) {
          Text("Save Changes")
        }
      }
    }
  }

  if (showDeleteConfirm) {
    AlertDialog(
      onDismissRequest = { showDeleteConfirm = false },
      title = { Text("Delete this ${if (task.isNote) "note" else "task"}?") },
      text = { Text("\"${task.title}\" will be moved to Trash. You can restore it later.") },
      confirmButton = {
        TextButton(
          onClick = {
            showDeleteConfirm = false
            onDelete()
            onDismiss()
          },
          modifier = Modifier.testTag("detail_delete_confirm_button")
        ) {
          Text("Delete", color = MaterialTheme.colorScheme.error)
        }
      },
      dismissButton = {
        TextButton(onClick = { showDeleteConfirm = false }) { Text("Keep") }
      }
    )
  }

  // The draft is only dirty when it differs from what the repository holds. Closing a pristine
  // sheet never asks; closing one with edits offers a way back.
  if (showDiscardConfirm) {
    AlertDialog(
      onDismissRequest = { showDiscardConfirm = false },
      title = { Text("Discard changes?") },
      text = { Text("Your edits to \"${task.title}\" have not been saved.") },
      confirmButton = {
        TextButton(
          onClick = {
            showDiscardConfirm = false
            onDismiss()
          }
        ) { Text("Discard", color = MaterialTheme.colorScheme.error) }
      },
      dismissButton = {
        TextButton(
          onClick = {
            showDiscardConfirm = false
            // A swipe-down has already animated the sheet to Hidden before it reports a dismiss,
            // so "Keep editing" has to bring it back explicitly or it stays off screen.
            scope.launch { sheetState.show() }
          }
        ) { Text("Keep editing") }
      }
    )
  }
}
