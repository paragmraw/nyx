package com.nyx.core.sync.calendar

import android.Manifest
import android.content.ContentUris
import android.content.Context
import android.content.pm.PackageManager
import android.database.Cursor
import android.database.sqlite.SQLiteBlobTooBigException
import android.net.Uri
import android.os.CancellationSignal
import android.os.OperationCanceledException
import android.provider.CalendarContract
import androidx.core.content.ContextCompat
import com.nyx.core.domain.engine.CalendarDeduplicationEngine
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
import com.nyx.core.network.api.SessionExpiredException
import com.nyx.core.network.auth.SessionStore
import com.nyx.core.network.calendar.CalendarAccountSyncDto
import com.nyx.core.network.calendar.CalendarEventSyncDto
import com.nyx.core.network.calendar.CalendarSyncApi
import com.nyx.core.network.calendar.CalendarSyncPushRequestDto
import dagger.hilt.android.qualifiers.ApplicationContext
import java.security.MessageDigest
import java.util.Calendar
import java.util.Locale
import java.util.TimeZone
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.abs
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout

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
  private val clockMillis: () -> Long,
  private val discoveryTimeoutMillis: Long = DEFAULT_DISCOVERY_TIMEOUT_MS,
  private val calendarQueryTimeoutMillis: Long = DEFAULT_CALENDAR_QUERY_TIMEOUT_MS,
  private val icsSyncTimeoutMillis: Long = DEFAULT_ICS_SYNC_TIMEOUT_MS,
  private val cloudPushTimeoutMillis: Long = DEFAULT_CLOUD_PUSH_TIMEOUT_MS,
  private val mergeTimeoutMillis: Long = DEFAULT_MERGE_TIMEOUT_MS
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

  private data class ActiveSync(
    val pushToCloud: Boolean,
    val deferred: CompletableDeferred<CalendarSyncSummary>
  )

  private data class CalendarQueryResult(
    val events: List<ExternalCalendarEvent>,
    val warning: String? = null
  )

  private val syncLock = Mutex()
  @Volatile
  private var activeSync: ActiveSync? = null

  // Independent daemon-backed scope so a wedged Binder call in ContentResolver never blocks
  // withTimeout() from releasing the sync runner after signal.cancel() is invoked.
  private val queryScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

  suspend fun syncAll(pushToCloud: Boolean = false): CalendarSyncSummary {
    activeSync?.let { active ->
      if (active.pushToCloud || !pushToCloud) {
        return active.deferred.await()
      }
    }

    var joined: ActiveSync? = null
    return syncLock.withLock {
      activeSync?.let { active ->
        if (active.pushToCloud || !pushToCloud) {
          joined = active
          return@withLock null
        }
      }
      val fresh = ActiveSync(pushToCloud = pushToCloud, deferred = CompletableDeferred())
      activeSync = fresh
      try {
        val summary = runSync(pushToCloud)
        fresh.deferred.complete(summary)
        summary
      } catch (error: Throwable) {
        fresh.deferred.completeExceptionally(error)
        throw error
      } finally {
        if (activeSync === fresh) {
          activeSync = null
        }
      }
    } ?: joined!!.deferred.await()
  }

  private suspend fun runSync(pushToCloud: Boolean): CalendarSyncSummary = withContext(Dispatchers.IO) {
    val nowMillis = clockMillis()
    val windowStartMillis = nowMillis - THIRTY_DAYS_MS
    val windowEndMillis = nowMillis + NINETY_DAYS_MS
    val errors = mutableListOf<String>()
    val emitter = CalendarSyncProgressEmitter(
      startedAtMillis = nowMillis,
      nowMillis = clockMillis,
      sink = { snapshot -> progressReporter?.publish(snapshot) }
    )

    try {
      var accountsDiscovered = 0
      var eventsImported = 0
      var icsFeedsSynced = 0

      emitter.enterStage(CalendarSyncStage.DISCOVERING_CALENDARS)

      val existingAccountsById = calendarRepository.getExternalAccountsSnapshot()
        .associateBy { it.id }

      val hasPermission = ContextCompat.checkSelfPermission(
        context,
        Manifest.permission.READ_CALENDAR
      ) == PackageManager.PERMISSION_GRANTED

      if (!hasPermission) {
        val msg = "Calendar permission (READ_CALENDAR) not granted; skipped device calendar import."
        errors += msg
        emitter.noteError(errorMessage = msg)
      } else {
        try {
          val discoveredAccounts = queryDeviceCalendars(existingAccountsById, nowMillis)
          accountsDiscovered = discoveredAccounts.size
          val discoveredIds = discoveredAccounts.mapTo(mutableSetOf()) { it.id }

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
              val queryResult = queryInstancesForCalendar(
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
                incomingEvents = queryResult.events
              )
              calendarRepository.replaceEventsForAccount(account.id, reconciled)
              eventsImported += reconciled.size
              val warning = queryResult.warning
              val statusMessage = if (warning != null) {
                errors += warning
                emitter.noteError(errorMessage = warning)
                "Synced ${reconciled.size} events (capped at $MAX_EVENTS_PER_CALENDAR)"
              } else {
                "Synced ${reconciled.size} events"
              }
              calendarRepository.upsertAccount(
                account.copy(
                  lastSyncedMillis = nowMillis,
                  syncStatusMessage = statusMessage
                )
              )
              emitter.itemFinished(eventsDelta = reconciled.size)
            } catch (_: TimeoutCancellationException) {
              val msg = "Timed out reading ${account.displayName} (calendar provider busy/unresponsive)"
              errors += msg
              calendarRepository.upsertAccount(account.copy(syncStatusMessage = msg))
              emitter.itemFinished(failed = true, errorMessage = msg, timedOut = true)
            } catch (_: SecurityException) {
              val msg = "Access restricted for ${account.displayName} (check organization / Intune calendar policy)"
              errors += msg
              calendarRepository.upsertAccount(account.copy(syncStatusMessage = msg))
              emitter.itemFinished(failed = true, errorMessage = msg)
            } catch (_: OperationCanceledException) {
              val msg = "Cancelled reading ${account.displayName}"
              errors += msg
              calendarRepository.upsertAccount(account.copy(syncStatusMessage = msg))
              emitter.itemFinished(failed = true, errorMessage = msg)
            } catch (cancelled: CancellationException) {
              throw cancelled
            } catch (error: Throwable) {
              val msg = "Could not sync ${account.displayName}: ${error.message ?: error::class.simpleName}"
              errors += msg
              calendarRepository.upsertAccount(account.copy(syncStatusMessage = msg))
              emitter.itemFinished(failed = true, errorMessage = msg)
            }
          }

          // Surface previously enabled device accounts that disappeared without wiping their cached events.
          existingAccountsById.values
            .filter { existing ->
              existing.id.startsWith(DEVICE_ACCOUNT_PREFIX) &&
                existing.isEnabled &&
                existing.id !in discoveredIds
            }
            .forEach { missing ->
              val msg = "Temporarily unavailable on device — check Outlook/Google account sync"
              val detail = "${missing.displayName}: $msg"
              errors += detail
              calendarRepository.upsertAccount(missing.copy(syncStatusMessage = msg))
              emitter.noteError(errorMessage = detail)
            }

          // Retire legacy/duplicate device calendar accounts so events are not stored twice.
          existingAccountsById.keys
            .filter { id -> id == LEGACY_ANDROID_ACCOUNT_ID || id.startsWith(LEGACY_ANDROID_CAL_PREFIX) }
            .forEach { legacyId ->
              runCatching { calendarRepository.deleteAccount(legacyId) }
            }
        } catch (_: TimeoutCancellationException) {
          val msg = "Timed out discovering device calendars (calendar provider busy/unresponsive)"
          errors += msg
          emitter.noteError(errorMessage = msg)
        } catch (_: SecurityException) {
          val msg = "Access restricted while discovering device calendars (check organization / Intune calendar policy)"
          errors += msg
          emitter.noteError(errorMessage = msg)
        } catch (_: OperationCanceledException) {
          val msg = "Cancelled while discovering device calendars"
          errors += msg
          emitter.noteError(errorMessage = msg)
        } catch (cancelled: CancellationException) {
          throw cancelled
        } catch (error: Throwable) {
          val msg = "Device calendar discovery failed: ${error.message ?: error::class.simpleName}"
          errors += msg
          emitter.noteError(errorMessage = msg)
        }
      }

      val allAccounts = calendarRepository.getExternalAccountsSnapshot()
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
          emitter.itemFinished(failed = true, errorMessage = msg)
          continue
        }
        try {
          val parsedEvents = withTimeout(icsSyncTimeoutMillis) {
            val result = api.fetchIcsFeed(url)
            val icsContent = result.getOrElse { throw it }
            if (!IcsCalendarParser.isValidIcsPayload(icsContent)) {
              throw IllegalStateException(
                "Feed did not return valid calendar data (may require organization sign-in)"
              )
            }
            withContext(Dispatchers.Default) {
              IcsCalendarParser.parse(
                icsContent = icsContent,
                accountId = account.id,
                windowStartMillis = windowStartMillis,
                windowEndMillis = windowEndMillis,
                defaultColorHex = account.colorHex
              ).map { it.copy(updatedAtMillis = nowMillis) }
            }
          }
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
        } catch (_: TimeoutCancellationException) {
          val msg = "Timed out syncing ICS feed ${account.displayName}"
          errors += msg
          calendarRepository.upsertAccount(account.copy(syncStatusMessage = msg))
          emitter.itemFinished(failed = true, errorMessage = msg, timedOut = true)
        } catch (cancelled: CancellationException) {
          throw cancelled
        } catch (error: Throwable) {
          val msg = "ICS sync failed for ${account.displayName}: ${error.message ?: error::class.simpleName}"
          errors += msg
          calendarRepository.upsertAccount(account.copy(syncStatusMessage = msg))
          emitter.itemFinished(failed = true, errorMessage = msg)
        }
      }

      emitter.enterStage(CalendarSyncStage.MERGING_DUPLICATES)
      val snapshotAccounts = calendarRepository.getExternalAccountsSnapshot()
      val enabledEvents = calendarRepository.getEnabledEventsInRangeSnapshot(windowStartMillis, windowEndMillis)
      var duplicatesCancelled = 0
      var eventsForCloud = enabledEvents
      try {
        val accountsById = snapshotAccounts.associateBy { it.id }
        val overrides = calendarRepository.getDedupOverridesSnapshot()
          .mapTo(mutableSetOf()) { it.eventKeyA to it.eventKeyB }
        val dedupResult = withTimeout(mergeTimeoutMillis) {
          withContext(Dispatchers.Default) {
            CalendarDeduplicationEngine.deduplicate(
              events = enabledEvents,
              accountsById = accountsById,
              overrides = overrides
            )
          }
        }
        duplicatesCancelled = dedupResult.suppressedCount
        eventsForCloud = dedupResult.mergedEvents.flatMap { group ->
          listOf(group.primary) + group.duplicates
        }
      } catch (_: TimeoutCancellationException) {
        val msg = "Duplicate merge timed out — continuing with unmerged events"
        errors += msg
        emitter.noteError(errorMessage = msg)
      } catch (cancelled: CancellationException) {
        throw cancelled
      } catch (error: Throwable) {
        val msg = "Duplicate merge failed: ${error.message ?: error::class.simpleName}"
        errors += msg
        emitter.noteError(errorMessage = msg)
      }

      if (pushToCloud && calendarSyncApi != null) {
        emitter.enterStage(CalendarSyncStage.PUSHING_TO_CLOUD)
        val isSignedIn = if (sessionStore != null) {
          runCatching { sessionStore.readTokens() != null }.getOrDefault(false)
        } else {
          true
        }
        if (isSignedIn) {
          pushToCloudInBatches(
            api = calendarSyncApi,
            accounts = snapshotAccounts,
            events = eventsForCloud,
            nowMillis = nowMillis,
            errors = errors,
            emitter = emitter
          )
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
    } catch (cancelled: CancellationException) {
      if (progressReporter?.progress?.value?.isRunning != false) {
        emitter.fail("Sync cancelled", errors = emptyList())
      }
      throw cancelled
    } catch (fatal: Throwable) {
      val msg = fatal.message ?: fatal::class.simpleName ?: "Calendar sync failed"
      emitter.fail(msg, errors + msg)
      throw fatal
    }
  }

  private suspend fun pushToCloudInBatches(
    api: CalendarSyncApi,
    accounts: List<ExternalCalendarAccount>,
    events: List<ExternalCalendarEvent>,
    nowMillis: Long,
    errors: MutableList<String>,
    emitter: CalendarSyncProgressEmitter
  ) {
    val batches = buildCloudPushBatches(accounts = accounts, events = events, nowMillis = nowMillis)
    if (batches.isEmpty()) return
    try {
      withTimeout(cloudPushTimeoutMillis) {
        for (batch in batches) {
          try {
            api.pushSync(batch)
          } catch (authRequired: AuthenticationRequiredException) {
            throw authRequired
          } catch (expired: SessionExpiredException) {
            throw expired
          } catch (timeout: TimeoutCancellationException) {
            throw timeout
          } catch (cancelled: CancellationException) {
            throw cancelled
          } catch (error: Throwable) {
            val msg = "Cloud calendar push failed: ${error.message ?: error::class.simpleName}"
            errors += msg
            emitter.noteError(errorMessage = msg)
          }
        }
      }
    } catch (_: AuthenticationRequiredException) {
      // Local sync remains successful when the user is signed out.
    } catch (_: SessionExpiredException) {
      val msg = "Cloud calendar sync skipped — sign in again to sync to cloud"
      errors += msg
      emitter.noteError(errorMessage = msg)
    } catch (_: TimeoutCancellationException) {
      val msg = "Cloud calendar push timed out — local calendars are up to date"
      errors += msg
      emitter.noteError(errorMessage = msg)
    }
  }

  private suspend fun <T> runCancellableQuery(
    timeoutMillis: Long,
    block: (CancellationSignal) -> T
  ): T {
    val signal = CancellationSignal()
    val resultDeferred = CompletableDeferred<Result<T>>()
    queryScope.launch {
      val result = try {
        Result.success(block(signal))
      } catch (cancelled: CancellationException) {
        Result.failure(cancelled)
      } catch (error: Throwable) {
        Result.failure(error)
      }
      resultDeferred.complete(result)
    }
    return try {
      withTimeout(timeoutMillis) {
        resultDeferred.await().getOrThrow()
      }
    } catch (timeout: TimeoutCancellationException) {
      runCatching { signal.cancel() }
      throw timeout
    } catch (cancelled: CancellationException) {
      runCatching { signal.cancel() }
      throw cancelled
    }
  }

  private suspend fun queryDeviceCalendars(
    existingAccountsById: Map<String, ExternalCalendarAccount>,
    nowMillis: Long
  ): List<ExternalCalendarAccount> = runCancellableQuery(discoveryTimeoutMillis) { signal ->
    val fullProjection = arrayOf(
      CalendarContract.Calendars._ID,
      CalendarContract.Calendars.ACCOUNT_NAME,
      CalendarContract.Calendars.ACCOUNT_TYPE,
      CalendarContract.Calendars.CALENDAR_DISPLAY_NAME,
      CalendarContract.Calendars.CALENDAR_COLOR,
      CalendarContract.Calendars.VISIBLE,
      CalendarContract.Calendars.IS_PRIMARY,
      CalendarContract.Calendars.OWNER_ACCOUNT,
      CalendarContract.Calendars.CALENDAR_ACCESS_LEVEL,
      CalendarContract.Calendars.DELETED
    )
    val minimalProjection = arrayOf(
      CalendarContract.Calendars._ID,
      CalendarContract.Calendars.ACCOUNT_NAME,
      CalendarContract.Calendars.ACCOUNT_TYPE,
      CalendarContract.Calendars.CALENDAR_DISPLAY_NAME,
      CalendarContract.Calendars.CALENDAR_COLOR,
      CalendarContract.Calendars.VISIBLE
    )

    try {
      executeCalendarsQuery(fullProjection, existingAccountsById, nowMillis, signal)
    } catch (cancelled: OperationCanceledException) {
      throw cancelled
    } catch (security: SecurityException) {
      throw security
    } catch (_: IllegalArgumentException) {
      executeCalendarsQuery(minimalProjection, existingAccountsById, nowMillis, signal)
    }
  }

  private fun executeCalendarsQuery(
    projection: Array<String>,
    existingAccountsById: Map<String, ExternalCalendarAccount>,
    nowMillis: Long,
    signal: CancellationSignal
  ): List<ExternalCalendarAccount> {
    val discovered = mutableListOf<ExternalCalendarAccount>()
    context.contentResolver.query(
      CalendarContract.Calendars.CONTENT_URI,
      projection,
      null,
      null,
      null,
      signal
    )?.use { cursor ->
      while (cursor.moveToNext()) {
        if (signal.isCanceled) throw OperationCanceledException()
        val deleted = (cursor.getIntOrNull(CalendarContract.Calendars.DELETED) ?: 0) == 1
        if (deleted) continue

        val calendarId = cursor.getLongOrNull(CalendarContract.Calendars._ID) ?: continue
        val accountName = cursor.getStringOrNull(CalendarContract.Calendars.ACCOUNT_NAME).orEmpty()
        val accountType = cursor.getStringOrNull(CalendarContract.Calendars.ACCOUNT_TYPE)
        val ownerAccount = cursor.getStringOrNull(CalendarContract.Calendars.OWNER_ACCOUNT)
        val displayName = cursor.getStringOrNull(CalendarContract.Calendars.CALENDAR_DISPLAY_NAME)
          ?.takeIf { it.isNotBlank() }
          ?: accountName.ifBlank { "Calendar $calendarId" }
        val colorInt = cursor.getIntOrNull(CalendarContract.Calendars.CALENDAR_COLOR)
        val visible = (cursor.getIntOrNull(CalendarContract.Calendars.VISIBLE) ?: 1) == 1
        val isPrimary = (cursor.getIntOrNull(CalendarContract.Calendars.IS_PRIMARY) ?: 0) == 1
        val accessLevel = cursor.getIntOrNull(CalendarContract.Calendars.CALENDAR_ACCESS_LEVEL)
        val defaultTwoWay = accessLevel == null || accessLevel >= CalendarContract.Calendars.CAL_ACCESS_CONTRIBUTOR

        val id = "$DEVICE_ACCOUNT_PREFIX$calendarId"
        val existing = existingAccountsById[id]
          ?: existingAccountsById["$LEGACY_ANDROID_CAL_PREFIX$calendarId"]
        val provider = classifyProvider(accountType, accountName)
        val colorHex = colorInt?.let(::toHexColor) ?: existing?.colorHex ?: DEFAULT_COLOR_HEX
        val accountEmail = accountName.trim().takeIf { it.contains('@') }
          ?: ownerAccount?.trim()?.takeIf { it.contains('@') }

        discovered += ExternalCalendarAccount(
          id = id,
          providerType = provider,
          displayName = displayName,
          accountIdentifier = accountName.ifBlank { calendarId.toString() },
          subscriptionUrl = existing?.subscriptionUrl,
          colorHex = colorHex,
          isTwoWaySync = existing?.isTwoWaySync ?: defaultTwoWay,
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

  private suspend fun queryInstancesForCalendar(
    calendarId: Long,
    account: ExternalCalendarAccount,
    windowStartMillis: Long,
    windowEndMillis: Long,
    nowMillis: Long
  ): CalendarQueryResult = runCancellableQuery(calendarQueryTimeoutMillis) { signal ->
    val uriBuilder = CalendarContract.Instances.CONTENT_URI.buildUpon()
    ContentUris.appendId(uriBuilder, windowStartMillis)
    ContentUris.appendId(uriBuilder, windowEndMillis)
    val uri = uriBuilder.build()

    val fullProjection = arrayOf(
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
    val minimalProjection = arrayOf(
      CalendarContract.Instances.BEGIN,
      CalendarContract.Instances.END,
      CalendarContract.Instances.EVENT_ID,
      CalendarContract.Instances.CALENDAR_ID,
      CalendarContract.Instances.TITLE,
      CalendarContract.Instances.ALL_DAY,
      CalendarContract.Instances.EVENT_LOCATION,
      CalendarContract.Instances.DESCRIPTION
    )
    val ultraMinimalProjection = arrayOf(
      CalendarContract.Instances.BEGIN,
      CalendarContract.Instances.END,
      CalendarContract.Instances.EVENT_ID,
      CalendarContract.Instances.CALENDAR_ID,
      CalendarContract.Instances.TITLE,
      CalendarContract.Instances.ALL_DAY,
      CalendarContract.Instances.EVENT_LOCATION
    )

    try {
      executeInstancesQuery(uri, fullProjection, calendarId, account, nowMillis, signal)
    } catch (cancelled: OperationCanceledException) {
      throw cancelled
    } catch (security: SecurityException) {
      throw security
    } catch (_: IllegalArgumentException) {
      try {
        executeInstancesQuery(uri, minimalProjection, calendarId, account, nowMillis, signal)
      } catch (cancelled: OperationCanceledException) {
        throw cancelled
      } catch (security: SecurityException) {
        throw security
      } catch (_: SQLiteBlobTooBigException) {
        executeInstancesQuery(uri, ultraMinimalProjection, calendarId, account, nowMillis, signal)
      } catch (_: IllegalStateException) {
        executeInstancesQuery(uri, ultraMinimalProjection, calendarId, account, nowMillis, signal)
      }
    } catch (_: SQLiteBlobTooBigException) {
      executeInstancesQuery(uri, ultraMinimalProjection, calendarId, account, nowMillis, signal)
    } catch (_: IllegalStateException) {
      executeInstancesQuery(uri, ultraMinimalProjection, calendarId, account, nowMillis, signal)
    }
  }

  private fun executeInstancesQuery(
    uri: Uri,
    projection: Array<String>,
    calendarId: Long,
    account: ExternalCalendarAccount,
    nowMillis: Long,
    signal: CancellationSignal
  ): CalendarQueryResult {
    val eventsById = LinkedHashMap<String, ExternalCalendarEvent>()
    var warning: String? = null

    context.contentResolver.query(
      uri,
      projection,
      "${CalendarContract.Instances.CALENDAR_ID} = ?",
      arrayOf(calendarId.toString()),
      "${CalendarContract.Instances.BEGIN} ASC",
      signal
    )?.use { cursor ->
      while (cursor.moveToNext()) {
        if (signal.isCanceled) throw OperationCanceledException()
        val beginMillis = cursor.getLongOrNull(CalendarContract.Instances.BEGIN) ?: continue
        val rawEventId = cursor.getLongOrNull(CalendarContract.Instances.EVENT_ID)?.toString() ?: continue
        val isAllDay = (runCatching { cursor.getIntOrNull(CalendarContract.Instances.ALL_DAY) }.getOrNull() ?: 0) == 1
        val rawEndMillis = runCatching { cursor.getLongOrNull(CalendarContract.Instances.END) }.getOrNull()
          ?: if (isAllDay) beginMillis + DAY_MS else beginMillis + DEFAULT_EVENT_DURATION_MS
        val (normalizedStart, normalizedEnd) = if (isAllDay) {
          normalizeAllDayToLocalRange(beginMillis, rawEndMillis)
        } else {
          beginMillis to (if (rawEndMillis > beginMillis) rawEndMillis else beginMillis + DEFAULT_EVENT_DURATION_MS)
        }

        val eventId = boundedId("${account.id}_${rawEventId}_$normalizedStart")
        if (eventsById.size >= MAX_EVENTS_PER_CALENDAR && !eventsById.containsKey(eventId)) {
          warning = "${account.displayName} reached $MAX_EVENTS_PER_CALENDAR-event window cap (showing earliest events)"
          break
        }

        val title = runCatching { cursor.getStringOrNull(CalendarContract.Instances.TITLE) }
          .getOrNull()
          .orEmpty()
          .ifBlank { "(No title)" }
          .take(MAX_TITLE_LENGTH)
        val description = runCatching { cursor.getStringOrNull(CalendarContract.Instances.DESCRIPTION) }
          .getOrNull()
          .orEmpty()
          .take(MAX_DESCRIPTION_LENGTH)
        val location = runCatching { cursor.getStringOrNull(CalendarContract.Instances.EVENT_LOCATION) }
          .getOrNull()
          .orEmpty()
          .take(MAX_LOCATION_LENGTH)
        val iCalUid = runCatching { cursor.getStringOrNull(CalendarContract.Instances.UID_2445) }
          .getOrNull()
          ?.trim()
          ?.takeIf { it.isNotEmpty() }
        val organizerEmail = runCatching { cursor.getStringOrNull(CalendarContract.Instances.ORGANIZER) }
          .getOrNull()
          ?.trim()
          ?.takeIf { it.isNotEmpty() }
        val availability = mapAvailability(
          runCatching { cursor.getIntOrNull(CalendarContract.Instances.AVAILABILITY) }.getOrNull()
        )
        val responseStatus = mapResponseStatus(
          runCatching { cursor.getIntOrNull(CalendarContract.Instances.SELF_ATTENDEE_STATUS) }.getOrNull()
        )
        val displayColor = runCatching { cursor.getIntOrNull(CalendarContract.Instances.DISPLAY_COLOR) }
          .getOrNull()
          ?.let(::toHexColor)
          ?: account.colorHex

        val classification = CalendarEventClassifier.classify(
          title = title,
          description = description,
          location = location,
          isAllDay = isAllDay,
          organizerEmail = organizerEmail
        )

        eventsById[eventId] = ExternalCalendarEvent(
          id = eventId,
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
          conferenceUrl = classification.conferenceUrl?.take(MAX_CONFERENCE_URL_LENGTH),
          category = classification.category,
          responseStatus = responseStatus,
          availability = availability,
          isActionableCandidate = classification.isActionableCandidate,
          updatedAtMillis = nowMillis
        )
      }
    }
    return CalendarQueryResult(events = eventsById.values.toList(), warning = warning)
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

  companion object {
    internal const val DEFAULT_DISCOVERY_TIMEOUT_MS = 15_000L
    internal const val DEFAULT_CALENDAR_QUERY_TIMEOUT_MS = 25_000L
    internal const val DEFAULT_ICS_SYNC_TIMEOUT_MS = 35_000L
    internal const val DEFAULT_CLOUD_PUSH_TIMEOUT_MS = 90_000L
    internal const val DEFAULT_MERGE_TIMEOUT_MS = 15_000L

    internal const val MAX_EVENTS_PER_CALENDAR = 2_500
    internal const val MAX_ACCOUNTS_PER_CLOUD_BATCH = 20
    internal const val MAX_EVENTS_PER_CLOUD_BATCH = 500
    internal const val MAX_EVENTS_PER_ACCOUNT_CLOUD = 2_000

    internal const val MAX_ID_LENGTH = 128
    internal const val MAX_ACCOUNT_NAME_LENGTH = 255
    internal const val MAX_ACCOUNT_IDENTIFIER_LENGTH = 255
    internal const val MAX_EXTERNAL_EVENT_ID_LENGTH = 255
    internal const val MAX_TITLE_LENGTH = 512
    internal const val MAX_DESCRIPTION_LENGTH = 12_000
    internal const val MAX_SYNC_DESCRIPTION_LENGTH = 16_000
    internal const val MAX_LOCATION_LENGTH = 512
    internal const val MAX_CONFERENCE_URL_LENGTH = 2_048
    internal const val MAX_ICAL_UID_LENGTH = 255
    internal const val MAX_EMAIL_LENGTH = 255
    internal const val MAX_COLOR_HEX_LENGTH = 16

    private const val DAY_MS = 86_400_000L
    private const val HALF_DAY_MS = 43_200_000L
    private const val THIRTY_DAYS_MS = 30L * DAY_MS
    private const val NINETY_DAYS_MS = 90L * DAY_MS
    private const val DEFAULT_EVENT_DURATION_MS = 60L * 60_000L
    private const val DEFAULT_COLOR_HEX = "#6366F1"
    private const val DEVICE_ACCOUNT_PREFIX = "device_"
    private const val LEGACY_ANDROID_ACCOUNT_ID = "android_local_calendar"
    private const val LEGACY_ANDROID_CAL_PREFIX = "android_cal_"

    /**
     * Deterministically bounds an identifier to [maxLength] characters using a SHA-256 suffix when
     * truncation is required, preventing backend Pydantic rejections and duplicate collisions.
     */
    internal fun boundedId(raw: String, maxLength: Int = MAX_ID_LENGTH): String {
      if (raw.length <= maxLength) return raw
      val hash = sha256Hex(raw).take(32)
      val prefixLen = (maxLength - hash.length - 1).coerceAtLeast(1)
      return "${raw.take(prefixLen)}_$hash"
    }

    private fun sha256Hex(value: String): String {
      val digest = MessageDigest.getInstance("SHA-256").digest(value.toByteArray(Charsets.UTF_8))
      val chars = CharArray(digest.size * 2)
      val hexDigits = "0123456789abcdef"
      for (i in digest.indices) {
        val v = digest[i].toInt() and 0xFF
        chars[i * 2] = hexDigits[v ushr 4]
        chars[i * 2 + 1] = hexDigits[v and 0x0F]
      }
      return String(chars)
    }

    internal fun buildCloudPushBatches(
      accounts: List<ExternalCalendarAccount>,
      events: List<ExternalCalendarEvent>,
      nowMillis: Long
    ): List<CalendarSyncPushRequestDto> {
      if (accounts.isEmpty()) return emptyList()
      val eventsByAccountId = events.groupBy { it.accountId }
      val batches = mutableListOf<CalendarSyncPushRequestDto>()
      val batchAccounts = mutableListOf<CalendarAccountSyncDto>()
      val batchEvents = mutableListOf<CalendarEventSyncDto>()

      fun flush() {
        if (batchAccounts.isEmpty()) return
        batches += CalendarSyncPushRequestDto(
          accounts = batchAccounts.toList(),
          events = batchEvents.toList(),
          syncedAtMillis = nowMillis
        )
        batchAccounts.clear()
        batchEvents.clear()
      }

      for (account in accounts) {
        val accountEvents = eventsByAccountId[account.id].orEmpty()
        val cappedEvents = if (accountEvents.size > MAX_EVENTS_PER_ACCOUNT_CLOUD) {
          accountEvents.sortedBy { abs(it.startMillis - nowMillis) }.take(MAX_EVENTS_PER_ACCOUNT_CLOUD)
        } else {
          accountEvents
        }
        val accountDto = account.toSanitizedSyncDto()
        val eventDtos = cappedEvents.map { it.toSanitizedSyncDto() }

        val exceedsAccountLimit = batchAccounts.size >= MAX_ACCOUNTS_PER_CLOUD_BATCH
        val exceedsEventLimit = batchAccounts.isNotEmpty() &&
          batchEvents.size + eventDtos.size > MAX_EVENTS_PER_CLOUD_BATCH
        if (exceedsAccountLimit || exceedsEventLimit) {
          flush()
        }
        // Keep every account whole in a single batch because the backend replaces all events for
        // each account_id present in the request payload.
        batchAccounts += accountDto
        batchEvents += eventDtos
      }
      flush()
      return batches
    }

    private fun ExternalCalendarAccount.toSanitizedSyncDto(): CalendarAccountSyncDto {
      val safeId = boundedId(id)
      val safeIdentifier = accountIdentifier.trim().ifBlank { safeId }.take(MAX_ACCOUNT_IDENTIFIER_LENGTH)
      val safeDisplayName = displayName.trim().ifBlank { safeIdentifier }.ifBlank { "Calendar" }
        .take(MAX_ACCOUNT_NAME_LENGTH)
      return CalendarAccountSyncDto(
        id = safeId,
        providerType = providerType.name,
        displayName = safeDisplayName,
        accountIdentifier = safeIdentifier,
        accountEmail = accountEmail?.trim()?.takeIf { it.isNotEmpty() }?.take(MAX_EMAIL_LENGTH),
        colorHex = colorHex.trim().ifBlank { DEFAULT_COLOR_HEX }.take(MAX_COLOR_HEX_LENGTH),
        isPrimary = isPrimary,
        isEnabled = isEnabled,
        isTwoWaySync = isTwoWaySync,
        lastSyncedMillis = lastSyncedMillis,
        externalCalendarId = externalCalendarId?.take(MAX_ID_LENGTH),
        syncStatusMessage = syncStatusMessage?.take(MAX_TITLE_LENGTH)
      )
    }

    private fun ExternalCalendarEvent.toSanitizedSyncDto(): CalendarEventSyncDto {
      val safeId = boundedId(id)
      val safeAccountId = boundedId(accountId)
      val safeStart = startMillis.coerceAtLeast(0L)
      val safeEnd = endMillis.coerceAtLeast(safeStart)
      return CalendarEventSyncDto(
        id = safeId,
        accountId = safeAccountId,
        externalEventId = externalEventId.trim().ifBlank { safeId }.take(MAX_EXTERNAL_EVENT_ID_LENGTH),
        title = title.trim().ifBlank { "(No title)" }.take(MAX_TITLE_LENGTH),
        description = description.take(MAX_SYNC_DESCRIPTION_LENGTH),
        location = location.take(MAX_LOCATION_LENGTH),
        startMillis = safeStart,
        endMillis = safeEnd,
        isAllDay = isAllDay,
        colorHex = colorHex.trim().ifBlank { DEFAULT_COLOR_HEX }.take(MAX_COLOR_HEX_LENGTH),
        isReadOnly = isReadOnly,
        iCalUid = iCalUid?.trim()?.takeIf { it.isNotEmpty() }?.take(MAX_ICAL_UID_LENGTH),
        organizerEmail = organizerEmail?.trim()?.takeIf { it.isNotEmpty() }?.take(MAX_EMAIL_LENGTH),
        attendeeCount = attendeeCount.coerceIn(0, 10_000),
        conferenceUrl = conferenceUrl?.trim()?.takeIf { it.isNotEmpty() }?.take(MAX_CONFERENCE_URL_LENGTH),
        category = category.name,
        responseStatus = responseStatus.name,
        availability = availability.name,
        isActionableCandidate = isActionableCandidate,
        linkedTaskId = linkedTaskId?.trim()?.takeIf { it.isNotEmpty() }?.take(MAX_ID_LENGTH),
        dedupGroupId = dedupGroupId,
        isDuplicateSuppressed = isDuplicateSuppressed,
        updatedAtMillis = updatedAtMillis.coerceAtLeast(0L)
      )
    }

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
        calendarRepository.getLinkedEventsForAccount(accountId)
      }.getOrDefault(emptyList())
        .filter { !it.linkedTaskId.isNullOrBlank() }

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
        type == "com.samsung.android.exchange" ||
        type == "com.android.exchange" ||
        type == "eas" ||
        type.startsWith("eas.") ||
        type.endsWith(".eas") ||
        type.contains(".eas.") ||
        type.contains("_eas") ||
        type.contains("intune") ||
        type.contains("workaccount") ||
        type.contains("exchange") ||
        type.contains("activesync") ||
        type.contains("office365") ||
        name.endsWith("@outlook.com") ||
        name.endsWith("@hotmail.com") ||
        name.endsWith("@live.com") ||
        name.endsWith("@onmicrosoft.com") ||
        name.contains(".onmicrosoft.com")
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
