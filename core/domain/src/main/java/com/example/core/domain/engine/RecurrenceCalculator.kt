package com.example.core.domain.engine

import com.example.core.domain.model.RecurrenceBasis
import com.example.core.domain.model.RecurrenceFrequency
import com.example.core.domain.model.RecurrenceRule
import java.util.Calendar
import java.util.TimeZone
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class RecurrenceCalculator @Inject constructor() {

  fun nextOccurrenceMillis(
    rule: RecurrenceRule,
    currentDueMillis: Long,
    completedAtMillis: Long = System.currentTimeMillis(),
    timeZone: TimeZone = TimeZone.getDefault()
  ): Long? {
    val maxOcc = rule.maxOccurrences
    if (maxOcc != null && rule.completedOccurrences + 1 >= maxOcc) return null

    val anchorMillis = when (rule.basis) {
      RecurrenceBasis.DUE_DATE -> currentDueMillis
      RecurrenceBasis.COMPLETION_DATE -> completedAtMillis
    }

    val cal = Calendar.getInstance(timeZone).apply { timeInMillis = anchorMillis }
    val interval = rule.interval.coerceAtLeast(1)

    when (rule.frequency) {
      RecurrenceFrequency.DAILY, RecurrenceFrequency.CUSTOM_DAYS -> {
        cal.add(Calendar.DAY_OF_YEAR, interval)
      }
      RecurrenceFrequency.WEEKLY -> {
        if (rule.daysOfWeek.isEmpty()) {
          cal.add(Calendar.WEEK_OF_YEAR, interval)
        } else {
          val sortedDays = rule.daysOfWeek.sorted()
          val currentIso = calendarDowToIso(cal.get(Calendar.DAY_OF_WEEK))
          val nextSameWeek = sortedDays.firstOrNull { it > currentIso }
          if (nextSameWeek != null) {
            cal.add(Calendar.DAY_OF_YEAR, nextSameWeek - currentIso)
          } else {
            // Advance to Monday of +interval weeks, then pick first scheduled day
            val daysBackToMonday = currentIso - 1
            cal.add(Calendar.DAY_OF_YEAR, -daysBackToMonday)
            cal.add(Calendar.WEEK_OF_YEAR, interval)
            cal.add(Calendar.DAY_OF_YEAR, sortedDays.first() - 1)
          }
        }
      }
      RecurrenceFrequency.MONTHLY -> {
        cal.set(Calendar.DAY_OF_MONTH, 1)
        cal.add(Calendar.MONTH, interval)
        val weekOfMonth = rule.weekOfMonth
        if (weekOfMonth != null && rule.daysOfWeek.isNotEmpty()) {
          val targetIso = rule.daysOfWeek.first()
          setNthWeekdayOfMonth(cal, targetIso, weekOfMonth)
        } else {
          val originalDay = rule.dayOfMonth ?: Calendar.getInstance(timeZone).apply {
            timeInMillis = anchorMillis
          }.get(Calendar.DAY_OF_MONTH)
          val maxDay = cal.getActualMaximum(Calendar.DAY_OF_MONTH)
          cal.set(Calendar.DAY_OF_MONTH, originalDay.coerceIn(1, maxDay))
        }
      }
      RecurrenceFrequency.YEARLY -> {
        cal.add(Calendar.YEAR, interval)
      }
    }

    val nextMillis = cal.timeInMillis
    val endMillis = rule.endDateMillis
    if (endMillis != null && nextMillis > endMillis) return null
    return nextMillis
  }

  private fun setNthWeekdayOfMonth(cal: Calendar, targetIsoDow: Int, nth: Int) {
    val targetCalDow = isoToCalendarDow(targetIsoDow)
    if (nth < 0) {
      val maxDay = cal.getActualMaximum(Calendar.DAY_OF_MONTH)
      cal.set(Calendar.DAY_OF_MONTH, maxDay)
      while (cal.get(Calendar.DAY_OF_WEEK) != targetCalDow) {
        cal.add(Calendar.DAY_OF_MONTH, -1)
      }
    } else {
      cal.set(Calendar.DAY_OF_MONTH, 1)
      var count = 0
      val maxDay = cal.getActualMaximum(Calendar.DAY_OF_MONTH)
      for (day in 1..maxDay) {
        cal.set(Calendar.DAY_OF_MONTH, day)
        if (cal.get(Calendar.DAY_OF_WEEK) == targetCalDow) {
          count++
          if (count == nth) return
        }
      }
    }
  }

  private fun calendarDowToIso(dow: Int): Int = when (dow) {
    Calendar.MONDAY -> 1
    Calendar.TUESDAY -> 2
    Calendar.WEDNESDAY -> 3
    Calendar.THURSDAY -> 4
    Calendar.FRIDAY -> 5
    Calendar.SATURDAY -> 6
    else -> 7
  }

  private fun isoToCalendarDow(iso: Int): Int = when (iso) {
    1 -> Calendar.MONDAY
    2 -> Calendar.TUESDAY
    3 -> Calendar.WEDNESDAY
    4 -> Calendar.THURSDAY
    5 -> Calendar.FRIDAY
    6 -> Calendar.SATURDAY
    else -> Calendar.SUNDAY
  }
}
