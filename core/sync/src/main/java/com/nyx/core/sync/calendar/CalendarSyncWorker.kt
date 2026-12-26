package com.nyx.core.sync.calendar

import android.content.Context
import androidx.hilt.work.HiltWorker
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import kotlinx.coroutines.CancellationException

@HiltWorker
class CalendarSyncWorker @AssistedInject constructor(
  @Assisted appContext: Context,
  @Assisted params: WorkerParameters,
  private val calendarSyncService: DeviceCalendarSyncService
) : CoroutineWorker(appContext, params) {
  override suspend fun doWork(): Result = try {
    calendarSyncService.syncAll(pushToCloud = true)
    Result.success()
  } catch (cancelled: CancellationException) {
    throw cancelled
  } catch (_: Throwable) {
    if (runAttemptCount < 3) Result.retry() else Result.failure()
  }
}
