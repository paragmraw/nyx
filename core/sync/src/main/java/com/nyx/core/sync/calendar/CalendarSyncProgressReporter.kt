package com.nyx.core.sync.calendar

import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Process-wide holder for the calendar sync that is currently running (or the one that just
 * finished). The sync itself runs inside [CalendarSyncWorker], so the UI cannot own the state —
 * it observes this instead and gets stage and percent complete while the job keeps running in the
 * background, including while the calendar screen is closed.
 */
@Singleton
class CalendarSyncProgressReporter @Inject constructor() {

  private val _progress = MutableStateFlow<CalendarSyncProgress?>(null)
  val progress: StateFlow<CalendarSyncProgress?> = _progress.asStateFlow()

  fun publish(snapshot: CalendarSyncProgress) {
    _progress.value = snapshot
  }

  /**
   * Puts an immediate "waiting to start" snapshot in place so the UI reacts the moment the user
   * asks for a sync, instead of staying idle until WorkManager schedules the worker.
   */
  fun markQueued(nowMillis: Long = System.currentTimeMillis()) {
    if (_progress.value?.isRunning == true) return
    _progress.value = CalendarSyncProgress(
      stage = CalendarSyncStage.QUEUED,
      fraction = 0f,
      isRunning = true,
      startedAtMillis = nowMillis,
      updatedAtMillis = nowMillis
    )
  }

  /** Drops a finished snapshot so the UI stops showing the summary. Never clears a live run. */
  fun clear() {
    if (_progress.value?.isRunning == true) return
    _progress.value = null
  }
}
