package com.nyx

import android.Manifest
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.provider.CalendarContract
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.test.core.app.ApplicationProvider
import androidx.test.espresso.Espresso
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.work.WorkManager
import com.nyx.core.domain.engine.FilterEvaluator
import com.nyx.core.domain.model.CalendarProviderType
import com.nyx.core.domain.model.ExternalCalendarAccount
import com.nyx.core.domain.model.ExternalCalendarEvent
import com.nyx.core.domain.repository.CalendarRepository
import com.nyx.core.sync.calendar.CalendarSyncProgress
import com.nyx.core.sync.calendar.CalendarSyncProgressReporter
import com.nyx.core.sync.calendar.CalendarSyncScheduler
import com.nyx.core.sync.calendar.CalendarSyncStage
import dagger.hilt.android.EntryPointAccessors
import java.util.Calendar
import java.util.TimeZone
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Rigorous end-to-end tests on the Pixel 9 virtual device exercising the real Android
 * CalendarProvider2, WorkManager CalendarSyncWorker, DeviceCalendarSyncService, Room persistence,
 * default Google Calendar filtering, stale Outlook purge, truncation, error surfacing,
 * Cancel/Retry controls, and stuck-work health recovery even while PERIODIC_WORK sits ENQUEUED.
 */
@RunWith(AndroidJUnit4::class)
class CalendarSyncInstrumentedTest {

  @get:Rule
  val composeRule = createAndroidComposeRule<MainActivity>()

  private lateinit var context: Context
  private lateinit var calendarRepository: CalendarRepository
  private lateinit var progressReporter: CalendarSyncProgressReporter
  private lateinit var scheduler: CalendarSyncScheduler

  private val createdProviderCalendars = mutableListOf<Triple<Long, String, String>>()
  private val seededAccountIds = mutableListOf<String>()

  @Before
  fun setUp() = runBlocking {
    context = ApplicationProvider.getApplicationContext()
    val automation = InstrumentationRegistry.getInstrumentation().uiAutomation
    automation.grantRuntimePermission(context.packageName, Manifest.permission.READ_CALENDAR)
    automation.grantRuntimePermission(context.packageName, Manifest.permission.WRITE_CALENDAR)
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
      automation.grantRuntimePermission(context.packageName, Manifest.permission.POST_NOTIFICATIONS)
    }

    val entry = EntryPointAccessors.fromApplication(context, CalendarDebugEntryPoint::class.java)
    calendarRepository = entry.calendarRepository()
    progressReporter = entry.calendarSyncProgressReporter()
    scheduler = entry.calendarSyncScheduler()

