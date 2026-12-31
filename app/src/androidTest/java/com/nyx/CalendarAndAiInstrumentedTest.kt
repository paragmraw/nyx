package com.nyx

import android.graphics.Bitmap
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ApplicationProvider
import androidx.test.espresso.Espresso
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.nyx.core.domain.engine.FilterEvaluator
import com.nyx.core.domain.model.CalendarAvailability
import com.nyx.core.domain.model.CalendarEventCategory
import com.nyx.core.domain.model.CalendarProviderType
import com.nyx.core.domain.model.CalendarResponseStatus
import com.nyx.core.domain.model.ExternalCalendarAccount
import com.nyx.core.domain.model.ExternalCalendarEvent
import com.nyx.core.domain.model.SmartListType
import com.nyx.core.domain.repository.CalendarRepository
import com.nyx.core.domain.repository.TaskRepository
import dagger.hilt.android.EntryPointAccessors
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.FileOutputStream
import java.util.Calendar

/**
 * End-to-end virtual device verification for unified Google Calendar + ICS sync,
 * cross-calendar deduplication, non-task event separation, and Nyx AI calendar access.
 */
@RunWith(AndroidJUnit4::class)
class CalendarAndAiInstrumentedTest {

  @get:Rule
  val composeRule = createAndroidComposeRule<MainActivity>()

  private lateinit var calendarRepository: CalendarRepository
  private lateinit var taskRepository: TaskRepository

  private val googleAccountId = "e2e_google_acc"
  private val icsAccountId = "e2e_ics_acc"

