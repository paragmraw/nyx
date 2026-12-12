package com.example.core.database.repository

import com.example.core.database.dao.CalendarDao
import com.example.core.database.dao.CountdownDao
import com.example.core.database.dao.FilterMatrixDao
import com.example.core.database.dao.FocusDao
import com.example.core.database.dao.HabitDao
import com.example.core.database.dao.WidgetConfigDao
import com.example.core.database.entity.CountdownEntity
import com.example.core.database.entity.CustomFilterEntity
import com.example.core.database.entity.EisenhowerMatrixViewEntity
import com.example.core.database.entity.ExternalCalendarAccountEntity
import com.example.core.database.entity.ExternalCalendarEventEntity
import com.example.core.database.entity.FocusSessionEntity
import com.example.core.database.entity.HabitEntity
import com.example.core.database.entity.HabitLogEntity
import com.example.core.database.entity.MatrixQuadrantConfigEntity
import com.example.core.database.entity.SyncColumns
import com.example.core.database.mapper.toDomain
import com.example.core.database.mapper.toEntity
import com.example.core.domain.model.CalendarViewMode
import com.example.core.domain.model.CountdownItem
import com.example.core.domain.model.CustomFilter
import com.example.core.domain.model.EisenhowerMatrixView
import com.example.core.domain.model.ExternalCalendarAccount
import com.example.core.domain.model.ExternalCalendarEvent
import com.example.core.domain.model.FocusSession
import com.example.core.domain.model.Habit
import com.example.core.domain.model.HabitLog
import com.example.core.domain.model.MatrixQuadrantConfig
import com.example.core.domain.model.WidgetConfig
import com.example.core.domain.repository.CalendarRepository
import com.example.core.domain.repository.CountdownRepository
import com.example.core.domain.repository.FilterAndMatrixRepository
import com.example.core.domain.repository.FocusRepository
import com.example.core.domain.repository.HabitRepository
import com.example.core.domain.repository.WidgetConfigRepository
import com.example.core.domain.repository.WidgetRefreshNotifier
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.map
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class FilterAndMatrixRepositoryImpl @Inject constructor(
  private val dao: FilterMatrixDao,
  private val widgetRefreshNotifier: WidgetRefreshNotifier
) : FilterAndMatrixRepository {

  override fun observeCustomFilters(): Flow<List<CustomFilter>> =
    dao.observeCustomFilters().map { list -> list.map { it.toDomain() } }

  override fun observeMatrixViews(): Flow<List<EisenhowerMatrixView>> =
    dao.observeMatrixViews().map { list -> list.map { it.toDomain() } }

  override suspend fun upsertCustomFilter(filter: CustomFilter) {
    dao.upsertCustomFilter(
      CustomFilterEntity(
        id = filter.id, name = filter.name, iconName = filter.iconName,
        colorHex = filter.colorHex, ruleSet = filter.ruleSet, sortOrder = filter.sortOrder,
        sync = SyncColumns.fromDomain(filter.sync)
      )
    )
    widgetRefreshNotifier.notifyDataChanged("MATRIX")
  }

  override suspend fun deleteCustomFilter(filterId: String) {
    dao.deleteCustomFilter(filterId)
    widgetRefreshNotifier.notifyDataChanged("MATRIX")
  }

  override suspend fun upsertMatrixView(view: EisenhowerMatrixView) {
    dao.upsertMatrixView(
      EisenhowerMatrixViewEntity(
        id = view.id, name = view.name, isDefault = view.isDefault,
        sortOrder = view.sortOrder, sync = SyncColumns.fromDomain(view.sync)
      )
    )
    if (view.quadrants.isNotEmpty()) {
      dao.upsertQuadrantConfigs(
        view.quadrants.map { q ->
          MatrixQuadrantConfigEntity(
            id = q.id, matrixViewId = view.id, quadrant = q.quadrant, title = q.title,
            subtitle = q.subtitle, accentColorHex = q.accentColorHex, ruleSet = q.ruleSet,
            autoAssignPriority = q.autoAssignPriority, autoAssignDueOffsetDays = q.autoAssignDueOffsetDays,
            autoAssignListId = q.autoAssignListId, autoAssignTagIds = q.autoAssignTagIds
          )
        }
      )
    }
    widgetRefreshNotifier.notifyDataChanged("MATRIX")
  }

  override suspend fun updateQuadrantConfig(config: MatrixQuadrantConfig) {
    dao.upsertQuadrantConfig(
      MatrixQuadrantConfigEntity(
        id = config.id, matrixViewId = config.matrixViewId, quadrant = config.quadrant,
        title = config.title, subtitle = config.subtitle, accentColorHex = config.accentColorHex,
        ruleSet = config.ruleSet, autoAssignPriority = config.autoAssignPriority,
        autoAssignDueOffsetDays = config.autoAssignDueOffsetDays,
        autoAssignListId = config.autoAssignListId, autoAssignTagIds = config.autoAssignTagIds
      )
    )
    widgetRefreshNotifier.notifyDataChanged("MATRIX")
  }
}

