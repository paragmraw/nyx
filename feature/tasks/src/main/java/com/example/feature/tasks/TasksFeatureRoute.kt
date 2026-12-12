package com.example.feature.tasks

import android.app.Activity
import android.content.Intent
import android.speech.RecognizerIntent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ListAlt
import androidx.compose.material.icons.automirrored.rounded.Redo
import androidx.compose.material.icons.automirrored.rounded.Undo
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.CreateNewFolder
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.FilterList
import androidx.compose.material.icons.outlined.Mic
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material.icons.outlined.ViewKanban
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DoneAll
import androidx.compose.material.icons.rounded.Flag
import androidx.compose.material.icons.rounded.Timeline
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.core.designsystem.components.MeridianEmptyState
import com.example.core.designsystem.components.MeridianSurfaceCard
import com.example.core.domain.model.BooleanOperator
import com.example.core.domain.model.FilterDateScope
import com.example.core.domain.model.ListKind
import com.example.core.domain.model.ListViewMode
import com.example.core.domain.model.SmartListType
import com.example.core.domain.model.TaskPriority

@OptIn(ExperimentalFoundationApi::class, ExperimentalLayoutApi::class)
@Composable
fun TasksFeatureRoute(
  modifier: Modifier = Modifier,
  onLaunchFocusForTask: (String) -> Unit = {},
  viewModel: TasksViewModel = hiltViewModel()
) {
  val state by viewModel.uiState.collectAsStateWithLifecycle()
  val editingTask by viewModel.editingTask.collectAsStateWithLifecycle()
  val editingSubtasks by viewModel.editingSubtasks.collectAsStateWithLifecycle()
  val editingComments by viewModel.editingComments.collectAsStateWithLifecycle()

  var showQuickAdd by remember { mutableStateOf(false) }
  var quickAddSectionId by remember { mutableStateOf<String?>(null) }
  var draftInput by remember { mutableStateOf("") }
  var showCreateListDialog by remember { mutableStateOf(false) }
  var showCreateFilterDialog by remember { mutableStateOf(false) }
  var showCreateSectionDialog by remember { mutableStateOf(false) }
  var showTemplatesDialog by remember { mutableStateOf(false) }

  val voiceLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
    if (result.resultCode == Activity.RESULT_OK) {
      val matches = result.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)
      val spoken = matches?.firstOrNull()
      if (!spoken.isNullOrBlank()) {
        viewModel.captureFromVoiceTranscript(spoken)
      }
    }
  }

  fun launchVoiceCapture() {
    val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
      putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
      putExtra(RecognizerIntent.EXTRA_PROMPT, "Speak tasks with dates, tags (#tag), or priorities (!high)...")
    }
    runCatching { voiceLauncher.launch(intent) }
  }

  Scaffold(
    modifier = modifier.fillMaxSize(),
    containerColor = Color.Transparent,
    floatingActionButton = {
      // Tap for Smart NLP Quick Capture, Long-press for Voice Capture!
      Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
        Surface(
          shape = CircleShape,
          color = MaterialTheme.colorScheme.secondaryContainer,
          tonalElevation = 4.dp,
          modifier = Modifier
            .size(48.dp)
            .clip(CircleShape)
            .combinedClickable(onClick = { launchVoiceCapture() })
            .testTag("tasks_voice_capture_button")
        ) {
          Box(contentAlignment = Alignment.Center) {
            Icon(Icons.Outlined.Mic, contentDescription = "Voice capture task", tint = MaterialTheme.colorScheme.onSecondaryContainer)
          }
        }
        Surface(
          shape = MaterialTheme.shapes.medium,
          color = MaterialTheme.colorScheme.primary,
          contentColor = MaterialTheme.colorScheme.onPrimary,
          tonalElevation = 6.dp,
          modifier = Modifier
            .size(56.dp)
            .clip(MaterialTheme.shapes.medium)
            .combinedClickable(
              onClick = {
                quickAddSectionId = null
                showQuickAdd = true
              },
              onLongClick = { launchVoiceCapture() }
            )
            .testTag("tasks_quick_add_fab")
        ) {
          Box(contentAlignment = Alignment.Center) {
            Icon(Icons.Rounded.Add, contentDescription = "Quick add task (long-press for voice)")
          }
        }
      }
    }
  ) { innerPadding ->
    Column(
      modifier = Modifier
        .fillMaxSize()
        .padding(innerPadding)
    ) {
      // Multi-Select Batch Action Toolbar OR Smart Lists + Lists Strip
      if (state.selectedTaskIds.isNotEmpty()) {
        MeridianSurfaceCard(
          modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 6.dp),
          contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
        ) {
          Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
          ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
              IconButton(onClick = viewModel::clearSelection) {
                Icon(Icons.Rounded.Close, contentDescription = "Cancel multi-select")
              }
              Text("${state.selectedTaskIds.size} selected", style = MaterialTheme.typography.titleSmall)
            }
            Row {
              IconButton(onClick = viewModel::bulkComplete) {
                Icon(Icons.Rounded.DoneAll, contentDescription = "Complete selected")
              }
              IconButton(onClick = viewModel::bulkPostpone) {
                Icon(Icons.Outlined.Schedule, contentDescription = "Postpone selected +1 day")
              }
              IconButton(onClick = { viewModel.bulkSetPriority(TaskPriority.HIGH) }) {
                Icon(Icons.Rounded.Flag, contentDescription = "Set high priority")
              }
              IconButton(onClick = viewModel::bulkDelete) {
                Icon(Icons.Outlined.Delete, contentDescription = "Trash selected")
              }
            }
          }
        }
      }

      // Smart Lists & User Lists Horizontal Switcher
      LazyRow(
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp)
      ) {
        items(SmartListType.entries) { smart ->
          FilterChip(
            selected = state.destination == TaskDestination.Smart(smart),
            onClick = { viewModel.selectDestination(TaskDestination.Smart(smart)) },
            label = { Text(smart.name.replace('_', ' ').lowercase().replaceFirstChar { it.uppercase() }) },
            modifier = Modifier.testTag("smart_list_${smart.name.lowercase()}")
          )
        }
        items(state.lists, key = { it.id }) { list ->
          FilterChip(
            selected = state.destination == TaskDestination.UserList(list.id),
            onClick = { viewModel.selectDestination(TaskDestination.UserList(list.id)) },
            label = { Text(list.name) },
            leadingIcon = {
              if (list.kind == ListKind.NOTE_LIST) Icon(Icons.Outlined.Description, null, Modifier.size(16.dp))
            }
          )
        }
        items(state.customFilters, key = { it.id }) { filter ->
          FilterChip(
            selected = state.destination == TaskDestination.SavedFilter(filter.id),
            onClick = { viewModel.selectDestination(TaskDestination.SavedFilter(filter.id)) },
            label = { Text(filter.name) },
            leadingIcon = { Icon(Icons.Outlined.FilterList, null, Modifier.size(16.dp)) }
          )
        }
      }

      // View Mode Switcher + Undo/Redo + Create List / Filter / Templates Row
      Row(
        modifier = Modifier
          .fillMaxWidth()
          .padding(horizontal = 16.dp, vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
      ) {
        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
          IconButton(
            onClick = { viewModel.setViewMode(ListViewMode.LIST) },
            modifier = Modifier.testTag("view_mode_list")
          ) {
            Icon(
              Icons.AutoMirrored.Outlined.ListAlt,
              contentDescription = "List view",
              tint = if (state.viewMode == ListViewMode.LIST) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
            )
          }
          IconButton(
            onClick = { viewModel.setViewMode(ListViewMode.KANBAN) },
            modifier = Modifier.testTag("view_mode_kanban")
          ) {
            Icon(
              Icons.Outlined.ViewKanban,
              contentDescription = "Kanban board view",
              tint = if (state.viewMode == ListViewMode.KANBAN) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
            )
          }
          IconButton(
            onClick = { viewModel.setViewMode(ListViewMode.TIMELINE) },
            modifier = Modifier.testTag("view_mode_timeline")
          ) {
            Icon(
              Icons.Rounded.Timeline,
              contentDescription = "Timeline Gantt view",
              tint = if (state.viewMode == ListViewMode.TIMELINE) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
            )
          }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
          if (state.canUndo) {
            IconButton(onClick = viewModel::undo) {
              Icon(Icons.AutoMirrored.Rounded.Undo, contentDescription = "Undo")
            }
          }
          if (state.canRedo) {
            IconButton(onClick = viewModel::redo) {
              Icon(Icons.AutoMirrored.Rounded.Redo, contentDescription = "Redo")
            }
          }
          IconButton(onClick = { showCreateListDialog = true }) {
            Icon(Icons.Outlined.CreateNewFolder, contentDescription = "New list or note list")
          }
          IconButton(onClick = { showCreateFilterDialog = true }) {
            Icon(Icons.Outlined.FilterList, contentDescription = "New custom filter")
          }
          if (state.templates.isNotEmpty()) {
            AssistChip(onClick = { showTemplatesDialog = true }, label = { Text("Templates") })
          }
        }
      }

      // Main Content Area
      if (state.destination == TaskDestination.Smart(SmartListType.SUMMARY)) {
        LazyColumn(
          modifier = Modifier.fillMaxSize().widthIn(max = 720.dp),
          contentPadding = PaddingValues(16.dp),
          verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
          item { TaskSummaryCard(markdownSummary = state.summaryMarkdown) }
        }
      } else {
        when (state.viewMode) {
          ListViewMode.LIST -> {
            if (state.tasks.isEmpty()) {
              Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                MeridianEmptyState(
                  icon = Icons.Outlined.CheckCircle,
                  title = "Nothing scheduled here",
                  subtitle = "Tap + to capture using natural language like \"Submit report tomorrow at 9am every weekday #work !high\", or long-press + for voice capture.",
                  actionLabel = "Quick Capture",
                  onAction = { showQuickAdd = true }
                )
              }
            } else {
              LazyColumn(
                modifier = Modifier.fillMaxSize().widthIn(max = 760.dp),
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 6.dp, bottom = 96.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
              ) {
                items(state.tasks, key = { it.id }) { task ->
                  TaskListCard(
                    task = task,
                    isSelected = task.id in state.selectedTaskIds,
                    inMultiSelectMode = state.selectedTaskIds.isNotEmpty(),
                    onToggleComplete = { viewModel.toggleTaskComplete(task) },
                    onPostpone = { viewModel.postponeOneDay(task) },
                    onOpenDetail = { viewModel.openTaskDetail(task.id) },
                    onToggleSelect = { viewModel.toggleSelection(task.id) },
                    onStartFocus = { onLaunchFocusForTask(task.id) }
                  )
                }
              }
            }
          }

          ListViewMode.KANBAN -> {
            TaskKanbanBoardView(
              sections = state.sections,
              tasks = state.tasks,
              onMoveTask = viewModel::moveTaskToSection,
              onOpenDetail = { viewModel.openTaskDetail(it) },
              onQuickAddInSection = { secId ->
                quickAddSectionId = secId
                showQuickAdd = true
              },
              onAddSection = { showCreateSectionDialog = true }
            )
          }

          ListViewMode.TIMELINE -> {
            TaskTimelineGanttView(
              tasks = state.tasks,
              onOpenDetail = { viewModel.openTaskDetail(it) }
            )
          }
        }
      }
    }
  }

  // Smart NLP Quick Capture Dialog
  if (showQuickAdd) {
    val liveParsed = remember(draftInput, state.nlpEnabled) { viewModel.previewNlp(draftInput) }
    AlertDialog(
      onDismissRequest = { showQuickAdd = false },
      title = {
        Row(
          modifier = Modifier.fillMaxWidth(),
          horizontalArrangement = Arrangement.SpaceBetween,
          verticalAlignment = Alignment.CenterVertically
        ) {
          Text("Smart Capture")
          Row(verticalAlignment = Alignment.CenterVertically) {
            Text("NLP", style = MaterialTheme.typography.labelMedium)
            Spacer(Modifier.width(4.dp))
            Switch(checked = state.nlpEnabled, onCheckedChange = viewModel::setNlpEnabled)
          }
        }
      },
      text = {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
          OutlinedTextField(
            value = draftInput,
            onValueChange = { draftInput = it },
            label = { Text("e.g. Design review tomorrow 2pm-4pm #work !high") },
            modifier = Modifier.fillMaxWidth().testTag("quick_add_task_input")
          )
          if (liveParsed.detectedBadges.isNotEmpty()) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
              liveParsed.detectedBadges.forEach { badge ->
                AssistChip(onClick = {}, label = { Text(badge) })
              }
            }
          }
        }
      },
      confirmButton = {
        TextButton(
          onClick = {
            viewModel.quickCapture(draftInput, sectionId = quickAddSectionId)
            draftInput = ""
            showQuickAdd = false
          },
          modifier = Modifier.testTag("quick_add_confirm_button")
        ) { Text("Save") }
      },
      dismissButton = {
        TextButton(onClick = { showQuickAdd = false }) { Text("Cancel") }
      }
    )
  }

  // Create New List / Note List Dialog
  if (showCreateListDialog) {
    var listName by remember { mutableStateOf("") }
    var kind by remember { mutableStateOf(ListKind.TASK_LIST) }
    AlertDialog(
      onDismissRequest = { showCreateListDialog = false },
      title = { Text("New List") },
      text = {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
          OutlinedTextField(value = listName, onValueChange = { listName = it }, label = { Text("List name") }, singleLine = true)
          Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(selected = kind == ListKind.TASK_LIST, onClick = { kind = ListKind.TASK_LIST }, label = { Text("Task List") })
            FilterChip(selected = kind == ListKind.NOTE_LIST, onClick = { kind = ListKind.NOTE_LIST }, label = { Text("Note List") })
          }
        }
      },
      confirmButton = {
        TextButton(onClick = {
          viewModel.createList(listName, kind)
          showCreateListDialog = false
        }) { Text("Create") }
      },
      dismissButton = { TextButton(onClick = { showCreateListDialog = false }) { Text("Cancel") } }
    )
  }

  // Create Custom Smart Filter Dialog
  if (showCreateFilterDialog) {
    var filterName by remember { mutableStateOf("") }
    var keyword by remember { mutableStateOf("") }
    var selectedPriority by remember { mutableStateOf<TaskPriority?>(TaskPriority.HIGH) }
    var dateScope by remember { mutableStateOf(FilterDateScope.NEXT_7_DAYS) }
    var op by remember { mutableStateOf(BooleanOperator.AND) }
    AlertDialog(
      onDismissRequest = { showCreateFilterDialog = false },
      title = { Text("New Custom Filter") },
      text = {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
          OutlinedTextField(value = filterName, onValueChange = { filterName = it }, label = { Text("Filter name") }, singleLine = true)
          OutlinedTextField(value = keyword, onValueChange = { keyword = it }, label = { Text("Keyword (optional)") }, singleLine = true)
          FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            FilterChip(selected = op == BooleanOperator.AND, onClick = { op = BooleanOperator.AND }, label = { Text("Match ALL (AND)") })
            FilterChip(selected = op == BooleanOperator.OR, onClick = { op = BooleanOperator.OR }, label = { Text("Match ANY (OR)") })
          }
          FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            listOf(FilterDateScope.ANY, FilterDateScope.TODAY, FilterDateScope.NEXT_7_DAYS, FilterDateScope.OVERDUE).forEach { scope ->
              FilterChip(selected = dateScope == scope, onClick = { dateScope = scope }, label = { Text(scope.name) })
            }
          }
          FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            TaskPriority.entries.forEach { p ->
              FilterChip(selected = selectedPriority == p, onClick = { selectedPriority = if (selectedPriority == p) null else p }, label = { Text(p.name) })
            }
          }
        }
      },
      confirmButton = {
        TextButton(onClick = {
          viewModel.createCustomFilter(
            name = filterName,
            operator = op,
            priorities = selectedPriority?.let { setOf(it) } ?: emptySet(),
            dateScope = dateScope,
            keyword = keyword
          )
          showCreateFilterDialog = false
        }) { Text("Save Filter") }
      },
      dismissButton = { TextButton(onClick = { showCreateFilterDialog = false }) { Text("Cancel") } }
    )
  }

  // Create Kanban Section Dialog
  if (showCreateSectionDialog) {
    var secTitle by remember { mutableStateOf("") }
    val activeListId = (state.destination as? TaskDestination.UserList)?.listId ?: state.lists.firstOrNull()?.id
    AlertDialog(
      onDismissRequest = { showCreateSectionDialog = false },
      title = { Text("New Kanban Section") },
      text = {
        OutlinedTextField(value = secTitle, onValueChange = { secTitle = it }, label = { Text("Section title (e.g. In Progress)") }, singleLine = true)
      },
      confirmButton = {
        TextButton(onClick = {
          if (activeListId != null) viewModel.createSection(activeListId, secTitle)
          showCreateSectionDialog = false
        }) { Text("Add") }
      },
      dismissButton = { TextButton(onClick = { showCreateSectionDialog = false }) { Text("Cancel") } }
    )
  }

  // Apply Template Dialog
  if (showTemplatesDialog) {
    AlertDialog(
      onDismissRequest = { showTemplatesDialog = false },
      title = { Text("Task Templates") },
      text = {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
          state.templates.forEach { tpl ->
            MeridianSurfaceCard(
              modifier = Modifier.fillMaxWidth(),
              onClick = {
                viewModel.applyTemplate(tpl)
                showTemplatesDialog = false
              }
            ) {
              Text(tpl.name, style = MaterialTheme.typography.titleSmall)
              if (tpl.description.isNotBlank()) {
                Text(tpl.description, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
              }
            }
          }
        }
      },
      confirmButton = { TextButton(onClick = { showTemplatesDialog = false }) { Text("Close") } }
    )
  }

  // Rich Task / Note Detail Sheet
  editingTask?.let { activeTask ->
    TaskDetailBottomSheet(
      task = activeTask,
      subtasks = editingSubtasks,
      comments = editingComments,
      allTags = state.tags,
      onDismiss = { viewModel.openTaskDetail(null) },
      onSave = viewModel::saveTask,
      onToggleSubtask = viewModel::toggleTaskComplete,
      onAddSubtask = { viewModel.addSubtask(activeTask.id, it) },
      onAddAttachment = { type, name, uri, mime -> viewModel.addAttachment(activeTask.id, type, name, uri, mime) },
      onAddComment = { viewModel.addComment(activeTask.id, it) },
      onDuplicate = { viewModel.duplicateTask(activeTask) },
      onSaveTemplate = { viewModel.saveAsTemplate(activeTask, activeTask.title) },
      onAiBreakdown = { viewModel.generateAiBreakdownForTask(activeTask) },
      onDelete = { viewModel.trashOrDeleteTask(activeTask) }
    )
  }
}
