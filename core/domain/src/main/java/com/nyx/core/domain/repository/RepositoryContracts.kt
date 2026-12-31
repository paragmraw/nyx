package com.nyx.core.domain.repository

import com.nyx.core.domain.model.ActionExecutionStatus
import com.nyx.core.domain.model.AssistantConnectionMode
import com.nyx.core.domain.model.AssistantMemoryItem
import com.nyx.core.domain.model.AssistantMode
import com.nyx.core.domain.model.AssistantProposal
import com.nyx.core.domain.model.AssistantSession
import com.nyx.core.domain.model.CalendarDedupOverride
import com.nyx.core.domain.model.CalendarDeduplicationResult
import com.nyx.core.domain.model.CalendarViewMode
import com.nyx.core.domain.model.CountdownItem
import com.nyx.core.domain.model.CustomFilter
import com.nyx.core.domain.model.EisenhowerMatrixView
import com.nyx.core.domain.model.ExternalCalendarAccount
import com.nyx.core.domain.model.ExternalCalendarEvent
import com.nyx.core.domain.model.FocusSession
import com.nyx.core.domain.model.Folder
import com.nyx.core.domain.model.Habit
import com.nyx.core.domain.model.HabitLog
import com.nyx.core.domain.model.MatrixQuadrantConfig
import com.nyx.core.domain.model.SmartListType
import com.nyx.core.domain.model.Tag
import com.nyx.core.domain.model.TaskItem
import com.nyx.core.domain.model.TaskList
import com.nyx.core.domain.model.TaskSection
import com.nyx.core.domain.model.TaskStatus
import com.nyx.core.domain.model.TaskTemplate
import com.nyx.core.domain.model.UserPreferences
import com.nyx.core.domain.model.WidgetConfig
import kotlinx.coroutines.flow.Flow

interface TaskRepository {
  fun observeFolders(): Flow<List<Folder>>
  fun observeLists(): Flow<List<TaskList>>
  fun observeSections(listId: String): Flow<List<TaskSection>>
  fun observeTags(): Flow<List<Tag>>
  fun observeTasksByList(listId: String): Flow<List<TaskItem>>
  fun observeSmartList(type: SmartListType, nowMillis: Long): Flow<List<TaskItem>>
  fun observeSubtasks(parentTaskId: String): Flow<List<TaskItem>>
  fun observeTaskById(taskId: String): Flow<TaskItem?>
  fun searchTasks(query: String): Flow<List<TaskItem>>
  fun observeTemplates(): Flow<List<TaskTemplate>>

  suspend fun upsertFolder(folder: Folder)
  suspend fun upsertList(list: TaskList)
  suspend fun upsertSection(section: TaskSection)
  suspend fun upsertTag(tag: Tag)
  suspend fun upsertTask(task: TaskItem)

  /**
   * Persists several tasks as one unit. The default loops so simple fakes stay valid; the Room
   * implementation wraps the batch in a single transaction, which is what makes approving an
   * assistant proposal all-or-nothing instead of leaving half the tasks behind on failure.
   */
  suspend fun upsertTasks(tasks: List<TaskItem>) {
    tasks.forEach { upsertTask(it) }
  }

  suspend fun updateTaskStatus(taskId: String, status: TaskStatus)
  suspend fun deleteTaskPermanently(taskId: String)
  suspend fun saveTemplate(template: TaskTemplate)
}

interface FilterAndMatrixRepository {
  fun observeCustomFilters(): Flow<List<CustomFilter>>
  fun observeMatrixViews(): Flow<List<EisenhowerMatrixView>>
  suspend fun upsertCustomFilter(filter: CustomFilter)
  suspend fun deleteCustomFilter(filterId: String)
  suspend fun upsertMatrixView(view: EisenhowerMatrixView)
  suspend fun updateQuadrantConfig(config: MatrixQuadrantConfig)
}

interface HabitRepository {
  fun observeActiveHabits(): Flow<List<Habit>>
  fun observeLogsForDateRange(startEpochDay: Long, endEpochDay: Long): Flow<List<HabitLog>>
  fun observeLogsForHabit(habitId: String): Flow<List<HabitLog>>
  suspend fun upsertHabit(habit: Habit)
  suspend fun archiveHabit(habitId: String)
  suspend fun recordCheckIn(log: HabitLog)
}

interface FocusRepository {
  fun observeFocusSessions(startMillis: Long, endMillis: Long): Flow<List<FocusSession>>
  fun observeSessionsForTask(taskId: String): Flow<List<FocusSession>>
  suspend fun upsertSession(session: FocusSession)
  suspend fun deleteSessions(sessionIds: List<String>)
}