@Singleton
class HabitRepositoryImpl @Inject constructor(
  private val habitDao: HabitDao,
  private val widgetRefreshNotifier: WidgetRefreshNotifier
) : HabitRepository {

  override fun observeActiveHabits(): Flow<List<Habit>> =
    habitDao.observeActiveHabits().map { list -> list.map { it.toDomain() } }

  override fun observeLogsForDateRange(startEpochDay: Long, endEpochDay: Long): Flow<List<HabitLog>> =
    habitDao.observeLogsInRange(startEpochDay, endEpochDay).map { list -> list.map { it.toDomain() } }

  override fun observeLogsForHabit(habitId: String): Flow<List<HabitLog>> =
    habitDao.observeLogsForHabit(habitId).map { list -> list.map { it.toDomain() } }

  override suspend fun upsertHabit(habit: Habit) {
    habitDao.upsertHabit(
      HabitEntity(
        id = habit.id, name = habit.name, iconName = habit.iconName, colorHex = habit.colorHex,
        motivationalQuote = habit.motivationalQuote, section = habit.section,
        frequencyType = habit.frequencyType, daysOfWeekMask = habit.daysOfWeekMask,
        targetTimesPerPeriod = habit.targetTimesPerPeriod, goalType = habit.goalType,
        numericTarget = habit.numericTarget, numericUnit = habit.numericUnit,
        reminderMinutesOfDay = habit.reminderMinutesOfDay, showInToday = habit.showInToday,
        showInCalendar = habit.showInCalendar, currentStreak = habit.currentStreak,
        bestStreak = habit.bestStreak, isArchived = habit.isArchived, sortOrder = habit.sortOrder,
        createdAtMillis = habit.createdAtMillis, sync = SyncColumns.fromDomain(habit.sync)
      )
    )
    widgetRefreshNotifier.notifyDataChanged("HABITS")
  }

  override suspend fun archiveHabit(habitId: String) {
    habitDao.archiveHabit(habitId, System.currentTimeMillis())
    widgetRefreshNotifier.notifyDataChanged("HABITS")
  }

  override suspend fun recordCheckIn(log: HabitLog) {
    habitDao.upsertLog(
      HabitLogEntity(
        id = log.id, habitId = log.habitId, epochDay = log.epochDay, value = log.value,
        targetValue = log.targetValue, isCompleted = log.isCompleted,
        journalNote = log.journalNote, mood = log.mood, loggedAtMillis = log.loggedAtMillis
      )
    )
    // Recompute current & best streaks accurately from completed logs
    val habit = habitDao.observeHabitById(log.habitId).firstOrNull()
    if (habit != null) {
      val completedDays = habitDao.observeLogsForHabit(log.habitId)
        .firstOrNull().orEmpty()
        .filter { it.isCompleted }
        .map { it.epochDay }
        .distinct()
        .sortedDescending()
      var currentStreak = 0
      var bestStreak = 0
      var run = 0
      var prev: Long? = null
      for (day in completedDays.sorted()) {
        run = if (prev != null && day == prev + 1L) run + 1 else 1
        if (run > bestStreak) bestStreak = run
        prev = day
      }
      val todayEpochDay = System.currentTimeMillis() / 86_400_000L
      if (completedDays.isNotEmpty()) {
        val mostRecent = completedDays.first()
        if (mostRecent == todayEpochDay || mostRecent == todayEpochDay - 1L) {
          var cursor = mostRecent
          for (d in completedDays) {
            if (d == cursor) {
              currentStreak++
              cursor--
            } else break
          }
        }
      }
      habitDao.upsertHabit(
        habit.copy(
          currentStreak = currentStreak,
          bestStreak = maxOf(habit.bestStreak, bestStreak)
        )
      )
    }
    widgetRefreshNotifier.notifyDataChanged("HABITS")
  }
}

@Singleton
class FocusRepositoryImpl @Inject constructor(
  private val focusDao: FocusDao,
  private val widgetRefreshNotifier: WidgetRefreshNotifier
) : FocusRepository {

  override fun observeFocusSessions(startMillis: Long, endMillis: Long): Flow<List<FocusSession>> =
    focusDao.observeSessionsInRange(startMillis, endMillis).map { list -> list.map { it.toDomain() } }

  override fun observeSessionsForTask(taskId: String): Flow<List<FocusSession>> =
    focusDao.observeSessionsForTask(taskId).map { list -> list.map { it.toDomain() } }

  override suspend fun upsertSession(session: FocusSession) {
    focusDao.upsertSession(
      FocusSessionEntity(
        id = session.id, mode = session.mode, taskId = session.taskId, habitId = session.habitId,
        titleSnapshot = session.titleSnapshot, startMillis = session.startMillis, endMillis = session.endMillis,
        plannedDurationSeconds = session.plannedDurationSeconds, actualDurationSeconds = session.actualDurationSeconds,
        overtimeSeconds = session.overtimeSeconds, soundscape = session.soundscape,
        strictModeEnabled = session.strictModeEnabled, distractionCount = session.distractionCount,
        wasCompleted = session.wasCompleted, note = session.note, sync = SyncColumns.fromDomain(session.sync)
      )
    )
    widgetRefreshNotifier.notifyDataChanged("FOCUS")
  }

  override suspend fun deleteSessions(sessionIds: List<String>) {
    focusDao.deleteSessions(sessionIds)
    widgetRefreshNotifier.notifyDataChanged("FOCUS")
  }
}

