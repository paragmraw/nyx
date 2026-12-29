package com.nyx.core.sync

import android.content.Context
import androidx.hilt.work.HiltWorker
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject

@HiltWorker
class CloudSyncWorker @AssistedInject constructor(
  @Assisted appContext: Context,
  @Assisted params: WorkerParameters,
  private val syncEngine: SyncEngine
) : CoroutineWorker(appContext, params) {
  override suspend fun doWork(): Result = when (syncEngine.syncNow()) {
    is SyncResult.Success, SyncResult.NotAuthenticated, SyncResult.AlreadyRunning -> Result.success()
    SyncResult.Offline -> Result.retry()
    // WorkManager never re-schedules periodic work that returns failure(), so exhausting the
    // retries (or merely being signed out) silently disabled background sync for good. Give up
    // politely and let the next period try again.
    is SyncResult.Failure -> if (runAttemptCount < MAX_ATTEMPTS) Result.retry() else Result.success()
  }

  private companion object {
    const val MAX_ATTEMPTS = 5
  }
}
