package com.nyx.core.sync.calendar

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CalendarSyncProgressEmitterTest {

  private var now = 1_000L
  private val snapshots = mutableListOf<CalendarSyncProgress>()
  private val emitter = CalendarSyncProgressEmitter(
    startedAtMillis = 1_000L,
    nowMillis = { now },
    sink = { snapshots += it }
  )

  @Test
  fun `fraction never moves backwards while stages and items advance`() {
    emitter.enterStage(CalendarSyncStage.DISCOVERING_CALENDARS)
    emitter.enterStage(CalendarSyncStage.IMPORTING_DEVICE_CALENDARS, itemCount = 3)
    emitter.itemStarted("Work")
    emitter.itemFinished(eventsDelta = 10)
    emitter.itemStarted("Personal")
    emitter.itemFinished(eventsDelta = 5)
    emitter.itemStarted("Family")
    emitter.itemFinished(failed = true)
    emitter.enterStage(CalendarSyncStage.SYNCING_ICS_FEEDS, itemCount = 1)
    emitter.itemStarted("Holidays")
    emitter.itemFinished(eventsDelta = 2)
    emitter.enterStage(CalendarSyncStage.MERGING_DUPLICATES)
    emitter.enterStage(CalendarSyncStage.PUSHING_TO_CLOUD)
    emitter.finish(summary(eventsImported = 17, duplicatesCancelled = 3))

    val fractions = snapshots.map { it.fraction }
    assertEquals(fractions.sorted(), fractions)

    val last = snapshots.last()
    assertEquals(CalendarSyncStage.COMPLETED, last.stage)
    assertEquals(1f, last.fraction, 0.0001f)
    assertEquals(100, last.percent)
    assertFalse(last.isRunning)
    assertEquals(17, last.eventsProcessed)
    assertEquals(1, last.errorCount)
    assertTrue(last.detail.contains("17 events"))
    assertTrue(last.detail.contains("Synced 17 events"))
    assertTrue(last.detail.contains("3 duplicates merged"))
  }

  @Test
  fun `detail names the calendar in flight and how far through the stage it is`() {
    emitter.enterStage(CalendarSyncStage.IMPORTING_DEVICE_CALENDARS, itemCount = 4)
    emitter.itemStarted("Work (Google)")

    val inFlight = snapshots.last()
    assertEquals("Importing device calendars", inFlight.headline)
    assertEquals("Work (Google) · 0/4", inFlight.detail)

    emitter.itemFinished(eventsDelta = 12)
    assertEquals("1/4 · 12 events", snapshots.last().detail)

    emitter.itemStarted("Personal (Outlook)")
    assertTrue(snapshots.last().fraction > 0.05f)
    assertTrue(snapshots.last().fraction < 0.72f)
  }

  @Test
  fun `a stage with nothing to import jumps to the end of its slice`() {
    emitter.enterStage(CalendarSyncStage.DISCOVERING_CALENDARS)
    emitter.enterStage(CalendarSyncStage.IMPORTING_DEVICE_CALENDARS, itemCount = 0)

    assertEquals(0.72f, snapshots.last().fraction, 0.0001f)
  }

  @Test
  fun `failure keeps the high water mark and stops the run`() {
    emitter.enterStage(CalendarSyncStage.IMPORTING_DEVICE_CALENDARS, itemCount = 2)
    emitter.itemStarted("Work")
    emitter.itemFinished(eventsDelta = 4)
    val beforeFailure = snapshots.last().fraction

    emitter.fail("Calendar provider not responding")

    val last = snapshots.last()
    assertEquals(CalendarSyncStage.FAILED, last.stage)
    assertEquals(beforeFailure, last.fraction, 0.0001f)
    assertFalse(last.isRunning)
    assertTrue(last.detail.startsWith("Calendar provider not responding"))
    assertEquals(listOf("Calendar provider not responding"), last.errors)
    assertEquals(1, last.errorCount)
    assertFalse(last.hasWarnings)
  }

  @Test
  fun `emitter records error messages, timedOutItems, and sets hasWarnings on partial success`() {
    emitter.enterStage(CalendarSyncStage.IMPORTING_DEVICE_CALENDARS, itemCount = 3)
    emitter.itemStarted("Outlook Slow")
    emitter.itemFinished(failed = true, errorMessage = "Timed out reading Outlook Slow", timedOut = true)
    emitter.itemStarted("Outlook Policy")
    emitter.itemFinished(failed = true, errorMessage = "Access restricted for Outlook Policy")
    emitter.itemStarted("Google Work")
    emitter.itemFinished(eventsDelta = 5)
    emitter.noteError(errorMessage = "Cloud warning")

    val inFlight = snapshots.last()
    assertEquals(1, inFlight.timedOutItems)
    assertEquals(3, inFlight.errorCount)
    assertEquals(
      listOf("Timed out reading Outlook Slow", "Access restricted for Outlook Policy", "Cloud warning"),
      inFlight.errors
    )

    val allErrors = (1..12).map { "Issue $it" }
    emitter.finish(
      CalendarSyncSummary(
        accountsDiscovered = 3,
        eventsImported = 5,
        icsFeedsSynced = 0,
        duplicatesCancelled = 0,
        errors = allErrors
      )
    )

    val finished = snapshots.last()
    assertEquals(CalendarSyncStage.COMPLETED, finished.stage)
    assertTrue(finished.hasWarnings)
    assertEquals(1, finished.timedOutItems)
    assertEquals(12, finished.errorCount)
    assertEquals(10, finished.errors.size)
    assertEquals("Issue 1", finished.errors.first())
    assertEquals("Issue 10", finished.errors.last())
    assertEquals("Synced 5 events across 3 calendar(s) · 12 issues", finished.detail)
  }

  @Test
  fun `fail captures explicit error list and keeps existing higher error count`() {
    emitter.enterStage(CalendarSyncStage.IMPORTING_DEVICE_CALENDARS, itemCount = 2)
    emitter.noteError(errorDelta = 3, errorMessage = "Earlier error")

    val manyErrors = (1..12).map { "Fatal $it" }
    emitter.fail("Sync crashed", manyErrors)

    val last = snapshots.last()
    assertEquals(CalendarSyncStage.FAILED, last.stage)
    assertEquals(12, last.errorCount)
    assertEquals(10, last.errors.size)
    assertEquals("Fatal 1", last.errors.first())
    assertFalse(last.hasWarnings)
  }

  private fun summary(eventsImported: Int, duplicatesCancelled: Int) = CalendarSyncSummary(
    accountsDiscovered = 2,
    eventsImported = eventsImported,
    icsFeedsSynced = 1,
    duplicatesCancelled = duplicatesCancelled,
    errors = listOf("Failed to import Family")
  )
}
