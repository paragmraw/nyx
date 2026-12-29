package com.nyx.feature.tasks

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.nyx.core.database.dao.TaskDao
import com.nyx.core.database.entity.TaskAttachmentEntity
import com.nyx.core.database.entity.TaskCommentEntity
import com.nyx.core.database.mapper.toDomain
import com.nyx.core.domain.engine.DayMath
import com.nyx.core.domain.engine.FilterEvaluator
import com.nyx.core.domain.engine.NaturalLanguageTaskParser
import com.nyx.core.domain.engine.ParsedTaskInput
import com.nyx.core.domain.model.AttachmentType
import com.nyx.core.domain.model.BooleanOperator
import com.nyx.core.domain.model.ChecklistItem
import com.nyx.core.domain.model.CustomFilter
import com.nyx.core.domain.model.FilterDateScope
import com.nyx.core.domain.model.FilterRuleSet
import com.nyx.core.domain.model.Folder
import com.nyx.core.domain.model.ListKind
import com.nyx.core.domain.model.ListViewMode
import com.nyx.core.domain.model.SmartListType
import com.nyx.core.domain.model.Tag
import com.nyx.core.domain.model.TaskComment
import com.nyx.core.domain.model.TaskItem
import com.nyx.core.domain.model.TaskList
import com.nyx.core.domain.model.TaskPriority
import com.nyx.core.domain.model.TaskReminder
import com.nyx.core.domain.model.TaskSection
import com.nyx.core.domain.model.TaskStatus
import com.nyx.core.domain.model.TaskTemplate
import com.nyx.core.domain.repository.AiProductivityAssistant
import com.nyx.core.domain.repository.FilterAndMatrixRepository
import com.nyx.core.domain.repository.TaskRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID
import javax.inject.Inject

sealed interface TaskDestination {
  data class Smart(val type: SmartListType) : TaskDestination
  data class UserList(val listId: String) : TaskDestination
  data class SavedFilter(val filterId: String) : TaskDestination
  data class TagView(val tagId: String) : TaskDestination
}

data class TasksWorkspaceUiState(
  val destination: TaskDestination = TaskDestination.Smart(SmartListType.TODAY),
  val viewMode: ListViewMode = ListViewMode.LIST,
  val folders: List<Folder> = emptyList(),
  val lists: List<TaskList> = emptyList(),
  val sections: List<TaskSection> = emptyList(),
  val tags: List<Tag> = emptyList(),
  val customFilters: List<CustomFilter> = emptyList(),
  val templates: List<TaskTemplate> = emptyList(),
  val tasks: List<TaskItem> = emptyList(),
  val selectedTaskIds: Set<String> = emptySet(),
  val canUndo: Boolean = false,
  val canRedo: Boolean = false,
  val nlpEnabled: Boolean = true,
  val summaryMarkdown: String = "",
  val editingTaskId: String? = null
)