    WorkManager.getInstance(context).cancelUniqueWork(CalendarSyncScheduler.IMMEDIATE_WORK)
    progressReporter.markCancelled("reset")
    progressReporter.clear()
  }

  @After
  fun tearDown() = runBlocking {
    runCatching {
      WorkManager.getInstance(context).cancelUniqueWork(CalendarSyncScheduler.IMMEDIATE_WORK)
    }
    runCatching {
      progressReporter.markCancelled("cleanup")
      progressReporter.clear()
    }
    for ((calId, accountName, accountType) in createdProviderCalendars) {
      runCatching {
        val deleteUri = asSyncAdapter(
          ContentUris.withAppendedId(CalendarContract.Calendars.CONTENT_URI, calId),
          accountName,
          accountType
        )
        context.contentResolver.delete(deleteUri, null, null)
      }
    }
    createdProviderCalendars.clear()

    val existingAccounts = runCatching {
      calendarRepository.getExternalAccountsSnapshot()
    }.getOrDefault(emptyList())
    for (acc in existingAccounts) {
      if (acc.id in seededAccountIds ||
        acc.displayName.endsWith(" E2E") ||
        acc.displayName.startsWith("Org Outlook ") ||
        acc.id == "device_999001"
      ) {
        runCatching { calendarRepository.deleteAccount(acc.id) }
      }
    }
    seededAccountIds.clear()
  }

  private fun asSyncAdapter(uri: Uri, accountName: String, accountType: String): Uri =
    uri.buildUpon()
      .appendQueryParameter(CalendarContract.CALLER_IS_SYNCADAPTER, "true")
      .appendQueryParameter(CalendarContract.Calendars.ACCOUNT_NAME, accountName)
      .appendQueryParameter(CalendarContract.Calendars.ACCOUNT_TYPE, accountType)
      .build()

  private fun insertDeviceCalendar(
    accountName: String,
    accountType: String,
    displayName: String,
    accessLevel: Int,
    color: Int,
    isPrimary: Int = 1,
    ownerAccount: String = accountName
  ): Long {
    val values = ContentValues().apply {
      put(CalendarContract.Calendars.ACCOUNT_NAME, accountName)
      put(CalendarContract.Calendars.ACCOUNT_TYPE, accountType)
      put(CalendarContract.Calendars.NAME, displayName)
      put(CalendarContract.Calendars.CALENDAR_DISPLAY_NAME, displayName)
      put(CalendarContract.Calendars.CALENDAR_COLOR, color)
      put(CalendarContract.Calendars.CALENDAR_ACCESS_LEVEL, accessLevel)
      put(CalendarContract.Calendars.OWNER_ACCOUNT, ownerAccount)
      put(CalendarContract.Calendars.IS_PRIMARY, isPrimary)
      put(CalendarContract.Calendars.VISIBLE, 1)
      put(CalendarContract.Calendars.SYNC_EVENTS, 1)
      put(CalendarContract.Calendars.CALENDAR_TIME_ZONE, TimeZone.getDefault().id)
    }
    val uri = context.contentResolver.insert(
      asSyncAdapter(CalendarContract.Calendars.CONTENT_URI, accountName, accountType),
      values
    )
    requireNotNull(uri) { "Failed to insert test calendar $displayName" }
    val id = ContentUris.parseId(uri)
    createdProviderCalendars += Triple(id, accountName, accountType)
    return id
  }

  private fun insertDeviceEvent(
    calendarId: Long,
    accountName: String,
    accountType: String,
    title: String,
    startMillis: Long,
    endMillis: Long,
    uid: String? = null,
    description: String = "",
    allDay: Boolean = false
  ) {
    val values = ContentValues().apply {
      put(CalendarContract.Events.CALENDAR_ID, calendarId)
      put(CalendarContract.Events.TITLE, title)
      put(CalendarContract.Events.DESCRIPTION, description)
      put(CalendarContract.Events.DTSTART, startMillis)
      put(CalendarContract.Events.DTEND, endMillis)
      put(CalendarContract.Events.EVENT_TIMEZONE, if (allDay) "UTC" else TimeZone.getDefault().id)
      put(CalendarContract.Events.ALL_DAY, if (allDay) 1 else 0)
      put(CalendarContract.Events.AVAILABILITY, CalendarContract.Events.AVAILABILITY_BUSY)
      if (uid != null) {
        put(CalendarContract.Events.UID_2445, uid)
      }
    }
    val uri = context.contentResolver.insert(
      asSyncAdapter(CalendarContract.Events.CONTENT_URI, accountName, accountType),
      values
    )
    requireNotNull(uri) { "Failed to insert test event $title" }
  }

  private fun navigateToCalendar() {
    composeRule.waitUntil(timeoutMillis = 10_000) {
      composeRule.onAllNodesWithTag("bottom_tab_plan").fetchSemanticsNodes().isNotEmpty()
    }
    composeRule.onNodeWithTag("bottom_tab_plan").performClick()
    composeRule.waitUntil(timeoutMillis = 10_000) {
      composeRule.onAllNodesWithTag("plan_view_calendar").fetchSemanticsNodes().isNotEmpty()
    }
    composeRule.onNodeWithTag("plan_view_calendar").performClick()
    composeRule.waitUntil(timeoutMillis = 10_000) {
      composeRule.onAllNodesWithTag("calendar_sync_button").fetchSemanticsNodes().isNotEmpty()
    }
  }

  @Test
  fun realDefaultGoogleCalendarSync_ignoresOutlookAndSecondary_purgesStale_truncatesAndMerges() {
    val todayStart = FilterEvaluator.startOfDay(System.currentTimeMillis())
    fun atHour(hour: Int, minute: Int = 0): Long = Calendar.getInstance().apply {
      timeInMillis = todayStart
      set(Calendar.HOUR_OF_DAY, hour)
      set(Calendar.MINUTE, minute)
      set(Calendar.SECOND, 0)
      set(Calendar.MILLISECOND, 0)
    }.timeInMillis

    val utcCal = Calendar.getInstance(TimeZone.getTimeZone("UTC")).apply {
      val local = Calendar.getInstance().apply { timeInMillis = todayStart }
      clear()
      set(local.get(Calendar.YEAR), local.get(Calendar.MONTH), local.get(Calendar.DAY_OF_MONTH))
    }
    val allDayStartUtc = utcCal.timeInMillis
    val allDayEndUtc = allDayStartUtc + 86_400_000L

    // Pre-seed a stale legacy Outlook row (deserialized as LOCAL_ANDROID_PROVIDER) that sync must purge.
    val staleAccountId = "device_999001"
    seededAccountIds += staleAccountId
    runBlocking {
      calendarRepository.upsertAccount(
        ExternalCalendarAccount(
          id = staleAccountId,
          providerType = CalendarProviderType.LOCAL_ANDROID_PROVIDER,
          displayName = "Stale Legacy Outlook",
          accountIdentifier = "old@org-alpha.com",
          externalCalendarId = "999001",
          isEnabled = true
        )
      )
      calendarRepository.upsertEvents(
        listOf(
          ExternalCalendarEvent(
            id = "e2e_stale_outlook_evt",
            accountId = staleAccountId,
            externalEventId = "stale-1",
            title = "Stale Outlook Meeting",
            startMillis = atHour(9, 0),
            endMillis = atHour(9, 30)
          )
        )
      )
    }

    // 1. Default primary writable Google Calendar with 20KB Teams body + all-day event.
    val googleCalId = insertDeviceCalendar(
      accountName = "parag.sync.e2e@gmail.com",
      accountType = "com.google",
      displayName = "Google Personal E2E",
      accessLevel = CalendarContract.Calendars.CAL_ACCESS_OWNER,
      color = 0x4285F4,
      isPrimary = 1,
      ownerAccount = "parag.sync.e2e@gmail.com"
    )
    val hugeTeamsBody = "Join Teams: https://teams.microsoft.com/l/meetup-join/e2e-room\n" +
      "A".repeat(20_000)
    insertDeviceEvent(
      calendarId = googleCalId,
      accountName = "parag.sync.e2e@gmail.com",
      accountType = "com.google",
      title = "Weekly Architecture Sync",
      startMillis = atHour(10, 0),
      endMillis = atHour(10, 45),
      uid = "uid-sync-e2e-1",
      description = hugeTeamsBody
    )
    insertDeviceEvent(
      calendarId = googleCalId,
      accountName = "parag.sync.e2e@gmail.com",
      accountType = "com.google",
      title = "Dentist Visit",
      startMillis = atHour(13, 0),
      endMillis = atHour(14, 0)
    )
    insertDeviceEvent(
      calendarId = googleCalId,
      accountName = "parag.sync.e2e@gmail.com",
      accountType = "com.google",
      title = "Holiday E2E",
      startMillis = allDayStartUtc,
      endMillis = allDayEndUtc,
      allDay = true
    )

    // 2. Secondary Google "Birthdays E2E" calendar (must be ignored).
    val birthdaysCalId = insertDeviceCalendar(
      accountName = "parag.sync.e2e@gmail.com",
      accountType = "com.google",
      displayName = "Birthdays E2E",
      accessLevel = CalendarContract.Calendars.CAL_ACCESS_READ,
      color = 0xF59E0B,
      isPrimary = 0,
      ownerAccount = "addressbook#contacts@group.v.calendar.google.com"
    )
    insertDeviceEvent(
      calendarId = birthdaysCalId,
      accountName = "parag.sync.e2e@gmail.com",
      accountType = "com.google",
      title = "Ignored Birthday E2E",
      startMillis = allDayStartUtc,
      endMillis = allDayEndUtc,
      allDay = true
    )

    // 3. Read-only org-protected Outlook calendar (must be ignored).
    val outlookAlphaId = insertDeviceCalendar(
      accountName = "parag@org-alpha.com",
      accountType = "com.microsoft.office.outlook.USER_ACCOUNT",
      displayName = "Org Outlook Alpha",
      accessLevel = CalendarContract.Calendars.CAL_ACCESS_READ,
      color = 0x0078D4
    )
    insertDeviceEvent(
      calendarId = outlookAlphaId,
      accountName = "parag@org-alpha.com",
      accountType = "com.microsoft.office.outlook.USER_ACCOUNT",
      title = "Org Alpha Town Hall",
      startMillis = atHour(15, 0),
      endMillis = atHour(16, 0)
    )

    // 4. Read-only Intune/MAM Outlook calendar (must be ignored).
    val outlookBetaId = insertDeviceCalendar(
      accountName = "parag@org-beta.com",
      accountType = "com.microsoft.intune.mam",
      displayName = "Org Outlook Beta",
      accessLevel = CalendarContract.Calendars.CAL_ACCESS_READ,
      color = 0x8B5CF6
    )
    insertDeviceEvent(
      calendarId = outlookBetaId,
      accountName = "parag@org-beta.com",
      accountType = "com.microsoft.intune.mam",
      title = "Org Beta Security Review",
      startMillis = atHour(16, 30),
      endMillis = atHour(17, 30)
    )

    // 5. Soft-deleted Google calendar (DELETED = 1 via non-sync-adapter delete; must be ignored).
    val deletedCalId = insertDeviceCalendar(
      accountName = "deleted@gmail.com",
      accountType = "com.google",
      displayName = "Deleted Google E2E",
      accessLevel = CalendarContract.Calendars.CAL_ACCESS_OWNER,
      color = 0xEF4444
    )
    context.contentResolver.delete(
      ContentUris.withAppendedId(CalendarContract.Calendars.CONTENT_URI, deletedCalId),
      null,
      null
    )

    navigateToCalendar()
    val beforeSync = System.currentTimeMillis()
    composeRule.onNodeWithTag("calendar_sync_button").performClick()

    composeRule.waitUntil(timeoutMillis = 30_000) {
      val progress = progressReporter.progress.value
      progress != null &&
        progress.updatedAtMillis >= beforeSync &&
        !progress.isRunning &&
        progress.stage == CalendarSyncStage.COMPLETED
    }

    val finalProgress = progressReporter.progress.value
    assertNotNull(finalProgress)
    assertEquals(100, finalProgress!!.percent)

    val accounts = runBlocking { calendarRepository.getExternalAccountsSnapshot() }
    val googleAcc = accounts.firstOrNull { it.displayName == "Google Personal E2E" }
    assertNotNull("Default Google Calendar must be discovered", googleAcc)
    assertEquals(CalendarProviderType.GOOGLE_CALENDAR, googleAcc!!.providerType)
    assertTrue("Default Google Calendar must be primary", googleAcc.isPrimary)
    assertTrue("Writable Google Calendar must be two-way", googleAcc.isTwoWaySync)

    for (ignored in listOf("Birthdays E2E", "Org Outlook Alpha", "Org Outlook Beta", "Deleted Google E2E", "Stale Legacy Outlook")) {
      assertTrue(
        "Ignored/stale calendar '$ignored' must not remain in Room",
        accounts.none { it.displayName == ignored }
      )
    }

    val allEvents = runBlocking {
      calendarRepository.getEnabledEventsInRangeSnapshot(0L, Long.MAX_VALUE)
    }
    val weekly = allEvents.firstOrNull {
      it.accountId == googleAcc.id && it.title == "Weekly Architecture Sync"
    }
    assertNotNull(weekly)
    assertTrue(
      "20KB Teams description must be truncated to <= 12,000 chars",
      weekly!!.description.length <= 12_000
    )
    assertEquals(
      "https://teams.microsoft.com/l/meetup-join/e2e-room",
      weekly.conferenceUrl
    )
    assertTrue(
      "All-day event must be imported",
      allEvents.any { it.accountId == googleAcc.id && it.title == "Holiday E2E" && it.isAllDay }
    )
    assertTrue(
      "Stale Outlook event must be purged",
      allEvents.none { it.title == "Stale Outlook Meeting" || it.title.startsWith("Org ") }
    )

    // Verify Sources sheet shows only Google Personal E2E and "Sync Google Calendar" with zero Outlook copy.
    composeRule.onNodeWithTag("calendar_sources_button").performClick()
    composeRule.waitUntil(timeoutMillis = 5_000) {
      composeRule.onAllNodesWithTag("calendar_sources_sheet").fetchSemanticsNodes().isNotEmpty()
    }
    composeRule.onNodeWithText("Sync Google Calendar", substring = false).assertIsDisplayed()
    composeRule.onNodeWithTag("calendar_sources_sheet")
      .performScrollToNode(hasText("Google Personal E2E", substring = true))
    composeRule.onNodeWithText("Google Personal E2E", substring = true).assertIsDisplayed()
    assertTrue(
      "Outlook text must not appear in CalendarSourcesSheet",
      composeRule.onAllNodesWithText("Outlook", substring = true, ignoreCase = true)
        .fetchSemanticsNodes().isEmpty()
    )
    Espresso.pressBack()
  }

  @Test
  fun syncUi_cancelControl_warningPersistence_perAccountError_andWorkHealthRecovery() {
    navigateToCalendar()

    // 1. Live running snapshot shows percent and Cancel button; tapping Cancel stops run and re-enables Sync.
    val now = System.currentTimeMillis()
    progressReporter.publish(
      CalendarSyncProgress(
        stage = CalendarSyncStage.IMPORTING_DEVICE_CALENDARS,
        fraction = 0.45f,
        completedItems = 1,
        totalItems = 3,
        currentItem = "Google Personal E2E",
        isRunning = true,
        startedAtMillis = now,
        updatedAtMillis = now
      )
    )
    composeRule.waitUntil(timeoutMillis = 5_000) {
      composeRule.onAllNodesWithTag("calendar_sync_progress_cancel").fetchSemanticsNodes().isNotEmpty()
    }
    composeRule.onNodeWithTag("calendar_sync_progress_percent").assertIsDisplayed()
    composeRule.onNodeWithText("45%").assertIsDisplayed()
    composeRule.onNodeWithTag("calendar_sync_progress_cancel").performClick()
    composeRule.waitUntil(timeoutMillis = 5_000) {
      progressReporter.progress.value?.isRunning == false
    }
    composeRule.onNodeWithTag("calendar_sync_button").assertIsEnabled()

    // 2. Seed error account + publish warning snapshot -> verify no duplicate bullet,
    // Retry button present, card persists past normal auto-dismiss window, and Sources sheet shows error.
    val errAccId = "e2e_err_google"
    val errMsg = "Access restricted for Google Personal E2E (check Google Calendar permission)"
    seededAccountIds += errAccId
    runBlocking {
      calendarRepository.upsertAccount(
        ExternalCalendarAccount(
          id = errAccId,
          providerType = CalendarProviderType.GOOGLE_CALENDAR,
          displayName = "Google Personal E2E",
          accountIdentifier = "parag.sync.e2e@gmail.com",
          colorHex = "#4285F4",
          isTwoWaySync = true,
          isEnabled = true,
          syncStatusMessage = errMsg
        )
      )
    }

    progressReporter.publish(
      CalendarSyncProgress(
        stage = CalendarSyncStage.COMPLETED,
        fraction = 1f,
        eventsProcessed = 4,
        errorCount = 1,
        isRunning = false,
        startedAtMillis = now,
        updatedAtMillis = System.currentTimeMillis(),
        message = "Synced 4 events across 2 calendar(s) · 1 issue",
        errors = listOf(errMsg)
      )
    )
    composeRule.waitUntil(timeoutMillis = 5_000) {
      composeRule.onAllNodesWithText("Synced with 1 issue", substring = false)
        .fetchSemanticsNodes().isNotEmpty()
    }
    composeRule.onNodeWithTag("calendar_sync_progress_retry").assertIsDisplayed()
    assertEquals(
      "Error message should render once on progress card without duplication",
      1,
      composeRule.onAllNodesWithText(errMsg, substring = true).fetchSemanticsNodes().size
    )

    // Wait briefly past 8.5s to ensure warning summary does NOT auto-dismiss like clean completion.
    Thread.sleep(8_600L)
    composeRule.onNodeWithTag("calendar_sync_progress_card").assertIsDisplayed()

    // Open Sources sheet and verify per-account error message appears.
    composeRule.onNodeWithTag("calendar_sources_button").performClick()
    composeRule.waitUntil(timeoutMillis = 5_000) {
      composeRule.onAllNodesWithTag("calendar_sources_sheet").fetchSemanticsNodes().isNotEmpty()
    }
    composeRule.onNodeWithTag("calendar_sources_sheet")
      .performScrollToNode(hasText("Access restricted", substring = true))
    assertTrue(
      "Expected at least 2 'Access restricted' nodes (sheet progress card + account status row)",
      composeRule.onAllNodesWithText("Access restricted", substring = true)
        .fetchSemanticsNodes().size >= 2
    )
    Espresso.pressBack()

    // 3. Even with PERIODIC_WORK sitting ENQUEUED from NyxApplication.onCreate(), an orphaned
    // running snapshot backdated 10s must recover to FAILED via observeWorkHealth().
    val staleNow = System.currentTimeMillis() - 10_000L
    progressReporter.publish(
      CalendarSyncProgress(
        stage = CalendarSyncStage.QUEUED,
        fraction = 0f,
        isRunning = true,
        startedAtMillis = staleNow,
        updatedAtMillis = staleNow
      )
    )
    val hasActive = runBlocking { scheduler.observeWorkHealth().first() }
    assertFalse(
      "Idle enqueued PERIODIC_WORK must not report as active sync work",
      hasActive
    )
    val recovered = progressReporter.progress.value
    assertNotNull(recovered)
    assertEquals(CalendarSyncStage.FAILED, recovered!!.stage)
    assertFalse(recovered.isRunning)
    composeRule.waitForIdle()
    composeRule.onNodeWithTag("calendar_sync_button").assertIsEnabled()
  }
}
