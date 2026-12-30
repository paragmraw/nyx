package com.nyx.core.sync.calendar

import android.Manifest
import android.content.ContentUris
import android.content.Context
import android.content.pm.PackageManager
import android.database.Cursor
import android.provider.CalendarContract
import androidx.core.content.ContextCompat
import com.nyx.core.domain.engine.CalendarEventClassifier
import com.nyx.core.domain.engine.IcsCalendarParser
import com.nyx.core.domain.model.CalendarAvailability
import com.nyx.core.domain.model.CalendarProviderType
import com.nyx.core.domain.model.CalendarResponseStatus
import com.nyx.core.domain.model.ExternalCalendarAccount
import com.nyx.core.domain.model.ExternalCalendarEvent
import com.nyx.core.domain.model.TaskStatus
import com.nyx.core.domain.repository.CalendarRepository
import com.nyx.core.domain.repository.TaskRepository
import com.nyx.core.network.api.AuthenticationRequiredException
import com.nyx.core.network.auth.SessionStore
import com.nyx.core.network.calendar.CalendarAccountSyncDto
import com.nyx.core.network.calendar.CalendarEventSyncDto
import com.nyx.core.network.calendar.CalendarSyncApi
import com.nyx.core.network.calendar.CalendarSyncPushRequestDto
import dagger.hilt.android.qualifiers.ApplicationContext
import java.util.Calendar
import java.util.Locale
import java.util.TimeZone
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext

data class CalendarSyncSummary(
  val accountsDiscovered: Int,
  val eventsImported: Int,
  val icsFeedsSynced: Int,
  val duplicatesCancelled: Int,
  val errors: List<String>
)

