package com.nyx.core.sync.calendar

import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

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
  fun markQueued(nowMillis: Long = System.currentTimeMillis(), force: Boolean = false) {
    _progress.update { current ->
      if (!force && current?.isRunning == true) {
        current
      } else {
        CalendarSyncProgress(
          stage = CalendarSyncStage.QUEUED,
          fraction = 0f,
          isRunning = true,
          startedAtMillis = nowMillis,
          updatedAtMillis = nowMillis
        )
      }
    }
  }

  /** Transitions the current (or a new) snapshot to a terminal FAILED state. */
  fun markFailed(
    message: String,
    errors: List<String> = listOf(message),
    nowMillis: Long = System.currentTimeMillis()
  ) {
    _progress.update { current ->
      val previous = current ?: CalendarSyncProgress(
        stage = CalendarSyncStage.FAILED,
        startedAtMillis = nowMillis,
        updatedAtMillis = nowMillis
      )
      previous.copy(
        stage = CalendarSyncStage.FAILED,
        isRunning = false,
        currentItem = null,
        message = message,
        errorCount = maxOf(previous.errorCount, errors.size),
        errors = errors.take(MAX_REPORTED_ERRORS),
        updatedAtMillis = nowMillis
      )
    }
  }

  /** If a run is currently in flight, marks it stopped as cancelled. */
  fun markCancelled(
    message: String = "Sync cancelled",
    nowMillis: Long = System.currentTimeMillis()
  ) {
    _progress.update { current ->
      if (current == null || !current.isRunning) {
        current
      } else {
        current.copy(
          stage = CalendarSyncStage.FAILED,
          isRunning = false,
          currentItem = null,
          message = message,
          updatedAtMillis = nowMillis
        )
      }
    }
  }

  /** True when a run claims to be active but has not emitted progress within [staleThresholdMillis]. */
  fun isStale(
    nowMillis: Long = System.currentTimeMillis(),
    staleThresholdMillis: Long = DEFAULT_STALE_THRESHOLD_MILLIS
  ): Boolean {
    val current = _progress.value ?: return false
    return current.isRunning && (nowMillis - current.updatedAtMillis) >= staleThresholdMillis
  }

  /**
   * Recovers from an orphaned `isRunning = true` snapshot when WorkManager confirms no calendar
   * sync work is enqueued or running (after allowing [graceMillis] for handoff right after queuing).
   */
  fun reconcileWithNoActiveWork(
    nowMillis: Long = System.currentTimeMillis(),
    graceMillis: Long = NO_WORK_GRACE_MILLIS
  ) {
    val current = _progress.value ?: return
    if (current.isRunning && (nowMillis - current.updatedAtMillis) >= graceMillis) {
      markFailed(
        message = "Sync was interrupted before completing. Tap Retry to try again.",
        nowMillis = nowMillis
      )
    }
  }

  /** Drops a finished snapshot so the UI stops showing the summary. Never clears a live run. */
  fun clear() {
    _progress.update { current ->
      if (current?.isRunning == true) current else null
    }
  }

  companion object {
    const val DEFAULT_STALE_THRESHOLD_MILLIS = 120_000L
    const val NO_WORK_GRACE_MILLIS = 5_000L
    private const val MAX_REPORTED_ERRORS = CalendarSyncProgressEmitter.MAX_REPORTED_ERRORS
  }
}
