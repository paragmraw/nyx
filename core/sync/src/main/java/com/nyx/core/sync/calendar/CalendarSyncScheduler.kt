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
import androidx.work.workDataOf
import dagger.hilt.android.qualifiers.ApplicationContext
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class CalendarSyncScheduler @Inject constructor(
  @ApplicationContext private val context: Context,
  private val progressReporter: CalendarSyncProgressReporter
) {
  private val connectedConstraints = Constraints.Builder()
    .setRequiredNetworkType(NetworkType.CONNECTED)
    .build()

  private val pushToCloudData = workDataOf(CalendarSyncWorker.KEY_PUSH_TO_CLOUD to true)

  fun schedulePeriodic() {
    val request = PeriodicWorkRequestBuilder<CalendarSyncWorker>(30, TimeUnit.MINUTES)
      .setConstraints(connectedConstraints)
      .setInputData(pushToCloudData)
      .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 5, TimeUnit.MINUTES)
      .build()
    WorkManager.getInstance(context).enqueueUniquePeriodicWork(
      PERIODIC_WORK,
      ExistingPeriodicWorkPolicy.KEEP,
      request
    )
  }

  /**
   * Runs a full sync off the calling screen: the work is handed to WorkManager so it survives the
   * user leaving the calendar, and the caller only publishes the "queued" snapshot the UI shows
   * until the worker reports its first real stage.
   */
  fun requestImmediate() {
    progressReporter.markQueued()
    val request = OneTimeWorkRequestBuilder<CalendarSyncWorker>()
      .setInputData(pushToCloudData)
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
