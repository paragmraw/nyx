package com.nyx.core.sync.calendar

import kotlin.math.roundToInt

/**
 * Ordered stages of a calendar sync run. The label is user facing: it is rendered verbatim in the
 * in-app progress card and in the ongoing notification, so it reads as a sentence fragment.
 */
enum class CalendarSyncStage(val label: String) {
  QUEUED("Waiting to start"),
  DISCOVERING_CALENDARS("Discovering calendars"),
  IMPORTING_DEVICE_CALENDARS("Importing device calendars"),
  SYNCING_ICS_FEEDS("Syncing subscribed feeds"),
  MERGING_DUPLICATES("Merging duplicates"),
  PUSHING_TO_CLOUD("Pushing to cloud"),
  COMPLETED("Sync complete"),
  FAILED("Sync interrupted")
}

/**
 * Immutable snapshot of a calendar sync run.
 *
 * [fraction] is monotonic for the whole run (it never moves backwards when more work is discovered
 * mid-flight), which lets the UI drive a determinate progress bar instead of a spinner.
 */
data class CalendarSyncProgress(
  val stage: CalendarSyncStage,
  val fraction: Float = 0f,
  val completedItems: Int = 0,
  val totalItems: Int = 0,
  val currentItem: String? = null,
  val eventsProcessed: Int = 0,
  val errorCount: Int = 0,
  val isRunning: Boolean = true,
  val startedAtMillis: Long = 0L,
  val updatedAtMillis: Long = 0L,
  val message: String? = null,
  val errors: List<String> = emptyList(),
  val timedOutItems: Int = 0
) {
  val percent: Int get() = (fraction.coerceIn(0f, 1f) * 100f).roundToInt()

  /** True when the run finished overall but hit one or more per-calendar/feed/cloud warnings. */
  val hasWarnings: Boolean
    get() = !isRunning && stage == CalendarSyncStage.COMPLETED && errorCount > 0

  /** One-line headline, e.g. "Importing device calendars". */
  val headline: String get() = stage.label

  /** Secondary line, e.g. "Work (Google) · 2/5 · 340 events · 1 issue". */
  val detail: String
    get() {
      // A finished run already carries its own summary sentence; counters would just repeat it.
      message?.takeIf { it.isNotBlank() }?.let { return it }
      return buildList {
        currentItem?.takeIf { it.isNotBlank() }?.let(::add)
        if (totalItems > 0) add("$completedItems/$totalItems")
        if (eventsProcessed > 0) add("$eventsProcessed events")
        if (errorCount > 0) add(if (errorCount == 1) "1 issue" else "$errorCount issues")
      }.joinToString(" \u00b7 ")
    }
}

/**
 * Folds the work done by one sync run into [CalendarSyncProgress] snapshots. Each stage owns a
 * slice of the overall progress bar so percent complete stays honest even though the total amount
 * of work (calendars, events, feeds) is only discovered while the run is in flight.
 */
