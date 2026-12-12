package com.example.system

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.example.R
import com.example.core.domain.model.SmartListType
import dagger.hilt.android.EntryPointAccessors
import kotlinx.coroutines.flow.firstOrNull

class DailyBriefingWorker(
  appContext: Context,
  workerParams: WorkerParameters
) : CoroutineWorker(appContext, workerParams) {

  override suspend fun doWork(): Result {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
      ContextCompat.checkSelfPermission(applicationContext, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
    ) return Result.success()

    val entryPoint = EntryPointAccessors.fromApplication(
      applicationContext,
      ReminderReceiverEntryPoint::class.java
    )
    val todayTasks = entryPoint.taskRepository()
      .observeSmartList(SmartListType.TODAY, System.currentTimeMillis())
      .firstOrNull().orEmpty()

    DaycraftNotificationChannels.ensureCreated(applicationContext)
    val summary = if (todayTasks.isEmpty()) {
      "Your schedule is clear today. Great time for deep focus or habits."
    } else {
      "${todayTasks.size} tasks scheduled today: " + todayTasks.take(3).joinToString(" • ") { it.title }
    }

    val notification = NotificationCompat.Builder(applicationContext, DaycraftNotificationChannels.CHANNEL_BRIEFINGS)
      .setSmallIcon(R.mipmap.ic_launcher)
      .setContentTitle("Daycraft Daily Briefing")
      .setContentText(summary)
      .setStyle(NotificationCompat.BigTextStyle().bigText(summary))
      .setAutoCancel(true)
      .build()

    NotificationManagerCompat.from(applicationContext).notify(8842, notification)
    return Result.success()
  }
}
