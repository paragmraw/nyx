package com.nyx.core.sync.calendar

import android.content.Context
import android.content.pm.ServiceInfo
import android.os.Build
import android.util.Log
import androidx.hilt.work.HiltWorker
import androidx.work.CoroutineWorker
import androidx.work.ForegroundInfo
import androidx.work.WorkerParameters
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlin.time.Duration.Companion.milliseconds

/**
 * Runs the whole calendar sync (device calendars, subscribed ICS feeds, dedupe, cloud push) off the
 * UI thread and out of the screen's lifecycle.
 *
 * The sync is promoted to a foreground job so the system keeps it alive once the user leaves Nyx,
 * and its progress is mirrored into an ongoing notification plus [CalendarSyncProgressReporter] for
 * the in-app progress card.
 */
@HiltWorker
class CalendarSyncWorker @AssistedInject constructor(
  @Assisted appContext: Context,
  @Assisted params: WorkerParameters,
  private val calendarSyncService: DeviceCalendarSyncService,
  private val progressReporter: CalendarSyncProgressReporter,
  private val notifier: CalendarSyncNotifier
) : CoroutineWorker(appContext, params) {

  override suspend fun getForegroundInfo(): ForegroundInfo = buildForegroundInfo()

  override suspend fun doWork(): Result {
    val pushToCloud = inputData.getBoolean(KEY_PUSH_TO_CLOUD, true)
    val isImmediate = inputData.getBoolean(KEY_IS_IMMEDIATE, false)
    CalendarSyncNotifier.ensureChannel(applicationContext)
    promoteToForeground()

    // Every progress snapshot the service emits is pushed to the notification from here so the
    // notification stays in lockstep with the in-app card without both knowing about each other.
    val notificationScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    val notificationJob = notificationScope.launch {
      progressReporter.progress.filterNotNull().collect { progress ->
        if (!progress.isRunning) return@collect
        runCatching { notifier.update(progress) }
          .onFailure { error -> Log.w(TAG, "Could not update sync notification", error) }
      }
    }

    return try {
      withTimeout(MAX_WORKER_SYNC_MILLIS.milliseconds) {
        calendarSyncService.syncAll(pushToCloud = pushToCloud)
      }
      Result.success()
    } catch (_: TimeoutCancellationException) {
      publishFailure("Calendar sync timed out after 3 minutes")
      if (isImmediate) Result.failure() else Result.success()
    } catch (cancelled: CancellationException) {
      if (progressReporter.progress.value?.isRunning == true) {
        publishFailure("Sync interrupted")
      }
      throw cancelled
    } catch (error: Throwable) {
      val message = error.message ?: error::class.simpleName ?: "Calendar sync failed"
      publishFailure(message)
      // A periodic request is dropped for good once its worker returns failure(), so give up
      // politely and let the next period try again instead of disabling calendar sync forever.
      if (isImmediate) {
        Result.failure()
      } else if (runAttemptCount < MAX_ATTEMPTS) {
        Result.retry()
      } else {
        Result.success()
      }
    } finally {
      withContext(NonCancellable) {
        notificationJob.cancelAndJoin()
        notificationScope.cancel()
        notifier.cancel()
      }
    }
  }

  private fun buildForegroundInfo(): ForegroundInfo {
    val progress = progressReporter.progress.value?.takeIf { it.isRunning }
      ?: CalendarSyncProgress(
        stage = CalendarSyncStage.QUEUED,
        startedAtMillis = System.currentTimeMillis(),
        updatedAtMillis = System.currentTimeMillis()
      )
    val notification = notifier.buildNotification(progress)
    return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
      ForegroundInfo(
        CalendarSyncNotifier.NOTIFICATION_ID,
        notification,
        ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
      )
    } else {
      ForegroundInfo(CalendarSyncNotifier.NOTIFICATION_ID, notification)
    }
  }

  private suspend fun promoteToForeground() {
    val info = buildForegroundInfo()
    try {
      setForeground(info)
    } catch (cancelled: CancellationException) {
      throw cancelled
    } catch (_: Throwable) {
      // Android 12+ refuses foreground-service starts from the background. The sync still runs as
      // a regular background job and keeps reporting progress through the reporter.
      Log.w(TAG, "Calendar sync could not become a foreground service; continuing in background")
    }
  }

  private fun publishFailure(message: String) {
    progressReporter.markFailed(message)
  }

  companion object {
    private const val TAG = "CalendarSyncWorker"
    const val KEY_PUSH_TO_CLOUD = "push_to_cloud"
    const val KEY_IS_IMMEDIATE = "is_immediate"
    private const val MAX_WORKER_SYNC_MILLIS = 180_000L
    private const val MAX_ATTEMPTS = 3
  }
}
