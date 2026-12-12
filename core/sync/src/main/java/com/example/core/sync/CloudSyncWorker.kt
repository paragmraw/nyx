package com.example.core.sync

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
    is SyncResult.Failure -> if (runAttemptCount < 5) Result.retry() else Result.failure()
  }
}