  @Before
  fun seedCalendars() = runBlocking {
    val ctx = ApplicationProvider.getApplicationContext<android.content.Context>()
    val entry = EntryPointAccessors.fromApplication(ctx, CalendarDebugEntryPoint::class.java)
    calendarRepository = entry.calendarRepository()
    taskRepository = entry.taskRepository()

    // Clean any previous test accounts so assertions are deterministic.
    calendarRepository.observeExternalAccounts().first()
      .filter { it.id.startsWith("e2e_") || it.id == "nyx_local_events" }
      .forEach { calendarRepository.deleteAccount(it.id) }
    calendarRepository.observeDedupOverrides().first()
      .forEach { calendarRepository.removeDedupOverride(it.id) }

    val now = System.currentTimeMillis()
    val todayStart = FilterEvaluator.startOfDay(now)

    fun atHour(hour: Int, minute: Int = 0): Long = Calendar.getInstance().apply {
      timeInMillis = todayStart
      set(Calendar.HOUR_OF_DAY, hour)
      set(Calendar.MINUTE, minute)
      set(Calendar.SECOND, 0)
      set(Calendar.MILLISECOND, 0)
    }.timeInMillis

    calendarRepository.upsertAccount(
      ExternalCalendarAccount(
        id = googleAccountId,
        providerType = CalendarProviderType.GOOGLE_CALENDAR,
        displayName = "Personal Google",
        accountIdentifier = "parag@gmail.com",
        accountEmail = "parag@gmail.com",
        colorHex = "#3B82F6",
        isPrimary = true,
        isEnabled = true,
        lastSyncedMillis = now
      )
    )
    calendarRepository.upsertAccount(
      ExternalCalendarAccount(
        id = icsAccountId,
        providerType = CalendarProviderType.ICAL_SUBSCRIPTION,
        displayName = "Work ICS Feed",
        accountIdentifier = "https://calendar.example.com/work.ics",
        subscriptionUrl = "https://calendar.example.com/work.ics",
        colorHex = "#8B5CF6",
        isPrimary = false,
        isEnabled = true,
        lastSyncedMillis = now
      )
    )

    val events = listOf(
      // 1. Exact iCal UID duplicate (Google + ICS; ICS has Teams link so it should win).
      ExternalCalendarEvent(
        id = "e2e_g_weekly",
        accountId = googleAccountId,
        externalEventId = "g-weekly-1",
        iCalUid = "uid-weekly-sync-e2e",
        title = "Weekly Sync",
        startMillis = atHour(10, 0),
        endMillis = atHour(10, 45),
        category = CalendarEventCategory.MEETING,
        availability = CalendarAvailability.BUSY,
        responseStatus = CalendarResponseStatus.ACCEPTED,
        updatedAtMillis = now
      ),
      ExternalCalendarEvent(
        id = "e2e_ics_weekly",
        accountId = icsAccountId,
        externalEventId = "o-weekly-1",
        iCalUid = "uid-weekly-sync-e2e",
        title = "Weekly Sync",
        description = "Sprint alignment meeting",
        location = "Teams Room A",
        conferenceUrl = "https://teams.microsoft.com/l/meetup-join/weekly-sync",
        organizerEmail = "lead@company.com",
        attendeeCount = 6,
        startMillis = atHour(10, 0),
        endMillis = atHour(10, 45),
        category = CalendarEventCategory.MEETING,
        availability = CalendarAvailability.BUSY,
        responseStatus = CalendarResponseStatus.ACCEPTED,
        updatedAtMillis = now
      ),

      // 2. Prefixed-title duplicate across providers.
      ExternalCalendarEvent(
        id = "e2e_g_design",
        accountId = googleAccountId,
        externalEventId = "g-design-1",
        title = "[Work] Design Review",
        startMillis = atHour(11, 30),
        endMillis = atHour(12, 30),
        category = CalendarEventCategory.MEETING,
        availability = CalendarAvailability.BUSY,
        responseStatus = CalendarResponseStatus.ACCEPTED,
        updatedAtMillis = now
      ),
      ExternalCalendarEvent(
        id = "e2e_ics_design",
        accountId = icsAccountId,
        externalEventId = "o-design-1",
        title = "Design Review",
        description = "Review unified calendar UX mocks",
        startMillis = atHour(11, 30),
        endMillis = atHour(12, 30),
        category = CalendarEventCategory.MEETING,
        availability = CalendarAvailability.BUSY,
        responseStatus = CalendarResponseStatus.ACCEPTED,
        updatedAtMillis = now
      ),

      // 3. Blocker mirror ("Busy" on Google mirrors real event on ICS feed).
      ExternalCalendarEvent(
        id = "e2e_g_busy",
        accountId = googleAccountId,
        externalEventId = "g-busy-1",
        title = "Busy",
        startMillis = atHour(14, 0),
        endMillis = atHour(15, 0),
        category = CalendarEventCategory.PERSONAL_EVENT,
        availability = CalendarAvailability.BUSY,
        responseStatus = CalendarResponseStatus.ACCEPTED,
        updatedAtMillis = now
      ),
      ExternalCalendarEvent(
        id = "e2e_ics_arch",
        accountId = icsAccountId,
        externalEventId = "o-arch-1",
        title = "Architecture Deep Dive",
        description = "Sync protocol scaling review",
        startMillis = atHour(14, 0),
        endMillis = atHour(15, 0),
        category = CalendarEventCategory.MEETING,
        availability = CalendarAvailability.BUSY,
        responseStatus = CalendarResponseStatus.ACCEPTED,
        updatedAtMillis = now
      ),

      // 4. Genuine overlapping conflict with Architecture Deep Dive (14:30-15:30).
      ExternalCalendarEvent(
        id = "e2e_g_escalation",
        accountId = googleAccountId,
        externalEventId = "g-esc-1",
        title = "Client Escalation",
        startMillis = atHour(14, 30),
        endMillis = atHour(15, 30),
        category = CalendarEventCategory.MEETING,
        availability = CalendarAvailability.BUSY,
        responseStatus = CalendarResponseStatus.ACCEPTED,
        updatedAtMillis = now
      ),

      // 5. Declined event (should be hidden by default).
      ExternalCalendarEvent(
        id = "e2e_ics_declined",
        accountId = icsAccountId,
        externalEventId = "o-dec-1",
        title = "Optional Town Hall",
        startMillis = atHour(16, 0),
        endMillis = atHour(17, 0),
        category = CalendarEventCategory.MEETING,
        availability = CalendarAvailability.FREE,
        responseStatus = CalendarResponseStatus.DECLINED,
        updatedAtMillis = now
      ),

      // 6. Actionable deadline event (promotable to task).
      ExternalCalendarEvent(
        id = "e2e_g_tax",
        accountId = googleAccountId,
        externalEventId = "g-tax-1",
        title = "Submit Q4 Tax Filing",
        description = "Upload quarterly receipts to portal",
        startMillis = atHour(17, 30),
        endMillis = atHour(18, 0),
        category = CalendarEventCategory.REMINDER_OR_DEADLINE,
        availability = CalendarAvailability.BUSY,
        responseStatus = CalendarResponseStatus.ACCEPTED,
        isActionableCandidate = true,
        updatedAtMillis = now
      )
    )
    calendarRepository.upsertEvents(events)
  }

