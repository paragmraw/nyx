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
import com.nyx.core.domain.engine.CalendarDeduplicationEngine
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
import java.util.Locale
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
  val syncBanner: String? = null
)

@HiltViewModel
class CalendarViewModel @Inject constructor(
  private val taskRepository: TaskRepository,
  private val habitRepository: HabitRepository,
  private val countdownRepository: CountdownRepository,
  private val calendarRepository: CalendarRepository,
  @ApplicationContext private val appContext: Context
) : ViewModel() {

  private val _viewMode = MutableStateFlow(CalendarViewMode.MONTHLY)
  private val _selectedDateMillis = MutableStateFlow(FilterEvaluator.startOfDay(System.currentTimeMillis()))
  private val _syncBanner = MutableStateFlow<String?>(null)
  private val _isSyncing = MutableStateFlow(false)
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
    combine(_isSyncing, _syncBanner) { syncing, banner -> syncing to banner }
  ) { mode, selectedDate, hideDeclined, suppressBlockers, syncPair ->
    UiFlags(
      viewMode = mode,
      selectedDateMillis = selectedDate,
      hideDeclinedEvents = hideDeclined,
      suppressBlockerMirrors = suppressBlockers,
      isSyncing = syncPair.first,
      syncBanner = syncPair.second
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
      syncBanner = flags.syncBanner
    )
  }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), CalendarUiState())

  fun setViewMode(mode: CalendarViewMode) { _viewMode.value = mode }
  fun selectDate(dayStartMillis: Long) { _selectedDateMillis.value = FilterEvaluator.startOfDay(dayStartMillis) }
  fun toggleHideDeclined() { _hideDeclinedEvents.value = !_hideDeclinedEvents.value }
  fun dismissSyncBanner() { _syncBanner.value = null }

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

  /** Local midnight → the UTC midnight CalendarContract expects for all-day spans. */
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
      _isSyncing.value = true
      try {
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
        val syncResult = runCatching {
          calendarRepository.syncExternalCalendars(_viewMode.value)
        }
        _syncBanner.value = if (syncResult.isSuccess) {
          "Added & synced \"$trimmedName\""
        } else {
          "Added \"$trimmedName\" (sync pending)"
        }
      } finally {
        _isSyncing.value = false
      }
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

  fun syncFromAndroidCalendarProvider(context: Context) {
    if (ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CALENDAR) != PackageManager.PERMISSION_GRANTED) {
      _syncBanner.value = "Calendar permission required to sync device calendars"
      return
    }
    viewModelScope.launch {
      _isSyncing.value = true
      try {
        val summary = withContext(Dispatchers.IO) {
          val now = System.currentTimeMillis()
          val windowStart = now - 30L * DAY_MILLIS
          val windowEnd = now + 90L * DAY_MILLIS

          val existingById = calendarRepository.observeExternalAccounts()
            .firstOrNull()
            .orEmpty()
            .associateBy { it.id }

          val discoveredAccounts = LinkedHashMap<String, ExternalCalendarAccount>()
          val providerCalIdToAccountId = HashMap<Long, String>()

          val calProjection = arrayOf(
            CalendarContract.Calendars._ID,
            CalendarContract.Calendars.CALENDAR_DISPLAY_NAME,
            CalendarContract.Calendars.ACCOUNT_NAME,
            CalendarContract.Calendars.ACCOUNT_TYPE,
            CalendarContract.Calendars.CALENDAR_COLOR,
            CalendarContract.Calendars.IS_PRIMARY
          )

          runCatching {
            context.contentResolver.query(
              CalendarContract.Calendars.CONTENT_URI,
              calProjection,
              null,
              null,
              null
            )?.use { cursor ->
              while (cursor.moveToNext()) {
                val calId = cursor.getLong(0)
                val displayName = cursor.getString(1)?.takeIf { it.isNotBlank() } ?: "Calendar $calId"
                val accountName = cursor.getString(2).orEmpty()
                val accountType = cursor.getString(3).orEmpty()
                val colorInt = if (!cursor.isNull(4)) cursor.getInt(4) else null
                val isPrimary = !cursor.isNull(5) && cursor.getInt(5) == 1

                val providerType = classifyProviderType(accountType, accountName)
                val accountId = "device_$calId"
                val existing = existingById[accountId] ?: existingById["android_cal_$calId"]
                val colorHex = colorInt?.let { String.format(Locale.US, "#%06X", 0xFFFFFF and it) }
                  ?: existing?.colorHex
                  ?: defaultProviderColor(providerType)

                val account = ExternalCalendarAccount(
                  id = accountId,
                  providerType = providerType,
                  displayName = displayName,
                  accountIdentifier = accountName.ifBlank { accountId },
                  colorHex = colorHex,
                  isTwoWaySync = false,
                  isEnabled = existing?.isEnabled ?: true,
                  lastSyncedMillis = now,
                  externalCalendarId = calId.toString(),
                  accountEmail = accountName.takeIf { it.contains("@") },
                  isPrimary = isPrimary,
                  syncStatusMessage = "Synced from device"
                )
                discoveredAccounts[accountId] = account
                providerCalIdToAccountId[calId] = accountId
                calendarRepository.upsertAccount(account)
              }
            }
          }

          val eventsByAccount = HashMap<String, MutableList<ExternalCalendarEvent>>()
          discoveredAccounts.keys.forEach { eventsByAccount[it] = mutableListOf() }

          val instancesBuilder = CalendarContract.Instances.CONTENT_URI.buildUpon()
          ContentUris.appendId(instancesBuilder, windowStart)
          ContentUris.appendId(instancesBuilder, windowEnd)

          val instancesProjection = arrayOf(
            CalendarContract.Instances.CALENDAR_ID,
            CalendarContract.Instances.EVENT_ID,
            CalendarContract.Instances.TITLE,
            CalendarContract.Instances.DESCRIPTION,
            CalendarContract.Instances.EVENT_LOCATION,
            CalendarContract.Instances.BEGIN,
            CalendarContract.Instances.END,
            CalendarContract.Instances.ALL_DAY,
            CalendarContract.Instances.UID_2445,
            CalendarContract.Instances.ORGANIZER,
            CalendarContract.Instances.AVAILABILITY,
            CalendarContract.Instances.SELF_ATTENDEE_STATUS,
            CalendarContract.Instances.DISPLAY_COLOR
          )

          var totalSynced = 0
          runCatching {
            context.contentResolver.query(
              instancesBuilder.build(),
              instancesProjection,
              null,
              null,
              "${CalendarContract.Instances.BEGIN} ASC"
            )?.use { cursor ->
              while (cursor.moveToNext() && totalSynced < MAX_IMPORTED_INSTANCES) {
                val calId = cursor.getLong(0)
                val accountId = providerCalIdToAccountId[calId] ?: continue
                val account = discoveredAccounts[accountId]
                val eventId = cursor.getString(1) ?: UUID.randomUUID().toString()
                val title = cursor.getString(2)?.takeIf { it.isNotBlank() } ?: "(No title)"
                val desc = cursor.getString(3).orEmpty()
                val loc = cursor.getString(4).orEmpty()
                val begin = cursor.getLong(5)
                val rawEnd = cursor.getLong(6)
                val allDay = !cursor.isNull(7) && cursor.getInt(7) == 1
                val iCalUid = if (!cursor.isNull(8)) cursor.getString(8)?.takeIf { it.isNotBlank() } else null
                val organizer = if (!cursor.isNull(9)) cursor.getString(9)?.takeIf { it.isNotBlank() } else null
                val availabilityRaw = if (!cursor.isNull(10)) cursor.getInt(10) else CalendarContract.Events.AVAILABILITY_BUSY
                val responseRaw = if (!cursor.isNull(11)) cursor.getInt(11) else CalendarContract.Attendees.ATTENDEE_STATUS_NONE
                val displayColor = if (!cursor.isNull(12)) {
                  String.format(Locale.US, "#%06X", 0xFFFFFF and cursor.getInt(12))
                } else {
                  account?.colorHex ?: "#6366F1"
                }

                val effectiveEnd = if (rawEnd > begin) rawEnd else if (allDay) begin + DAY_MILLIS else begin + 3_600_000L
                val (startMillis, endMillis) = if (allDay) {
                  val utcCal = Calendar.getInstance(java.util.TimeZone.getTimeZone("UTC")).apply {
                    timeInMillis = begin
                  }
                  val year = utcCal.get(Calendar.YEAR)
                  val month = utcCal.get(Calendar.MONTH)
                  val dayOfMonth = utcCal.get(Calendar.DAY_OF_MONTH)
                  val daySpan = (((effectiveEnd - begin).coerceAtLeast(DAY_MILLIS) + DAY_MILLIS / 2L) / DAY_MILLIS)
                    .toInt()
                    .coerceAtLeast(1)
                  val localStart = Calendar.getInstance().apply {
                    clear()
                    set(year, month, dayOfMonth, 0, 0, 0)
                    set(Calendar.MILLISECOND, 0)
                  }.timeInMillis
                  val localEnd = Calendar.getInstance().apply {
                    clear()
                    set(year, month, dayOfMonth + daySpan - 1, 23, 59, 59)
                    set(Calendar.MILLISECOND, 999)
                  }.timeInMillis
                  localStart to localEnd
                } else {
                  begin to effectiveEnd
                }
                val classification = CalendarEventClassifier.classify(
                  title = title,
                  description = desc,
                  location = loc,
                  isAllDay = allDay,
                  organizerEmail = organizer
                )

                val mappedEvent = ExternalCalendarEvent(
                  id = "${accountId}_${eventId}_$startMillis",
                  accountId = accountId,
                  externalEventId = eventId,
                  title = title,
                  description = desc,
                  location = loc,
                  startMillis = startMillis,
                  endMillis = endMillis,
                  isAllDay = allDay,
                  colorHex = displayColor,
                  isReadOnly = true,
                  iCalUid = iCalUid,
                  organizerEmail = organizer,
                  conferenceUrl = classification.conferenceUrl,
                  category = classification.category,
                  responseStatus = mapResponseStatus(responseRaw),
                  availability = mapAvailability(availabilityRaw),
                  isActionableCandidate = classification.isActionableCandidate,
                  updatedAtMillis = now
                )
                eventsByAccount.getOrPut(accountId) { mutableListOf() }.add(mappedEvent)
                totalSynced += 1
              }
            }
          }

          val existingLinkedEvents = calendarRepository.observeExternalEvents(0L, Long.MAX_VALUE)
            .firstOrNull()
            .orEmpty()
            .filter { !it.linkedTaskId.isNullOrBlank() }

          eventsByAccount.forEach { (accountId, events) ->
            val prevForAccount = existingLinkedEvents.filter { it.accountId == accountId }
            val byExternalId = HashMap<String, String>()
            val byUid = HashMap<String, String>()
            for (prev in prevForAccount) {
              val tid = prev.linkedTaskId ?: continue
              if (prev.externalEventId.isNotBlank()) byExternalId[prev.externalEventId] = tid
              prev.iCalUid?.trim()?.lowercase(Locale.US)?.takeIf { it.isNotEmpty() }?.let { byUid[it] = tid }
            }
            val reconciled = events.map { ev ->
              val tid = byExternalId[ev.externalEventId]
                ?: ev.iCalUid?.trim()?.lowercase(Locale.US)?.let { byUid[it] }
              if (tid == null) {
                ev
              } else {
                val task = taskRepository.observeTaskById(tid).firstOrNull()
                if (task != null && task.status == TaskStatus.ACTIVE) {
                  val nextDur = if (ev.isAllDay) null else {
                    ((ev.endMillis - ev.startMillis) / 60_000L).toInt().coerceAtLeast(15)
                  }
                  if (
                    task.startMillis != ev.startMillis ||
                    task.dueMillis != ev.endMillis ||
                    task.isAllDay != ev.isAllDay ||
                    task.title != ev.title
                  ) {
                    taskRepository.upsertTask(
                      task.copy(
                        title = ev.title,
                        startMillis = ev.startMillis,
                        dueMillis = ev.endMillis,
                        durationMinutes = nextDur,
                        isAllDay = ev.isAllDay
                      )
                    )
                  }
                }
                ev.copy(linkedTaskId = tid)
              }
            }
            calendarRepository.replaceEventsForAccount(accountId, reconciled)
          }

          // Retire legacy/duplicate device calendar accounts so events are not stored twice.
          existingById.keys
            .filter { id -> id == "android_local_calendar" || id.startsWith("android_cal_") }
            .forEach { legacyId ->
              runCatching { calendarRepository.deleteAccount(legacyId) }
            }

          runCatching { calendarRepository.syncExternalCalendars(_viewMode.value) }

          val allImportedEvents = eventsByAccount.values.flatten()
          val dedupCount = runCatching {
            calendarRepository.observeMergedEvents(windowStart, windowEnd).firstOrNull()?.suppressedCount
          }.getOrNull() ?: CalendarDeduplicationEngine.deduplicate(
            events = allImportedEvents,
            accountsById = discoveredAccounts
          ).suppressedCount

          SyncSummary(
            syncedEvents = totalSynced,
            calendarCount = discoveredAccounts.size,
            deduplicatedCount = dedupCount
          )
        }

        _syncBanner.value = buildString {
          append("Synced ${summary.syncedEvents} events across ${summary.calendarCount} calendar(s)")
          if (summary.deduplicatedCount > 0) {
            append(" (${summary.deduplicatedCount} duplicates merged)")
          }
        }
      } finally {
        _isSyncing.value = false
      }
    }
  }

  private fun classifyProviderType(accountType: String, accountName: String): CalendarProviderType {
    val typeLower = accountType.lowercase(Locale.US)
    val nameLower = accountName.lowercase(Locale.US)
    return when {
      // Check Exchange/Outlook/ActiveSync before Google so com.google.android.gm.exchange maps to OUTLOOK.
      typeLower.contains("exchange") ||
        typeLower.contains("outlook") ||
        typeLower.contains("microsoft") ||
        typeLower.contains("office") ||
        typeLower.contains("hotmail") ||
        typeLower.contains("activesync") ||
        typeLower.contains("eas") ||
        nameLower.endsWith("@outlook.com") ||
        nameLower.endsWith("@hotmail.com") ||
        nameLower.endsWith("@live.com") ->
        CalendarProviderType.OUTLOOK
      typeLower.contains("google") || nameLower.endsWith("@gmail.com") || nameLower.endsWith("@googlemail.com") ->
        CalendarProviderType.GOOGLE_CALENDAR
      else -> CalendarProviderType.LOCAL_ANDROID_PROVIDER
    }
  }

  private fun mapAvailability(raw: Int): CalendarAvailability = when (raw) {
    CalendarContract.Events.AVAILABILITY_FREE -> CalendarAvailability.FREE
    CalendarContract.Events.AVAILABILITY_TENTATIVE -> CalendarAvailability.TENTATIVE
    else -> CalendarAvailability.BUSY
  }

  private fun mapResponseStatus(raw: Int): CalendarResponseStatus = when (raw) {
    CalendarContract.Attendees.ATTENDEE_STATUS_ACCEPTED -> CalendarResponseStatus.ACCEPTED
    CalendarContract.Attendees.ATTENDEE_STATUS_DECLINED -> CalendarResponseStatus.DECLINED
    CalendarContract.Attendees.ATTENDEE_STATUS_TENTATIVE -> CalendarResponseStatus.TENTATIVE
    CalendarContract.Attendees.ATTENDEE_STATUS_INVITED -> CalendarResponseStatus.NEEDS_ACTION
    else -> CalendarResponseStatus.NONE
  }

  private data class SyncSummary(
    val syncedEvents: Int,
    val calendarCount: Int,
    val deduplicatedCount: Int
  )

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
    val syncBanner: String?
  )

  companion object {
    const val LOCAL_EVENTS_ACCOUNT_ID = "nyx_local_events"
    private const val DAY_MILLIS = 86_400_000L
    private const val MAX_IMPORTED_INSTANCES = 500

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