@Singleton
class CountdownRepositoryImpl @Inject constructor(
  private val countdownDao: CountdownDao,
  private val widgetRefreshNotifier: WidgetRefreshNotifier
) : CountdownRepository {

  override fun observeCountdowns(): Flow<List<CountdownItem>> =
    countdownDao.observeCountdowns().map { list -> list.map { it.toDomain() } }

  override fun observePinnedCountdowns(): Flow<List<CountdownItem>> =
    countdownDao.observePinnedCountdowns().map { list -> list.map { it.toDomain() } }

  override suspend fun upsertCountdown(item: CountdownItem) {
    countdownDao.upsertCountdown(
      CountdownEntity(
        id = item.id, title = item.title, targetEpochMillis = item.targetEpochMillis,
        mode = item.mode, displayUnit = item.displayUnit, themePreset = item.themePreset,
        accentColorHex = item.accentColorHex, coverImageUri = item.coverImageUri,
        isAnnualRecurring = item.isAnnualRecurring, isPinned = item.isPinned,
        showInSmartLists = item.showInSmartLists, showInCalendar = item.showInCalendar,
        reminderDaysBefore = item.reminderDaysBefore, notes = item.notes,
        sortOrder = item.sortOrder, sync = SyncColumns.fromDomain(item.sync)
      )
    )
    widgetRefreshNotifier.notifyDataChanged("COUNTDOWN")
  }

  override suspend fun deleteCountdown(id: String) {
    countdownDao.deleteCountdown(id)
    widgetRefreshNotifier.notifyDataChanged("COUNTDOWN")
  }
}

@Singleton
class CalendarRepositoryImpl @Inject constructor(
  private val calendarDao: CalendarDao,
  private val widgetRefreshNotifier: WidgetRefreshNotifier
) : CalendarRepository {

  override fun observeExternalAccounts(): Flow<List<ExternalCalendarAccount>> =
    calendarDao.observeAccounts().map { list -> list.map { it.toDomain() } }

  override fun observeExternalEvents(startMillis: Long, endMillis: Long): Flow<List<ExternalCalendarEvent>> =
    calendarDao.observeEventsInRange(startMillis, endMillis).map { list -> list.map { it.toDomain() } }

  override suspend fun upsertAccount(account: ExternalCalendarAccount) {
    calendarDao.upsertAccount(
      ExternalCalendarAccountEntity(
        id = account.id, providerType = account.providerType, displayName = account.displayName,
        accountIdentifier = account.accountIdentifier, subscriptionUrl = account.subscriptionUrl,
        colorHex = account.colorHex, isTwoWaySync = account.isTwoWaySync,
        isEnabled = account.isEnabled, lastSyncedMillis = account.lastSyncedMillis
      )
    )
    widgetRefreshNotifier.notifyDataChanged("CALENDAR")
  }

  override suspend fun upsertEvents(events: List<ExternalCalendarEvent>) {
    calendarDao.upsertEvents(
      events.map { e ->
        ExternalCalendarEventEntity(
          id = e.id, accountId = e.accountId, externalEventId = e.externalEventId,
          title = e.title, description = e.description, location = e.location,
          startMillis = e.startMillis, endMillis = e.endMillis, isAllDay = e.isAllDay,
          colorHex = e.colorHex, isReadOnly = e.isReadOnly
        )
      }
    )
    widgetRefreshNotifier.notifyDataChanged("CALENDAR")
  }

  override suspend fun syncExternalCalendars(viewMode: CalendarViewMode) {
    widgetRefreshNotifier.notifyDataChanged("CALENDAR")
  }
}

@Singleton
class WidgetConfigRepositoryImpl @Inject constructor(
  private val widgetConfigDao: WidgetConfigDao,
  private val widgetRefreshNotifier: WidgetRefreshNotifier
) : WidgetConfigRepository {

  override fun observeAllWidgetConfigs(): Flow<List<WidgetConfig>> =
    widgetConfigDao.observeAllConfigs().map { list -> list.map { it.toDomain() } }

  override fun observeWidgetConfig(appWidgetId: Int): Flow<WidgetConfig?> =
    widgetConfigDao.observeConfig(appWidgetId).map { it?.toDomain() }

  override suspend fun upsertWidgetConfig(config: WidgetConfig) {
    widgetConfigDao.upsertConfig(config.toEntity())
    widgetRefreshNotifier.notifyDataChanged("WIDGET_${config.appWidgetId}")
  }

  override suspend fun deleteWidgetConfig(appWidgetId: Int) {
    widgetConfigDao.deleteConfig(appWidgetId)
  }
}
