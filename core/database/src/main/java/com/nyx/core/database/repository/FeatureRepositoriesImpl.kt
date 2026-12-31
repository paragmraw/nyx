package com.nyx.core.database.repository

import com.nyx.core.database.dao.CalendarDao
import com.nyx.core.database.dao.CountdownDao
import com.nyx.core.database.dao.FilterMatrixDao
import com.nyx.core.database.dao.FocusDao
import com.nyx.core.database.dao.HabitDao
import com.nyx.core.database.dao.WidgetConfigDao
import com.nyx.core.database.entity.CountdownEntity
import com.nyx.core.database.entity.CustomFilterEntity
import com.nyx.core.database.entity.EisenhowerMatrixViewEntity
import com.nyx.core.database.entity.FocusSessionEntity
import com.nyx.core.database.entity.HabitEntity
import com.nyx.core.database.entity.HabitLogEntity
import com.nyx.core.database.entity.MatrixQuadrantConfigEntity
import com.nyx.core.database.entity.SyncColumns
import com.nyx.core.database.mapper.toDomain
import com.nyx.core.database.mapper.toEntity
import com.nyx.core.domain.engine.CalendarDeduplicationEngine
import com.nyx.core.domain.engine.DayMath
import com.nyx.core.domain.engine.HabitScheduling
import com.nyx.core.domain.model.CalendarDedupOverride
import com.nyx.core.domain.model.CalendarDeduplicationResult
import com.nyx.core.domain.model.CalendarViewMode
import com.nyx.core.domain.model.CountdownItem
import com.nyx.core.domain.model.CustomFilter
import com.nyx.core.domain.model.EisenhowerMatrixView
import com.nyx.core.domain.model.ExternalCalendarAccount
import com.nyx.core.domain.model.ExternalCalendarEvent
import com.nyx.core.domain.model.FocusSession
import com.nyx.core.domain.model.Habit
import com.nyx.core.domain.model.HabitLog
import com.nyx.core.domain.model.MatrixQuadrantConfig
import com.nyx.core.domain.model.WidgetConfig
import com.nyx.core.domain.repository.CalendarRepository
import com.nyx.core.domain.repository.CountdownRepository
import com.nyx.core.domain.repository.FilterAndMatrixRepository
import com.nyx.core.domain.repository.FocusRepository
import com.nyx.core.domain.repository.HabitRepository
import com.nyx.core.domain.repository.WidgetConfigRepository
import com.nyx.core.domain.repository.WidgetRefreshNotifier
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import java.util.TimeZone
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

  @OptIn(ExperimentalCoroutinesApi::class)
  override fun observeActiveHabits(): Flow<List<Habit>> =
    dayTicker().flatMapLatest {
      combine(habitDao.observeActiveHabits(), habitDao.observeCompletedLogDays()) { habits, completed ->
        val today = DayMath.todayEpochDay()
        val completedByHabit = completed
          .groupBy({ it.habitId }, { it.epochDay })
          .mapValues { entry -> entry.value.toSet() }
        habits.map { entity ->
          val habit = entity.toDomain()
          val completedDays = completedByHabit[habit.id].orEmpty()
          habit.copy(
            currentStreak = HabitScheduling.currentStreak(habit, completedDays, today),
            bestStreak = maxOf(habit.bestStreak, HabitScheduling.bestStreak(habit, completedDays))
          )
        }
      }
    }

  /** Emits immediately and again at each local midnight so day-based values cannot go stale. */
  private fun dayTicker(): Flow<Unit> = flow {
    while (true) {
      emit(Unit)
      val zone = TimeZone.getDefault()
      val now = System.currentTimeMillis()
      val nextMidnight = DayMath.startOfEpochDay(DayMath.epochDay(now, zone) + 1, zone)
      delay((nextMidnight - now).coerceAtLeast(1_000L))
    }
  }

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
    // Mirror the streaks onto the row so sync and old exports keep sensible values; the values
    // shown in the app are recomputed from logs on every read (see observeActiveHabits).
    val habit = habitDao.observeHabitById(log.habitId).firstOrNull()
    if (habit != null) {
      val completedDays = habitDao.observeLogsForHabit(log.habitId)
        .firstOrNull().orEmpty()
        .filter { it.isCompleted }
        .map { it.epochDay }
        .toSet()
      // Local calendar day: the old UTC division put evening check-ins on tomorrow (and early
      // morning ones on yesterday) outside UTC.
      val todayEpochDay = DayMath.todayEpochDay()
      val domain = habit.toDomain()
      habitDao.upsertHabit(
        habit.copy(
          currentStreak = HabitScheduling.currentStreak(domain, completedDays, todayEpochDay),
          bestStreak = maxOf(habit.bestStreak, HabitScheduling.bestStreak(domain, completedDays))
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

  override fun observeMergedEvents(startMillis: Long, endMillis: Long): Flow<CalendarDeduplicationResult> =
    combine(
      calendarDao.observeEventsInRange(startMillis, endMillis),
      calendarDao.observeAccounts(),
      calendarDao.observeDedupOverrides()
    ) { eventEntities, accountEntities, overrideEntities ->
      val events = eventEntities.map { it.toDomain() }
      val accountsById = accountEntities.associate { it.id to it.toDomain() }
      val overrides = overrideEntities.map { it.eventKeyA to it.eventKeyB }.toSet()
      CalendarDeduplicationEngine.deduplicate(
        events = events,
        accountsById = accountsById,
        overrides = overrides
      )
    }
      .conflate()
      .flowOn(Dispatchers.Default)

  override fun observeDedupOverrides(): Flow<List<CalendarDedupOverride>> =
    calendarDao.observeDedupOverrides().map { list -> list.map { it.toDomain() } }

  override suspend fun getExternalAccountsSnapshot(): List<ExternalCalendarAccount> =
    calendarDao.getAccountsSnapshot().map { it.toDomain() }

  override suspend fun getLinkedEventsForAccount(accountId: String): List<ExternalCalendarEvent> =
    calendarDao.getLinkedEventsForAccount(accountId).map { it.toDomain() }

  override suspend fun getEnabledEventsInRangeSnapshot(startMillis: Long, endMillis: Long): List<ExternalCalendarEvent> =
    calendarDao.getEnabledEventsInRangeSnapshot(startMillis, endMillis).map { it.toDomain() }

  override suspend fun getDedupOverridesSnapshot(): List<CalendarDedupOverride> =
    calendarDao.getDedupOverridesSnapshot().map { it.toDomain() }

  override suspend fun upsertAccount(account: ExternalCalendarAccount) {
    calendarDao.upsertAccount(account.toEntity())
    widgetRefreshNotifier.notifyDataChanged("CALENDAR")
  }

  override suspend fun deleteAccount(accountId: String) {
    calendarDao.deleteAccount(accountId)
    widgetRefreshNotifier.notifyDataChanged("CALENDAR")
  }

  override suspend fun setAccountEnabled(accountId: String, enabled: Boolean) {
    calendarDao.setAccountEnabled(accountId, enabled)
    widgetRefreshNotifier.notifyDataChanged("CALENDAR")
  }

  override suspend fun upsertEvents(events: List<ExternalCalendarEvent>) {
    calendarDao.upsertEvents(events.map { it.toEntity() })
    widgetRefreshNotifier.notifyDataChanged("CALENDAR")
  }

  override suspend fun replaceEventsForAccount(accountId: String, events: List<ExternalCalendarEvent>) {
    calendarDao.replaceEventsForAccount(accountId, events.map { it.toEntity() })
    widgetRefreshNotifier.notifyDataChanged("CALENDAR")
  }

  override suspend fun deleteEvent(eventId: String) {
    calendarDao.deleteEvent(eventId)
    widgetRefreshNotifier.notifyDataChanged("CALENDAR")
  }

  override suspend fun linkEventToTask(eventId: String, taskId: String) {
    calendarDao.linkEventToTask(eventId, taskId)
    widgetRefreshNotifier.notifyDataChanged("CALENDAR")
  }

  override suspend fun addDedupOverride(override: CalendarDedupOverride) {
    calendarDao.upsertDedupOverride(override.toEntity())
    widgetRefreshNotifier.notifyDataChanged("CALENDAR")
  }

  override suspend fun removeDedupOverride(overrideId: String) {
    calendarDao.deleteDedupOverride(overrideId)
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
