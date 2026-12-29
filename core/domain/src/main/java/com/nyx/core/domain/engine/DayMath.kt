package com.nyx.core.domain.engine

import java.util.Calendar
import java.util.TimeZone

/**
 * Local-calendar-day helpers.
 *
 * `epochDay` is a *local* day everywhere in Nyx: a habit check-in at 00:30 local time belongs to
 * today, not to yesterday. Dividing epoch millis by 86,400,000 put every evening (or early
 * morning) check-in on the wrong day for most of the world, so all callers go through here.
 *
 * Day arithmetic uses [Calendar] rather than a literal 24 hours: a local day is 23 or 25 hours
 * long across a daylight-saving transition.
 */
object DayMath {
  private const val DAY_MILLIS = 86_400_000L

  /** Local calendar day index for [millis] (days since 1970-01-01 in [zone]). */
  fun epochDay(millis: Long, zone: TimeZone = TimeZone.getDefault()): Long {
    val offset = zone.getOffset(millis)
    return Math.floorDiv(millis + offset, DAY_MILLIS)
  }

  /** The current local calendar day index. */
  fun todayEpochDay(
    zone: TimeZone = TimeZone.getDefault(),
    nowMillis: Long = System.currentTimeMillis()
  ): Long = epochDay(nowMillis, zone)

  /** First millisecond of [epochDay] in [zone]. */
  fun startOfEpochDay(epochDay: Long, zone: TimeZone = TimeZone.getDefault()): Long {
    val plain = epochDay * DAY_MILLIS
    // The offset at local midnight is resolved at the candidate instant, then corrected once so a
    // DST boundary right at midnight still lands on the first real millisecond of the day.
    val firstGuess = plain - zone.getOffset(plain)
    return plain - zone.getOffset(firstGuess)
  }

  /** Last millisecond of [epochDay] in [zone]. */
  fun endOfEpochDay(epochDay: Long, zone: TimeZone = TimeZone.getDefault()): Long =
    startOfEpochDay(epochDay + 1, zone) - 1L

  /** The same local time of day [days] later, preserving wall-clock time across DST changes. */
  fun plusDays(
    millis: Long,
    days: Int,
    zone: TimeZone = TimeZone.getDefault()
  ): Long {
    val calendar = Calendar.getInstance(zone)
    calendar.timeInMillis = millis
    calendar.add(Calendar.DAY_OF_MONTH, days)
    return calendar.timeInMillis
  }
}
