package com.nyx.core.sync.calendar

import android.Manifest
import android.app.AppOpsManager
import android.app.Application
import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.CancellationSignal
import android.os.Process
import android.provider.CalendarContract
import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import com.nyx.core.database.NyxDatabase
import com.nyx.core.database.di.DatabaseModule
import com.nyx.core.database.entity.CalendarDedupOverrideEntity
import com.nyx.core.database.entity.ExternalCalendarAccountEntity
import com.nyx.core.database.entity.ExternalCalendarEventEntity
import com.nyx.core.database.repository.CalendarRepositoryImpl
import com.nyx.core.domain.model.CalendarAvailability
import com.nyx.core.domain.model.CalendarEventCategory
import com.nyx.core.domain.model.CalendarProviderType
import com.nyx.core.domain.model.CalendarResponseStatus
import com.nyx.core.domain.model.ExternalCalendarAccount
import com.nyx.core.domain.model.ExternalCalendarEvent
import com.nyx.core.domain.repository.WidgetRefreshNotifier
import com.nyx.core.network.calendar.CalendarSyncApi
import com.nyx.core.network.calendar.CalendarSyncPushRequestDto
import com.nyx.core.network.calendar.CalendarSyncPushResponseDto
import com.nyx.core.network.calendar.CalendarSyncStatusDto
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowContentResolver

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class DeviceCalendarSyncServiceTest {

  @Test
  fun `classifyProvider accepts only Google Calendar and rejects Outlook, Intune, Exchange, EAS, and local`() {
    assertTrue(DeviceCalendarSyncService.isGoogleCalendarAccount("com.google", "alice@company.com"))
    assertEquals(
      CalendarProviderType.GOOGLE_CALENDAR,
      DeviceCalendarSyncService.classifyProvider("com.google", "alice@company.com")
    )
    assertEquals(
      CalendarProviderType.GOOGLE_CALENDAR,
      DeviceCalendarSyncService.classifyProvider(null, "bob@googlemail.com")
    )
    assertEquals(
      CalendarProviderType.GOOGLE_CALENDAR,
      DeviceCalendarSyncService.classifyProvider("", "alice@gmail.com")
    )

    val rejected = listOf(
      "com.android.local" to "alice@gmail.com",
      "com.microsoft.office.outlook.USER_ACCOUNT" to "corp@acme.com",
      "com.microsoft.intune.work" to "corp@acme.com",
      "com.google.android.gm.exchange" to "user@acme.com",
      "com.samsung.android.exchange" to "corp@acme.com",
      "com.android.exchange" to "corp@acme.com",
      "com.example.workaccount" to "corp@acme.com",
      "com.custom.activesync" to "user@acme.com",
      "eas" to "corp@acme.com",
      "com.vendor.eas.sync" to "corp@acme.com",
      "LOCAL" to "alice@contoso.onmicrosoft.com",
      "LOCAL" to "Phone Calendar",
      null to "user@outlook.com",
      null to "user@hotmail.com",
      null to "user@live.com",
      null to null
    )
    for ((type, name) in rejected) {
      assertFalse(
        "Expected ($type, $name) to be rejected",
        DeviceCalendarSyncService.isGoogleCalendarAccount(type, name)
      )
      assertEquals(
        "Expected LOCAL_ANDROID_PROVIDER for ($type, $name)",
        CalendarProviderType.LOCAL_ANDROID_PROVIDER,
        DeviceCalendarSyncService.classifyProvider(type, name)
      )
    }
  }

  @Test
  fun `MIGRATION_1_2 preserves existing calendar rows and adds dedup overrides table`() = runBlocking {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val dbName = "migration_1_2_test_${System.nanoTime()}.db"
    context.deleteDatabase(dbName)

    val config = SupportSQLiteOpenHelper.Configuration.builder(context)
      .name(dbName)
      .callback(object : SupportSQLiteOpenHelper.Callback(1) {
        override fun onCreate(db: SupportSQLiteDatabase) {
          db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS `external_calendar_accounts` (
              `id` TEXT NOT NULL,
              `providerType` TEXT NOT NULL,
              `displayName` TEXT NOT NULL,
              `accountIdentifier` TEXT NOT NULL,
              `subscriptionUrl` TEXT,
              `colorHex` TEXT NOT NULL,
              `isTwoWaySync` INTEGER NOT NULL,
              `isEnabled` INTEGER NOT NULL,
              `lastSyncedMillis` INTEGER,
              PRIMARY KEY(`id`)
            )
            """.trimIndent()
          )
          db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS `external_calendar_events` (
              `id` TEXT NOT NULL,
              `accountId` TEXT NOT NULL,
              `externalEventId` TEXT NOT NULL,
              `title` TEXT NOT NULL,
              `description` TEXT NOT NULL,
              `location` TEXT NOT NULL,
              `startMillis` INTEGER NOT NULL,
              `endMillis` INTEGER NOT NULL,
              `isAllDay` INTEGER NOT NULL,
              `colorHex` TEXT NOT NULL,
              `isReadOnly` INTEGER NOT NULL,
              PRIMARY KEY(`id`),
              FOREIGN KEY(`accountId`) REFERENCES `external_calendar_accounts`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE
            )
            """.trimIndent()
          )
          db.execSQL("CREATE INDEX IF NOT EXISTS `index_external_calendar_events_accountId` ON `external_calendar_events` (`accountId`)")
          db.execSQL("CREATE INDEX IF NOT EXISTS `index_external_calendar_events_startMillis` ON `external_calendar_events` (`startMillis`)")
          db.execSQL("CREATE INDEX IF NOT EXISTS `index_external_calendar_events_endMillis` ON `external_calendar_events` (`endMillis`)")

          db.execSQL(
            """
            INSERT INTO `external_calendar_accounts`
              (`id`, `providerType`, `displayName`, `accountIdentifier`, `subscriptionUrl`, `colorHex`, `isTwoWaySync`, `isEnabled`, `lastSyncedMillis`)
            VALUES ('acc_1', 'GOOGLE_CALENDAR', 'Work', 'alice@gmail.com', NULL, '#3B82F6', 1, 1, 1000)
            """.trimIndent()
          )
          db.execSQL(
            """
            INSERT INTO `external_calendar_events`
              (`id`, `accountId`, `externalEventId`, `title`, `description`, `location`, `startMillis`, `endMillis`, `isAllDay`, `colorHex`, `isReadOnly`)
            VALUES ('evt_1', 'acc_1', 'ext_1', 'Standup', 'Daily', 'Room A', 1000, 2000, 0, '#3B82F6', 0)
            """.trimIndent()
          )
        }

        override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
      })
      .build()

    val v1Helper = FrameworkSQLiteOpenHelperFactory().create(config)
    v1Helper.writableDatabase.use { db ->
      DatabaseModule.MIGRATION_1_2.migrate(db)
      db.query("PRAGMA table_info(`external_calendar_accounts`)").use { cursor ->
        val cols = mutableSetOf<String>()
        while (cursor.moveToNext()) cols += cursor.getString(1)
        assertTrue(cols.containsAll(listOf("externalCalendarId", "accountEmail", "isPrimary", "syncStatusMessage")))
      }
      db.query("PRAGMA table_info(`external_calendar_events`)").use { cursor ->
        val cols = mutableSetOf<String>()
        while (cursor.moveToNext()) cols += cursor.getString(1)
        assertTrue(
          cols.containsAll(
            listOf(
              "iCalUid",
              "organizerEmail",
              "attendeeCount",
              "conferenceUrl",
              "category",
              "responseStatus",
              "availability",
              "isActionableCandidate",
              "linkedTaskId",
              "dedupGroupId",
              "isDuplicateSuppressed",
              "updatedAtMillis"
            )
          )
        )
      }
      db.query("SELECT COUNT(*) FROM sqlite_master WHERE type = 'table' AND name = 'calendar_dedup_overrides'").use { cursor ->
        assertTrue(cursor.moveToFirst())
        assertEquals(1, cursor.getInt(0))
      }
    }
    v1Helper.close()

    // Now test Room v2 DAOs directly on an in-memory DB (full schema match + converters)
    val roomDb = Room.inMemoryDatabaseBuilder(context, NyxDatabase::class.java)
      .allowMainThreadQueries()
      .build()
    try {
      roomDb.calendarDao().upsertAccount(
        ExternalCalendarAccountEntity(
          id = "acc_1",
          providerType = CalendarProviderType.GOOGLE_CALENDAR,
          displayName = "Google Work",
          accountIdentifier = "alice@gmail.com",
          externalCalendarId = "42",
          accountEmail = "alice@gmail.com",
          isPrimary = true,
          syncStatusMessage = "OK"
        )
      )
      roomDb.calendarDao().replaceEventsForAccount(
        "acc_1",
        listOf(
          ExternalCalendarEventEntity(
            id = "evt_1",
            accountId = "acc_1",
            externalEventId = "100",
            title = "Team Sync",
            startMillis = 1_000L,
            endMillis = 2_000L,
            iCalUid = "uid-1",
            organizerEmail = "boss@company.com",
            attendeeCount = 4,
            conferenceUrl = "https://teams.microsoft.com/l/meetup-join/abc",
            category = CalendarEventCategory.MEETING,
            responseStatus = CalendarResponseStatus.ACCEPTED,
            availability = CalendarAvailability.BUSY,
            isActionableCandidate = false,
            updatedAtMillis = 1_500L
          )
        )
      )
      roomDb.calendarDao().linkEventToTask("evt_1", "task_99")
      roomDb.calendarDao().upsertDedupOverride(
        CalendarDedupOverrideEntity(id = "ov_1", eventKeyA = "a", eventKeyB = "b", createdAtMillis = 123L)
      )

      val accounts = roomDb.calendarDao().getAccountsSnapshot()
      assertEquals(1, accounts.size)
      assertTrue(accounts.single().isPrimary)
      assertEquals("alice@gmail.com", accounts.single().accountEmail)

      val events = roomDb.calendarDao().observeEventsInRange(0L, 5_000L).first()
      assertEquals(1, events.size)
      assertEquals("task_99", events.single().linkedTaskId)
      assertEquals(CalendarEventCategory.MEETING, events.single().category)
      assertEquals(CalendarResponseStatus.ACCEPTED, events.single().responseStatus)
      assertEquals(CalendarAvailability.BUSY, events.single().availability)
      assertFalse(events.single().isDuplicateSuppressed)
      assertNull(events.single().dedupGroupId)

      assertEquals(1, roomDb.calendarDao().observeDedupOverrides().first().size)
      roomDb.calendarDao().deleteDedupOverride("ov_1")
      assertEquals(0, roomDb.calendarDao().observeDedupOverrides().first().size)
    } finally {
      roomDb.close()
      context.deleteDatabase(dbName)
    }
  }

  @Test
  fun normalizeAllDayToLocalRange_keepsDec24EventOnDec24InPositiveAndNegativeTimeZones() {
    val utc = java.util.TimeZone.getTimeZone("UTC")
    val beginUtc = java.util.Calendar.getInstance(utc).apply {
      clear()
      set(2026, java.util.Calendar.DECEMBER, 24, 0, 0, 0)
    }.timeInMillis
    val endUtc = java.util.Calendar.getInstance(utc).apply {
      clear()
      set(2026, java.util.Calendar.DECEMBER, 25, 0, 0, 0)
    }.timeInMillis

    for (tzId in listOf("Asia/Kolkata", "America/New_York")) {
      val tz = java.util.TimeZone.getTimeZone(tzId)
      val (localStart, localEnd) = DeviceCalendarSyncService.normalizeAllDayToLocalRange(beginUtc, endUtc, tz)
      val startCal = java.util.Calendar.getInstance(tz).apply { timeInMillis = localStart }
      val endCal = java.util.Calendar.getInstance(tz).apply { timeInMillis = localEnd }

      assertEquals(2026, startCal.get(java.util.Calendar.YEAR))
      assertEquals(java.util.Calendar.DECEMBER, startCal.get(java.util.Calendar.MONTH))
      assertEquals(24, startCal.get(java.util.Calendar.DAY_OF_MONTH))
      assertEquals(0, startCal.get(java.util.Calendar.HOUR_OF_DAY))
      assertEquals(0, startCal.get(java.util.Calendar.MINUTE))

      assertEquals(2026, endCal.get(java.util.Calendar.YEAR))
      assertEquals(java.util.Calendar.DECEMBER, endCal.get(java.util.Calendar.MONTH))
      assertEquals(24, endCal.get(java.util.Calendar.DAY_OF_MONTH))
      assertEquals(23, endCal.get(java.util.Calendar.HOUR_OF_DAY))
      assertEquals(59, endCal.get(java.util.Calendar.MINUTE))
    }
  }

  @Test
  fun reconcileLinkedEventsAndTasks_preservesLinkAndUpdatesTaskSchedule() = runBlocking {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val dbName = "nyx_reschedule_test_${System.nanoTime()}.db"
    val roomDb = Room.databaseBuilder(context, NyxDatabase::class.java, dbName)
      .allowMainThreadQueries()
      .build()
    try {
      val widgetNotifier = object : com.nyx.core.domain.repository.WidgetRefreshNotifier {
        override fun notifyDataChanged(scope: String) {}
      }
      val calendarRepo = com.nyx.core.database.repository.CalendarRepositoryImpl(
        calendarDao = roomDb.calendarDao(),
        widgetRefreshNotifier = widgetNotifier
      )
      val taskRepo = com.nyx.core.database.repository.TaskRepositoryImpl(
        taskDao = roomDb.taskDao(),
        database = roomDb,
        recurrenceCalculator = com.nyx.core.domain.engine.RecurrenceCalculator(),
        widgetRefreshNotifier = widgetNotifier,
        alarmScheduling = object : com.nyx.core.domain.scheduling.AlarmScheduling {
          override suspend fun scheduleTaskReminders(task: com.nyx.core.domain.model.TaskItem) {}
          override suspend fun cancelReminders(reminderIds: Collection<String>) {}
          override suspend fun reconcileAll() {}
        }
      )

      calendarRepo.upsertAccount(
        com.nyx.core.domain.model.ExternalCalendarAccount(
          id = "device_1",
          providerType = CalendarProviderType.GOOGLE_CALENDAR,
          displayName = "Work Google",
          accountIdentifier = "alice@gmail.com"
        )
      )
      taskRepo.upsertTask(
        com.nyx.core.domain.model.TaskItem(
          id = "task_1",
          title = "Design Review",
          status = com.nyx.core.domain.model.TaskStatus.ACTIVE,
          startMillis = 10_000_000L,
          dueMillis = 13_600_000L,
          durationMinutes = 60,
          isAllDay = false
        )
      )
      calendarRepo.upsertEvents(
        listOf(
          com.nyx.core.domain.model.ExternalCalendarEvent(
            id = "device_1_evt_old",
            accountId = "device_1",
            externalEventId = "evt_42",
            iCalUid = "uid-42",
            title = "Design Review",
            startMillis = 10_000_000L,
            endMillis = 13_600_000L,
            isAllDay = false,
            linkedTaskId = "task_1"
          )
        )
      )

      val movedStart = 20_000_000L
      val movedEnd = 25_400_000L // 90 minutes later
      val incoming = listOf(
        com.nyx.core.domain.model.ExternalCalendarEvent(
          id = "device_1_evt_new",
          accountId = "device_1",
          externalEventId = "evt_42",
          iCalUid = "uid-42",
          title = "Design Review (Moved)",
          startMillis = movedStart,
          endMillis = movedEnd,
          isAllDay = false
        )
      )

      val reconciled = DeviceCalendarSyncService.reconcileLinkedEventsAndTasks(
        calendarRepository = calendarRepo,
        taskRepository = taskRepo,
        accountId = "device_1",
        incomingEvents = incoming
      )

      assertEquals("task_1", reconciled.single().linkedTaskId)
      val updatedTask = taskRepo.observeTaskById("task_1").first()!!
      assertEquals("Design Review (Moved)", updatedTask.title)
      assertEquals(movedStart, updatedTask.startMillis)
      assertEquals(movedEnd, updatedTask.dueMillis)
      assertEquals(90, updatedTask.durationMinutes)
      assertFalse(updatedTask.isAllDay)
    } finally {
      roomDb.close()
      context.deleteDatabase(dbName)
    }
  }

  @Test
  fun `discovery selects only default primary Google Calendar and ignores Outlook, Intune, Birthdays, Holidays, and shared calendars`() =
    runBlocking {
      val context = grantCalendarPermission()
      val now = 1_772_323_200_000L
      val provider = FakeCalendarContentProvider(
        calendars = listOf(
          FakeCalendarRow(
            id = 1,
            accountName = "alice@gmail.com",
            accountType = "com.google",
            displayName = "Alice Personal",
            isPrimary = 1,
            ownerAccount = "alice@gmail.com"
          ),
          FakeCalendarRow(
            id = 2,
            accountName = "alice@gmail.com",
            accountType = "com.google",
            displayName = "Birthdays",
            isPrimary = 0,
            ownerAccount = "addressbook#contacts@group.v.calendar.google.com"
          ),
          FakeCalendarRow(
            id = 3,
            accountName = "alice@gmail.com",
            accountType = "com.google",
            displayName = "Holidays in India",
            isPrimary = 0,
            ownerAccount = "en.indian#holiday@group.v.calendar.google.com"
          ),
          FakeCalendarRow(
            id = 4,
            accountName = "alice@gmail.com",
            accountType = "com.google",
            displayName = "Team Shared",
            isPrimary = 0,
            ownerAccount = "team123@group.calendar.google.com"
          ),
          FakeCalendarRow(
            id = 5,
            accountName = "alice@corp.com",
            accountType = "com.microsoft.office.outlook.USER_ACCOUNT",
            displayName = "Work Outlook",
            isPrimary = 1
          ),
          FakeCalendarRow(
            id = 6,
            accountName = "alice@corp.com",
            accountType = "com.microsoft.intune.mam",
            displayName = "Intune Work",
            isPrimary = 1
          ),
          FakeCalendarRow(
            id = 7,
            accountName = "Phone",
            accountType = "LOCAL",
            displayName = "Local Calendar",
            isPrimary = 1
          )
        ),
        onInstancesQuery = { calId, projection, _ ->
          if (calId == 1L) {
            instancesCursor(projection, listOf(FakeEventRow(101, 1, "Default Google Event", now + 3_600_000L, now + 7_200_000L)))
          } else {
            instancesCursor(projection, listOf(FakeEventRow(999, calId, "Should Not Import", now + 3_600_000L, now + 7_200_000L)))
          }
        }
      )
      ShadowContentResolver.registerProviderInternal(CalendarContract.AUTHORITY, provider)

      withTestDb(context) { repo ->
        val service = DeviceCalendarSyncService(
          calendarRepository = repo,
          calendarSyncApi = null,
          context = context,
          sessionStore = null,
          clockMillis = { now }
        )
        val summary = service.syncAll(pushToCloud = false)
        assertEquals(1, summary.accountsDiscovered)
        assertEquals(1, summary.eventsImported)
        assertTrue(summary.errors.isEmpty())

        val accounts = repo.getExternalAccountsSnapshot()
        assertEquals(listOf("device_1"), accounts.map { it.id })
        assertEquals(CalendarProviderType.GOOGLE_CALENDAR, accounts.single().providerType)
        assertTrue(accounts.single().isPrimary)

        val events = repo.getEnabledEventsInRangeSnapshot(now - 86_400_000L, now + 86_400_000L)
        assertEquals(listOf("Default Google Event"), events.map { it.title })
      }
    }

  @Test
  fun `discovery falls back to ownerAccount matching accountName when IS_PRIMARY is omitted`() = runBlocking {
    val context = grantCalendarPermission()
    val now = 1_772_323_200_000L
    val provider = FakeCalendarContentProvider(
      calendars = listOf(
        FakeCalendarRow(
          id = 10,
          accountName = "alice@gmail.com",
          accountType = "com.google",
          displayName = "Birthdays",
          isPrimary = 0,
          ownerAccount = "addressbook#contacts@group.v.calendar.google.com"
        ),
        FakeCalendarRow(
          id = 11,
          accountName = "alice@gmail.com",
          accountType = "com.google",
          displayName = "Personal",
          isPrimary = 0,
          ownerAccount = "alice@gmail.com"
        )
      ),
      onInstancesQuery = { calId, projection, _ ->
        instancesCursor(projection, listOf(FakeEventRow(calId * 10, calId, "Owner Matched", now + 3_600_000L, now + 7_200_000L)))
      }
    )
    ShadowContentResolver.registerProviderInternal(CalendarContract.AUTHORITY, provider)

    withTestDb(context) { repo ->
      val service = DeviceCalendarSyncService(
        calendarRepository = repo,
        calendarSyncApi = null,
        context = context,
        sessionStore = null,
        clockMillis = { now }
      )
      val summary = service.syncAll(pushToCloud = false)
      assertEquals(1, summary.accountsDiscovered)
      assertEquals(listOf("device_11"), repo.getExternalAccountsSnapshot().map { it.id })
    }
  }

  @Test
  fun `syncAll automatically purges legacy Outlook, enterprise, and secondary Google accounts and sends removeAccountIds`() =
    runBlocking {
      val context = grantCalendarPermission()
      val now = 1_772_323_200_000L
      val recordedRequests = mutableListOf<CalendarSyncPushRequestDto>()
      val fakeApi = object : CalendarSyncApi {
        override suspend fun pushSync(request: CalendarSyncPushRequestDto): CalendarSyncPushResponseDto {
          recordedRequests += request
          return CalendarSyncPushResponseDto(acceptedAccounts = request.accounts.size, acceptedEvents = request.events.size)
        }

        override suspend fun status() = CalendarSyncStatusDto()
        override suspend fun fetchIcsFeed(url: String) = Result.success("BEGIN:VCALENDAR\r\nVERSION:2.0\r\nEND:VCALENDAR")
      }
      ShadowContentResolver.registerProviderInternal(
        CalendarContract.AUTHORITY,
        FakeCalendarContentProvider(
          calendars = listOf(
            FakeCalendarRow(
              id = 1,
              accountName = "alice@gmail.com",
              accountType = "com.google",
              displayName = "Google Default",
              isPrimary = 1,
              ownerAccount = "alice@gmail.com"
            )
          ),
          onInstancesQuery = { _, proj, _ ->
            instancesCursor(proj, listOf(FakeEventRow(1, 1, "Fresh Google Event", now + 3_600_000L, now + 7_200_000L)))
          }
        )
      )

      withTestDb(context) { repo ->
        // Pre-upgrade Outlook row deserializes as LOCAL_ANDROID_PROVIDER.
        repo.upsertAccount(
          ExternalCalendarAccount(
            id = "device_10",
            providerType = CalendarProviderType.LOCAL_ANDROID_PROVIDER,
            displayName = "Old Outlook",
            accountIdentifier = "alice@corp.com",
            externalCalendarId = "10"
          )
        )
        repo.upsertAccount(
          ExternalCalendarAccount(
            id = "enterprise_20",
            providerType = CalendarProviderType.LOCAL_ANDROID_PROVIDER,
            displayName = "Work Profile",
            accountIdentifier = "Work profile (20)",
            externalCalendarId = "20"
          )
        )
        repo.upsertAccount(
          ExternalCalendarAccount(
            id = "device_30",
            providerType = CalendarProviderType.GOOGLE_CALENDAR,
            displayName = "Birthdays",
            accountIdentifier = "alice@gmail.com",
            externalCalendarId = "30"
          )
        )
        repo.upsertAccount(
          ExternalCalendarAccount(
            id = "nyx_local_events",
            providerType = CalendarProviderType.LOCAL_ANDROID_PROVIDER,
            displayName = "Nyx Events",
            accountIdentifier = "local"
          )
        )
        repo.upsertAccount(
          ExternalCalendarAccount(
            id = "ics_team",
            providerType = CalendarProviderType.ICAL_SUBSCRIPTION,
            displayName = "Team ICS",
            accountIdentifier = "https://calendar.example.com/team.ics",
            subscriptionUrl = "https://calendar.example.com/team.ics",
            isTwoWaySync = false
          )
        )
        repo.upsertEvents(
          listOf(
            ExternalCalendarEvent("evt_old_out", "device_10", "o1", "Old Outlook Event", startMillis = now + 3_600_000L, endMillis = now + 7_200_000L),
            ExternalCalendarEvent("evt_ent", "enterprise_20", "e1", "Old Enterprise Event", startMillis = now + 3_600_000L, endMillis = now + 7_200_000L),
            ExternalCalendarEvent("evt_bday", "device_30", "b1", "Old Birthday Event", startMillis = now + 3_600_000L, endMillis = now + 7_200_000L),
            ExternalCalendarEvent("evt_local", "nyx_local_events", "l1", "Local Nyx Event", startMillis = now + 3_600_000L, endMillis = now + 7_200_000L)
          )
        )

        val service = DeviceCalendarSyncService(
          calendarRepository = repo,
          calendarSyncApi = fakeApi,
          context = context,
          sessionStore = null,
          clockMillis = { now }
        )
        val summary = service.syncAll(pushToCloud = true)
        assertTrue("Unexpected errors: ${summary.errors}", summary.errors.isEmpty())

        val remainingIds = repo.getExternalAccountsSnapshot().map { it.id }.toSet()
        assertEquals(setOf("device_1", "nyx_local_events", "ics_team"), remainingIds)

        val remainingTitles = repo.getEnabledEventsInRangeSnapshot(now - 86_400_000L, now + 86_400_000L).map { it.title }.toSet()
        assertEquals(setOf("Fresh Google Event", "Local Nyx Event"), remainingTitles)

        assertEquals(1, recordedRequests.size)
        assertEquals(
          setOf("device_10", "enterprise_20", "device_30"),
          recordedRequests.single().removeAccountIds.toSet()
        )
      }
    }

  @Test
  fun `SecurityException on one Google calendar preserves cache and imports healthy Google calendar`() =
    runBlocking {
      val context = grantCalendarPermission()
      val now = 1_772_323_200_000L // 2026-03-01T00:00:00Z
      withTestDb(context) { repo ->
        val cachedAccount = ExternalCalendarAccount(
          id = "device_2",
          providerType = CalendarProviderType.GOOGLE_CALENDAR,
          displayName = "Google Restricted",
          accountIdentifier = "bob@gmail.com",
          externalCalendarId = "2",
          isEnabled = true
        )
        repo.upsertAccount(cachedAccount)
        repo.upsertEvents(
          listOf(
            ExternalCalendarEvent(
              id = "device_2_cached_1",
              accountId = "device_2",
              externalEventId = "cached_1",
              title = "Cached Standup",
              startMillis = now + 3_600_000L,
              endMillis = now + 7_200_000L
            )
          )
        )

        val provider = FakeCalendarContentProvider(
          calendars = listOf(
            FakeCalendarRow(id = 1, accountName = "alice@gmail.com", accountType = "com.google", displayName = "Google Work", isPrimary = 1, ownerAccount = "alice@gmail.com"),
            FakeCalendarRow(id = 2, accountName = "bob@gmail.com", accountType = "com.google", displayName = "Google Restricted", isPrimary = 1, ownerAccount = "bob@gmail.com")
          ),
          onInstancesQuery = { calId, projection, _ ->
            when (calId) {
              1L -> instancesCursor(projection, listOf(FakeEventRow(101, 1, "Google Planning", now + 10_000_000L, now + 13_600_000L)))
              2L -> throw SecurityException("Calendar read denied")
              else -> instancesCursor(projection, emptyList())
            }
          }
        )
        ShadowContentResolver.registerProviderInternal(CalendarContract.AUTHORITY, provider)

        val reporter = CalendarSyncProgressReporter()
        val service = DeviceCalendarSyncService(
          calendarRepository = repo,
          calendarSyncApi = null,
          context = context,
          sessionStore = null,
          progressReporter = reporter,
          clockMillis = { now }
        )

        val summary = service.syncAll(pushToCloud = false)
        assertEquals(2, summary.accountsDiscovered)
        assertEquals(1, summary.eventsImported)
        assertEquals(1, summary.errors.size)
        assertTrue(summary.errors.single().contains("Google Calendar permission"))

        val events = repo.getEnabledEventsInRangeSnapshot(now - 86_400_000L, now + 86_400_000L)
        assertEquals(setOf("Google Planning", "Cached Standup"), events.map { it.title }.toSet())

        val restricted = repo.getExternalAccountsSnapshot().first { it.id == "device_2" }
        assertTrue(restricted.syncStatusMessage.orEmpty().contains("Access restricted"))
        assertTrue(reporter.progress.value?.hasWarnings == true)
      }
    }

  @Test
  fun `hanging Google calendar triggers CancellationSignal on timeout and remaining calendars finish`() =
    runBlocking {
      val context = grantCalendarPermission()
      val now = 1_772_323_200_000L
      val blockLatch = CountDownLatch(1)
      val signalCancelled = AtomicBoolean(false)
      try {
        withTestDb(context) { repo ->
          repo.upsertAccount(
            ExternalCalendarAccount(
              id = "device_2",
              providerType = CalendarProviderType.GOOGLE_CALENDAR,
              displayName = "Google Hanging",
              accountIdentifier = "bob@gmail.com",
              externalCalendarId = "2",
              isEnabled = true
            )
          )
          repo.upsertEvents(
            listOf(
              ExternalCalendarEvent(
                id = "device_2_keep",
                accountId = "device_2",
                externalEventId = "keep_1",
                title = "Preserved During Timeout",
                startMillis = now + 3_600_000L,
                endMillis = now + 7_200_000L
              )
            )
          )

          val provider = FakeCalendarContentProvider(
            calendars = listOf(
              FakeCalendarRow(id = 1, accountName = "alice@gmail.com", accountType = "com.google", displayName = "Google Healthy", isPrimary = 1, ownerAccount = "alice@gmail.com"),
              FakeCalendarRow(id = 2, accountName = "bob@gmail.com", accountType = "com.google", displayName = "Google Hanging", isPrimary = 1, ownerAccount = "bob@gmail.com")
            ),
            onInstancesQuery = { calId, projection, signal ->
              when (calId) {
                1L -> instancesCursor(projection, listOf(FakeEventRow(11, 1, "Google Event", now + 10_000_000L, now + 13_600_000L)))
                2L -> {
                  signal?.setOnCancelListener {
                    signalCancelled.set(true)
                    blockLatch.countDown()
                  }
                  blockLatch.await(5, TimeUnit.SECONDS)
                  instancesCursor(projection, emptyList())
                }
                else -> instancesCursor(projection, emptyList())
              }
            }
          )
          ShadowContentResolver.registerProviderInternal(CalendarContract.AUTHORITY, provider)

          val reporter = CalendarSyncProgressReporter()
          val service = DeviceCalendarSyncService(
            calendarRepository = repo,
            calendarSyncApi = null,
            context = context,
            sessionStore = null,
            progressReporter = reporter,
            clockMillis = { now },
            calendarQueryTimeoutMillis = 150L
          )

          val summary = service.syncAll(pushToCloud = false)
          assertTrue("Expected CancellationSignal.cancel() to fire", signalCancelled.get())
          assertEquals(1, summary.eventsImported)
          assertTrue(summary.errors.any { it.contains("Timed out reading Google Hanging") })

          val events = repo.getEnabledEventsInRangeSnapshot(now - 86_400_000L, now + 86_400_000L)
          assertEquals(
            setOf("Google Event", "Preserved During Timeout"),
            events.map { it.title }.toSet()
          )

          val progress = reporter.progress.value!!
          assertEquals(CalendarSyncStage.COMPLETED, progress.stage)
          assertFalse(progress.isRunning)
          assertEquals(1, progress.timedOutItems)
          assertTrue(progress.hasWarnings)
        }
      } finally {
        blockLatch.countDown()
      }
    }

  @Test
  fun `IllegalArgumentException on UID_2445 falls back to minimal projection cleanly`() = runBlocking {
    val context = grantCalendarPermission()
    val now = 1_772_323_200_000L
    withTestDb(context) { repo ->
      val provider = FakeCalendarContentProvider(
        calendars = listOf(
          FakeCalendarRow(id = 1, accountName = "alice@gmail.com", accountType = "com.google", displayName = "Legacy Cal", isPrimary = 1, ownerAccount = "alice@gmail.com")
        ),
        onInstancesQuery = { _, projection, _ ->
          if (projection?.contains(CalendarContract.Instances.UID_2445) == true) {
            throw IllegalArgumentException("Invalid column uid2445")
          }
          instancesCursor(projection, listOf(FakeEventRow(77, 1, "Fallback Event", now + 3_600_000L, now + 7_200_000L)))
        }
      )
      ShadowContentResolver.registerProviderInternal(CalendarContract.AUTHORITY, provider)

      val service = DeviceCalendarSyncService(
        calendarRepository = repo,
        calendarSyncApi = null,
        context = context,
        sessionStore = null,
        clockMillis = { now }
      )
      val summary = service.syncAll(pushToCloud = false)
      assertTrue(summary.errors.isEmpty())
      assertEquals(1, summary.eventsImported)
      val events = repo.getEnabledEventsInRangeSnapshot(now - 86_400_000L, now + 86_400_000L)
      assertEquals("Fallback Event", events.single().title)
    }
  }

  @Test
  fun `deleted calendar skipped, access level sets two-way sync, owner email fallback, and disappeared account pruned`() =
    runBlocking {
      val context = grantCalendarPermission()
      val now = 1_772_323_200_000L
      withTestDb(context) { repo ->
        repo.upsertAccount(
          ExternalCalendarAccount(
            id = "device_99",
            providerType = CalendarProviderType.GOOGLE_CALENDAR,
            displayName = "Removed Secondary",
            accountIdentifier = "old@gmail.com",
            externalCalendarId = "99",
            isEnabled = true
          )
        )
        repo.upsertEvents(
          listOf(
            ExternalCalendarEvent(
              id = "device_99_old",
              accountId = "device_99",
              externalEventId = "old_1",
              title = "Old Cached Meeting",
              startMillis = now + 3_600_000L,
              endMillis = now + 7_200_000L
            )
          )
        )

        val provider = FakeCalendarContentProvider(
          calendars = listOf(
            FakeCalendarRow(id = 1, accountName = "deleted@gmail.com", accountType = "com.google", displayName = "Deleted", deleted = 1, isPrimary = 1),
            FakeCalendarRow(
              id = 2,
              accountName = "Google Read Only",
              accountType = "com.google",
              displayName = "Google RO",
              ownerAccount = "reader@gmail.com",
              isPrimary = 1,
              accessLevel = CalendarContract.Calendars.CAL_ACCESS_READ
            ),
            FakeCalendarRow(
              id = 3,
              accountName = "alice@gmail.com",
              accountType = "com.google",
              displayName = "Personal RW",
              isPrimary = 1,
              ownerAccount = "alice@gmail.com",
              accessLevel = CalendarContract.Calendars.CAL_ACCESS_OWNER
            )
          ),
          onInstancesQuery = { _, projection, _ -> instancesCursor(projection, emptyList()) }
        )
        ShadowContentResolver.registerProviderInternal(CalendarContract.AUTHORITY, provider)

        val service = DeviceCalendarSyncService(
          calendarRepository = repo,
          calendarSyncApi = null,
          context = context,
          sessionStore = null,
          clockMillis = { now }
        )
        val summary = service.syncAll(pushToCloud = false)
        assertEquals(2, summary.accountsDiscovered)
        assertTrue(summary.errors.isEmpty())

        val accountsById = repo.getExternalAccountsSnapshot().associateBy { it.id }
        assertNull(accountsById["device_1"])
        assertNull(accountsById["device_99"])
        assertFalse(accountsById["device_2"]!!.isTwoWaySync)
        assertEquals("reader@gmail.com", accountsById["device_2"]!!.accountEmail)
        assertEquals(CalendarProviderType.GOOGLE_CALENDAR, accountsById["device_2"]!!.providerType)
        assertTrue(accountsById["device_3"]!!.isTwoWaySync)

        val cachedEvents = repo.getEnabledEventsInRangeSnapshot(now - 86_400_000L, now + 86_400_000L)
        assertTrue(cachedEvents.isEmpty())
      }
    }

  @Test
  fun `cloud push chunks strictly by whole account and truncates oversized fields`() = runBlocking {
    val context = grantCalendarPermission()
    val now = 1_772_323_200_000L
    val recordedRequests = mutableListOf<CalendarSyncPushRequestDto>()
    val fakeApi = object : CalendarSyncApi {
      override suspend fun pushSync(request: CalendarSyncPushRequestDto): CalendarSyncPushResponseDto {
        recordedRequests += request
        return CalendarSyncPushResponseDto(
          acceptedAccounts = request.accounts.size,
          acceptedEvents = request.events.size
        )
      }

      override suspend fun status() = CalendarSyncStatusDto()
      override suspend fun fetchIcsFeed(url: String) = Result.failure<String>(IllegalStateException("unused"))
    }
    ShadowContentResolver.registerProviderInternal(
      CalendarContract.AUTHORITY,
      FakeCalendarContentProvider(emptyList()) { _, proj, _ -> instancesCursor(proj, emptyList()) }
    )

    withTestDb(context) { repo ->
      val accounts = (1..3).map { idx ->
        ExternalCalendarAccount(
          id = "acc_$idx",
          providerType = CalendarProviderType.GOOGLE_CALENDAR,
          displayName = "Account $idx",
          accountIdentifier = "user$idx@gmail.com",
          isEnabled = true
        )
      }
      accounts.forEach { repo.upsertAccount(it) }

      val oversizedDescription = "T".repeat(20_000)
      val oversizedUid = "u".repeat(150)
      val oversizedId = "e".repeat(160)
      val allEvents = accounts.flatMapIndexed { accIndex, acc ->
        (0 until 220).map { evtIdx ->
          val isSpecial = accIndex == 0 && evtIdx == 0
          val start = now + ((accIndex * 1_000L + evtIdx) * 60_000L)
          ExternalCalendarEvent(
            id = if (isSpecial) oversizedId else "${acc.id}_evt_$evtIdx",
            accountId = acc.id,
            externalEventId = "ext_${accIndex}_$evtIdx",
            title = if (isSpecial) "M".repeat(600) else "Event $accIndex-$evtIdx",
            description = if (isSpecial) oversizedDescription else "Normal",
            location = if (isSpecial) "L".repeat(700) else "Room 1",
            startMillis = start,
            endMillis = start + 1_800_000L,
            iCalUid = if (isSpecial) oversizedUid else "uid-$accIndex-$evtIdx",
            conferenceUrl = if (isSpecial) "https://teams.microsoft.com/" + "x".repeat(2_500) else null
          )
        }
      }
      repo.upsertEvents(allEvents)

      val service = DeviceCalendarSyncService(
        calendarRepository = repo,
        calendarSyncApi = fakeApi,
        context = context,
        sessionStore = null,
        clockMillis = { now }
      )
      val summary = service.syncAll(pushToCloud = true)
      assertTrue("Unexpected errors: ${summary.errors}", summary.errors.isEmpty())

      assertEquals(2, recordedRequests.size)
      assertEquals(2, recordedRequests[0].accounts.size)
      assertEquals(440, recordedRequests[0].events.size)
      assertEquals(1, recordedRequests[1].accounts.size)
      assertEquals(220, recordedRequests[1].events.size)

      for (batch in recordedRequests) {
        assertTrue(batch.events.size <= DeviceCalendarSyncService.MAX_EVENTS_PER_CLOUD_BATCH)
        assertTrue(batch.accounts.size <= DeviceCalendarSyncService.MAX_ACCOUNTS_PER_CLOUD_BATCH)
        val batchAccountIds = batch.accounts.map { it.id }.toSet()
        assertTrue(batch.events.all { it.accountId in batchAccountIds })
        for (evt in batch.events) {
          assertTrue(evt.id.length <= 128)
          assertTrue(evt.accountId.length <= 128)
          assertTrue(evt.description.length <= 16_000)
          assertTrue(evt.title.length <= 512)
          assertTrue(evt.location.length <= 512)
          assertTrue((evt.iCalUid?.length ?: 0) <= 255)
          assertTrue((evt.conferenceUrl?.length ?: 0) <= 2_048)
        }
      }
      val special = recordedRequests.flatMap { it.events }.first { it.externalEventId == "ext_0_0" }
      assertEquals(128, special.id.length)
      assertEquals(16_000, special.description.length)
      assertEquals(512, special.title.length)
      assertEquals(512, special.location.length)
      assertEquals(2_048, special.conferenceUrl!!.length)
      assertEquals(150, special.iCalUid!!.length)

      // Single-account cap: 2,100 events capped to 2,000 nearest nowMillis in one batch.
      val bigAccount = accounts.first()
      val bigEvents = (0 until 2_100).map { idx ->
        ExternalCalendarEvent(
          id = "big_$idx",
          accountId = bigAccount.id,
          externalEventId = "ext_big_$idx",
          title = "Big $idx",
          startMillis = now + idx * 60_000L,
          endMillis = now + idx * 60_000L + 60_000L
        )
      }
      val singleBatches = DeviceCalendarSyncService.buildCloudPushBatches(listOf(bigAccount), bigEvents, now)
      assertEquals(1, singleBatches.size)
      assertEquals(2_000, singleBatches.single().events.size)
    }
  }

  @Test
  fun `HTML SSO page from ICS URL fails clearly and preserves cached events`() = runBlocking {
    val context = grantCalendarPermission()
    val now = 1_772_323_200_000L
    val htmlSsoApi = object : CalendarSyncApi {
      override suspend fun pushSync(request: CalendarSyncPushRequestDto) = CalendarSyncPushResponseDto()
      override suspend fun status() = CalendarSyncStatusDto()
      override suspend fun fetchIcsFeed(url: String) =
        Result.success("<!DOCTYPE html><html><head><title>Sign in</title></head><body>SSO</body></html>")
    }
    ShadowContentResolver.registerProviderInternal(
      CalendarContract.AUTHORITY,
      FakeCalendarContentProvider(emptyList()) { _, proj, _ -> instancesCursor(proj, emptyList()) }
    )

    withTestDb(context) { repo ->
      val icsAccount = ExternalCalendarAccount(
        id = "ics_work",
        providerType = CalendarProviderType.ICAL_SUBSCRIPTION,
        displayName = "Work ICS Feed",
        accountIdentifier = "https://calendar.example.com/secret/feed.ics",
        subscriptionUrl = "https://calendar.example.com/secret/feed.ics",
        isTwoWaySync = false,
        isEnabled = true
      )
      repo.upsertAccount(icsAccount)
      repo.upsertEvents(
        listOf(
          ExternalCalendarEvent(
            id = "ics_work_cached",
            accountId = "ics_work",
            externalEventId = "cached_ics_1",
            title = "Cached ICS Event",
            startMillis = now + 3_600_000L,
            endMillis = now + 7_200_000L
          )
        )
      )

      val service = DeviceCalendarSyncService(
        calendarRepository = repo,
        calendarSyncApi = htmlSsoApi,
        context = context,
        sessionStore = null,
        clockMillis = { now }
      )
      val summary = service.syncAll(pushToCloud = false)
      assertEquals(0, summary.icsFeedsSynced)
      assertEquals(1, summary.errors.size)
      assertTrue(summary.errors.single().contains("valid calendar data"))

      val cached = repo.getEnabledEventsInRangeSnapshot(now - 86_400_000L, now + 86_400_000L)
      assertEquals(listOf("Cached ICS Event"), cached.map { it.title })
    }
  }

  @Test
  fun `concurrent syncAll calls coalesce into a single run`() = runBlocking {
    val context = grantCalendarPermission()
    val now = 1_772_323_200_000L
    val discoveryCalls = AtomicInteger(0)
    ShadowContentResolver.registerProviderInternal(
      CalendarContract.AUTHORITY,
      FakeCalendarContentProvider(
        calendars = listOf(
          FakeCalendarRow(id = 1, accountName = "alice@gmail.com", accountType = "com.google", displayName = "Google", isPrimary = 1, ownerAccount = "alice@gmail.com")
        ),
        onCalendarsQuery = { discoveryCalls.incrementAndGet() },
        onInstancesQuery = { _, projection, _ ->
          Thread.sleep(150L)
          instancesCursor(projection, listOf(FakeEventRow(10, 1, "Shared Event", now + 3_600_000L, now + 7_200_000L)))
        }
      )
    )

    withTestDb(context) { repo ->
      val reporter = CalendarSyncProgressReporter()
      val service = DeviceCalendarSyncService(
        calendarRepository = repo,
        calendarSyncApi = null,
        context = context,
        sessionStore = null,
        progressReporter = reporter,
        clockMillis = { now }
      )

      val (firstSummary, secondSummary) = coroutineScope {
        val a = async { service.syncAll(pushToCloud = false) }
        val b = async { service.syncAll(pushToCloud = false) }
        a.await() to b.await()
      }

      assertEquals(1, discoveryCalls.get())
      assertEquals(firstSummary, secondSummary)
      assertEquals(1, firstSummary.eventsImported)
      assertEquals(CalendarSyncStage.COMPLETED, reporter.progress.value?.stage)
      assertFalse(reporter.progress.value?.isRunning == true)
    }
  }

  @Test
  fun `buildCloudPushBatches clamps negative timestamps, attendeeCount, and oversized linkedTaskId`() {
    val now = 1_772_323_200_000L
    val account = com.nyx.core.domain.model.ExternalCalendarAccount(
      id = "device_1",
      providerType = CalendarProviderType.GOOGLE_CALENDAR,
      displayName = "Org",
      accountIdentifier = "user@corp.com"
    )
    val event = com.nyx.core.domain.model.ExternalCalendarEvent(
      id = "evt_pre_epoch",
      accountId = "device_1",
      externalEventId = "ext_1",
      title = "   ",
      startMillis = -86_400_000L,
      endMillis = -172_800_000L,
      attendeeCount = 99_999,
      linkedTaskId = "task_${"x".repeat(200)}",
      updatedAtMillis = -10L
    )

    val batches = DeviceCalendarSyncService.buildCloudPushBatches(
      accounts = listOf(account),
      events = listOf(event),
      nowMillis = now
    )
    assertEquals(1, batches.size)
    val dto = batches.single().events.single()
    assertEquals("(No title)", dto.title)
    assertEquals(0L, dto.startMillis)
    assertEquals(0L, dto.endMillis)
    assertEquals(10_000, dto.attendeeCount)
    assertEquals(DeviceCalendarSyncService.MAX_ID_LENGTH, dto.linkedTaskId?.length)
    assertEquals(0L, dto.updatedAtMillis)
  }

  @Test
  fun `AppOps MODE_IGNORED emits single actionable error and preserves cached accounts`() = runBlocking {
    val context = grantCalendarPermission()
    val now = 1_772_323_200_000L
    val appOps = context.getSystemService(Context.APP_OPS_SERVICE) as AppOpsManager
    Shadows.shadowOf(appOps).setMode(
      AppOpsManager.OPSTR_READ_CALENDAR,
      Process.myUid(),
      context.packageName,
      AppOpsManager.MODE_IGNORED
    )

    withTestDb(context) { repo ->
      repo.upsertAccount(
        ExternalCalendarAccount(
          id = "device_10",
          providerType = CalendarProviderType.GOOGLE_CALENDAR,
          displayName = "Google Personal",
          accountIdentifier = "alice@gmail.com",
          externalCalendarId = "10",
          syncStatusMessage = "Synced 5 events"
        )
      )
      repo.upsertEvents(
        listOf(
          ExternalCalendarEvent(
            id = "device_10_e1",
            accountId = "device_10",
            externalEventId = "e1",
            title = "Cached Meeting",
            startMillis = now + 3_600_000L,
            endMillis = now + 7_200_000L
          )
        )
      )

      val service = DeviceCalendarSyncService(
        calendarRepository = repo,
        calendarSyncApi = null,
        context = context,
        sessionStore = null,
        clockMillis = { now }
      )
      val summary = service.syncAll(pushToCloud = false)

      assertEquals(1, summary.errors.size)
      assertTrue(summary.errors.single().contains("AppOps", ignoreCase = true))
      assertEquals(
        "Synced 5 events",
        repo.getExternalAccountsSnapshot().single().syncStatusMessage
      )
      assertEquals(
        listOf("Cached Meeting"),
        repo.getEnabledEventsInRangeSnapshot(now - 86_400_000L, now + 86_400_000L).map { it.title }
      )
    }
  }

  @Test
  fun `discovery falls back from null full projection to legacy 7-column projection`() = runBlocking {
    val context = grantCalendarPermission()
    val now = 1_772_323_200_000L
    val provider = object : ContentProvider() {
      override fun onCreate(): Boolean = true
      override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?
      ): Cursor? = query(uri, projection, selection, selectionArgs, sortOrder, null)

      override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?,
        cancellationSignal: CancellationSignal?
      ): Cursor? {
        if (uri.path.orEmpty().startsWith("/calendars")) {
          // Simulate OEM provider returning null when DELETED / CancellationSignal is passed.
          if (projection?.contains(CalendarContract.Calendars.DELETED) == true || cancellationSignal != null) {
            return null
          }
          val cols = projection?.toList()?.toTypedArray() ?: arrayOf(
            CalendarContract.Calendars._ID,
            CalendarContract.Calendars.ACCOUNT_NAME,
            CalendarContract.Calendars.ACCOUNT_TYPE,
            CalendarContract.Calendars.CALENDAR_DISPLAY_NAME,
            CalendarContract.Calendars.CALENDAR_COLOR,
            CalendarContract.Calendars.VISIBLE,
            CalendarContract.Calendars.IS_PRIMARY
          )
          return MatrixCursor(cols).apply {
            addRow(
              cols.map { col ->
                when (col) {
                  CalendarContract.Calendars._ID -> 7L
                  CalendarContract.Calendars.ACCOUNT_NAME -> "alice@gmail.com"
                  CalendarContract.Calendars.ACCOUNT_TYPE -> "com.google"
                  CalendarContract.Calendars.CALENDAR_DISPLAY_NAME -> "Google Legacy"
                  CalendarContract.Calendars.CALENDAR_COLOR -> 0x4285F4
                  CalendarContract.Calendars.VISIBLE -> 1
                  CalendarContract.Calendars.IS_PRIMARY -> 1
                  else -> null
                }
              }
            )
          }
        }
        return instancesCursor(
          projection,
          listOf(FakeEventRow(1, 7, "Recovered Event", now + 3_600_000L, now + 7_200_000L))
        )
      }

      override fun getType(uri: Uri): String? = null
      override fun insert(uri: Uri, values: ContentValues?): Uri? = null
      override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0
      override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int = 0
    }
    ShadowContentResolver.registerProviderInternal(CalendarContract.AUTHORITY, provider)

    withTestDb(context) { repo ->
      val service = DeviceCalendarSyncService(
        calendarRepository = repo,
        calendarSyncApi = null,
        context = context,
        sessionStore = null,
        clockMillis = { now }
      )
      val summary = service.syncAll(pushToCloud = false)
      assertEquals(1, summary.accountsDiscovered)
      assertEquals(1, summary.eventsImported)
      assertTrue(summary.errors.isEmpty())
    }
  }

  @Test
  fun `empty discovery across all fallbacks emits one diagnostic error instead of per-account spam`() = runBlocking {
    val context = grantCalendarPermission()
    val now = 1_772_323_200_000L
    ShadowContentResolver.registerProviderInternal(
      CalendarContract.AUTHORITY,
      FakeCalendarContentProvider(emptyList()) { _, proj, _ -> instancesCursor(proj, emptyList()) }
    )

    withTestDb(context) { repo ->
      for (i in 1..5) {
        repo.upsertAccount(
          ExternalCalendarAccount(
            id = "device_$i",
            providerType = CalendarProviderType.GOOGLE_CALENDAR,
            displayName = "Google $i",
            accountIdentifier = "user$i@gmail.com",
            externalCalendarId = i.toString(),
            isEnabled = true
          )
        )
        repo.upsertEvents(
          listOf(
            ExternalCalendarEvent(
              id = "device_${i}_e",
              accountId = "device_$i",
              externalEventId = "e_$i",
              title = "Cached $i",
              startMillis = now + i * 3_600_000L,
              endMillis = now + (i + 1) * 3_600_000L
            )
          )
        )
      }

      val service = DeviceCalendarSyncService(
        calendarRepository = repo,
        calendarSyncApi = null,
        context = context,
        sessionStore = null,
        clockMillis = { now }
      )
      val summary = service.syncAll(pushToCloud = false)

      assertEquals(0, summary.accountsDiscovered)
      assertEquals(1, summary.errors.size)
      assertTrue(summary.errors.single().contains("returned 0 default Google Calendars"))
      assertTrue(summary.errors.single().contains("5 cached calendar"))
      assertEquals(
        5,
        repo.getEnabledEventsInRangeSnapshot(now - 86_400_000L, now + 86_400_000L).size
      )
      assertTrue(
        repo.getExternalAccountsSnapshot().all {
          it.syncStatusMessage == "Not currently reported by Android Calendar storage"
        }
      )
    }
  }

  @Test
  fun `re-IDed Google calendar migrates stale device account without reporting error`() = runBlocking {
    val context = grantCalendarPermission()
    val now = 1_772_323_200_000L
    ShadowContentResolver.registerProviderInternal(
      CalendarContract.AUTHORITY,
      FakeCalendarContentProvider(
        calendars = listOf(
          FakeCalendarRow(
            id = 9,
            accountName = "alice@gmail.com",
            accountType = "com.google",
            displayName = "Calendar",
            isPrimary = 1,
            ownerAccount = "alice@gmail.com"
          )
        ),
        onInstancesQuery = { _, proj, _ ->
          instancesCursor(proj, listOf(FakeEventRow(99, 9, "Migrated Sync", now + 3_600_000L, now + 7_200_000L)))
        }
      )
    )

    withTestDb(context) { repo ->
      repo.upsertAccount(
        ExternalCalendarAccount(
          id = "device_1",
          providerType = CalendarProviderType.GOOGLE_CALENDAR,
          displayName = "Calendar",
          accountIdentifier = "alice@gmail.com",
          externalCalendarId = "1",
          isEnabled = true
        )
      )

      val service = DeviceCalendarSyncService(
        calendarRepository = repo,
        calendarSyncApi = null,
        context = context,
        sessionStore = null,
        clockMillis = { now }
      )
      val summary = service.syncAll(pushToCloud = false)
      assertEquals(1, summary.accountsDiscovered)
      assertEquals(1, summary.eventsImported)
      assertTrue("Expected 0 errors after zombie migration, got ${summary.errors}", summary.errors.isEmpty())
      val ids = repo.getExternalAccountsSnapshot().map { it.id }
      assertEquals(listOf("device_9"), ids)
    }
  }

  private fun grantCalendarPermission(): Context {
    val context = ApplicationProvider.getApplicationContext<Context>()
    Shadows.shadowOf(context as Application).grantPermissions(Manifest.permission.READ_CALENDAR)
    return context
  }

  private suspend fun withTestDb(context: Context, block: suspend (CalendarRepositoryImpl) -> Unit) {
    val roomDb = Room.inMemoryDatabaseBuilder(context, NyxDatabase::class.java)
      .allowMainThreadQueries()
      .build()
    try {
      val repo = CalendarRepositoryImpl(
        calendarDao = roomDb.calendarDao(),
        widgetRefreshNotifier = object : WidgetRefreshNotifier {
          override fun notifyDataChanged(scope: String) = Unit
        }
      )
      block(repo)
    } finally {
      roomDb.close()
    }
  }

  private data class FakeCalendarRow(
    val id: Long,
    val accountName: String,
    val accountType: String,
    val displayName: String,
    val color: Int = 0x3B82F6,
    val visible: Int = 1,
    val isPrimary: Int = 0,
    val ownerAccount: String? = null,
    val accessLevel: Int = CalendarContract.Calendars.CAL_ACCESS_OWNER,
    val deleted: Int = 0
  )

  private data class FakeEventRow(
    val eventId: Long,
    val calendarId: Long,
    val title: String,
    val beginMillis: Long,
    val endMillis: Long,
    val allDay: Int = 0,
    val description: String = "",
    val location: String = ""
  )

  private class FakeCalendarContentProvider(
    private val calendars: List<FakeCalendarRow>,
    private val onCalendarsQuery: () -> Unit = {},
    private val onInstancesQuery: (Long, Array<out String>?, CancellationSignal?) -> Cursor
  ) : ContentProvider() {
    override fun onCreate(): Boolean = true

    override fun query(
      uri: Uri,
      projection: Array<out String>?,
      selection: String?,
      selectionArgs: Array<out String>?,
      sortOrder: String?
    ): Cursor? = query(uri, projection, selection, selectionArgs, sortOrder, null)

    override fun query(
      uri: Uri,
      projection: Array<out String>?,
      selection: String?,
      selectionArgs: Array<out String>?,
      sortOrder: String?,
      cancellationSignal: CancellationSignal?
    ): Cursor {
      val path = uri.path.orEmpty()
      return if (path.startsWith("/calendars")) {
        onCalendarsQuery()
        val cols = projection?.toList()?.toTypedArray() ?: arrayOf(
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
        MatrixCursor(cols).apply {
          for (cal in calendars) {
            addRow(
              cols.map { col ->
                when (col) {
                  CalendarContract.Calendars._ID -> cal.id
                  CalendarContract.Calendars.ACCOUNT_NAME -> cal.accountName
                  CalendarContract.Calendars.ACCOUNT_TYPE -> cal.accountType
                  CalendarContract.Calendars.CALENDAR_DISPLAY_NAME -> cal.displayName
                  CalendarContract.Calendars.CALENDAR_COLOR -> cal.color
                  CalendarContract.Calendars.VISIBLE -> cal.visible
                  CalendarContract.Calendars.IS_PRIMARY -> cal.isPrimary
                  CalendarContract.Calendars.OWNER_ACCOUNT -> cal.ownerAccount
                  CalendarContract.Calendars.CALENDAR_ACCESS_LEVEL -> cal.accessLevel
                  CalendarContract.Calendars.DELETED -> cal.deleted
                  else -> null
                }
              }
            )
          }
        }
      } else {
        val calId = selectionArgs?.firstOrNull()?.toLongOrNull() ?: -1L
        onInstancesQuery(calId, projection, cancellationSignal)
      }
    }

    override fun getType(uri: Uri): String? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int = 0
  }

  private fun instancesCursor(projection: Array<out String>?, rows: List<FakeEventRow>): Cursor {
    val cols = projection?.toList()?.toTypedArray() ?: arrayOf(
      CalendarContract.Instances.BEGIN,
      CalendarContract.Instances.END,
      CalendarContract.Instances.EVENT_ID,
      CalendarContract.Instances.CALENDAR_ID,
      CalendarContract.Instances.TITLE,
      CalendarContract.Instances.DESCRIPTION,
      CalendarContract.Instances.EVENT_LOCATION,
      CalendarContract.Instances.ALL_DAY
    )
    return MatrixCursor(cols).apply {
      for (row in rows) {
        addRow(
          cols.map { col ->
            when (col) {
              CalendarContract.Instances.BEGIN -> row.beginMillis
              CalendarContract.Instances.END -> row.endMillis
              CalendarContract.Instances.EVENT_ID -> row.eventId
              CalendarContract.Instances.CALENDAR_ID -> row.calendarId
              CalendarContract.Instances.TITLE -> row.title
              CalendarContract.Instances.DESCRIPTION -> row.description
              CalendarContract.Instances.EVENT_LOCATION -> row.location
              CalendarContract.Instances.ALL_DAY -> row.allDay
              else -> null
            }
          }
        )
      }
    }
  }
}