internal class CalendarSyncProgressEmitter(
  private val startedAtMillis: Long,
  private val nowMillis: () -> Long,
  private val sink: (CalendarSyncProgress) -> Unit
) {
  private var highWaterMark = 0f
  private var stage = CalendarSyncStage.QUEUED
  private var completedItems = 0
  private var totalItems = 0
  private var currentItem: String? = null
  private var eventsProcessed = 0
  private var errorCount = 0
  private var timedOutItems = 0
  private val recordedErrors = mutableListOf<String>()

  /** Moves to [next] and resets the per-stage item counter. */
  fun enterStage(next: CalendarSyncStage, itemCount: Int = 0, itemLabel: String? = null) {
    stage = next
    completedItems = 0
    totalItems = itemCount
    currentItem = itemLabel
    publish()
  }

  /** Announces which calendar/feed is in flight. */
  fun itemStarted(label: String) {
    currentItem = label
    publish()
  }

  /** Marks the in-flight item finished and folds its event/error counts into the snapshot. */
  fun itemFinished(
    eventsDelta: Int = 0,
    failed: Boolean = false,
    errorMessage: String? = null,
    timedOut: Boolean = false
  ) {
    completedItems += 1
    eventsProcessed += eventsDelta
    if (failed) errorCount += 1
    if (timedOut) timedOutItems += 1
    recordErrorMessage(errorMessage)
    currentItem = null
    publish()
  }

  fun noteError(errorDelta: Int = 1, errorMessage: String? = null) {
    errorCount += errorDelta
    recordErrorMessage(errorMessage)
    publish()
  }

  fun finish(summary: CalendarSyncSummary) {
    eventsProcessed = maxOf(eventsProcessed, summary.eventsImported)
    errorCount = maxOf(errorCount, summary.errors.size)
    stage = CalendarSyncStage.COMPLETED
    currentItem = null
    publish(
      isRunning = false,
      fractionOverride = 1f,
      message = buildString {
        append("Synced ${summary.eventsImported} event")
        if (summary.eventsImported != 1) append('s')
        if (summary.accountsDiscovered > 0) append(" across ${summary.accountsDiscovered} calendar(s)")
        if (summary.icsFeedsSynced > 0) append(" and ${summary.icsFeedsSynced} feed(s)")
        if (summary.duplicatesCancelled > 0) append(" · ${summary.duplicatesCancelled} duplicates merged")
        if (summary.errors.isNotEmpty()) {
          append(" · ${summary.errors.size} issue")
          if (summary.errors.size != 1) append('s')
        }
      },
      errorsOverride = summary.errors.take(MAX_REPORTED_ERRORS)
    )
  }

  fun fail(message: String, errors: List<String> = listOf(message)) {
    stage = CalendarSyncStage.FAILED
    currentItem = null
    errorCount = maxOf(errorCount, errors.size)
    val sanitizedErrors = errors.take(MAX_REPORTED_ERRORS)
    publish(
      isRunning = false,
      fractionOverride = highWaterMark,
      message = message,
      errorsOverride = sanitizedErrors
    )
  }

  private fun recordErrorMessage(errorMessage: String?) {
    val clean = errorMessage?.trim()?.takeIf { it.isNotEmpty() } ?: return
    if (clean !in recordedErrors && recordedErrors.size < MAX_REPORTED_ERRORS) {
      recordedErrors += clean
    }
  }

  private fun publish(
    isRunning: Boolean = true,
    fractionOverride: Float? = null,
    message: String? = null,
    errorsOverride: List<String>? = null
  ) {
    val computed = fractionOverride ?: bandFraction()
    highWaterMark = maxOf(highWaterMark, computed).coerceIn(0f, 1f)
    sink(
      CalendarSyncProgress(
        stage = stage,
        fraction = highWaterMark,
        completedItems = completedItems,
        totalItems = totalItems,
        currentItem = currentItem,
        eventsProcessed = eventsProcessed,
        errorCount = errorCount,
        isRunning = isRunning,
        startedAtMillis = startedAtMillis,
        updatedAtMillis = nowMillis(),
        message = message,
        errors = errorsOverride ?: recordedErrors.toList(),
        timedOutItems = timedOutItems
      )
    )
  }

  private fun bandFraction(): Float = when (stage) {
    CalendarSyncStage.QUEUED -> 0f
    CalendarSyncStage.DISCOVERING_CALENDARS -> DISCOVERY_END
    CalendarSyncStage.IMPORTING_DEVICE_CALENDARS ->
      DISCOVERY_END + (DEVICE_IMPORT_END - DISCOVERY_END) * stageRatio()
    CalendarSyncStage.SYNCING_ICS_FEEDS ->
      DEVICE_IMPORT_END + (ICS_END - DEVICE_IMPORT_END) * stageRatio()
    CalendarSyncStage.MERGING_DUPLICATES -> MERGE_END
    CalendarSyncStage.PUSHING_TO_CLOUD -> PUSH_END
    CalendarSyncStage.COMPLETED -> 1f
    CalendarSyncStage.FAILED -> highWaterMark
  }

  private fun stageRatio(): Float =
    if (totalItems <= 0) 1f else (completedItems.toFloat() / totalItems).coerceIn(0f, 1f)

  internal companion object {
    const val MAX_REPORTED_ERRORS = 10
    private const val DISCOVERY_END = 0.05f
    private const val DEVICE_IMPORT_END = 0.72f
    private const val ICS_END = 0.88f
    private const val MERGE_END = 0.94f
    private const val PUSH_END = 0.99f
  }
}