  private fun captureScreenshot(name: String) {
    composeRule.waitForIdle()
    Thread.sleep(350)
    val inst = InstrumentationRegistry.getInstrumentation()
    val pfd = inst.uiAutomation.executeShellCommand("screencap -p /sdcard/Download/nyx_e2e/$name.png")
    android.os.ParcelFileDescriptor.AutoCloseInputStream(pfd).use { it.readBytes() }
  }

  private fun dismissSheet(sheetTag: String) {
    Espresso.pressBack()
    composeRule.waitUntil(timeoutMillis = 5_000) {
      composeRule.onAllNodesWithTag(sheetTag).fetchSemanticsNodes().isEmpty()
    }
    composeRule.waitForIdle()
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
      composeRule.onAllNodesWithTag("calendar_dedup_badge").fetchSemanticsNodes().isNotEmpty()
    }
  }

  @Test
  fun calendarDeduplication_conflictDetection_sheets_promoteAndModes_workEndToEnd() {
    navigateToCalendar()

    // 1. Verify deduplicated badge ("3 merged"), conflict banner, free slots, and hidden declined event.
    composeRule.onNodeWithTag("calendar_dedup_badge").assertIsDisplayed()
    composeRule.onNodeWithText("3 merged", substring = true).assertIsDisplayed()
    composeRule.onNodeWithTag("calendar_conflict_banner").assertIsDisplayed()
    composeRule.onNodeWithTag("calendar_agenda_list")
      .performScrollToNode(hasTestTag("calendar_free_slots_bar"))
    composeRule.onNodeWithTag("calendar_free_slots_bar").assertIsDisplayed()
    assertTrue(
      "Declined event should be hidden by default",
      composeRule.onAllNodesWithText("Optional Town Hall", substring = true)
        .fetchSemanticsNodes().isEmpty()
    )
    composeRule.onNodeWithTag("calendar_agenda_list")
      .performScrollToNode(hasTestTag("calendar_dedup_badge"))
    captureScreenshot("01_calendar_monthly_unified")

    // 2. Open Dedup Inspector sheet, inspect cancelled duplicates, and Keep Separate one group.
    composeRule.onNodeWithTag("calendar_dedup_badge").performClick()
    composeRule.waitUntil(timeoutMillis = 5_000) {
      composeRule.onAllNodesWithTag("calendar_dedup_sheet").fetchSemanticsNodes().isNotEmpty()
    }
    captureScreenshot("02_calendar_dedup_sheet")
    composeRule.onNodeWithTag("keep_separate_e2e_ics_weekly").performClick()
    composeRule.waitUntil(timeoutMillis = 5_000) {
      composeRule.onAllNodesWithText("2 merged", substring = true).fetchSemanticsNodes().isNotEmpty()
    }
    // Dismiss sheet properly via focused Dialog back event.
    dismissSheet("calendar_dedup_sheet")

    // 3. Open Calendar Sources sheet and verify Google + ICS accounts show up.
    composeRule.onNodeWithTag("calendar_sources_button").performClick()
    composeRule.waitUntil(timeoutMillis = 5_000) {
      composeRule.onAllNodesWithTag("calendar_sources_sheet").fetchSemanticsNodes().isNotEmpty()
    }
    composeRule.onNodeWithText("Personal Google", substring = true).assertIsDisplayed()
    composeRule.onNodeWithText("Work ICS Feed", substring = true).assertIsDisplayed()
    captureScreenshot("03_calendar_sources_sheet")
    dismissSheet("calendar_sources_sheet")

    // 4. Open Create Event dialog and add a non-task event ("Dentist Checkup").
    composeRule.onNodeWithTag("calendar_add_event_button").performClick()
    composeRule.waitUntil(timeoutMillis = 5_000) {
      composeRule.onAllNodesWithTag("calendar_create_event_dialog").fetchSemanticsNodes().isNotEmpty()
    }
    composeRule.onNodeWithTag("create_event_title_input")
      .performTextInput("Dentist Checkup")
    composeRule.onNodeWithTag("create_event_save_button").performClick()
    composeRule.waitUntil(timeoutMillis = 5_000) {
      composeRule.onAllNodesWithTag("calendar_create_event_dialog").fetchSemanticsNodes().isEmpty()
    }

    // 5. Switch to Agenda view, verify created non-task event + scroll to & promote tax filing.
    composeRule.onNodeWithTag("calendar_mode_agenda").performClick()
    composeRule.waitUntil(timeoutMillis = 5_000) {
      composeRule.onAllNodesWithTag("calendar_agenda_list").fetchSemanticsNodes().isNotEmpty()
    }
    composeRule.onNodeWithTag("calendar_agenda_list")
      .performScrollToNode(hasText("Dentist Checkup"))
    composeRule.onNodeWithText("Dentist Checkup").assertIsDisplayed()
    captureScreenshot("04_calendar_agenda_view")
    composeRule.onNodeWithTag("calendar_agenda_list")
      .performScrollToNode(hasTestTag("calendar_event_card_e2e_g_tax"))
    composeRule.onNodeWithTag("calendar_event_card_e2e_g_tax").performClick()
    composeRule.waitUntil(timeoutMillis = 5_000) {
      composeRule.onAllNodesWithTag("calendar_event_detail_sheet").fetchSemanticsNodes().isNotEmpty()
    }
    captureScreenshot("05_calendar_event_detail_sheet")
    composeRule.onNodeWithText("Promote to Task").performClick()
    composeRule.waitUntil(timeoutMillis = 5_000) {
      runBlocking {
        taskRepository.observeSmartList(SmartListType.ALL, System.currentTimeMillis()).first()
          .any { it.title == "Submit Q4 Tax Filing" }
      }
    }
    // Verify other non-task meetings were NOT turned into tasks.
    val allTasks = runBlocking {
      taskRepository.observeSmartList(SmartListType.ALL, System.currentTimeMillis()).first()
    }
    assertTrue(
      "Weekly Sync must remain a non-task calendar event",
      allTasks.none { it.title.contains("Weekly Sync") }
    )
    assertTrue(
      "Dentist Checkup must remain a non-task calendar event",
      allTasks.none { it.title.contains("Dentist Checkup") }
    )

    // 6. Smoke-switch through all 6 calendar modes without crashing.
    listOf("weekly", "multi_day", "daily", "yearly", "monthly").forEach { mode ->
      composeRule.onNodeWithTag("calendar_agenda_list")
        .performScrollToNode(hasTestTag("calendar_mode_$mode"))
      composeRule.onNodeWithTag("calendar_mode_$mode").performClick()
      composeRule.waitForIdle()
    }
    composeRule.onNodeWithTag("calendar_mode_daily").performClick()
    composeRule.waitForIdle()
    captureScreenshot("06_calendar_daily_view")
  }

  @Test
  fun nyxAi_answersCalendar_freeSlots_andConflictsQueries() {
    composeRule.waitUntil(timeoutMillis = 10_000) {
      composeRule.onAllNodesWithTag("bottom_tab_assistant").fetchSemanticsNodes().isNotEmpty()
    }
    composeRule.onNodeWithTag("bottom_tab_assistant").performClick()
    composeRule.waitUntil(timeoutMillis = 10_000) {
      composeRule.onAllNodesWithTag("assistant_composer_input").fetchSemanticsNodes().isNotEmpty()
    }

    fun send(cmd: String) {
      composeRule.onNodeWithTag("assistant_composer_input").performTextClearance()
      composeRule.onNodeWithTag("assistant_composer_input").performTextInput(cmd)
      composeRule.onNodeWithTag("assistant_send_button").performClick()
      composeRule.waitForIdle()
    }

    // /calendar -> unified deduplicated Google Calendar + ICS schedule
    send("/calendar")
    composeRule.waitUntil(timeoutMillis = 10_000) {
      composeRule.onAllNodesWithText("Weekly Sync", substring = true).fetchSemanticsNodes().isNotEmpty()
    }
    assertTrue(
      composeRule.onAllNodesWithText("Design Review", substring = true)
        .fetchSemanticsNodes().isNotEmpty()
    )
    assertTrue(
      composeRule.onAllNodesWithText("3", substring = true)
        .fetchSemanticsNodes().isNotEmpty()
    )

    // /free -> genuine free time windows
    send("/free")
    composeRule.waitUntil(timeoutMillis = 10_000) {
      composeRule.onAllNodesWithText("free", substring = true, ignoreCase = true)
        .fetchSemanticsNodes().size >= 2
    }

    // /conflicts -> reports overlapping conflict and cancelled duplicates
    send("/conflicts")
    composeRule.waitUntil(timeoutMillis = 10_000) {
      composeRule.onAllNodesWithText("Client Escalation", substring = true).fetchSemanticsNodes().isNotEmpty()
    }
    captureScreenshot("07_nyx_ai_calendar_responses")
  }
}
