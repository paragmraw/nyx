package com.nyx.core.sync.calendar

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import dagger.hilt.android.qualifiers.ApplicationContext
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class CalendarSyncScheduler @Inject constructor(
  @ApplicationContext private val context: Context
) {
  private val connectedConstraints = Constraints.Builder()
    .setRequiredNetworkType(NetworkType.CONNECTED)
    .build()

  fun schedulePeriodic() {
    val request = PeriodicWorkRequestBuilder<CalendarSyncWorker>(30, TimeUnit.MINUTES)
      .setConstraints(connectedConstraints)
      .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 5, TimeUnit.MINUTES)
      .build()
    WorkManager.getInstance(context).enqueueUniquePeriodicWork(
      PERIODIC_WORK,
      ExistingPeriodicWorkPolicy.KEEP,
      request
    )
  }

  fun requestImmediate() {
    val request = OneTimeWorkRequestBuilder<CalendarSyncWorker>()
      .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
      .build()
    WorkManager.getInstance(context).enqueueUniqueWork(
      IMMEDIATE_WORK,
      ExistingWorkPolicy.KEEP,
      request
    )
  }

  private companion object {
    const val PERIODIC_WORK = "nyx_calendar_periodic_sync"
    const val IMMEDIATE_WORK = "nyx_calendar_sync_now"
  }
}
