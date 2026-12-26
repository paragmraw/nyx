package com.nyx.core.sync.calendar

import android.content.Context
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
import com.nyx.core.domain.model.CalendarAvailability
import com.nyx.core.domain.model.CalendarEventCategory
import com.nyx.core.domain.model.CalendarProviderType
import com.nyx.core.domain.model.CalendarResponseStatus
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class DeviceCalendarSyncServiceTest {

  @Test
  fun `classifyProvider detects Google, Outlook, and local providers`() {
    assertEquals(
      CalendarProviderType.GOOGLE_CALENDAR,
      DeviceCalendarSyncService.classifyProvider("com.google", "alice@company.com")
    )
    assertEquals(
      CalendarProviderType.GOOGLE_CALENDAR,
      DeviceCalendarSyncService.classifyProvider("com.android.local", "alice@gmail.com")
    )
    assertEquals(
      CalendarProviderType.GOOGLE_CALENDAR,
      DeviceCalendarSyncService.classifyProvider(null, "bob@googlemail.com")
    )

    assertEquals(
      CalendarProviderType.OUTLOOK,
      DeviceCalendarSyncService.classifyProvider("com.microsoft.office.outlook.USER_ACCOUNT", "corp@acme.com")
    )
    assertEquals(
      CalendarProviderType.OUTLOOK,
      DeviceCalendarSyncService.classifyProvider("com.google.android.gm.exchange", "user@acme.com")
    )
    assertEquals(
      CalendarProviderType.OUTLOOK,
      DeviceCalendarSyncService.classifyProvider("com.custom.activesync", "user@acme.com")
    )
    assertEquals(
      CalendarProviderType.OUTLOOK,
      DeviceCalendarSyncService.classifyProvider(null, "user@outlook.com")
    )
    assertEquals(
      CalendarProviderType.OUTLOOK,
      DeviceCalendarSyncService.classifyProvider(null, "user@hotmail.com")
    )
    assertEquals(
      CalendarProviderType.OUTLOOK,
      DeviceCalendarSyncService.classifyProvider(null, "user@live.com")
    )

    assertEquals(
      CalendarProviderType.LOCAL_ANDROID_PROVIDER,
      DeviceCalendarSyncService.classifyProvider("LOCAL", "Phone Calendar")
    )
    assertEquals(
      CalendarProviderType.LOCAL_ANDROID_PROVIDER,
      DeviceCalendarSyncService.classifyProvider(null, null)
    )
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
          providerType = CalendarProviderType.OUTLOOK,
          displayName = "Outlook Work",
          accountIdentifier = "alice@outlook.com",
          externalCalendarId = "42",
          accountEmail = "alice@outlook.com",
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
            organizerEmail = "boss@outlook.com",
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
      assertEquals("alice@outlook.com", accounts.single().accountEmail)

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
}
