package com.example.system

import android.Manifest
import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import com.example.MainActivity
import com.example.R
import com.example.core.database.dao.TaskDao
import com.example.core.domain.model.TaskItem
import com.example.core.domain.model.TaskReminder
import com.example.core.domain.model.TaskStatus
import com.example.core.domain.scheduling.AlarmScheduling
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.firstOrNull
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class ReminderScheduler @Inject constructor(
  @ApplicationContext private val context: Context,
  private val taskDao: TaskDao
) : AlarmScheduling {
  private val alarmManager: AlarmManager
    get() = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager

  override suspend fun scheduleTaskReminders(task: TaskItem) {
    // Re-arming must be idempotent: drop alarms left over from a previous edit first.
    task.reminders.forEach { cancelReminder(it.id) }
    task.reminders.filter { it.isEnabled }.take(5).forEach { reminder ->
      val triggerAt = resolveTriggerMillis(task, reminder) ?: return@forEach
      if (triggerAt > System.currentTimeMillis() - 5_000L) {
        scheduleExactAlarm(
          reminderId = reminder.id,
          taskId = task.id,
          taskTitle = task.title,
          triggerAtMillis = triggerAt,
          isConstantNagging = reminder.isConstantNagging,
          naggingIntervalMinutes = reminder.naggingIntervalMinutes.coerceAtLeast(1),
          isFullScreenAlarm = reminder.isFullScreenAlarm
        )
      }
    }
  }

  fun scheduleExactAlarm(
    reminderId: String,
    taskId: String,
    taskTitle: String,
    triggerAtMillis: Long,
    isConstantNagging: Boolean,
    naggingIntervalMinutes: Int,
    isFullScreenAlarm: Boolean
  ) {
    val intent = Intent(context, ReminderBroadcastReceiver::class.java).apply {
      action = ReminderBroadcastReceiver.ACTION_TRIGGER_REMINDER
      putExtra(ReminderBroadcastReceiver.EXTRA_REMINDER_ID, reminderId)
      putExtra(ReminderBroadcastReceiver.EXTRA_TASK_ID, taskId)
      putExtra(ReminderBroadcastReceiver.EXTRA_TASK_TITLE, taskTitle)
      putExtra(ReminderBroadcastReceiver.EXTRA_IS_NAGGING, isConstantNagging)
      putExtra(ReminderBroadcastReceiver.EXTRA_NAGGING_INTERVAL, naggingIntervalMinutes)
      putExtra(ReminderBroadcastReceiver.EXTRA_IS_FULL_SCREEN, isFullScreenAlarm)
    }

    val pendingIntent = PendingIntent.getBroadcast(
      context,
      reminderId.hashCode(),
      intent,
      PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
    )

    val canScheduleExact = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
      alarmManager.canScheduleExactAlarms()
    } else true

    if (canScheduleExact) {
      alarmManager.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAtMillis, pendingIntent)
    } else {
      alarmManager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAtMillis, pendingIntent)
    }
  }

  fun cancelReminder(reminderId: String) {
    val intent = Intent(context, ReminderBroadcastReceiver::class.java).apply {
      action = ReminderBroadcastReceiver.ACTION_TRIGGER_REMINDER
    }
    val pendingIntent = PendingIntent.getBroadcast(
      context,
      reminderId.hashCode(),
      intent,
      PendingIntent.FLAG_NO_CREATE or PendingIntent.FLAG_IMMUTABLE
    )
    if (pendingIntent != null) {
      alarmManager.cancel(pendingIntent)
      pendingIntent.cancel()
    }
  }

  override suspend fun cancelReminders(reminderIds: Collection<String>) {
    reminderIds.forEach { cancelReminder(it) }
  }

  /**
   * Re-arms every enabled reminder still in the future. Runs on each process start so
   * reminders created before this scheduler was wired, or lost to a reboot, still fire.
   */
  override suspend fun reconcileAll() {
    val now = System.currentTimeMillis()
    taskDao.observeActiveTimedReminders().firstOrNull().orEmpty().forEach { reminder ->
      val trigger = reminder.triggerAtMillis ?: return@forEach
      if (trigger <= now) return@forEach
      val task = taskDao.observeTaskById(reminder.taskId).firstOrNull()?.task ?: return@forEach
      if (task.status != TaskStatus.ACTIVE) return@forEach
      scheduleExactAlarm(
        reminderId = reminder.id,
        taskId = task.id,
        taskTitle = task.title,
        triggerAtMillis = trigger,
        isConstantNagging = reminder.isConstantNagging,
        naggingIntervalMinutes = reminder.naggingIntervalMinutes.coerceAtLeast(1),
        isFullScreenAlarm = reminder.isFullScreenAlarm
      )
    }
  }

  fun scheduleDailyBriefingWorker(enabled: Boolean) {
    val workManager = WorkManager.getInstance(context)
    if (enabled) {
      val request = PeriodicWorkRequestBuilder<DailyBriefingWorker>(12, TimeUnit.HOURS).build()
      workManager.enqueueUniquePeriodicWork(
        "daycraft_daily_briefing",
        ExistingPeriodicWorkPolicy.UPDATE,
        request
      )
    } else {
      workManager.cancelUniqueWork("daycraft_daily_briefing")
    }
  }

  fun updatePersistentQuickAddNotification(enabled: Boolean) {
    val nm = NotificationManagerCompat.from(context)
    if (!enabled) {
      nm.cancel(DaycraftNotificationChannels.QUICK_ADD_NOTIFICATION_ID)
      return
    }
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
      ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
    ) return

    DaycraftNotificationChannels.ensureCreated(context)
    val openQuickAdd = Intent(context, MainActivity::class.java).apply {
      flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
      putExtra("daycraft_action", "QUICK_ADD")
    }
    val pending = PendingIntent.getActivity(
      context,
      9001,
      openQuickAdd,
      PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
    )
    val notification = NotificationCompat.Builder(context, DaycraftNotificationChannels.CHANNEL_BRIEFINGS)
      .setSmallIcon(R.mipmap.ic_launcher)
      .setContentTitle("Daycraft Quick Capture")
      .setContentText("Tap to add a task, note, or voice reminder instantly")
      .setOngoing(true)
      .setSilent(true)
      .setContentIntent(pending)
      .build()
    nm.notify(DaycraftNotificationChannels.QUICK_ADD_NOTIFICATION_ID, notification)
  }

  private fun resolveTriggerMillis(task: TaskItem, reminder: TaskReminder): Long? {
    return reminder.triggerAtMillis ?: run {
      val due = task.dueMillis ?: return null
      val offset = reminder.offsetMinutes ?: 0
      due - (offset * 60_000L)
    }
  }
}
