package com.example.core.domain.repository

import com.example.core.domain.model.CalendarViewMode
import com.example.core.domain.model.CountdownItem
import com.example.core.domain.model.CustomFilter
import com.example.core.domain.model.EisenhowerMatrixView
import com.example.core.domain.model.ExternalCalendarAccount
import com.example.core.domain.model.ExternalCalendarEvent
import com.example.core.domain.model.FocusSession
import com.example.core.domain.model.Folder
import com.example.core.domain.model.Habit
import com.example.core.domain.model.HabitLog
import com.example.core.domain.model.MatrixQuadrantConfig
import com.example.core.domain.model.SmartListType
import com.example.core.domain.model.Tag
import com.example.core.domain.model.TaskItem
import com.example.core.domain.model.TaskList
import com.example.core.domain.model.TaskSection
import com.example.core.domain.model.TaskStatus
import com.example.core.domain.model.TaskTemplate
import com.example.core.domain.model.UserPreferences
import com.example.core.domain.model.WidgetConfig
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
  suspend fun upsertAccount(account: ExternalCalendarAccount)
  suspend fun upsertEvents(events: List<ExternalCalendarEvent>)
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
 * Local export/import & sync-ready backup contract (JSON, CSV, iCal).
 */
interface BackupRepository {
  suspend fun exportJson(): Result<String>
  suspend fun exportCsv(): Result<String>
  suspend fun exportICal(): Result<String>
  suspend fun importJson(jsonPayload: String): Result<Unit>
}
