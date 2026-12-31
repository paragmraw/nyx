package com.nyx.feature.calendar

import android.Manifest
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageManager
import android.provider.CalendarContract
import androidx.core.content.ContextCompat
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.nyx.core.domain.engine.CalendarEventClassifier
import com.nyx.core.domain.engine.FilterEvaluator
import com.nyx.core.domain.engine.FreeSlotCalculator
import com.nyx.core.domain.model.CalendarAvailability
import com.nyx.core.domain.model.CalendarConflict
import com.nyx.core.domain.model.CalendarDedupOverride
import com.nyx.core.domain.model.CalendarDeduplicationResult
import com.nyx.core.domain.model.CalendarEventCategory
import com.nyx.core.domain.model.CalendarProviderType
import com.nyx.core.domain.model.CalendarResponseStatus
import com.nyx.core.domain.model.CalendarViewMode
import com.nyx.core.domain.model.CountdownItem
import com.nyx.core.domain.model.ExternalCalendarAccount
import com.nyx.core.domain.model.ExternalCalendarEvent
import com.nyx.core.domain.model.FreeTimeSlot
import com.nyx.core.domain.model.Habit
import com.nyx.core.domain.model.MergedCalendarEvent
import com.nyx.core.domain.model.SmartListType
import com.nyx.core.domain.model.TaskItem
import com.nyx.core.domain.model.TaskStatus
import com.nyx.core.domain.repository.CalendarRepository
import com.nyx.core.domain.repository.CountdownRepository
import com.nyx.core.domain.repository.HabitRepository
import com.nyx.core.domain.repository.TaskRepository
import com.nyx.core.sync.calendar.CalendarSyncProgress
import com.nyx.core.sync.calendar.CalendarSyncProgressReporter
import com.nyx.core.sync.calendar.CalendarSyncScheduler
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Calendar
import java.util.UUID
import javax.inject.Inject

data class CalendarUiState(
  val viewMode: CalendarViewMode = CalendarViewMode.MONTHLY,
  val selectedDateMillis: Long = FilterEvaluator.startOfDay(System.currentTimeMillis()),
  val tasks: List<TaskItem> = emptyList(),
  val unscheduledTasks: List<TaskItem> = emptyList(),
  val habits: List<Habit> = emptyList(),
  val countdowns: List<CountdownItem> = emptyList(),
  val mergedEvents: List<MergedCalendarEvent> = emptyList(),
  val duplicateGroups: List<MergedCalendarEvent> = emptyList(),
  val duplicatesCancelledCount: Int = 0,
  val accounts: List<ExternalCalendarAccount> = emptyList(),
  val hideDeclinedEvents: Boolean = true,
  val suppressBlockerMirrors: Boolean = true,
  val conflictsForSelectedDay: List<CalendarConflict> = emptyList(),
  val freeSlotsForSelectedDay: List<FreeTimeSlot> = emptyList(),
  val isSyncing: Boolean = false,
  val externalEvents: List<ExternalCalendarEvent> = emptyList(),
  val syncedAccountCount: Int = 0,
  val syncBanner: String? = null,
  val syncProgress: CalendarSyncProgress? = null
)

