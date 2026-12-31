package com.nyx.core.sync.calendar

import android.Manifest
import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class CalendarSyncNotifierTest {

  private lateinit var context: Context
  private lateinit var manager: NotificationManager
  private lateinit var notifier: CalendarSyncNotifier

  @Before
  fun setUp() {
    context = ApplicationProvider.getApplicationContext()
    Shadows.shadowOf(context as Application)
      .grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
    manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
    notifier = CalendarSyncNotifier(context)
    CalendarSyncNotifier.ensureChannel(context)
  }

  @Test
  fun `a new stage replaces the notification even when the percentage has not moved`() {
    notifier.update(
      CalendarSyncProgress(
        stage = CalendarSyncStage.IMPORTING_DEVICE_CALENDARS,
        fraction = 0.72f,
        completedItems = 3,
        totalItems = 3,
        eventsProcessed = 120,
        isRunning = true
      )
    )
    assertEquals("Importing device calendars", posted().extras.getString(Notification.EXTRA_TITLE))

    // The feed stage starts on the same 72% the device-import stage finished on.
    notifier.update(
      CalendarSyncProgress(
        stage = CalendarSyncStage.SYNCING_ICS_FEEDS,
        fraction = 0.72f,
        completedItems = 0,
        totalItems = 2,
        currentItem = "Slow Feed",
        eventsProcessed = 120,
        isRunning = true
      )
    )

    val updated = posted()
    assertEquals("Syncing subscribed feeds", updated.extras.getString(Notification.EXTRA_TITLE))
    assertEquals("Slow Feed · 0/2 · 120 events", updated.extras.getString(Notification.EXTRA_TEXT))
    assertEquals(72, updated.extras.getInt(Notification.EXTRA_PROGRESS))
    assertEquals(100, updated.extras.getInt(Notification.EXTRA_PROGRESS_MAX))
  }

  @Test
  fun `the running notification is ongoing and carries the percentage as subtext`() {
    notifier.update(
      CalendarSyncProgress(
        stage = CalendarSyncStage.DISCOVERING_CALENDARS,
        fraction = 0.05f,
        isRunning = true
      )
    )
    val notification = posted()
    assertTrue(notification.flags and Notification.FLAG_ONGOING_EVENT != 0)
    assertEquals("5%", notification.extras.getString(Notification.EXTRA_SUB_TEXT))
  }

  @Test
  fun `cancel removes the notification`() {
    notifier.update(
      CalendarSyncProgress(
        stage = CalendarSyncStage.MERGING_DUPLICATES,
        fraction = 0.9f,
        isRunning = true
      )
    )
    notifier.cancel()
    assertEquals(
      null,
      manager.activeNotifications.firstOrNull { it.id == CalendarSyncNotifier.NOTIFICATION_ID }
    )
  }

  @Test
  fun `notification updates immediately when errorCount changes at same stage and percent`() {
    notifier.update(
      CalendarSyncProgress(
        stage = CalendarSyncStage.IMPORTING_DEVICE_CALENDARS,
        fraction = 0.5f,
        completedItems = 1,
        totalItems = 2,
        currentItem = "Outlook Corp",
        isRunning = true,
        errorCount = 0
      )
    )
    val initialBigText = posted().extras.getCharSequence(Notification.EXTRA_BIG_TEXT).toString()
    assertTrue(!initialBigText.contains("issue"))

    notifier.update(
      CalendarSyncProgress(
        stage = CalendarSyncStage.IMPORTING_DEVICE_CALENDARS,
        fraction = 0.5f,
        completedItems = 1,
        totalItems = 2,
        currentItem = "Outlook Corp",
        isRunning = true,
        errorCount = 1,
        errors = listOf("Access restricted for Outlook Corp")
      )
    )
    val updated = posted()
    val updatedBigText = updated.extras.getCharSequence(Notification.EXTRA_BIG_TEXT).toString()
    assertTrue(updatedBigText.contains("1 issue"))
    assertTrue(updatedBigText.contains("Access restricted for Outlook Corp"))
  }

  @Test
  fun `notification updates when isRunning changes at same stage and percent`() {
    notifier.update(
      CalendarSyncProgress(
        stage = CalendarSyncStage.FAILED,
        fraction = 0.4f,
        isRunning = true,
        message = "Stopping"
      )
    )
    assertTrue(posted().flags and Notification.FLAG_ONGOING_EVENT != 0)

    notifier.update(
      CalendarSyncProgress(
        stage = CalendarSyncStage.FAILED,
        fraction = 0.4f,
        isRunning = false,
        message = "Sync cancelled"
      )
    )
    val stopped = posted()
    assertEquals(0, stopped.flags and Notification.FLAG_ONGOING_EVENT)
    assertEquals("Sync cancelled", stopped.extras.getString(Notification.EXTRA_TEXT))
  }

  private fun posted(): Notification {
    val record = manager.activeNotifications.firstOrNull {
      it.id == CalendarSyncNotifier.NOTIFICATION_ID
    }
    requireNotNull(record) { "No calendar sync notification was posted" }
    return record.notification
  }
}
