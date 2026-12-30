package com.nyx.system

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.os.Build
import com.nyx.core.sync.calendar.CalendarSyncNotifier

object NyxNotificationChannels {
  const val CHANNEL_REMINDERS = "nyx_reminders"
  const val CHANNEL_ALARMS = "nyx_alarms"
  const val CHANNEL_FOCUS = "nyx_focus"
  const val CHANNEL_BRIEFINGS = "nyx_briefings"
  const val QUICK_ADD_NOTIFICATION_ID = 9001

  fun ensureCreated(context: Context) {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
    // The calendar sync channel is owned by core:sync so the worker can post progress even when
    // the app has not finished bootstrapping its own channels yet.
    CalendarSyncNotifier.ensureChannel(context)
    val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

    val channels = listOf(
      NotificationChannel(
        CHANNEL_REMINDERS,
        "Task & Habit Reminders",
        NotificationManager.IMPORTANCE_HIGH
      ).apply {
        description = "Exact time, relative offset, constant nagging, and geofence reminders"
        enableVibration(true)
      },
      NotificationChannel(
        CHANNEL_ALARMS,
        "Critical Deadline Alarms",
        NotificationManager.IMPORTANCE_HIGH
      ).apply {
        description = "Full-screen alarms for urgent deadlines"
        enableVibration(true)
      },
      NotificationChannel(
        CHANNEL_FOCUS,
        "Focus Timer & White Noise",
        NotificationManager.IMPORTANCE_LOW
      ).apply {
        description = "Live Pomodoro / Stopwatch timer controls and ambient audio"
        setShowBadge(false)
      },
      NotificationChannel(
        CHANNEL_BRIEFINGS,
        "Daily Briefings & Quick Add",
        NotificationManager.IMPORTANCE_DEFAULT
      ).apply {
        description = "Morning/evening schedule summaries and status-bar quick capture"
      }
    )
    manager.createNotificationChannels(channels)
  }
}