interface CountdownRepository {
  fun observeCountdowns(): Flow<List<CountdownItem>>
  fun observePinnedCountdowns(): Flow<List<CountdownItem>>
  suspend fun upsertCountdown(item: CountdownItem)
  suspend fun deleteCountdown(id: String)
}

interface CalendarRepository {
  fun observeExternalAccounts(): Flow<List<ExternalCalendarAccount>>
  fun observeExternalEvents(startMillis: Long, endMillis: Long): Flow<List<ExternalCalendarEvent>>
  fun observeMergedEvents(startMillis: Long, endMillis: Long): Flow<CalendarDeduplicationResult>
  fun observeDedupOverrides(): Flow<List<CalendarDedupOverride>>
  suspend fun getExternalAccountsSnapshot(): List<ExternalCalendarAccount>
  suspend fun getLinkedEventsForAccount(accountId: String): List<ExternalCalendarEvent>
  suspend fun getEnabledEventsInRangeSnapshot(startMillis: Long, endMillis: Long): List<ExternalCalendarEvent>
  suspend fun getDedupOverridesSnapshot(): List<CalendarDedupOverride>
  suspend fun upsertAccount(account: ExternalCalendarAccount)
  suspend fun deleteAccount(accountId: String)
  suspend fun setAccountEnabled(accountId: String, enabled: Boolean)
  suspend fun upsertEvents(events: List<ExternalCalendarEvent>)
  suspend fun replaceEventsForAccount(accountId: String, events: List<ExternalCalendarEvent>)
  suspend fun deleteEvent(eventId: String)
  suspend fun linkEventToTask(eventId: String, taskId: String)
  suspend fun addDedupOverride(override: CalendarDedupOverride)
  suspend fun removeDedupOverride(overrideId: String)
  suspend fun syncExternalCalendars(viewMode: CalendarViewMode)
}

interface WidgetConfigRepository {
  fun observeAllWidgetConfigs(): Flow<List<WidgetConfig>>
  fun observeWidgetConfig(appWidgetId: Int): Flow<WidgetConfig?>
  suspend fun upsertWidgetConfig(config: WidgetConfig)
  suspend fun deleteWidgetConfig(appWidgetId: Int)
}

interface PreferencesRepository {
  val preferences: Flow<UserPreferences>
  suspend fun updatePreferences(transform: (UserPreferences) -> UserPreferences)
}

/**
 * Modular, pluggable AI Productivity Assistant interface supporting future LLM backends
 * (e.g. Firebase AI Logic / Gemini) without coupling core domain modules to any SDK.
 */
interface AiProductivityAssistant {
  suspend fun breakDownProject(goalPrompt: String): Result<List<String>>
  suspend fun recommendDailySchedule(
    tasks: List<TaskItem>,
    habits: List<Habit>,
    recentFocusMinutes: Int
  ): Result<String>
  suspend fun extractTasksFromTranscript(transcript: String): Result<List<TaskItem>>
}

/**
 * Nyx AI conversational planning assistant repository supporting multi-session chat,
 * staged task proposals with explicit user review/approval, and cloud/offline modes.
 */
interface NyxAiRepository {
  val sessions: Flow<List<AssistantSession>>
  val connectionMode: Flow<AssistantConnectionMode>
  val memories: Flow<List<AssistantMemoryItem>>
  suspend fun refreshSessions(): Result<List<AssistantSession>>
  suspend fun createSession(title: String? = null): Result<AssistantSession>
  suspend fun loadSession(sessionId: String): Result<AssistantSession>
  suspend fun deleteSession(sessionId: String): Result<Unit>
  suspend fun sendMessage(
    sessionId: String,
    content: String,
    mode: AssistantMode = AssistantMode.CHAT
  ): Result<AssistantSession>
  suspend fun updateProposal(proposal: AssistantProposal): Result<AssistantProposal>
  suspend fun approveProposal(proposalId: String): Result<Int>
  suspend fun rejectProposal(proposalId: String): Result<AssistantProposal>
  suspend fun refreshMemories(): Result<List<AssistantMemoryItem>>
  suspend fun saveMemory(
    key: String,
    content: String,
    category: String = "context"
  ): Result<AssistantMemoryItem>
  suspend fun deleteMemory(memoryId: String): Result<Unit>
  suspend fun updateActionStatus(
    sessionId: String,
    messageId: String,
    actionId: String,
    status: ActionExecutionStatus,
    resultMessage: String? = null
  )
}

/**
 * Local export/import & sync-ready backup contract (JSON, CSV, iCal).
 */
interface BackupRepository {
  suspend fun exportJson(): Result<String>
  suspend fun exportCsv(): Result<String>
  suspend fun exportICal(): Result<String>
  suspend fun importJson(jsonPayload: String): Result<Unit>
}
