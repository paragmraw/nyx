package com.nyx.core.sync.calendar

import android.Manifest
import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.SystemClock
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Drives the ongoing "Calendar sync" notification. It is both the foreground-service notification
 * of [CalendarSyncWorker] and the live progress surface a user sees while the sync runs with the
 * app in the background.
 */
@Singleton
class CalendarSyncNotifier @Inject constructor(
  @ApplicationContext private val context: Context,
) {
  private var lastPostMillis = 0L
  private var lastSignature: String? = null
  private var lastStage: CalendarSyncStage? = null
  private var lastErrorCount = 0
  private var lastIsRunning: Boolean? = null

  fun buildNotification(progress: CalendarSyncProgress): Notification {
    val bigText = buildList {
      progress.headline.takeIf { it.isNotBlank() }?.let(::add)
      progress.detail.takeIf { it.isNotBlank() }?.let(::add)
      if (progress.errorCount > 0) {
        val firstError = progress.errors.firstOrNull { it.isNotBlank() }
        val hint = when {
          firstError != null && firstError != progress.detail ->
            if (progress.errorCount == 1) "Issue: $firstError"
            else "${progress.errorCount} issues — e.g. $firstError"
          progress.stage == CalendarSyncStage.FAILED && progress.detail.isNotBlank() -> null
          else ->
            if (progress.errorCount == 1) "1 issue encountered"
            else "${progress.errorCount} issues encountered"
        }
        hint?.let(::add)
      }
    }.joinToString(" \u00b7 ")

    val builder = NotificationCompat.Builder(context, CHANNEL_ID)
      .setSmallIcon(android.R.drawable.stat_notify_sync)
      .setContentTitle(progress.headline)
      .setContentText(progress.detail)
      .setSubText("${progress.percent}%")
      .setStyle(NotificationCompat.BigTextStyle().bigText(bigText))
      .setProgress(100, progress.percent, false)
      .setOngoing(progress.isRunning)
      .setAutoCancel(!progress.isRunning)
      .setOnlyAlertOnce(true)
      .setPriority(NotificationCompat.PRIORITY_DEFAULT)
      .setCategory(NotificationCompat.CATEGORY_PROGRESS)
      .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)

    context.packageManager.getLaunchIntentForPackage(context.packageName)?.let { launchIntent ->
      builder.setContentIntent(
        PendingIntent.getActivity(
          context,
          0,
          launchIntent,
          PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
      )
    }
    return builder.build()
  }

  /**
   * Posts a throttled progress update. A new stage, calendar, error count, or running state change
   * always goes out immediately; plain percentage ticks inside the same stage are rate limited.
   */
  fun update(progress: CalendarSyncProgress) {
    val signature =
      "${progress.stage}|${progress.currentItem}|${progress.percent}|${progress.errorCount}|${progress.isRunning}"
    val now = SystemClock.elapsedRealtime()
    if (signature == lastSignature) return
    val isUrgentChange = progress.stage != lastStage ||
      progress.errorCount != lastErrorCount ||
      progress.isRunning != lastIsRunning
    if (!isUrgentChange && (now - lastPostMillis) < MIN_UPDATE_INTERVAL_MILLIS) return
    lastSignature = signature
    lastStage = progress.stage
    lastErrorCount = progress.errorCount
    lastIsRunning = progress.isRunning
    lastPostMillis = now
    post(buildNotification(progress))
  }

  fun cancel() {
    NotificationManagerCompat.from(context).cancel(NOTIFICATION_ID)
    lastSignature = null
    lastStage = null
    lastErrorCount = 0
    lastIsRunning = null
    lastPostMillis = 0L
  }

  // POST_NOTIFICATIONS is checked at runtime below; lint cannot follow the early return.
  @SuppressLint("MissingPermission")
  private fun post(notification: Notification) {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
      if (
        ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) !=
        PackageManager.PERMISSION_GRANTED
      ) {
        Log.i(TAG, "Calendar sync notification skipped: POST_NOTIFICATIONS not granted")
        return
      }
    }
    val manager = NotificationManagerCompat.from(context)
    if (!manager.areNotificationsEnabled()) {
      Log.i(TAG, "Calendar sync notification skipped: notifications disabled for the app")
      return
    }
    runCatching { manager.notify(NOTIFICATION_ID, notification) }
      .onFailure { error -> Log.w(TAG, "Could not post calendar sync notification", error) }
  }

  companion object {
    private const val TAG = "CalendarSyncNotifier"
    const val CHANNEL_ID = "nyx_calendar_sync"
    const val NOTIFICATION_ID = 9110
    private const val MIN_UPDATE_INTERVAL_MILLIS = 250L

    /** Safe to call repeatedly; also invoked from the app's channel bootstrap. */
    fun ensureChannel(context: Context) {
      if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
      val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
      manager.createNotificationChannel(
        NotificationChannel(
          CHANNEL_ID,
          "Calendar Sync",
          // DEFAULT so the ongoing progress stays visible in the shade; the notification itself is
          // posted silent + only-alert-once, so raising importance adds no sound or heads-up.
          NotificationManager.IMPORTANCE_DEFAULT
        ).apply {
          description = "Progress of device calendar and subscribed feed sync"
          setShowBadge(false)
          setSound(null, null)
          enableVibration(false)
        }
      )
    }
  }
}