@Singleton
class DeviceCalendarSyncService internal constructor(
  private val calendarRepository: CalendarRepository,
  private val calendarSyncApi: CalendarSyncApi?,
  private val context: Context,
  private val sessionStore: SessionStore?,
  private val taskRepository: TaskRepository? = null,
  private val progressReporter: CalendarSyncProgressReporter? = null,
  private val clockMillis: () -> Long
) {

  @Inject
  constructor(
    calendarRepository: CalendarRepository,
    calendarSyncApi: CalendarSyncApi,
    sessionStore: SessionStore,
    taskRepository: TaskRepository,
    progressReporter: CalendarSyncProgressReporter,
    @ApplicationContext context: Context
  ) : this(
    calendarRepository = calendarRepository,
    calendarSyncApi = calendarSyncApi,
    context = context,
    sessionStore = sessionStore,
    taskRepository = taskRepository,
    progressReporter = progressReporter,
    clockMillis = System::currentTimeMillis
  )

  constructor(
    calendarRepository: CalendarRepository,
    calendarSyncApi: CalendarSyncApi? = null,
    context: Context
  ) : this(
    calendarRepository = calendarRepository,
    calendarSyncApi = calendarSyncApi,
    context = context,
    sessionStore = null,
    taskRepository = null,
    clockMillis = System::currentTimeMillis
  )

  suspend fun syncAll(pushToCloud: Boolean = false): CalendarSyncSummary = withContext(Dispatchers.IO) {
    val nowMillis = clockMillis()
    val windowStartMillis = nowMillis - THIRTY_DAYS_MS
    val windowEndMillis = nowMillis + NINETY_DAYS_MS
    val errors = mutableListOf<String>()
    val emitter = CalendarSyncProgressEmitter(
      startedAtMillis = nowMillis,
      nowMillis = clockMillis,
      sink = { snapshot -> progressReporter?.publish(snapshot) }
    )

    var accountsDiscovered = 0
    var eventsImported = 0
    var icsFeedsSynced = 0

    emitter.enterStage(CalendarSyncStage.DISCOVERING_CALENDARS)

    val existingAccountsById = calendarRepository.observeExternalAccounts()
      .first()
      .associateBy { it.id }

    val hasPermission = ContextCompat.checkSelfPermission(
      context,
      Manifest.permission.READ_CALENDAR
    ) == PackageManager.PERMISSION_GRANTED

    if (!hasPermission) {
      errors += "Calendar permission (READ_CALENDAR) not granted; skipped device calendar import."
      emitter.noteError()
    } else {
      try {
        val discoveredAccounts = queryDeviceCalendars(existingAccountsById, nowMillis)
        accountsDiscovered = discoveredAccounts.size
        emitter.enterStage(
          CalendarSyncStage.IMPORTING_DEVICE_CALENDARS,
          itemCount = discoveredAccounts.count { it.isEnabled }
        )

        for (account in discoveredAccounts) {
          calendarRepository.upsertAccount(account)
          if (!account.isEnabled) continue
          val externalCalId = account.externalCalendarId?.toLongOrNull() ?: continue
          emitter.itemStarted(account.displayName)
          try {
            val events = queryInstancesForCalendar(
              calendarId = externalCalId,
              account = account,
              windowStartMillis = windowStartMillis,
              windowEndMillis = windowEndMillis,
              nowMillis = nowMillis
            )
            val reconciled = reconcileLinkedEventsAndTasks(
              calendarRepository = calendarRepository,
              taskRepository = taskRepository,
              accountId = account.id,
              incomingEvents = events
            )
            calendarRepository.replaceEventsForAccount(account.id, reconciled)
            eventsImported += reconciled.size
            calendarRepository.upsertAccount(
              account.copy(
                lastSyncedMillis = nowMillis,
                syncStatusMessage = "Synced ${reconciled.size} events"
              )
            )
            emitter.itemFinished(eventsDelta = reconciled.size)
          } catch (cancelled: CancellationException) {
            throw cancelled
          } catch (error: Throwable) {
            val msg = "Failed to import ${account.displayName}: ${error.message ?: error::class.simpleName}"
            errors += msg
            calendarRepository.upsertAccount(
              account.copy(syncStatusMessage = msg)
            )
            emitter.itemFinished(failed = true)
          }
        }

        // Retire legacy/duplicate device calendar accounts so events are not stored twice.
        existingAccountsById.keys
          .filter { id -> id == LEGACY_ANDROID_ACCOUNT_ID || id.startsWith(LEGACY_ANDROID_CAL_PREFIX) }
          .forEach { legacyId ->
            runCatching { calendarRepository.deleteAccount(legacyId) }
          }
      } catch (cancelled: CancellationException) {
        throw cancelled
      } catch (error: Throwable) {
        errors += "Device calendar discovery failed: ${error.message ?: error::class.simpleName}"
        emitter.noteError()
      }
    }

    val allAccounts = calendarRepository.observeExternalAccounts().first()
    val icsAccounts = allAccounts.filter { it.isEnabled && !it.subscriptionUrl.isNullOrBlank() }
    emitter.enterStage(CalendarSyncStage.SYNCING_ICS_FEEDS, itemCount = icsAccounts.size)
    for (account in icsAccounts) {
      val url = account.subscriptionUrl?.trim().orEmpty()
      val api = calendarSyncApi
      emitter.itemStarted(account.displayName)
      if (api == null) {
        val msg = "ICS sync unavailable for ${account.displayName}: network API not configured."
        errors += msg
        calendarRepository.upsertAccount(account.copy(syncStatusMessage = msg))
        emitter.itemFinished(failed = true)
        continue
      }
      try {
        val result = api.fetchIcsFeed(url)
        val icsContent = result.getOrElse { throw it }
        val parsedEvents = IcsCalendarParser.parse(
          icsContent = icsContent,
          accountId = account.id,
          windowStartMillis = windowStartMillis,
          windowEndMillis = windowEndMillis,
          defaultColorHex = account.colorHex
        ).map { it.copy(updatedAtMillis = nowMillis) }
        val reconciled = reconcileLinkedEventsAndTasks(
          calendarRepository = calendarRepository,
          taskRepository = taskRepository,
          accountId = account.id,
          incomingEvents = parsedEvents
        )
        calendarRepository.replaceEventsForAccount(account.id, reconciled)
        icsFeedsSynced++
        eventsImported += reconciled.size
        calendarRepository.upsertAccount(
          account.copy(
            lastSyncedMillis = nowMillis,
            syncStatusMessage = "Synced ${reconciled.size} events"
          )
        )
        emitter.itemFinished(eventsDelta = reconciled.size)
      } catch (cancelled: CancellationException) {
        throw cancelled
      } catch (error: Throwable) {
        val msg = "ICS sync failed for ${account.displayName}: ${error.message ?: error::class.simpleName}"
        errors += msg
        calendarRepository.upsertAccount(account.copy(syncStatusMessage = msg))
        emitter.itemFinished(failed = true)
      }
    }

    emitter.enterStage(CalendarSyncStage.MERGING_DUPLICATES)
    val dedupResult = calendarRepository.observeMergedEvents(windowStartMillis, windowEndMillis).first()
    val duplicatesCancelled = dedupResult.suppressedCount

    if (pushToCloud && calendarSyncApi != null) {
      emitter.enterStage(CalendarSyncStage.PUSHING_TO_CLOUD)
      val isSignedIn = if (sessionStore != null) {
        runCatching { sessionStore.readTokens() != null }.getOrDefault(false)
      } else {
        true
      }
      if (isSignedIn) {
        try {
          val refreshedAccounts = calendarRepository.observeExternalAccounts().first()
          val normalizedEvents = dedupResult.mergedEvents.flatMap { group ->
            listOf(group.primary) + group.duplicates
          }
          val request = CalendarSyncPushRequestDto(
            accounts = refreshedAccounts.map { it.toSyncDto() },
            events = normalizedEvents.map { it.toSyncDto() },
            syncedAtMillis = nowMillis
          )
          calendarSyncApi.pushSync(request)
        } catch (cancelled: CancellationException) {
          throw cancelled
        } catch (_: AuthenticationRequiredException) {
          // Local sync remains successful when the user is signed out.
        } catch (error: Throwable) {
          errors += "Cloud calendar push failed: ${error.message ?: error::class.simpleName}"
        }
      }
    }

    val summary = CalendarSyncSummary(
      accountsDiscovered = accountsDiscovered,
      eventsImported = eventsImported,
      icsFeedsSynced = icsFeedsSynced,
      duplicatesCancelled = duplicatesCancelled,
      errors = errors
    )
    emitter.finish(summary)
    summary
  }

  private fun queryDeviceCalendars(
    existingAccountsById: Map<String, ExternalCalendarAccount>,
    nowMillis: Long
  ): List<ExternalCalendarAccount> {
    val projection = arrayOf(
      CalendarContract.Calendars._ID,
      CalendarContract.Calendars.ACCOUNT_NAME,
      CalendarContract.Calendars.ACCOUNT_TYPE,
      CalendarContract.Calendars.CALENDAR_DISPLAY_NAME,
      CalendarContract.Calendars.CALENDAR_COLOR,
      CalendarContract.Calendars.VISIBLE,
      CalendarContract.Calendars.IS_PRIMARY
    )

    val discovered = mutableListOf<ExternalCalendarAccount>()
    context.contentResolver.query(
      CalendarContract.Calendars.CONTENT_URI,
      projection,
      null,
      null,
      null
    )?.use { cursor ->
      while (cursor.moveToNext()) {
        val calendarId = cursor.getLongOrNull(CalendarContract.Calendars._ID) ?: continue
        val accountName = cursor.getStringOrNull(CalendarContract.Calendars.ACCOUNT_NAME).orEmpty()
        val accountType = cursor.getStringOrNull(CalendarContract.Calendars.ACCOUNT_TYPE)
        val displayName = cursor.getStringOrNull(CalendarContract.Calendars.CALENDAR_DISPLAY_NAME)
          ?.takeIf { it.isNotBlank() }
          ?: accountName.ifBlank { "Calendar $calendarId" }
        val colorInt = cursor.getIntOrNull(CalendarContract.Calendars.CALENDAR_COLOR)
        val visible = (cursor.getIntOrNull(CalendarContract.Calendars.VISIBLE) ?: 1) == 1
        val isPrimary = (cursor.getIntOrNull(CalendarContract.Calendars.IS_PRIMARY) ?: 0) == 1

        val id = "device_$calendarId"
        val existing = existingAccountsById[id]
          ?: existingAccountsById["$LEGACY_ANDROID_CAL_PREFIX$calendarId"]
        val provider = classifyProvider(accountType, accountName)
        val colorHex = colorInt?.let(::toHexColor) ?: existing?.colorHex ?: DEFAULT_COLOR_HEX
        val accountEmail = accountName.trim().takeIf { it.contains('@') }

        discovered += ExternalCalendarAccount(
          id = id,
          providerType = provider,
          displayName = displayName,
          accountIdentifier = accountName.ifBlank { calendarId.toString() },
          subscriptionUrl = existing?.subscriptionUrl,
          colorHex = colorHex,
          isTwoWaySync = existing?.isTwoWaySync ?: true,
          isEnabled = existing?.isEnabled ?: visible,
          lastSyncedMillis = existing?.lastSyncedMillis ?: nowMillis,
          externalCalendarId = calendarId.toString(),
          accountEmail = accountEmail,
          isPrimary = isPrimary,
          syncStatusMessage = existing?.syncStatusMessage
        )
      }
    }
    return discovered
  }

  private fun queryInstancesForCalendar(
    calendarId: Long,
    account: ExternalCalendarAccount,
    windowStartMillis: Long,
    windowEndMillis: Long,
    nowMillis: Long
  ): List<ExternalCalendarEvent> {
    val uriBuilder = CalendarContract.Instances.CONTENT_URI.buildUpon()
    ContentUris.appendId(uriBuilder, windowStartMillis)
    ContentUris.appendId(uriBuilder, windowEndMillis)

    val projection = arrayOf(
      CalendarContract.Instances.BEGIN,
      CalendarContract.Instances.END,
      CalendarContract.Instances.EVENT_ID,
      CalendarContract.Instances.CALENDAR_ID,
      CalendarContract.Instances.TITLE,
      CalendarContract.Instances.DESCRIPTION,
      CalendarContract.Instances.EVENT_LOCATION,
      CalendarContract.Instances.ALL_DAY,
      CalendarContract.Instances.UID_2445,
      CalendarContract.Instances.ORGANIZER,
      CalendarContract.Instances.AVAILABILITY,
      CalendarContract.Instances.SELF_ATTENDEE_STATUS,
      CalendarContract.Instances.DISPLAY_COLOR
    )

    val events = mutableListOf<ExternalCalendarEvent>()
    context.contentResolver.query(
      uriBuilder.build(),
      projection,
      "${CalendarContract.Instances.CALENDAR_ID} = ?",
      arrayOf(calendarId.toString()),
      "${CalendarContract.Instances.BEGIN} ASC"
    )?.use { cursor ->
      while (cursor.moveToNext()) {
        val beginMillis = cursor.getLongOrNull(CalendarContract.Instances.BEGIN) ?: continue
        val rawEventId = cursor.getLongOrNull(CalendarContract.Instances.EVENT_ID)?.toString() ?: continue
        val title = cursor.getStringOrNull(CalendarContract.Instances.TITLE).orEmpty().ifBlank { "(No title)" }
        val description = cursor.getStringOrNull(CalendarContract.Instances.DESCRIPTION).orEmpty()
        val location = cursor.getStringOrNull(CalendarContract.Instances.EVENT_LOCATION).orEmpty()
        val isAllDay = (cursor.getIntOrNull(CalendarContract.Instances.ALL_DAY) ?: 0) == 1
        val iCalUid = cursor.getStringOrNull(CalendarContract.Instances.UID_2445)?.trim()?.takeIf { it.isNotEmpty() }
        val organizerEmail = cursor.getStringOrNull(CalendarContract.Instances.ORGANIZER)?.trim()?.takeIf { it.isNotEmpty() }
        val availability = mapAvailability(cursor.getIntOrNull(CalendarContract.Instances.AVAILABILITY))
        val responseStatus = mapResponseStatus(cursor.getIntOrNull(CalendarContract.Instances.SELF_ATTENDEE_STATUS))
        val displayColor = cursor.getIntOrNull(CalendarContract.Instances.DISPLAY_COLOR)?.let(::toHexColor) ?: account.colorHex
        val rawEndMillis = cursor.getLongOrNull(CalendarContract.Instances.END)
          ?: if (isAllDay) beginMillis + DAY_MS else beginMillis + DEFAULT_EVENT_DURATION_MS
        val (normalizedStart, normalizedEnd) = if (isAllDay) {
          normalizeAllDayToLocalRange(beginMillis, rawEndMillis)
        } else {
          beginMillis to (if (rawEndMillis > beginMillis) rawEndMillis else beginMillis + DEFAULT_EVENT_DURATION_MS)
        }

        val classification = CalendarEventClassifier.classify(
          title = title,
          description = description,
          location = location,
          isAllDay = isAllDay,
          organizerEmail = organizerEmail
        )

        events += ExternalCalendarEvent(
          id = "${account.id}_${rawEventId}_$normalizedStart",
          accountId = account.id,
          externalEventId = rawEventId,
          title = title,
          description = description,
          location = location,
          startMillis = normalizedStart,
          endMillis = normalizedEnd,
          isAllDay = isAllDay,
          colorHex = displayColor,
          isReadOnly = !account.isTwoWaySync,
          iCalUid = iCalUid,
          organizerEmail = organizerEmail,
          attendeeCount = 0,
          conferenceUrl = classification.conferenceUrl,
          category = classification.category,
          responseStatus = responseStatus,
          availability = availability,
          isActionableCandidate = classification.isActionableCandidate,
          updatedAtMillis = nowMillis
        )
      }
    }
    return events
  }

  private fun mapAvailability(raw: Int?): CalendarAvailability = when (raw) {
    CalendarContract.Events.AVAILABILITY_FREE -> CalendarAvailability.FREE
    CalendarContract.Events.AVAILABILITY_TENTATIVE -> CalendarAvailability.TENTATIVE
    CalendarContract.Events.AVAILABILITY_BUSY -> CalendarAvailability.BUSY
    else -> CalendarAvailability.BUSY
  }

  private fun mapResponseStatus(raw: Int?): CalendarResponseStatus = when (raw) {
    CalendarContract.Attendees.ATTENDEE_STATUS_ACCEPTED -> CalendarResponseStatus.ACCEPTED
    CalendarContract.Attendees.ATTENDEE_STATUS_TENTATIVE -> CalendarResponseStatus.TENTATIVE
    CalendarContract.Attendees.ATTENDEE_STATUS_DECLINED -> CalendarResponseStatus.DECLINED
    CalendarContract.Attendees.ATTENDEE_STATUS_INVITED -> CalendarResponseStatus.NEEDS_ACTION
    else -> CalendarResponseStatus.NONE
  }

  private fun toHexColor(colorInt: Int): String =
    String.format(Locale.US, "#%06X", 0xFFFFFF and colorInt)

  private fun Cursor.getStringOrNull(columnName: String): String? {
    val index = getColumnIndex(columnName)
    if (index < 0 || isNull(index)) return null
    return getString(index)
  }

  private fun Cursor.getLongOrNull(columnName: String): Long? {
    val index = getColumnIndex(columnName)
    if (index < 0 || isNull(index)) return null
    return getLong(index)
  }

  private fun Cursor.getIntOrNull(columnName: String): Int? {
    val index = getColumnIndex(columnName)
    if (index < 0 || isNull(index)) return null
    return getInt(index)
  }

  private fun ExternalCalendarAccount.toSyncDto() = CalendarAccountSyncDto(
    id = id,
    providerType = providerType.name,
    displayName = displayName,
    accountIdentifier = accountIdentifier,
    accountEmail = accountEmail,
    colorHex = colorHex,
    isPrimary = isPrimary,
    isEnabled = isEnabled,
    isTwoWaySync = isTwoWaySync,
    lastSyncedMillis = lastSyncedMillis,
    externalCalendarId = externalCalendarId,
    syncStatusMessage = syncStatusMessage
  )

  private fun ExternalCalendarEvent.toSyncDto() = CalendarEventSyncDto(
    id = id,
    accountId = accountId,
    externalEventId = externalEventId,
    title = title,
    description = description,
    location = location,
    startMillis = startMillis,
    endMillis = endMillis,
    isAllDay = isAllDay,
    colorHex = colorHex,
    isReadOnly = isReadOnly,
    iCalUid = iCalUid,
    organizerEmail = organizerEmail,
    attendeeCount = attendeeCount,
    conferenceUrl = conferenceUrl,
    category = category.name,
    responseStatus = responseStatus.name,
    availability = availability.name,
    isActionableCandidate = isActionableCandidate,
    linkedTaskId = linkedTaskId,
    dedupGroupId = dedupGroupId,
    isDuplicateSuppressed = isDuplicateSuppressed,
    updatedAtMillis = updatedAtMillis
  )

  companion object {
    private const val DAY_MS = 86_400_000L
    private const val HALF_DAY_MS = 43_200_000L
    private const val THIRTY_DAYS_MS = 30L * DAY_MS
    private const val NINETY_DAYS_MS = 90L * DAY_MS
    private const val DEFAULT_EVENT_DURATION_MS = 60L * 60_000L
    private const val DEFAULT_COLOR_HEX = "#6366F1"
    private const val LEGACY_ANDROID_ACCOUNT_ID = "android_local_calendar"
    private const val LEGACY_ANDROID_CAL_PREFIX = "android_cal_"

    /**
     * CalendarContract stores all-day event timestamps at UTC midnight (e.g. Dec 24 00:00Z to
     * Dec 25 00:00Z). Convert those calendar dates to local midnight..23:59:59.999 so positive
     * timezone offsets (like IST UTC+05:30) never bleed Dec 24 events into Dec 25.
     */
    fun normalizeAllDayToLocalRange(
      beginUtcMillis: Long,
      endUtcMillis: Long,
      timeZone: TimeZone = TimeZone.getDefault()
    ): Pair<Long, Long> {
      val utcCal = Calendar.getInstance(TimeZone.getTimeZone("UTC")).apply {
        timeInMillis = beginUtcMillis
      }
      val year = utcCal.get(Calendar.YEAR)
      val month = utcCal.get(Calendar.MONTH)
      val dayOfMonth = utcCal.get(Calendar.DAY_OF_MONTH)
      val rawDuration = (endUtcMillis - beginUtcMillis).coerceAtLeast(DAY_MS)
      val daySpan = ((rawDuration + HALF_DAY_MS) / DAY_MS).toInt().coerceAtLeast(1)

      val localStartCal = Calendar.getInstance(timeZone).apply {
        clear()
        set(year, month, dayOfMonth, 0, 0, 0)
        set(Calendar.MILLISECOND, 0)
      }
      val localEndCal = Calendar.getInstance(timeZone).apply {
        clear()
        set(year, month, dayOfMonth + daySpan - 1, 23, 59, 59)
        set(Calendar.MILLISECOND, 999)
      }
      return localStartCal.timeInMillis to localEndCal.timeInMillis
    }

    /**
     * Preserves `linkedTaskId` across full account event replacements (matching by `externalEventId`
     * or normalized `iCalUid`) and propagates external schedule/title changes into active linked
     * Nyx tasks so reschedules made in Google/Outlook Calendar reflect inside Nyx.
     */
    suspend fun reconcileLinkedEventsAndTasks(
      calendarRepository: CalendarRepository,
      taskRepository: TaskRepository?,
      accountId: String,
      incomingEvents: List<ExternalCalendarEvent>
    ): List<ExternalCalendarEvent> {
      val existingLinked = runCatching {
        calendarRepository.observeExternalEvents(0L, Long.MAX_VALUE).first()
      }.getOrDefault(emptyList())
        .filter { it.accountId == accountId && !it.linkedTaskId.isNullOrBlank() }

      if (existingLinked.isEmpty()) return incomingEvents

      val byExternalId = HashMap<String, String>()
      val byNormalizedUid = HashMap<String, String>()
      for (prev in existingLinked) {
        val taskId = prev.linkedTaskId ?: continue
        if (prev.externalEventId.isNotBlank()) byExternalId[prev.externalEventId] = taskId
        val normUid = prev.iCalUid?.trim()?.lowercase(Locale.US)?.takeIf { it.isNotEmpty() }
        if (normUid != null) byNormalizedUid[normUid] = taskId
      }

      return incomingEvents.map { incoming ->
        val matchedTaskId = incoming.linkedTaskId?.takeIf { it.isNotBlank() }
          ?: byExternalId[incoming.externalEventId]
          ?: incoming.iCalUid?.trim()?.lowercase(Locale.US)?.let { byNormalizedUid[it] }
        if (matchedTaskId == null) {
          incoming
        } else {
          if (taskRepository != null) {
            val task = taskRepository.observeTaskById(matchedTaskId).first()
            if (task != null && task.status == TaskStatus.ACTIVE) {
              val nextDuration = if (incoming.isAllDay) null else {
                ((incoming.endMillis - incoming.startMillis) / 60_000L).toInt().coerceAtLeast(15)
              }
              val changed = task.startMillis != incoming.startMillis ||
                task.dueMillis != incoming.endMillis ||
                task.isAllDay != incoming.isAllDay ||
                task.title != incoming.title
              if (changed) {
                taskRepository.upsertTask(
                  task.copy(
                    title = incoming.title,
                    startMillis = incoming.startMillis,
                    dueMillis = incoming.endMillis,
                    durationMinutes = nextDuration,
                    isAllDay = incoming.isAllDay
                  )
                )
              }
            }
          }
          incoming.copy(linkedTaskId = matchedTaskId)
        }
      }
    }

    fun classifyProvider(accountType: String?, accountName: String?): CalendarProviderType {
      val type = accountType?.trim()?.lowercase(Locale.US).orEmpty()
      val name = accountName?.trim()?.lowercase(Locale.US).orEmpty()

      if (
        type == "com.microsoft" ||
        type.startsWith("com.microsoft.") ||
        type == "com.outlook" ||
        type.startsWith("com.outlook.") ||
        type.contains("exchange") ||
        type.contains("activesync") ||
        type.contains("office365") ||
        name.endsWith("@outlook.com") ||
        name.endsWith("@hotmail.com") ||
        name.endsWith("@live.com")
      ) {
        return CalendarProviderType.OUTLOOK
      }

      if (
        type == "com.google" ||
        type.startsWith("com.google.") ||
        name.endsWith("@gmail.com") ||
        name.endsWith("@googlemail.com")
      ) {
        return CalendarProviderType.GOOGLE_CALENDAR
      }

      return CalendarProviderType.LOCAL_ANDROID_PROVIDER
    }
  }
}
