package com.nyx.core.sync.calendar

import android.Manifest
import android.app.Application
import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.work.WorkInfo
import com.nyx.core.database.NyxDatabase
import com.nyx.core.database.repository.CalendarRepositoryImpl
import com.nyx.core.domain.model.CalendarProviderType
import com.nyx.core.domain.model.ExternalCalendarAccount
import com.nyx.core.domain.repository.WidgetRefreshNotifier
import com.nyx.core.network.calendar.CalendarSyncApi
import com.nyx.core.network.calendar.CalendarSyncPushRequestDto
import com.nyx.core.network.calendar.CalendarSyncPushResponseDto
import com.nyx.core.network.calendar.CalendarSyncStatusDto
import java.util.Calendar
import java.util.TimeZone
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config

/**
 * Verifies that a real sync run reports what it is doing: every stage is announced, the progress
 * bar only ever moves forward, feeds are counted one by one, and the run always ends at 100%.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class CalendarSyncProgressReportingTest {

  private lateinit var context: Context
  private lateinit var database: NyxDatabase
  private lateinit var repository: CalendarRepositoryImpl
  private lateinit var reporter: CalendarSyncProgressReporter
  private lateinit var service: DeviceCalendarSyncService
  private lateinit var collector: Job
  private val snapshots = mutableListOf<CalendarSyncProgress>()

  private val nowMillis = utcMillis(2026, Calendar.MARCH, 1)

  @Before
  fun setUp() {
    context = ApplicationProvider.getApplicationContext()
    Shadows.shadowOf(context as Application).grantPermissions(Manifest.permission.READ_CALENDAR)
    database = Room.inMemoryDatabaseBuilder(context, NyxDatabase::class.java)
      .allowMainThreadQueries()
      .build()
    repository = CalendarRepositoryImpl(
      calendarDao = database.calendarDao(),
      widgetRefreshNotifier = object : WidgetRefreshNotifier {
        override fun notifyDataChanged(scope: String) = Unit
      }
    )
    reporter = CalendarSyncProgressReporter()
    collector = CoroutineScope(Dispatchers.Unconfined).launch {
      reporter.progress.filterNotNull().collect { snapshots += it }
    }
    service = DeviceCalendarSyncService(
      calendarRepository = repository,
      calendarSyncApi = FakeCalendarSyncApi(),
      context = context,
      sessionStore = null,
      taskRepository = null,
      progressReporter = reporter,
      clockMillis = { nowMillis }
    )
  }

  @After
  fun tearDown() {
    collector.cancel()
    database.close()
  }

  @Test
  fun `syncAll announces every stage and finishes at 100 percent`() = runBlocking {
    repository.upsertAccount(icsAccount(id = "ics_1", name = "Holidays", url = "https://example.com/holidays.ics"))
    repository.upsertAccount(icsAccount(id = "ics_2", name = "Team Feed", url = "https://example.com/team.ics"))

    val summary = service.syncAll(pushToCloud = false)

    assertEquals(2, summary.icsFeedsSynced)
    assertEquals(2, summary.eventsImported)
    assertTrue(summary.errors.isEmpty())

    val stages = snapshots.map { it.stage }
    assertTrue(stages.contains(CalendarSyncStage.DISCOVERING_CALENDARS))
    assertTrue(stages.contains(CalendarSyncStage.IMPORTING_DEVICE_CALENDARS))
    assertTrue(stages.contains(CalendarSyncStage.SYNCING_ICS_FEEDS))
    assertTrue(stages.contains(CalendarSyncStage.MERGING_DUPLICATES))

    // The feed in flight is named and the stage reports "0 of 2" before the first one finishes.
    val feedInFlight = snapshots.first {
      it.stage == CalendarSyncStage.SYNCING_ICS_FEEDS && it.currentItem == "Holidays"
    }
    assertEquals(2, feedInFlight.totalItems)
    assertEquals(0, feedInFlight.completedItems)
    assertTrue(feedInFlight.detail.contains("Holidays"))
    assertTrue(feedInFlight.detail.contains("0/2"))

    val fractions = snapshots.map { it.fraction }
    assertEquals(fractions.sorted(), fractions) // never moves backwards

    val last = snapshots.last()
    assertEquals(CalendarSyncStage.COMPLETED, last.stage)
    assertFalse(last.isRunning)
    assertEquals(100, last.percent)
    assertEquals(1f, last.fraction, 0.0001f)
    assertEquals(2, last.eventsProcessed)
    assertEquals(0, last.errorCount)
    assertTrue(last.detail.contains("Synced 2 events"))
    assertTrue(last.detail.contains("2 feed(s)"))
  }

  @Test
  fun `a failing feed is reported as an issue without stalling the run`() = runBlocking {
    repository.upsertAccount(icsAccount(id = "ics_bad", name = "Broken Feed", url = "https://example.com/broken.ics"))

    val summary = service.syncAll(pushToCloud = false)

    assertEquals(1, summary.errors.size)
    val last = snapshots.last()
    assertEquals(CalendarSyncStage.COMPLETED, last.stage)
    assertEquals(100, last.percent)
    assertEquals(1, last.errorCount)
    assertTrue(last.detail.contains("1 issue"))
  }

  @Test
  fun `a run with nothing to sync still reaches 100 percent`() = runBlocking {
    val summary = service.syncAll(pushToCloud = false)

    assertEquals(0, summary.icsFeedsSynced)
    val last = snapshots.last()
    assertEquals(CalendarSyncStage.COMPLETED, last.stage)
    assertEquals(100, last.percent)
    assertFalse(last.isRunning)
  }

  @Test
  fun `reporter keeps the finished snapshot readable and refuses to clear a live run`() {
    reporter.markQueued(nowMillis)
    assertTrue(reporter.progress.value?.isRunning == true)
    reporter.clear()
    assertTrue(reporter.progress.value?.isRunning == true)

    reporter.publish(
      CalendarSyncProgress(
        stage = CalendarSyncStage.COMPLETED,
        fraction = 1f,
        isRunning = false,
        updatedAtMillis = nowMillis
      )
    )
    reporter.clear()
    assertEquals(null, reporter.progress.value)
  }

  @Test
  fun `reporter recovers stuck running states via stale check, cancel, fail, and no-active-work reconcile`() {
    val t0 = 10_000L
    reporter.markQueued(nowMillis = t0)
    assertFalse(reporter.isStale(nowMillis = t0 + 10_000L))
    assertTrue(reporter.isStale(nowMillis = t0 + CalendarSyncProgressReporter.DEFAULT_STALE_THRESHOLD_MILLIS))

    // Within grace window, reconcile leaves freshly queued work alone.
    reporter.reconcileWithNoActiveWork(nowMillis = t0 + 1_000L, graceMillis = 5_000L)
    assertTrue(reporter.progress.value?.isRunning == true)

    // After grace window with no active work, reconcile flips stuck run to FAILED.
    reporter.reconcileWithNoActiveWork(nowMillis = t0 + 5_000L, graceMillis = 5_000L)
    val reconciled = reporter.progress.value!!
    assertEquals(CalendarSyncStage.FAILED, reconciled.stage)
    assertFalse(reconciled.isRunning)
    assertEquals(1, reconciled.errorCount)
    assertTrue(reconciled.detail.contains("interrupted"))

    // markQueued(force = true) restarts even if a run claims to be active.
    reporter.markQueued(nowMillis = t0 + 10_000L)
    reporter.markQueued(nowMillis = t0 + 11_000L, force = false)
    assertEquals(t0 + 10_000L, reporter.progress.value?.startedAtMillis)
    reporter.markQueued(nowMillis = t0 + 12_000L, force = true)
    assertEquals(t0 + 12_000L, reporter.progress.value?.startedAtMillis)

    // markCancelled transitions a running snapshot to FAILED.
    reporter.markCancelled("Cancelled by user", nowMillis = t0 + 13_000L)
    val cancelled = reporter.progress.value!!
    assertEquals(CalendarSyncStage.FAILED, cancelled.stage)
    assertFalse(cancelled.isRunning)
    assertEquals("Cancelled by user", cancelled.detail)

    // markCancelled is a no-op once stopped.
    reporter.markCancelled("Should not overwrite", nowMillis = t0 + 14_000L)
    assertEquals("Cancelled by user", reporter.progress.value?.detail)

    // markFailed records capped errors and keeps higher errorCount.
    reporter.markFailed(
      message = "Provider crashed",
      errors = (1..12).map { "Err $it" },
      nowMillis = t0 + 15_000L
    )
    val failed = reporter.progress.value!!
    assertEquals(CalendarSyncStage.FAILED, failed.stage)
    assertFalse(failed.isRunning)
    assertEquals(12, failed.errorCount)
    assertEquals(10, failed.errors.size)
  }

  @Test
  fun `isSyncWorkActive ignores idle enqueued periodic work and detects active runs`() {
    assertFalse(
      CalendarSyncScheduler.isSyncWorkActive(
        immediateStates = emptyList(),
        periodicStates = listOf(WorkInfo.State.ENQUEUED)
      )
    )
    assertFalse(
      CalendarSyncScheduler.isSyncWorkActive(
        immediateStates = listOf(WorkInfo.State.SUCCEEDED, WorkInfo.State.CANCELLED),
        periodicStates = listOf(WorkInfo.State.ENQUEUED)
      )
    )
    assertTrue(
      CalendarSyncScheduler.isSyncWorkActive(
        immediateStates = listOf(WorkInfo.State.ENQUEUED),
        periodicStates = listOf(WorkInfo.State.ENQUEUED)
      )
    )
    assertTrue(
      CalendarSyncScheduler.isSyncWorkActive(
        immediateStates = listOf(WorkInfo.State.RUNNING),
        periodicStates = emptyList()
      )
    )
    assertTrue(
      CalendarSyncScheduler.isSyncWorkActive(
        immediateStates = emptyList(),
        periodicStates = listOf(WorkInfo.State.RUNNING)
      )
    )
  }

  private fun icsAccount(id: String, name: String, url: String) = ExternalCalendarAccount(
    id = id,
    providerType = CalendarProviderType.ICAL_SUBSCRIPTION,
    displayName = name,
    accountIdentifier = url,
    subscriptionUrl = url,
    colorHex = "#8B5CF6",
    isTwoWaySync = false,
    isEnabled = true
  )

  private class FakeCalendarSyncApi : CalendarSyncApi {
    private val failingUrls = setOf("https://example.com/broken.ics")

    override suspend fun pushSync(request: CalendarSyncPushRequestDto) = CalendarSyncPushResponseDto()

    override suspend fun status() = CalendarSyncStatusDto()

    override suspend fun fetchIcsFeed(url: String): Result<String> =
      if (url in failingUrls) {
        Result.failure(IllegalStateException("HTTP 500"))
      } else {
        Result.success(icsFeed(uid = "uid-${url.hashCode()}", title = "Feed $url"))
      }

    private fun icsFeed(uid: String, title: String): String = buildString {
      appendLine("BEGIN:VCALENDAR")
      appendLine("VERSION:2.0")
      appendLine("BEGIN:VEVENT")
      appendLine("UID:$uid")
      appendLine("DTSTART:20260310T100000Z")
      appendLine("DTEND:20260310T110000Z")
      appendLine("SUMMARY:$title")
      appendLine("END:VEVENT")
      appendLine("END:VCALENDAR")
    }
  }

  private companion object {
    private fun utcMillis(year: Int, month: Int, day: Int): Long =
      Calendar.getInstance(TimeZone.getTimeZone("UTC")).apply {
        clear()
        set(year, month, day, 0, 0, 0)
      }.timeInMillis
  }
}