@HiltViewModel
class TasksViewModel @Inject constructor(
  private val taskRepository: TaskRepository,
  private val taskDao: TaskDao,
  private val filterRepository: FilterAndMatrixRepository,
  private val nlpParser: NaturalLanguageTaskParser,
  private val filterEvaluator: FilterEvaluator,
  private val aiAssistant: AiProductivityAssistant
) : ViewModel() {

  private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

  private val _destination = MutableStateFlow<TaskDestination>(TaskDestination.Smart(SmartListType.TODAY))
  private val _viewMode = MutableStateFlow(ListViewMode.LIST)
  private val _selectedIds = MutableStateFlow<Set<String>>(emptySet())
  private val _nlpEnabled = MutableStateFlow(true)
  private val _editingTaskId = MutableStateFlow<String?>(null)

  private val undoStack = ArrayDeque<List<TaskItem>>()
  private val redoStack = ArrayDeque<List<TaskItem>>()
  private val _historyTicks = MutableStateFlow(0)

  @OptIn(ExperimentalCoroutinesApi::class)
  private val activeSectionsFlow = _destination.flatMapLatest { dest ->
    if (dest is TaskDestination.UserList) taskRepository.observeSections(dest.listId)
    else flowOf(emptyList())
  }

  @OptIn(ExperimentalCoroutinesApi::class)
  private val destinationTasksFlow = combine(
    _destination,
    filterRepository.observeCustomFilters()
  ) { dest, filters -> dest to filters }.flatMapLatest { (dest, filters) ->
    val now = System.currentTimeMillis()
    when (dest) {
      is TaskDestination.Smart -> taskRepository.observeSmartList(dest.type, now)
      is TaskDestination.UserList -> taskRepository.observeTasksByList(dest.listId)
      is TaskDestination.SavedFilter -> {
        val rule = filters.firstOrNull { it.id == dest.filterId }?.ruleSet ?: FilterRuleSet()
        taskRepository.observeSmartList(SmartListType.ALL, now).map { all ->
          filterEvaluator.evaluate(all, rule, now)
        }
      }
      is TaskDestination.TagView -> taskRepository.observeSmartList(SmartListType.ALL, now).map { all ->
        all.filter { t -> t.tags.any { it.id == dest.tagId } }
      }
    }
  }

  private val metaFlow = combine(
    taskRepository.observeFolders(),
    taskRepository.observeLists(),
    taskRepository.observeTags(),
    filterRepository.observeCustomFilters(),
    taskRepository.observeTemplates()
  ) { folders, lists, tags, filters, templates ->
    MetaBundle(folders, lists, tags, filters, templates)
  }

  private val uiControlFlow = combine(
    _destination,
    _viewMode,
    _selectedIds,
    _nlpEnabled,
    _editingTaskId
  ) { dest, viewMode, selected, nlp, editingId ->
    ControlBundle(dest, viewMode, selected, nlp, editingId)
  }

  val uiState: StateFlow<TasksWorkspaceUiState> = combine(
    metaFlow,
    uiControlFlow,
    activeSectionsFlow,
    destinationTasksFlow,
    _historyTicks
  ) { meta, ctrl, sections, tasks, _ ->
    val summary = if (ctrl.dest == TaskDestination.Smart(SmartListType.SUMMARY)) {
      buildMarkdownSummary(tasks)
    } else ""

    TasksWorkspaceUiState(
      destination = ctrl.dest,
      viewMode = ctrl.viewMode,
      folders = meta.folders,
      lists = meta.lists,
      sections = sections,
      tags = meta.tags,
      customFilters = meta.filters,
      templates = meta.templates,
      tasks = tasks,
      selectedTaskIds = ctrl.selected,
      canUndo = undoStack.isNotEmpty(),
      canRedo = redoStack.isNotEmpty(),
      nlpEnabled = ctrl.nlp,
      summaryMarkdown = summary,
      editingTaskId = ctrl.editingId
    )
  }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), TasksWorkspaceUiState())

  @OptIn(ExperimentalCoroutinesApi::class)
  val editingTask: StateFlow<TaskItem?> = _editingTaskId
    .flatMapLatest { id -> if (id == null) flowOf(null) else taskRepository.observeTaskById(id) }
    .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

  @OptIn(ExperimentalCoroutinesApi::class)
  val editingSubtasks: StateFlow<List<TaskItem>> = _editingTaskId
    .flatMapLatest { id -> if (id == null) flowOf(emptyList()) else taskRepository.observeSubtasks(id) }
    .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

  @OptIn(ExperimentalCoroutinesApi::class)
  val editingComments: StateFlow<List<TaskComment>> = _editingTaskId
    .flatMapLatest { id ->
      if (id == null) flowOf(emptyList())
      else taskDao.observeCommentsForTask(id).map { list ->
        list.map {
          TaskComment(
            id = it.id, taskId = it.taskId, authorId = it.authorId,
            authorName = it.authorName, body = it.body,
            isSystemActivity = it.isSystemActivity, createdAtMillis = it.createdAtMillis
          )
        }
      }
    }
    .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

  fun selectDestination(dest: TaskDestination) {
    _destination.value = dest
    _selectedIds.value = emptySet()
    if (dest is TaskDestination.UserList) {
      val listMode = uiState.value.lists.firstOrNull { it.id == dest.listId }?.viewMode
      if (listMode != null) _viewMode.value = listMode
    }
  }

  fun setViewMode(mode: ListViewMode) {
    _viewMode.value = mode
    val dest = _destination.value
    if (dest is TaskDestination.UserList) {
      val list = uiState.value.lists.firstOrNull { it.id == dest.listId } ?: return
      viewModelScope.launch { taskRepository.upsertList(list.copy(viewMode = mode)) }
    }
  }

  fun setNlpEnabled(enabled: Boolean) { _nlpEnabled.value = enabled }
  fun openTaskDetail(taskId: String?) { _editingTaskId.value = taskId }

  fun previewNlp(raw: String): ParsedTaskInput =
    nlpParser.parse(raw, enabled = _nlpEnabled.value)

  fun quickCapture(rawInput: String, forceNote: Boolean = false, sectionId: String? = null) {
    val parsed = nlpParser.parse(rawInput, enabled = _nlpEnabled.value)
    if (parsed.cleanTitle.isBlank()) return
    viewModelScope.launch {
      val currentLists = uiState.value.lists
      val currentTags = uiState.value.tags
      val matchedList = parsed.listName?.let { target ->
        currentLists.firstOrNull { it.name.equals(target, ignoreCase = true) }
      } ?: when (val d = _destination.value) {
        is TaskDestination.UserList -> currentLists.firstOrNull { it.id == d.listId }
        else -> null
      }

      val resolvedTags = parsed.tagNames.map { tagName ->
        currentTags.firstOrNull { it.name.equals(tagName, ignoreCase = true) }
          ?: Tag(id = UUID.randomUUID().toString(), name = tagName).also {
            taskRepository.upsertTag(it)
          }
      }

      val isNote = forceNote || matchedList?.kind == ListKind.NOTE_LIST
      val defaultDue = if (parsed.dueMillis == null && _destination.value == TaskDestination.Smart(SmartListType.TODAY)) {
        FilterEvaluator.endOfDay(System.currentTimeMillis())
      } else parsed.dueMillis

      val task = TaskItem(
        id = UUID.randomUUID().toString(),
        listId = matchedList?.id,
        sectionId = sectionId,
        title = parsed.cleanTitle,
        isNote = isNote,
        priority = parsed.priority,
        startMillis = parsed.startMillis,
        dueMillis = defaultDue,
        durationMinutes = parsed.durationMinutes,
        isAllDay = parsed.isAllDay,
        recurrenceRule = parsed.recurrenceRule,
        tags = resolvedTags
      )
      taskRepository.upsertTask(task)
      logActivity(task.id, "Created via ${if (_nlpEnabled.value) "Smart Capture" else "Quick Add"}")
    }
  }

  fun captureFromVoiceTranscript(transcript: String) {
    viewModelScope.launch {
      val extracted = aiAssistant.extractTasksFromTranscript(transcript).getOrDefault(emptyList())
      extracted.forEach { taskRepository.upsertTask(it) }
    }
  }

  fun saveTask(task: TaskItem) {
    viewModelScope.launch {
      // Snapshot the *stored* task, not the edited one handed in: undo must restore the previous
      // values, and snapshotted edits made every Undo a no-op.
      val previous = taskRepository.observeTaskById(task.id).firstOrNull() ?: task
      pushUndoSnapshot(listOf(previous))
      taskRepository.upsertTask(task)
    }
  }

  fun toggleTaskComplete(task: TaskItem) {
    viewModelScope.launch {
      pushUndoSnapshot(listOf(task))
      val nextStatus = if (task.status == TaskStatus.COMPLETED) TaskStatus.ACTIVE else TaskStatus.COMPLETED
      taskRepository.updateTaskStatus(task.id, nextStatus)
    }
  }

  fun markWontDo(task: TaskItem) {
    viewModelScope.launch {
      pushUndoSnapshot(listOf(task))
      taskRepository.updateTaskStatus(task.id, TaskStatus.WONT_DO)
    }
  }

  fun postponeOneDay(task: TaskItem) {
    viewModelScope.launch {
      pushUndoSnapshot(listOf(task))
      val base = task.dueMillis ?: FilterEvaluator.endOfDay(System.currentTimeMillis())
      // Calendar-day arithmetic, not `+ 24h`: across a DST change a fixed 24 hours moved the
      // reminder's wall-clock time by an hour.
      val next = DayMath.plusDays(base, 1)
      taskRepository.upsertTask(
        task.copy(
          dueMillis = next,
          startMillis = task.startMillis?.let { DayMath.plusDays(it, 1) }
        )
      )
    }
  }

  fun togglePin(task: TaskItem) {
    viewModelScope.launch {
      pushUndoSnapshot(listOf(task))
      taskRepository.upsertTask(task.copy(isPinned = !task.isPinned))
    }
  }

  fun convertNoteTaskToggle(task: TaskItem) {
    viewModelScope.launch {
      pushUndoSnapshot(listOf(task))
      taskRepository.upsertTask(task.copy(isNote = !task.isNote))
    }
  }

  fun duplicateTask(task: TaskItem) {
    viewModelScope.launch {
      val copy = task.copy(
        id = UUID.randomUUID().toString(),
        title = "${task.title} (Copy)",
        status = TaskStatus.ACTIVE,
        completedAtMillis = null,
        checklist = task.checklist.map { it.copy(id = UUID.randomUUID().toString()) },
        reminders = task.reminders.map { it.copy(id = UUID.randomUUID().toString()) },
        createdAtMillis = System.currentTimeMillis()
      )
      taskRepository.upsertTask(copy)
    }
  }

  fun trashOrDeleteTask(task: TaskItem) {
    viewModelScope.launch {
      pushUndoSnapshot(listOf(task))
      if (task.status == TaskStatus.TRASHED) {
        taskRepository.deleteTaskPermanently(task.id)
      } else {
        taskRepository.updateTaskStatus(task.id, TaskStatus.TRASHED)
      }
    }
  }

  fun moveTaskToSection(task: TaskItem, sectionId: String?) {
    viewModelScope.launch {
      pushUndoSnapshot(listOf(task))
      taskRepository.upsertTask(task.copy(sectionId = sectionId))
    }
  }

  fun addSubtask(parentTaskId: String, title: String, priority: TaskPriority = TaskPriority.NONE) {
    val clean = title.trim()
    if (clean.isEmpty()) return
    viewModelScope.launch {
      taskRepository.upsertTask(
        TaskItem(
          id = UUID.randomUUID().toString(),
          parentTaskId = parentTaskId,
          title = clean,
          priority = priority
        )
      )
    }
  }

  fun addAttachment(taskId: String, type: AttachmentType, displayName: String, uri: String, mimeType: String) {
    viewModelScope.launch {
      taskDao.upsertAttachment(
        TaskAttachmentEntity(
          id = UUID.randomUUID().toString(),
          taskId = taskId,
          type = type,
          displayName = displayName,
          localUri = uri,
          mimeType = mimeType
        )
      )
      logActivity(taskId, "Attached $displayName")
    }
  }

  fun addComment(taskId: String, body: String) {
    val clean = body.trim()
    if (clean.isEmpty()) return
    viewModelScope.launch {
      taskDao.upsertComment(
        TaskCommentEntity(
          id = UUID.randomUUID().toString(),
          taskId = taskId,
          authorId = "local_user",
          authorName = "You",
          body = clean,
          isSystemActivity = false
        )
      )
    }
  }

  fun saveAsTemplate(task: TaskItem, templateName: String) {
    viewModelScope.launch {
      val payload = json.encodeToString(task)
      taskRepository.saveTemplate(
        TaskTemplate(
          id = UUID.randomUUID().toString(),
          name = templateName.ifBlank { task.title },
          description = task.markdownBody.take(80),
          isNoteTemplate = task.isNote,
          payloadJson = payload
        )
      )
    }
  }

  fun applyTemplate(template: TaskTemplate) {
    viewModelScope.launch {
      val decoded = runCatching { json.decodeFromString<TaskItem>(template.payloadJson) }.getOrNull() ?: return@launch
      val instance = decoded.copy(
        id = UUID.randomUUID().toString(),
        status = TaskStatus.ACTIVE,
        completedAtMillis = null,
        checklist = decoded.checklist.map { it.copy(id = UUID.randomUUID().toString(), isChecked = false) },
        reminders = emptyList(),
        createdAtMillis = System.currentTimeMillis()
      )
      taskRepository.upsertTask(instance)
    }
  }

  // Multi-select batch actions
  fun toggleSelection(taskId: String) {
    val current = _selectedIds.value.toMutableSet()
    if (!current.add(taskId)) current.remove(taskId)
    _selectedIds.value = current
  }

  fun clearSelection() { _selectedIds.value = emptySet() }

  fun bulkComplete() {
    val ids = _selectedIds.value.toList()
    if (ids.isEmpty()) return
    viewModelScope.launch {
      val affected = uiState.value.tasks.filter { it.id in ids }
      pushUndoSnapshot(affected)
      ids.forEach { taskRepository.updateTaskStatus(it, TaskStatus.COMPLETED) }
      _selectedIds.value = emptySet()
    }
  }

  fun bulkPostpone() {
    val ids = _selectedIds.value
    if (ids.isEmpty()) return
    viewModelScope.launch {
      val affected = uiState.value.tasks.filter { it.id in ids }
      pushUndoSnapshot(affected)
      affected.forEach { task ->
        val nextDue = DayMath.plusDays(task.dueMillis ?: FilterEvaluator.endOfDay(System.currentTimeMillis()), 1)
        taskRepository.upsertTask(task.copy(dueMillis = nextDue))
      }
      _selectedIds.value = emptySet()
    }
  }

  fun bulkSetPriority(priority: TaskPriority) {
    val ids = _selectedIds.value.toList()
    if (ids.isEmpty()) return
    viewModelScope.launch {
      val affected = uiState.value.tasks.filter { it.id in ids }
      pushUndoSnapshot(affected)
      taskDao.updateTasksPriority(ids, priority, System.currentTimeMillis())
      _selectedIds.value = emptySet()
    }
  }

  fun bulkDelete() {
    val ids = _selectedIds.value.toList()
    if (ids.isEmpty()) return
    viewModelScope.launch {
      val affected = uiState.value.tasks.filter { it.id in ids }
      pushUndoSnapshot(affected)
      ids.forEach { taskRepository.updateTaskStatus(it, TaskStatus.TRASHED) }
      _selectedIds.value = emptySet()
    }
  }

  // Undo / Redo
  fun undo() {
    val snapshot = undoStack.removeLastOrNull() ?: return
    viewModelScope.launch {
      val currentBeforeUndo = snapshot.mapNotNull { taskRepository.observeTaskById(it.id).firstOrNull() }
      redoStack.addLast(currentBeforeUndo)
      snapshot.forEach { taskRepository.upsertTask(it) }
      _historyTicks.value++
    }
  }

  fun redo() {
    val snapshot = redoStack.removeLastOrNull() ?: return
    viewModelScope.launch {
      val currentBeforeRedo = snapshot.mapNotNull { taskRepository.observeTaskById(it.id).firstOrNull() }
      undoStack.addLast(currentBeforeRedo)
      snapshot.forEach { taskRepository.upsertTask(it) }
      _historyTicks.value++
    }
  }

  // Organization creators
  fun createFolder(name: String) {
    if (name.isBlank()) return
    viewModelScope.launch {
      taskRepository.upsertFolder(Folder(id = UUID.randomUUID().toString(), name = name.trim()))
    }
  }

  fun createList(name: String, kind: ListKind, folderId: String? = null) {
    if (name.isBlank()) return
    viewModelScope.launch {
      val newList = TaskList(
        id = UUID.randomUUID().toString(),
        folderId = folderId,
        name = name.trim(),
        kind = kind,
        shareInviteCode = "NX-${UUID.randomUUID().toString().take(6).uppercase()}"
      )
      taskRepository.upsertList(newList)
      selectDestination(TaskDestination.UserList(newList.id))
    }
  }

  fun createSection(listId: String, title: String) {
    if (title.isBlank()) return
    viewModelScope.launch {
      val order = uiState.value.sections.size
      taskRepository.upsertSection(
        TaskSection(id = UUID.randomUUID().toString(), listId = listId, title = title.trim(), sortOrder = order)
      )
    }
  }

  fun createTag(name: String, parentTagId: String? = null) {
    if (name.isBlank()) return
    viewModelScope.launch {
      taskRepository.upsertTag(
        Tag(id = UUID.randomUUID().toString(), name = name.trim(), parentTagId = parentTagId)
      )
    }
  }

  fun createCustomFilter(
    name: String,
    operator: BooleanOperator,
    priorities: Set<TaskPriority>,
    dateScope: FilterDateScope,
    keyword: String
  ) {
    if (name.isBlank()) return
    viewModelScope.launch {
      val filter = CustomFilter(
        id = UUID.randomUUID().toString(),
        name = name.trim(),
        ruleSet = FilterRuleSet(
          operator = operator,
          priorities = priorities,
          dateScope = dateScope,
          keyword = keyword.trim().ifBlank { null }
        )
      )
      filterRepository.upsertCustomFilter(filter)
      selectDestination(TaskDestination.SavedFilter(filter.id))
    }
  }

  fun generateAiBreakdownForTask(task: TaskItem) {
    viewModelScope.launch {
      val steps = aiAssistant.breakDownProject(task.title).getOrDefault(emptyList())
      steps.forEach { stepTitle ->
        addSubtask(task.id, stepTitle)
      }
      logActivity(task.id, "Generated ${steps.size} subtasks via Productivity Assistant")
    }
  }

  private fun pushUndoSnapshot(items: List<TaskItem>) {
    if (items.isEmpty()) return
    undoStack.addLast(items)
    if (undoStack.size > 20) undoStack.removeFirst()
    redoStack.clear()
    _historyTicks.value++
  }

  private suspend fun logActivity(taskId: String, message: String) {
    taskDao.upsertComment(
      TaskCommentEntity(
        id = UUID.randomUUID().toString(),
        taskId = taskId,
        authorId = "system",
        authorName = "Activity",
        body = message,
        isSystemActivity = true
      )
    )
  }

  private fun buildMarkdownSummary(completedTasks: List<TaskItem>): String {
    val fmt = SimpleDateFormat("MMM d, yyyy", Locale.getDefault())
    val todayStr = fmt.format(Date())
    return buildString {
      appendLine("# Nyx Completion Summary — $todayStr")
      appendLine()
      appendLine("**Total Completed:** ${completedTasks.size}")
      appendLine()
      if (completedTasks.isEmpty()) {
        appendLine("_No completed tasks recorded yet._")
      } else {
        completedTasks.forEach { task ->
          val priorityTag = if (task.priority != TaskPriority.NONE) " `[${task.priority.name}]`" else ""
          val completedDate = task.completedAtMillis?.let { " (${fmt.format(Date(it))})" } ?: ""
          appendLine("- [x] ${task.title}$priorityTag$completedDate")
        }
      }
    }
  }

  private data class MetaBundle(
    val folders: List<Folder>,
    val lists: List<TaskList>,
    val tags: List<Tag>,
    val filters: List<CustomFilter>,
    val templates: List<TaskTemplate>
  )

  private data class ControlBundle(
    val dest: TaskDestination,
    val viewMode: ListViewMode,
    val selected: Set<String>,
    val nlp: Boolean,
    val editingId: String?
  )
}