@HiltViewModel
class CalendarViewModel @Inject constructor(
  private val taskRepository: TaskRepository,
  private val habitRepository: HabitRepository,
  private val countdownRepository: CountdownRepository,
  private val calendarRepository: CalendarRepository,
  private val calendarSyncScheduler: CalendarSyncScheduler,
  private val calendarSyncProgress: CalendarSyncProgressReporter,
  @ApplicationContext private val appContext: Context
) : ViewModel() {

  private val _viewMode = MutableStateFlow(CalendarViewMode.MONTHLY)
  private val _selectedDateMillis = MutableStateFlow(FilterEvaluator.startOfDay(System.currentTimeMillis()))
  private val _syncBanner = MutableStateFlow<String?>(null)
  private val _hideDeclinedEvents = MutableStateFlow(true)
  private val _suppressBlockerMirrors = MutableStateFlow(true)

  private val calendarDataFlow = combine(
    calendarRepository.observeMergedEvents(0L, Long.MAX_VALUE),
    calendarRepository.observeExternalAccounts(),
    calendarRepository.observeDedupOverrides()
  ) { dedupResult, accounts, overrides ->
    CalendarDataBundle(dedupResult, accounts, overrides)
  }

  private val coreDataFlow = combine(
    taskRepository.observeSmartList(SmartListType.ALL, System.currentTimeMillis()),
    habitRepository.observeActiveHabits(),
    countdownRepository.observeCountdowns(),
    calendarDataFlow
  ) { tasks, habits, countdowns, calendarData ->
    CalBundle(tasks, habits, countdowns, calendarData)
  }

  private val uiFlagsFlow = combine(
    _viewMode,
    _selectedDateMillis,
    _hideDeclinedEvents,
    _suppressBlockerMirrors,
    combine(_syncBanner, calendarSyncProgress.progress) { banner, progress ->
      SyncFlags(
        isSyncing = progress?.isRunning == true,
        banner = banner,
        progress = progress
      )
    }
  ) { mode, selectedDate, hideDeclined, suppressBlockers, syncFlags ->
    UiFlags(
      viewMode = mode,
      selectedDateMillis = selectedDate,
      hideDeclinedEvents = hideDeclined,
      suppressBlockerMirrors = suppressBlockers,
      isSyncing = syncFlags.isSyncing,
      syncBanner = syncFlags.banner,
      syncProgress = syncFlags.progress
    )
  }

  val uiState: StateFlow<CalendarUiState> = combine(
    uiFlagsFlow,
    coreDataFlow
  ) { flags, bundle ->
    val nonNoteTasks = bundle.tasks.filter { !it.isNote }
    val activeTasks = nonNoteTasks.filter { it.status == TaskStatus.ACTIVE }
    val dedupResult = bundle.calendarData.dedupResult
    val visibleMerged = if (flags.hideDeclinedEvents) {
      dedupResult.mergedEvents.filter { it.primary.responseStatus != CalendarResponseStatus.DECLINED }
    } else {
      dedupResult.mergedEvents
    }
    val visibleDuplicateGroups = if (flags.hideDeclinedEvents) {
      dedupResult.duplicateGroups.filter { it.primary.responseStatus != CalendarResponseStatus.DECLINED }
    } else {
      dedupResult.duplicateGroups
    }

    val dayStart = flags.selectedDateMillis
    val dayEnd = FilterEvaluator.endOfDay(dayStart)
    val dayEvents = visibleMerged.filter {
      it.primary.startMillis <= dayEnd &&
        (it.primary.endMillis > dayStart || it.primary.startMillis == it.primary.endMillis)
    }
    val conflicts = FreeSlotCalculator.detectConflicts(
      events = dayEvents,
      includeDeclined = !flags.hideDeclinedEvents
    )
    val freeSlots = FreeSlotCalculator.findFreeSlots(
      dayStartMillis = dayStart,
      events = dayEvents,
      tasks = activeTasks,
      includeDeclined = !flags.hideDeclinedEvents
    )

    CalendarUiState(
      viewMode = flags.viewMode,
      selectedDateMillis = dayStart,
      tasks = nonNoteTasks,
      unscheduledTasks = nonNoteTasks.filter { it.status == TaskStatus.ACTIVE && (it.dueMillis == null || it.isAllDay) },
      habits = bundle.habits.filter { it.showInCalendar },
      countdowns = bundle.countdowns.filter { it.showInCalendar },
      mergedEvents = visibleMerged,
      duplicateGroups = visibleDuplicateGroups,
      duplicatesCancelledCount = dedupResult.suppressedCount,
      accounts = bundle.calendarData.accounts,
      hideDeclinedEvents = flags.hideDeclinedEvents,
      suppressBlockerMirrors = flags.suppressBlockerMirrors,
      conflictsForSelectedDay = conflicts,
      freeSlotsForSelectedDay = freeSlots,
      isSyncing = flags.isSyncing,
      externalEvents = visibleMerged.map { it.primary },
      syncedAccountCount = bundle.calendarData.accounts.size,
      syncBanner = flags.syncBanner,
      syncProgress = flags.syncProgress
    )
  }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), CalendarUiState())

  init {
    viewModelScope.launch {
      try {
        calendarSyncScheduler.observeWorkHealth().collect { }
      } catch (cancelled: CancellationException) {
        throw cancelled
      } catch (_: Throwable) {
        // Ignore WorkManager initialization failures in preview/test environments.
      }
    }
  }

  fun setViewMode(mode: CalendarViewMode) { _viewMode.value = mode }
  fun selectDate(dayStartMillis: Long) { _selectedDateMillis.value = FilterEvaluator.startOfDay(dayStartMillis) }
  fun toggleHideDeclined() { _hideDeclinedEvents.value = !_hideDeclinedEvents.value }
  fun dismissSyncBanner() { _syncBanner.value = null }
  fun dismissSyncProgress() { calendarSyncProgress.clear() }

  fun shiftPeriod(delta: Int) {
    val cal = Calendar.getInstance().apply { timeInMillis = _selectedDateMillis.value }
    when (_viewMode.value) {
      CalendarViewMode.MONTHLY -> cal.add(Calendar.MONTH, delta)
      CalendarViewMode.WEEKLY -> cal.add(Calendar.WEEK_OF_YEAR, delta)
      CalendarViewMode.MULTI_DAY -> cal.add(Calendar.DAY_OF_YEAR, delta * 3)
      CalendarViewMode.YEARLY -> cal.add(Calendar.YEAR, delta)
      else -> cal.add(Calendar.DAY_OF_YEAR, delta)
    }
    _selectedDateMillis.value = FilterEvaluator.startOfDay(cal.timeInMillis)
  }

  fun timeBlockTask(task: TaskItem, dayStartMillis: Long, hourOfDay: Int, durationMinutes: Int) {
    viewModelScope.launch {
      val cal = Calendar.getInstance().apply {
        timeInMillis = dayStartMillis
        set(Calendar.HOUR_OF_DAY, hourOfDay.coerceIn(0, 23))
        set(Calendar.MINUTE, 0)
        set(Calendar.SECOND, 0)
        set(Calendar.MILLISECOND, 0)
      }
      val start = cal.timeInMillis
      val end = start + durationMinutes * 60_000L
      val updatedTask = task.copy(
        startMillis = start,
        dueMillis = end,
        durationMinutes = durationMinutes,
        isAllDay = false
      )
      taskRepository.upsertTask(updatedTask)
      mirrorTaskScheduleToLinkedEvents(updatedTask.id, start, end, false, updatedTask.title)
    }
  }

  fun adjustTaskDuration(task: TaskItem, deltaMinutes: Int) {
    val currentDur = task.durationMinutes ?: 30
    val nextDur = (currentDur + deltaMinutes).coerceIn(15, 480)
    val start = task.startMillis ?: task.dueMillis ?: return
    val end = start + nextDur * 60_000L
    viewModelScope.launch {
      val updatedTask = task.copy(
        durationMinutes = nextDur,
        dueMillis = end,
        isAllDay = false
      )
      taskRepository.upsertTask(updatedTask)
      mirrorTaskScheduleToLinkedEvents(updatedTask.id, start, end, false, updatedTask.title)
    }
  }

  fun rescheduleEvent(
    merged: MergedCalendarEvent,
    dayStartMillis: Long,
    startHour: Int,
    durationMinutes: Int,
    isAllDay: Boolean
  ) {
    viewModelScope.launch {
      val baseDay = FilterEvaluator.startOfDay(dayStartMillis)
      val (startMillis, endMillis) = if (isAllDay) {
        baseDay to FilterEvaluator.endOfDay(baseDay)
      } else {
        val cal = Calendar.getInstance().apply {
          timeInMillis = baseDay
          set(Calendar.HOUR_OF_DAY, startHour.coerceIn(0, 23))
          set(Calendar.MINUTE, 0)
          set(Calendar.SECOND, 0)
          set(Calendar.MILLISECOND, 0)
        }
        val s = cal.timeInMillis
        s to (s + durationMinutes.coerceIn(15, 480) * 60_000L)
      }

      val now = System.currentTimeMillis()
      val primary = merged.primary
      val accounts = calendarRepository.observeExternalAccounts().firstOrNull().orEmpty()
      val account = accounts.firstOrNull { it.id == primary.accountId }
      val externalId = primary.externalEventId.toLongOrNull()

      // Subscribed feeds are owned by a server: writing to the local mirror would look like it
      // worked and then be thrown away by the next sync. Refuse explicitly instead.
      if (account != null &&
        (account.providerType == CalendarProviderType.ICAL_SUBSCRIPTION || account.subscriptionUrl != null)
      ) {
        _syncBanner.value = "\"${primary.title}\" comes from a subscribed calendar and can only be changed there"
        return@launch
      }

      // Device calendar events must be written through to CalendarContract. Updating only the
      // mirror row made the change vanish on the next device sync (which replaces every event).
      if (account != null && externalId != null) {
        if (
          ContextCompat.checkSelfPermission(appContext, Manifest.permission.WRITE_CALENDAR) !=
            PackageManager.PERMISSION_GRANTED
        ) {
          _syncBanner.value = "Calendar write access is needed to reschedule \"${primary.title}\""
          return@launch
        }
        val writeError = writeScheduleToDeviceCalendar(
          eventId = externalId,
          startMillis = startMillis,
          endMillis = endMillis,
          isAllDay = isAllDay
        )
        if (writeError != null) {
          _syncBanner.value = writeError
          return@launch
        }
      }

      val updatedEvent = primary.copy(
        startMillis = startMillis,
        endMillis = endMillis,
        isAllDay = isAllDay,
        updatedAtMillis = now
      )
      calendarRepository.upsertEvents(listOf(updatedEvent))

      primary.linkedTaskId?.takeIf { it.isNotBlank() }?.let { taskId ->
        val task = taskRepository.observeTaskById(taskId).firstOrNull()
        if (task != null) {
          taskRepository.upsertTask(
            task.copy(
              startMillis = startMillis,
              dueMillis = endMillis,
              durationMinutes = if (isAllDay) null else durationMinutes.coerceIn(15, 480),
              isAllDay = isAllDay
            )
          )
        }
      }

      _syncBanner.value = "Rescheduled \"${primary.title}\""
    }
  }

  /**
   * Writes a new schedule into the device calendar. Returns a user-facing error message, or null
   * when the provider accepted the update.
   */
  private suspend fun writeScheduleToDeviceCalendar(
    eventId: Long,
    startMillis: Long,
    endMillis: Long,
    isAllDay: Boolean
  ): String? = withContext(Dispatchers.IO) {
    val values = ContentValues().apply {
      if (isAllDay) {
        // CalendarContract keeps all-day events as UTC-midnight spans.
        put(CalendarContract.Events.ALL_DAY, 1)
        put(CalendarContract.Events.DTSTART, localDayToUtcMidnight(startMillis))
        put(CalendarContract.Events.DTEND, localDayToUtcMidnight(endMillis + 1L))
      } else {
        put(CalendarContract.Events.ALL_DAY, 0)
        put(CalendarContract.Events.DTSTART, startMillis)
        put(CalendarContract.Events.DTEND, endMillis)
      }
    }
    try {
      val updated = appContext.contentResolver.update(
        ContentUris.withAppendedId(CalendarContract.Events.CONTENT_URI, eventId),
        values,
        null,
        null
      )
      if (updated <= 0) {
        "Could not update \"$eventId\" in the device calendar. It may have been deleted."
      } else {
        null
      }
    } catch (cancelled: CancellationException) {
      throw cancelled
    } catch (error: Throwable) {
      "Could not update the device calendar event: ${error.message ?: "unknown error"}"
    }
  }

  /** Local midnight â†’ the UTC midnight CalendarContract expects for all-day spans. */
  private fun localDayToUtcMidnight(localMillis: Long): Long {
    val local = Calendar.getInstance().apply { timeInMillis = localMillis }
    val utc = Calendar.getInstance(java.util.TimeZone.getTimeZone("UTC")).apply {
      clear()
      set(local.get(Calendar.YEAR), local.get(Calendar.MONTH), local.get(Calendar.DAY_OF_MONTH))
    }
    return utc.timeInMillis
  }

  private suspend fun mirrorTaskScheduleToLinkedEvents(
    taskId: String,
    startMillis: Long,
    endMillis: Long,
    isAllDay: Boolean,
    title: String
  ) {
    val linkedEvents = calendarRepository.observeExternalEvents(0L, Long.MAX_VALUE)
      .firstOrNull()
      .orEmpty()
      .filter { it.linkedTaskId == taskId }
    if (linkedEvents.isNotEmpty()) {
      val now = System.currentTimeMillis()
      calendarRepository.upsertEvents(
        linkedEvents.map { ev ->
          ev.copy(
            title = title,
            startMillis = startMillis,
            endMillis = endMillis,
            isAllDay = isAllDay,
            updatedAtMillis = now
          )
        }
      )
    }
  }

  fun toggleAccountEnabled(accountId: String, enabled: Boolean) {
    viewModelScope.launch {
      calendarRepository.setAccountEnabled(accountId, enabled)
    }
  }

  fun deleteAccount(accountId: String) {
    viewModelScope.launch {
      calendarRepository.deleteAccount(accountId)
      _syncBanner.value = "Calendar source removed"
    }
  }

  fun removeUnavailableDeviceAccounts() {
    viewModelScope.launch {
      val unavailable = calendarRepository.getExternalAccountsSnapshot().filter { account ->
        val isDevice = account.id.startsWith("device_") || account.id.startsWith("enterprise_")
        val msg = account.syncStatusMessage.orEmpty()
        isDevice && (
          msg.startsWith("Temporarily unavailable", ignoreCase = true) ||
            msg.startsWith("Not currently reported", ignoreCase = true)
          )
      }
      unavailable.forEach { calendarRepository.deleteAccount(it.id) }
      _syncBanner.value = if (unavailable.isEmpty()) {
        "No unavailable calendar sources to remove"
      } else {
        "Removed ${unavailable.size} unavailable calendar source(s)"
      }
    }
  }

  fun addIcsCalendarAccount(
    displayName: String,
    providerType: CalendarProviderType,
    icsUrl: String,
    colorHex: String
  ): String? {
    val trimmedName = displayName.trim()
    val trimmedUrl = icsUrl.trim()
    if (trimmedName.isEmpty()) return "Display name is required"
    if (!trimmedUrl.startsWith("https://", ignoreCase = true)) {
      return "ICS link must start with https://"
    }

    val safeColor = colorHex.trim().takeIf { it.matches(Regex("^#[0-9A-Fa-f]{6,8}$")) }
      ?: defaultProviderColor(providerType)

    viewModelScope.launch {
      val account = ExternalCalendarAccount(
        id = "ics_${UUID.randomUUID()}",
        providerType = providerType,
        displayName = trimmedName,
        accountIdentifier = trimmedUrl,
        subscriptionUrl = trimmedUrl,
        colorHex = safeColor,
        isTwoWaySync = false,
        isEnabled = true,
        lastSyncedMillis = null,
        syncStatusMessage = "Added ICS feed"
      )
      calendarRepository.upsertAccount(account)
      calendarSyncScheduler.requestImmediate(forceRestart = false)
      _syncBanner.value = "Added \"$trimmedName\" — syncing feed…"
    }
    return null
  }

  fun keepDuplicatesSeparate(eventAId: String, eventBId: String) {
    if (eventAId.isBlank() || eventBId.isBlank() || eventAId == eventBId) return
    viewModelScope.launch {
      calendarRepository.addDedupOverride(
        CalendarDedupOverride(
          id = "override_${UUID.randomUUID()}",
          eventKeyA = eventAId,
          eventKeyB = eventBId,
          createdAtMillis = System.currentTimeMillis()
        )
      )
      _syncBanner.value = "Events kept separate"
    }
  }

  fun promoteEventToTask(merged: MergedCalendarEvent) {
    val event = merged.primary
    if (event.linkedTaskId != null) {
      _syncBanner.value = "Event is already linked to a task"
      return
    }
    viewModelScope.launch {
      val taskId = UUID.randomUUID().toString()
      val notesParts = buildList {
        if (merged.effectiveLocation.isNotBlank()) add("Location: ${merged.effectiveLocation}")
        merged.effectiveConferenceUrl?.takeIf { it.isNotBlank() }?.let { add("Meeting link: $it") }
        if (merged.effectiveDescription.isNotBlank()) add(merged.effectiveDescription.trim())
      }
      val duration = if (event.isAllDay) null else {
        ((event.endMillis - event.startMillis) / 60_000L).toInt().coerceAtLeast(15)
      }
      val task = TaskItem(
        id = taskId,
        title = event.title,
        markdownBody = notesParts.joinToString("\n\n"),
        status = TaskStatus.ACTIVE,
        startMillis = event.startMillis,
        dueMillis = event.endMillis,
        durationMinutes = duration,
        isAllDay = event.isAllDay,
        createdAtMillis = System.currentTimeMillis()
      )
      taskRepository.upsertTask(task)
      calendarRepository.linkEventToTask(event.id, taskId)
      _syncBanner.value = "Promoted to task"
    }
  }

  fun createManualCalendarEvent(
    title: String,
    dayStartMillis: Long,
    startHour: Int,
    durationMinutes: Int,
    isAllDay: Boolean,
    category: CalendarEventCategory,
    location: String,
    notes: String
  ) {
    val trimmedTitle = title.trim()
    if (trimmedTitle.isEmpty()) return
    viewModelScope.launch {
      val accountId = LOCAL_EVENTS_ACCOUNT_ID
      val existingAccounts = calendarRepository.observeExternalAccounts().firstOrNull().orEmpty()
      if (existingAccounts.none { it.id == accountId }) {
        calendarRepository.upsertAccount(
          ExternalCalendarAccount(
            id = accountId,
            providerType = CalendarProviderType.LOCAL_ANDROID_PROVIDER,
            displayName = "Nyx Events",
            accountIdentifier = LOCAL_EVENTS_ACCOUNT_ID,
            colorHex = "#F59E0B",
            isTwoWaySync = false,
            isEnabled = true,
            lastSyncedMillis = System.currentTimeMillis()
          )
        )
      }

      val startMillis: Long
      val endMillis: Long
      if (isAllDay) {
        startMillis = FilterEvaluator.startOfDay(dayStartMillis)
        endMillis = FilterEvaluator.endOfDay(dayStartMillis)
      } else {
        val cal = Calendar.getInstance().apply {
          timeInMillis = FilterEvaluator.startOfDay(dayStartMillis)
          set(Calendar.HOUR_OF_DAY, startHour.coerceIn(0, 23))
          set(Calendar.MINUTE, 0)
          set(Calendar.SECOND, 0)
          set(Calendar.MILLISECOND, 0)
        }
        startMillis = cal.timeInMillis
        endMillis = startMillis + durationMinutes.coerceIn(15, 720) * 60_000L
      }

      val trimmedLoc = location.trim()
      val trimmedNotes = notes.trim()
      val classified = CalendarEventClassifier.classify(
        title = trimmedTitle,
        description = trimmedNotes,
        location = trimmedLoc,
        isAllDay = isAllDay
      )
      val eventId = "local_evt_${UUID.randomUUID()}"
      val event = ExternalCalendarEvent(
        id = eventId,
        accountId = accountId,
        externalEventId = eventId,
        title = trimmedTitle,
        description = trimmedNotes,
        location = trimmedLoc,
        startMillis = startMillis,
        endMillis = endMillis,
        isAllDay = isAllDay,
        colorHex = "#F59E0B",
        isReadOnly = false,
        conferenceUrl = classified.conferenceUrl,
        category = category,
        responseStatus = CalendarResponseStatus.ACCEPTED,
        availability = CalendarAvailability.BUSY,
        isActionableCandidate = category == CalendarEventCategory.REMINDER_OR_DEADLINE ||
          classified.isActionableCandidate,
        updatedAtMillis = System.currentTimeMillis()
      )
      calendarRepository.upsertEvents(listOf(event))
      _syncBanner.value = "Added event \"$trimmedTitle\""
    }
  }

  fun syncFromAndroidCalendarProvider(context: Context, forceRestart: Boolean = false) {
    val readGranted = ContextCompat.checkSelfPermission(
      context,
      Manifest.permission.READ_CALENDAR
    ) == PackageManager.PERMISSION_GRANTED
    if (readGranted) {
      // The import runs in CalendarSyncWorker, not here: it survives the user leaving this screen
      // and reports its stage and percent complete through CalendarSyncProgressReporter.
      calendarSyncScheduler.requestImmediate(forceRestart = forceRestart)
      return
    }
    viewModelScope.launch {
      val hasEnabledIcs = try {
        calendarRepository.getExternalAccountsSnapshot()
          .any { it.isEnabled && !it.subscriptionUrl.isNullOrBlank() }
      } catch (cancelled: CancellationException) {
        throw cancelled
      } catch (_: Throwable) {
        false
      }
      if (hasEnabledIcs) {
        calendarSyncScheduler.requestImmediate(forceRestart = forceRestart)
        _syncBanner.value = "Syncing ICS feeds (grant Calendar permission for Google & Outlook)"
      } else {
        _syncBanner.value = "Calendar permission required to sync Google & Outlook calendars"
      }
    }
  }

  fun cancelSync() {
    calendarSyncScheduler.cancelImmediateSync()
  }

  fun retrySync(context: Context) {
    syncFromAndroidCalendarProvider(context, forceRestart = true)
  }

  fun onCalendarPermissionDenied() {
    viewModelScope.launch {
      val hasEnabledIcs = try {
        calendarRepository.getExternalAccountsSnapshot()
          .any { it.isEnabled && !it.subscriptionUrl.isNullOrBlank() }
      } catch (cancelled: CancellationException) {
        throw cancelled
      } catch (_: Throwable) {
        false
      }
      if (hasEnabledIcs) {
        calendarSyncScheduler.requestImmediate(forceRestart = false)
        _syncBanner.value = "Calendar permission denied — syncing ICS feeds only"
      } else {
        _syncBanner.value =
          "Calendar permission denied. Allow Calendar access in Settings to sync Google & Outlook calendars."
      }
    }
  }

  private data class CalendarDataBundle(
    val dedupResult: CalendarDeduplicationResult,
    val accounts: List<ExternalCalendarAccount>,
    val overrides: List<CalendarDedupOverride>
  )

  private data class CalBundle(
    val tasks: List<TaskItem>,
    val habits: List<Habit>,
    val countdowns: List<CountdownItem>,
    val calendarData: CalendarDataBundle
  )

  private data class UiFlags(
    val viewMode: CalendarViewMode,
    val selectedDateMillis: Long,
    val hideDeclinedEvents: Boolean,
    val suppressBlockerMirrors: Boolean,
    val isSyncing: Boolean,
    val syncBanner: String?,
    val syncProgress: CalendarSyncProgress?
  )

  private data class SyncFlags(
    val isSyncing: Boolean,
    val banner: String?,
    val progress: CalendarSyncProgress?
  )

  companion object {
    const val LOCAL_EVENTS_ACCOUNT_ID = "nyx_local_events"

    fun defaultProviderColor(providerType: CalendarProviderType): String = when (providerType) {
      CalendarProviderType.GOOGLE_CALENDAR -> "#4285F4"
      CalendarProviderType.OUTLOOK -> "#0078D4"
      CalendarProviderType.ICAL_SUBSCRIPTION -> "#8B5CF6"
      CalendarProviderType.CALDAV -> "#10B981"
      CalendarProviderType.LOCAL_ANDROID_PROVIDER -> "#6366F1"
    }

    fun providerLabel(providerType: CalendarProviderType): String = when (providerType) {
      CalendarProviderType.GOOGLE_CALENDAR -> "Google Calendar"
      CalendarProviderType.OUTLOOK -> "Outlook"
      CalendarProviderType.ICAL_SUBSCRIPTION -> "ICS"
      CalendarProviderType.CALDAV -> "CalDAV"
      CalendarProviderType.LOCAL_ANDROID_PROVIDER -> "Device"
    }

    fun shortProviderLabel(providerType: CalendarProviderType): String = when (providerType) {
      CalendarProviderType.GOOGLE_CALENDAR -> "Google"
      CalendarProviderType.OUTLOOK -> "Outlook"
      CalendarProviderType.ICAL_SUBSCRIPTION -> "ICS"
      CalendarProviderType.CALDAV -> "CalDAV"
      CalendarProviderType.LOCAL_ANDROID_PROVIDER -> "Device"
    }
  }
}
