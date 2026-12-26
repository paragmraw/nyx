package com.nyx.core.domain.engine

import com.nyx.core.domain.model.CalendarAvailability
import com.nyx.core.domain.model.CalendarConflict
import com.nyx.core.domain.model.CalendarResponseStatus
import com.nyx.core.domain.model.FreeTimeSlot
import com.nyx.core.domain.model.MergedCalendarEvent
import com.nyx.core.domain.model.TaskItem
import com.nyx.core.domain.model.TaskStatus
import java.util.Calendar
import java.util.TimeZone
import kotlin.math.max
import kotlin.math.min

object FreeSlotCalculator {

  private const val DEFAULT_TASK_DURATION_MS = 30 * 60_000L
  private const val POMODORO_MINUTES = 25L

  fun detectConflicts(
    events: List<MergedCalendarEvent>,
    includeDeclined: Boolean = false
  ): List<CalendarConflict> {
    val active = events
      .filter { merged ->
        val ev = merged.primary
        !ev.isAllDay &&
          ev.endMillis > ev.startMillis &&
          ev.availability != CalendarAvailability.FREE &&
          (includeDeclined || ev.responseStatus != CalendarResponseStatus.DECLINED)
      }
      .sortedWith(compareBy<MergedCalendarEvent> { it.primary.startMillis }.thenBy { it.primary.endMillis })

    val conflicts = mutableListOf<CalendarConflict>()
    for (i in 0 until active.size) {
      val a = active[i]
      for (j in i + 1 until active.size) {
        val b = active[j]
        if (b.primary.startMillis >= a.primary.endMillis) break
        val overlapStart = max(a.primary.startMillis, b.primary.startMillis)
        val overlapEnd = min(a.primary.endMillis, b.primary.endMillis)
        if (overlapEnd > overlapStart) {
          conflicts.add(
            CalendarConflict(
              eventA = a,
              eventB = b,
              overlapStartMillis = overlapStart,
              overlapEndMillis = overlapEnd
            )
          )
        }
      }
    }
    return conflicts
  }

  fun findFreeSlots(
    dayStartMillis: Long,
    events: List<MergedCalendarEvent>,
    tasks: List<TaskItem>,
    workStartHour: Int = 8,
    workEndHour: Int = 20,
    minDurationMinutes: Int = 30,
    includeDeclined: Boolean = false,
    timeZone: TimeZone = TimeZone.getDefault()
  ): List<FreeTimeSlot> {
    val dayStart = FilterEvaluator.startOfDay(dayStartMillis, timeZone)
    val windowStart = Calendar.getInstance(timeZone).apply {
      timeInMillis = dayStart
      set(Calendar.HOUR_OF_DAY, workStartHour.coerceIn(0, 23))
      set(Calendar.MINUTE, 0)
      set(Calendar.SECOND, 0)
      set(Calendar.MILLISECOND, 0)
    }.timeInMillis
    val windowEnd = Calendar.getInstance(timeZone).apply {
      timeInMillis = dayStart
      set(Calendar.HOUR_OF_DAY, workEndHour.coerceIn(0, 24))
      set(Calendar.MINUTE, 0)
      set(Calendar.SECOND, 0)
      set(Calendar.MILLISECOND, 0)
    }.timeInMillis

    if (windowEnd <= windowStart) return emptyList()

    val busyIntervals = mutableListOf<Pair<Long, Long>>()

    for (merged in events) {
      val ev = merged.primary
      if (ev.isAllDay) continue
      if (ev.availability == CalendarAvailability.FREE) continue
      if (!includeDeclined && ev.responseStatus == CalendarResponseStatus.DECLINED) continue
      if (ev.endMillis <= ev.startMillis) continue
      val start = max(ev.startMillis, windowStart)
      val end = min(ev.endMillis, windowEnd)
      if (end > start) {
        busyIntervals.add(start to end)
      }
    }

    for (task in tasks) {
      if (task.isAllDay || task.isNote) continue
      if (task.status != TaskStatus.ACTIVE) continue
      val interval = resolveTaskInterval(task) ?: continue
      val start = max(interval.first, windowStart)
      val end = min(interval.second, windowEnd)
      if (end > start) {
        busyIntervals.add(start to end)
      }
    }

    val minDurationMs = minDurationMinutes.coerceAtLeast(1) * 60_000L
    if (busyIntervals.isEmpty()) {
      return if (windowEnd - windowStart >= minDurationMs) {
        listOf(FreeTimeSlot(windowStart, windowEnd))
      } else {
        emptyList()
      }
    }

    busyIntervals.sortWith(compareBy<Pair<Long, Long>> { it.first }.thenBy { it.second })

    val mergedBusy = mutableListOf<Pair<Long, Long>>()
    var currentStart = busyIntervals[0].first
    var currentEnd = busyIntervals[0].second
    for (i in 1 until busyIntervals.size) {
      val next = busyIntervals[i]
      if (next.first <= currentEnd) {
        currentEnd = max(currentEnd, next.second)
      } else {
        mergedBusy.add(currentStart to currentEnd)
        currentStart = next.first
        currentEnd = next.second
      }
    }
    mergedBusy.add(currentStart to currentEnd)

    val freeSlots = mutableListOf<FreeTimeSlot>()
    var cursor = windowStart
    for ((busyStart, busyEnd) in mergedBusy) {
      if (busyStart - cursor >= minDurationMs) {
        freeSlots.add(FreeTimeSlot(cursor, busyStart))
      }
      cursor = max(cursor, busyEnd)
    }
    if (windowEnd - cursor >= minDurationMs) {
      freeSlots.add(FreeTimeSlot(cursor, windowEnd))
    }

    return freeSlots
  }

  private fun resolveTaskInterval(task: TaskItem): Pair<Long, Long>? {
    val start = task.startMillis
    val due = task.dueMillis
    val explicitDurationMs = task.durationMinutes?.takeIf { it > 0 }?.let { it * 60_000L }
    val fallbackDurationMs = explicitDurationMs
      ?: task.estimatedPomodoros.takeIf { it > 0 }?.let { it * POMODORO_MINUTES * 60_000L }
      ?: DEFAULT_TASK_DURATION_MS

    return when {
      start != null && due != null && due > start -> start to due
      start != null -> start to (start + fallbackDurationMs)
      due != null -> (due - fallbackDurationMs) to due
      else -> null
    }
  }
}
