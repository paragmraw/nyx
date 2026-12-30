package com.nyx.feature.tasks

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
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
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
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.Timeline
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FloatingActionButton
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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nyx.core.designsystem.components.NyxEmptyState
import com.nyx.core.designsystem.components.NyxScrollAwareFab
import com.nyx.core.designsystem.components.NyxSurfaceCard
import com.nyx.core.designsystem.theme.NyxRadius
import com.nyx.core.domain.model.BooleanOperator
import com.nyx.core.domain.model.FilterDateScope
import com.nyx.core.domain.model.ListKind
import com.nyx.core.domain.model.ListViewMode
import com.nyx.core.domain.model.SmartListType
import com.nyx.core.domain.model.TaskPriority

@OptIn(ExperimentalFoundationApi::class, ExperimentalLayoutApi::class)
@Composable
fun TasksFeatureRoute(
  modifier: Modifier = Modifier,
  onLaunchFocusForTask: (String) -> Unit = {},
  initialTaskId: String? = null,
  onInitialTaskHandled: () -> Unit = {},
  initialAction: String? = null,
  onInitialActionHandled: () -> Unit = {},
  viewModel: TasksViewModel = hiltViewModel()
) {
  val state by viewModel.uiState.collectAsStateWithLifecycle()
  val editingTask by viewModel.editingTask.collectAsStateWithLifecycle()
  val editingSubtasks by viewModel.editingSubtasks.collectAsStateWithLifecycle()
  val editingComments by viewModel.editingComments.collectAsStateWithLifecycle()

  // Opens a task that arrived from search, then clears the hand-off signal.
  LaunchedEffect(initialTaskId) {
    if (initialTaskId != null) {
      viewModel.openTaskDetail(initialTaskId)
      onInitialTaskHandled()
    }
  }

  // Saveable: rotating or folding the phone with the capture dialog open dropped what you had
  // typed, because these lived in plain `remember`.
  var showQuickAdd by rememberSaveable { mutableStateOf(false) }
  var quickAddSectionId by rememberSaveable { mutableStateOf<String?>(null) }
  var draftInput by rememberSaveable { mutableStateOf("") }
  var showCreateListDialog by rememberSaveable { mutableStateOf(false) }
  var showCreateFilterDialog by rememberSaveable { mutableStateOf(false) }
  var showCreateSectionDialog by rememberSaveable { mutableStateOf(false) }
  var showTemplatesDialog by rememberSaveable { mutableStateOf(false) }
  // Menu expansions stay in `remember`: a restored menu floating over a freshly composed toolbar
  // is worse than no menu, and neither holds user input.
  var showViewModeMenu by remember { mutableStateOf(false) }
  var showListMenu by remember { mutableStateOf(false) }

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

  // Actions handed over from a home-screen widget or a reminder notification. `nyx_action`
  // was written by both but never read, so every widget button just opened the app.
  LaunchedEffect(initialAction) {
    when (initialAction?.uppercase()) {
      "QUICK_ADD" -> {
        quickAddSectionId = null
        showQuickAdd = true
      }
      "VOICE_ADD" -> {
        quickAddSectionId = null
        showQuickAdd = true
        launchVoiceCapture()
      }
    }
    if (initialAction != null) onInitialActionHandled()
  }

  // Two states, one per list: sharing a single one would carry a scroll offset from the summary
  // card into the task list when the destination changes.
  val summaryListState = rememberLazyListState()
  val tasksListState = rememberLazyListState()
  // Whichever list is actually on screen decides when the FAB gets out of the way.
  val fabAnchorState =
    if (state.destination == TaskDestination.Smart(SmartListType.SUMMARY)) summaryListState
    else tasksListState

  Scaffold(
    modifier = modifier.fillMaxSize(),
    containerColor = Color.Transparent,
    // The host shell has already consumed the system bar insets; re-applying them here
    // produced a dead ~40dp band above the smart-list chips.
    contentWindowInsets = WindowInsets(0, 0, 0, 0),
    floatingActionButton = {
      // One FAB. Voice capture moved into the capture dialog as a visible mic button,
      // instead of hiding behind a long-press on a second, near-identical button.
      NyxScrollAwareFab(listState = fabAnchorState) {
      FloatingActionButton(
        onClick = {
          quickAddSectionId = null
          showQuickAdd = true
        },
        // Explicit primary fill: the default primaryContainer is a dark brown against a
        // dark page, so the FAB looked disabled next to the bright yellow primary button.
        containerColor = MaterialTheme.colorScheme.primary,
        contentColor = MaterialTheme.colorScheme.onPrimary,
        modifier = Modifier.testTag("tasks_quick_add_fab")
      ) {
        Icon(Icons.Rounded.Add, contentDescription = "New task")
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
        NyxSurfaceCard(
          modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 6.dp),
          contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
        ) {
          Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
          ) {
            // The label group is weighted: four unweighted IconButtons claim a fixed 192dp, which
            // at 200% text left "12 selected" no room and it pushed the trash button off the card.
            Row(
              modifier = Modifier.weight(1f),
              verticalAlignment = Alignment.CenterVertically
            ) {
              IconButton(onClick = viewModel::clearSelection) {
                Icon(Icons.Rounded.Close, contentDescription = "Cancel multi-select")
              }
              Text(
                text = "${state.selectedTaskIds.size} selected",
                style = MaterialTheme.typography.titleSmall,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
              )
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

      // FlowRow rather than a horizontal scroller: there are ten smart lists plus user lists and
      // saved filters, so a LazyRow always clipped the trailing chip mid-word.
      FlowRow(
        modifier = Modifier
          .fillMaxWidth()
          .padding(horizontal = 16.dp, vertical = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
      ) {
        SmartListType.entries.forEach { smart ->
          FilterChip(
            selected = state.destination == TaskDestination.Smart(smart),
            onClick = { viewModel.selectDestination(TaskDestination.Smart(smart)) },
            label = { Text(smart.displayName) },
            modifier = Modifier.testTag("smart_list_${smart.name.lowercase()}")
          )
        }
        state.lists.forEach { list ->
          FilterChip(
            selected = state.destination == TaskDestination.UserList(list.id),
            onClick = { viewModel.selectDestination(TaskDestination.UserList(list.id)) },
            label = { Text(list.name) },
            leadingIcon = {
              if (list.kind == ListKind.NOTE_LIST) Icon(Icons.Outlined.Description, null, Modifier.size(16.dp))
            }
          )
        }
        state.customFilters.forEach { filter ->
          FilterChip(
            selected = state.destination == TaskDestination.SavedFilter(filter.id),
            onClick = { viewModel.selectDestination(TaskDestination.SavedFilter(filter.id)) },
            label = { Text(filter.name) },
            leadingIcon = { Icon(Icons.Outlined.FilterList, null, Modifier.size(16.dp)) }
          )
        }
      }

      // Compact toolbar: layout picker + overflow. Was five icon buttons plus
      // conditional undo/redo that shifted the row as you worked.
      Row(
        modifier = Modifier
          .fillMaxWidth()
          .padding(start = 16.dp, end = 8.dp, top = 0.dp, bottom = 0.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
      ) {
        Row(
          // `fill = false` so the label row takes only what it needs, but Weight bounds it:
          // the view-mode label grew with the font scale and shoved Undo/Redo and the overflow
          // button (a fixed 48dp) past the right edge of the row.
          modifier = Modifier.weight(1f, fill = false),
          verticalAlignment = Alignment.CenterVertically
        ) {
          Box {
            TextButton(
              onClick = { showViewModeMenu = true },
              contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
              modifier = Modifier.testTag("view_mode_menu_button")
            ) {
              Icon(
                imageVector = when (state.viewMode) {
                  ListViewMode.LIST -> Icons.AutoMirrored.Outlined.ListAlt
                  ListViewMode.KANBAN -> Icons.Outlined.ViewKanban
                  ListViewMode.TIMELINE -> Icons.Rounded.Timeline
                },
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary
              )
              Spacer(Modifier.width(6.dp))
              Text(
                text = when (state.viewMode) {
                  ListViewMode.LIST -> "List"
                  ListViewMode.KANBAN -> "Board"
                  ListViewMode.TIMELINE -> "Timeline"
                },
                style = MaterialTheme.typography.labelLarge,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
              )
            }
            DropdownMenu(
              expanded = showViewModeMenu,
              onDismissRequest = { showViewModeMenu = false }
            ) {
              listOf(
                ListViewMode.LIST to "List",
                ListViewMode.KANBAN to "Board",
                ListViewMode.TIMELINE to "Timeline"
              ).forEach { (mode, label) ->
                DropdownMenuItem(
                  text = { Text(label) },
                  onClick = {
                    viewModel.setViewMode(mode)
                    showViewModeMenu = false
                  }
                )
              }
            }
          }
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
        }
        Box {
          IconButton(
            onClick = { showListMenu = true },
            modifier = Modifier.testTag("lists_overflow_button")
          ) {
            Icon(Icons.Rounded.MoreVert, contentDescription = "List options")
          }
          DropdownMenu(
            expanded = showListMenu,
            onDismissRequest = { showListMenu = false }
          ) {
            DropdownMenuItem(
              text = { Text("New list") },
              leadingIcon = { Icon(Icons.Outlined.CreateNewFolder, contentDescription = null) },
              onClick = {
                showListMenu = false
                showCreateListDialog = true
              }
            )
            DropdownMenuItem(
              text = { Text("New saved filter") },
              leadingIcon = { Icon(Icons.Outlined.FilterList, contentDescription = null) },
              onClick = {
                showListMenu = false
                showCreateFilterDialog = true
              }
            )
            if (state.templates.isNotEmpty()) {
              DropdownMenuItem(
                text = { Text("Templates") },
                onClick = {
                  showListMenu = false
                  showTemplatesDialog = true
                }
              )
            }
          }
        }
      }

      // Main Content Area
      if (state.destination == TaskDestination.Smart(SmartListType.SUMMARY)) {
        LazyColumn(
          state = summaryListState,
          modifier = Modifier
            .fillMaxSize()
            .wrapContentWidth(Alignment.CenterHorizontally)
            .widthIn(max = 720.dp),
          contentPadding = PaddingValues(16.dp),
          verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
          item { TaskSummaryCard(markdownSummary = state.summaryMarkdown) }
        }
      } else {
        when (state.viewMode) {
          ListViewMode.LIST -> {
            if (state.tasks.isEmpty()) {
              // The empty state was a Box centred in a non-scrolling parent, so at 200% text its
              // own height outgrew the screen and "Add your first task…" plus the button were cut
              // off behind the FAB and the bottom bar. As a single lazy item it scrolls like the
              // list it replaces, and the 96dp bottom padding keeps the FAB clear of the button.
              // NOTE: TasksWorkspaceUiState exposes no loading flag — `tasks` is empty both before
              // the first emission and for a genuinely empty list — so this can still flash for a
              // frame on a cold start. Suppressing that needs an `isLoading` on the state class.
              LazyColumn(
                state = tasksListState,
                modifier = Modifier
                  .fillMaxSize()
                  .wrapContentWidth(Alignment.CenterHorizontally)
                  .widthIn(max = 720.dp),
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 96.dp),
                verticalArrangement = Arrangement.Center
              ) {
                item {
                  NyxEmptyState(
                    icon = Icons.Outlined.CheckCircle,
                    title = "Nothing here yet",
                    subtitle = "Add your first task. You can type naturally, like \"Call Sam tomorrow at 9am\".",
                    actionLabel = "Add a task",
                    onAction = { showQuickAdd = true }
                  )
                }
              }
            } else {
              LazyColumn(
                state = tasksListState,
                modifier = Modifier
                  .fillMaxSize()
                  .wrapContentWidth(Alignment.CenterHorizontally)
                  .widthIn(max = 720.dp),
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
          Text("New task")
          IconButton(
            onClick = { launchVoiceCapture() },
            modifier = Modifier.testTag("quick_add_voice_button")
          ) {
            Icon(Icons.Outlined.Mic, contentDescription = "Capture by voice")
          }
        }
      },
      text = {
        Column(
          modifier = Modifier.verticalScroll(rememberScrollState()),
          verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
          OutlinedTextField(
            value = draftInput,
            onValueChange = { draftInput = it },
            placeholder = { Text("Design review tomorrow 2pm #work !high") },
            modifier = Modifier.fillMaxWidth().testTag("quick_add_task_input")
          )
          if (liveParsed.detectedBadges.isNotEmpty()) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
              liveParsed.detectedBadges.forEach { badge ->
                // A readout of what the parser understood, not a control. As an
                // `AssistChip(onClick = {})` each badge was a focusable button that announced
                // itself as actionable and then did nothing when activated.
                Surface(
                  shape = RoundedCornerShape(NyxRadius.chip),
                  color = MaterialTheme.colorScheme.secondaryContainer,
                  contentColor = MaterialTheme.colorScheme.onSecondaryContainer
                ) {
                  Text(
                    text = badge,
                    style = MaterialTheme.typography.labelMedium,
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                  )
                }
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
    var listName by rememberSaveable { mutableStateOf("") }
    var kind by rememberSaveable { mutableStateOf(ListKind.TASK_LIST) }
    AlertDialog(
      onDismissRequest = { showCreateListDialog = false },
      title = { Text("New List") },
      text = {
        // Scrollable body: the AlertDialog text slot gives no scroll of its own, so at 200% text
        // the last field of a multi-row dialog sat under the button row.
        Column(
          modifier = Modifier.verticalScroll(rememberScrollState()),
          verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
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
    var filterName by rememberSaveable { mutableStateOf("") }
    var keyword by rememberSaveable { mutableStateOf("") }
    var selectedPriority by rememberSaveable { mutableStateOf<TaskPriority?>(TaskPriority.HIGH) }
    var dateScope by rememberSaveable { mutableStateOf(FilterDateScope.NEXT_7_DAYS) }
    var op by rememberSaveable { mutableStateOf(BooleanOperator.AND) }
    AlertDialog(
      onDismissRequest = { showCreateFilterDialog = false },
      title = { Text("New Custom Filter") },
      text = {
        // Three chip groups plus two fields is well over a screen at 200% text, and the text slot
        // does not scroll on its own.
        Column(
          modifier = Modifier.verticalScroll(rememberScrollState()),
          verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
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
    var secTitle by rememberSaveable { mutableStateOf("") }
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
        // A list of template cards is easily taller than the dialog viewport at 200% text, and the
        // text slot has no scroll of its own.
        Column(
          modifier = Modifier.verticalScroll(rememberScrollState()),
          verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
          state.templates.forEach { tpl ->
            NyxSurfaceCard(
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
