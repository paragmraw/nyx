package com.nyx.core.sync.calendar

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.OutOfQuotaPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.workDataOf
import dagger.hilt.android.qualifiers.ApplicationContext
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.transformLatest
import kotlin.time.Duration.Companion.milliseconds

@Singleton
class CalendarSyncScheduler @Inject constructor(
  @ApplicationContext private val context: Context,
  private val progressReporter: CalendarSyncProgressReporter
) {
  private val connectedConstraints = Constraints.Builder()
    .setRequiredNetworkType(NetworkType.CONNECTED)
    .build()

  private val pushToCloudData = workDataOf(CalendarSyncWorker.KEY_PUSH_TO_CLOUD to true)
  private val immediateData = workDataOf(
    CalendarSyncWorker.KEY_PUSH_TO_CLOUD to true,
    CalendarSyncWorker.KEY_IS_IMMEDIATE to true
  )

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
  fun requestImmediate(forceRestart: Boolean = false) {
    val keepExisting = progressReporter.progress.value?.isRunning == true &&
      !forceRestart &&
      !progressReporter.isStale()
    val policy = if (keepExisting) {
      ExistingWorkPolicy.KEEP
    } else {
      progressReporter.markQueued(force = true)
      ExistingWorkPolicy.REPLACE
    }
    val request = OneTimeWorkRequestBuilder<CalendarSyncWorker>()
      .setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
      .setInputData(immediateData)
      .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
      .build()
    WorkManager.getInstance(context).enqueueUniqueWork(
      IMMEDIATE_WORK,
      policy,
      request
    )
  }

  fun cancelImmediateSync() {
    WorkManager.getInstance(context).cancelUniqueWork(IMMEDIATE_WORK)
    progressReporter.markCancelled("Sync cancelled")
  }

  /**
   * Emits whether any immediate sync work is enqueued/running or a periodic sync is actively
   * running. Periodic work sitting idle in [WorkInfo.State.ENQUEUED] does NOT count as active,
   * ensuring orphaned in-memory running snapshots are recovered reliably after the grace window
   * and wedged active runs are caught by the stale watchdog.
   */
  @OptIn(ExperimentalCoroutinesApi::class)
  fun observeWorkHealth(): Flow<Boolean> {
    val workManager = WorkManager.getInstance(context)
    return combine(
      workManager.getWorkInfosForUniqueWorkFlow(IMMEDIATE_WORK),
      workManager.getWorkInfosForUniqueWorkFlow(PERIODIC_WORK)
    ) { immediateInfos, periodicInfos ->
      isSyncWorkActive(
        immediateStates = immediateInfos.map { it.state },
        periodicStates = periodicInfos.map { it.state }
      )
    }.transformLatest { hasActiveWork ->
      emit(hasActiveWork)
      if (!hasActiveWork) {
        progressReporter.reconcileWithNoActiveWork()
        if (progressReporter.progress.value?.isRunning == true) {
          delay((CalendarSyncProgressReporter.NO_WORK_GRACE_MILLIS + 500L).milliseconds)
          progressReporter.reconcileWithNoActiveWork()
        }
      } else {
        while (progressReporter.progress.value?.isRunning == true) {
          delay(STALE_WATCHDOG_CHECK_MILLIS.milliseconds)
          if (progressReporter.isStale(staleThresholdMillis = STALE_WATCHDOG_CHECK_MILLIS)) {
            progressReporter.markFailed(
              "Calendar sync stopped responding. Tap Retry to try again."
            )
            break
          }
        }
      }
    }
  }

  companion object {
    const val PERIODIC_WORK = "nyx_calendar_periodic_sync"
    const val IMMEDIATE_WORK = "nyx_calendar_sync_now"
    const val STALE_WATCHDOG_CHECK_MILLIS = 210_000L

    internal fun isSyncWorkActive(
      immediateStates: List<WorkInfo.State>,
      periodicStates: List<WorkInfo.State>
    ): Boolean {
      val immediateActive = immediateStates.any { state ->
        state == WorkInfo.State.ENQUEUED || state == WorkInfo.State.RUNNING
      }
      val periodicRunning = periodicStates.any { state ->
        state == WorkInfo.State.RUNNING
      }
      return immediateActive || periodicRunning
    }
  }
}
