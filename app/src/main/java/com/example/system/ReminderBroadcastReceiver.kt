package com.example.system

import android.Manifest
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.example.MainActivity
import com.example.R
import com.example.core.database.dao.TaskDao
import com.example.core.domain.model.TaskStatus
import com.example.core.domain.repository.TaskRepository
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.launch

@EntryPoint
@InstallIn(SingletonComponent::class)
interface ReminderReceiverEntryPoint {
  fun taskRepository(): TaskRepository
  fun taskDao(): TaskDao
  fun reminderScheduler(): ReminderScheduler
}

class ReminderBroadcastReceiver : BroadcastReceiver() {

  override fun onReceive(context: Context, intent: Intent) {
    val action = intent.action ?: return
    val entryPoint = EntryPointAccessors.fromApplication(
      context.applicationContext,
      ReminderReceiverEntryPoint::class.java
    )

    when (action) {
      ACTION_TRIGGER_REMINDER -> {
        val reminderId = intent.getStringExtra(EXTRA_REMINDER_ID) ?: return
        val taskId = intent.getStringExtra(EXTRA_TASK_ID) ?: return
        val taskTitle = intent.getStringExtra(EXTRA_TASK_TITLE) ?: "Scheduled Task"
        val isNagging = intent.getBooleanExtra(EXTRA_IS_NAGGING, false)
        val naggingInterval = intent.getIntExtra(EXTRA_NAGGING_INTERVAL, 5).coerceAtLeast(1)
        val isFullScreen = intent.getBooleanExtra(EXTRA_IS_FULL_SCREEN, false)

        postReminderNotification(
          context = context,
          reminderId = reminderId,
          taskId = taskId,
          taskTitle = taskTitle,
          isNagging = isNagging,
          isFullScreen = isFullScreen
        )

        if (isNagging) {
          val nextPing = System.currentTimeMillis() + naggingInterval * 60_000L
          entryPoint.reminderScheduler().scheduleExactAlarm(
            reminderId = reminderId,
            taskId = taskId,
            taskTitle = taskTitle,
            triggerAtMillis = nextPing,
            isConstantNagging = true,
            naggingIntervalMinutes = naggingInterval,
            isFullScreenAlarm = isFullScreen
          )
        }
      }

      ACTION_COMPLETE_TASK -> {
        val reminderId = intent.getStringExtra(EXTRA_REMINDER_ID).orEmpty()
        val taskId = intent.getStringExtra(EXTRA_TASK_ID) ?: return
        val pendingResult = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
          try {
            entryPoint.taskRepository().updateTaskStatus(taskId, TaskStatus.COMPLETED)
            if (reminderId.isNotEmpty()) entryPoint.reminderScheduler().cancelReminder(reminderId)
            NotificationManagerCompat.from(context).cancel(taskId.hashCode())
          } finally {
            pendingResult.finish()
          }
        }
      }

      ACTION_SNOOZE_TASK -> {
        val reminderId = intent.getStringExtra(EXTRA_REMINDER_ID) ?: return
        val taskId = intent.getStringExtra(EXTRA_TASK_ID) ?: return
        val taskTitle = intent.getStringExtra(EXTRA_TASK_TITLE) ?: "Scheduled Task"
        val delayMinutes = intent.getIntExtra(EXTRA_SNOOZE_MINUTES, 15)
        val isNagging = intent.getBooleanExtra(EXTRA_IS_NAGGING, false)
        val naggingInterval = intent.getIntExtra(EXTRA_NAGGING_INTERVAL, 5)
        entryPoint.reminderScheduler().scheduleExactAlarm(
          reminderId = reminderId,
          taskId = taskId,
          taskTitle = taskTitle,
          triggerAtMillis = System.currentTimeMillis() + delayMinutes * 60_000L,
          isConstantNagging = isNagging,
          naggingIntervalMinutes = naggingInterval,
          isFullScreenAlarm = false
        )
        NotificationManagerCompat.from(context).cancel(taskId.hashCode())
      }

      ACTION_DISMISS_NAGGING -> {
        val reminderId = intent.getStringExtra(EXTRA_REMINDER_ID).orEmpty()
        val taskId = intent.getStringExtra(EXTRA_TASK_ID).orEmpty()
        if (reminderId.isNotEmpty()) entryPoint.reminderScheduler().cancelReminder(reminderId)
        NotificationManagerCompat.from(context).cancel(taskId.hashCode())
      }

      Intent.ACTION_BOOT_COMPLETED -> {
        val pendingResult = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
          try {
            val reminders = entryPoint.taskDao().observeActiveTimedReminders().firstOrNull().orEmpty()
            val now = System.currentTimeMillis()
            reminders.forEach { r ->
              val trigger = r.triggerAtMillis ?: return@forEach
              if (trigger > now) {
                val task = entryPoint.taskDao().observeTaskById(r.taskId).firstOrNull()?.task
                if (task != null && task.status == TaskStatus.ACTIVE) {
                  entryPoint.reminderScheduler().scheduleExactAlarm(
                    reminderId = r.id,
                    taskId = task.id,
                    taskTitle = task.title,
                    triggerAtMillis = trigger,
                    isConstantNagging = r.isConstantNagging,
                    naggingIntervalMinutes = r.naggingIntervalMinutes,
                    isFullScreenAlarm = r.isFullScreenAlarm
                  )
                }
              }
            }
          } finally {
            pendingResult.finish()
          }
        }
      }
    }
  }

  private fun postReminderNotification(
    context: Context,
    reminderId: String,
    taskId: String,
    taskTitle: String,
    isNagging: Boolean,
    isFullScreen: Boolean
  ) {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
      ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
    ) return

    DaycraftNotificationChannels.ensureCreated(context)
    val channelId = if (isFullScreen) DaycraftNotificationChannels.CHANNEL_ALARMS else DaycraftNotificationChannels.CHANNEL_REMINDERS

    val openIntent = PendingIntent.getActivity(
      context,
      taskId.hashCode(),
      Intent(context, MainActivity::class.java).apply {
        flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
        putExtra("daycraft_task_id", taskId)
      },
      PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
    )

    val completeIntent = PendingIntent.getBroadcast(
      context,
      (reminderId + "_complete").hashCode(),
      Intent(context, ReminderBroadcastReceiver::class.java).apply {
        action = ACTION_COMPLETE_TASK
        putExtra(EXTRA_REMINDER_ID, reminderId)
        putExtra(EXTRA_TASK_ID, taskId)
      },
      PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
    )

    val snoozeIntent = PendingIntent.getBroadcast(
      context,
      (reminderId + "_snooze").hashCode(),
      Intent(context, ReminderBroadcastReceiver::class.java).apply {
        action = ACTION_SNOOZE_TASK
        putExtra(EXTRA_REMINDER_ID, reminderId)
        putExtra(EXTRA_TASK_ID, taskId)
        putExtra(EXTRA_TASK_TITLE, taskTitle)
        putExtra(EXTRA_SNOOZE_MINUTES, 15)
      },
      PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
    )

    val focusIntent = PendingIntent.getActivity(
      context,
      (reminderId + "_focus").hashCode(),
      Intent(context, MainActivity::class.java).apply {
        flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
        putExtra("daycraft_action", "START_FOCUS")
        putExtra("daycraft_task_id", taskId)
      },
      PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
    )

    val builder = NotificationCompat.Builder(context, channelId)
      .setSmallIcon(R.mipmap.ic_launcher)
      .setContentTitle(if (isNagging) "Reminder (Persistent): $taskTitle" else taskTitle)
      .setContentText(if (isFullScreen) "Critical deadline alarm" else "Daycraft reminder")
      .setPriority(NotificationCompat.PRIORITY_HIGH)
      .setCategory(if (isFullScreen) NotificationCompat.CATEGORY_ALARM else NotificationCompat.CATEGORY_REMINDER)
      .setAutoCancel(!isNagging)
      .setContentIntent(openIntent)
      .addAction(0, "Complete", completeIntent)
      .addAction(0, "Snooze 15m", snoozeIntent)
      .addAction(0, "Focus", focusIntent)

    if (isFullScreen) {
      val alarmPending = PendingIntent.getActivity(
        context,
        (reminderId + "_fullscreen").hashCode(),
        Intent(context, FullScreenAlarmActivity::class.java).apply {
          flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
          putExtra(EXTRA_REMINDER_ID, reminderId)
          putExtra(EXTRA_TASK_ID, taskId)
          putExtra(EXTRA_TASK_TITLE, taskTitle)
        },
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
      )
      builder.setFullScreenIntent(alarmPending, true)
    }

    NotificationManagerCompat.from(context).notify(taskId.hashCode(), builder.build())
  }

  companion object {
    const val ACTION_TRIGGER_REMINDER = "com.example.daycraft.ACTION_TRIGGER_REMINDER"
    const val ACTION_COMPLETE_TASK = "com.example.daycraft.ACTION_COMPLETE_TASK"
    const val ACTION_SNOOZE_TASK = "com.example.daycraft.ACTION_SNOOZE_TASK"
    const val ACTION_DISMISS_NAGGING = "com.example.daycraft.ACTION_DISMISS_NAGGING"
    const val EXTRA_REMINDER_ID = "extra_reminder_id"
    const val EXTRA_TASK_ID = "extra_task_id"
    const val EXTRA_TASK_TITLE = "extra_task_title"
    const val EXTRA_IS_NAGGING = "extra_is_nagging"
    const val EXTRA_NAGGING_INTERVAL = "extra_nagging_interval"
    const val EXTRA_IS_FULL_SCREEN = "extra_is_full_screen"
    const val EXTRA_SNOOZE_MINUTES = "extra_snooze_minutes"
  }
}
