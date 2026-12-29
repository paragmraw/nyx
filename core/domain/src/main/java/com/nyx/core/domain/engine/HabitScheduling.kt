package com.nyx.core.domain.engine

import com.nyx.core.domain.model.Habit
import com.nyx.core.domain.model.HabitFrequencyType
import java.util.Calendar

/**
 * Frequency and streak rules for habits.
 *
 * `frequencyType`, `daysOfWeekMask` and `targetTimesPerPeriod` were stored and editable in the
 * editor, but nothing read them: every habit behaved as a daily habit. Streaks were also only
 * recomputed when a check-in was written, so after a missed day the app kept showing the old
 * streak until the user checked in again.
 *
 * Everything here is pure and works on epoch days, so it can be evaluated whenever data is read.
 */
object HabitScheduling {

  private const val DAYS_PER_WEEK = 7

  /** Bit position (0 = Monday) for an epoch day, matching [Habit.daysOfWeekMask]. */
  fun mondayBasedDayOfWeek(epochDay: Long): Int = Math.floorMod(epochDay + 3L, DAYS_PER_WEEK.toLong()).toInt()

  /** Monday-based week number; 1970-01-05 (epoch day 4) starts week 1. */
  fun weekIndex(epochDay: Long): Long = Math.floorDiv(epochDay + 3L, DAYS_PER_WEEK.toLong())

  /** Calendar month number (year * 12 + month) in the device's local time zone. */
  fun monthIndex(epochDay: Long): Long {
    val calendar = Calendar.getInstance()
    calendar.timeInMillis = DayMath.startOfEpochDay(epochDay)
    return calendar.get(Calendar.YEAR).toLong() * 12L + calendar.get(Calendar.MONTH).toLong()
  }

  /** Period bucket used by weekly/monthly targets. */
  fun periodIndex(epochDay: Long, type: HabitFrequencyType): Long = when (type) {
    HabitFrequencyType.TIMES_PER_WEEK -> weekIndex(epochDay)
    HabitFrequencyType.TIMES_PER_MONTH -> monthIndex(epochDay)
    else -> epochDay
  }

  /** True when a check-in is expected on [epochDay] according to the day-of-week mask. */
  fun isScheduledOn(habit: Habit, epochDay: Long): Boolean = when (habit.frequencyType) {
    HabitFrequencyType.SPECIFIC_DAYS -> {
      val mask = habit.daysOfWeekMask
      // A zero mask is treated as "every day" rather than "never".
      mask == 0 || (mask and (1 shl mondayBasedDayOfWeek(epochDay))) != 0
    }
    else -> true
  }

  /**
   * Whether the habit still needs attention on [epochDay]: scheduled days must match the mask,
   * and weekly/monthly habits stop being due once their target for the period is met.
   */
  fun isDueOn(habit: Habit, completedDays: Set<Long>, epochDay: Long): Boolean = when (habit.frequencyType) {
    HabitFrequencyType.DAILY -> true
    HabitFrequencyType.SPECIFIC_DAYS -> isScheduledOn(habit, epochDay)
    HabitFrequencyType.TIMES_PER_WEEK ->
      completedInPeriod(completedDays, epochDay, HabitFrequencyType.TIMES_PER_WEEK) <
        habit.targetTimesPerPeriod.coerceAtLeast(1)
    HabitFrequencyType.TIMES_PER_MONTH ->
      completedInPeriod(completedDays, epochDay, HabitFrequencyType.TIMES_PER_MONTH) <
        habit.targetTimesPerPeriod.coerceAtLeast(1)
  }

  /** Completed check-ins in the week/month containing [epochDay]. */
  fun completedInPeriod(completedDays: Set<Long>, epochDay: Long, type: HabitFrequencyType): Int {
    val current = periodIndex(epochDay, type)
    return completedDays.count { periodIndex(it, type) == current }
  }

  /**
   * Streak that is still alive today.
   *
   * The current day (or current week/month) is treated as "in progress": not having checked in
   * yet does not break the streak, but a missed *past* period does.
   */
  fun currentStreak(habit: Habit, completedDays: Set<Long>, todayEpochDay: Long): Int =
    when (habit.frequencyType) {
      HabitFrequencyType.TIMES_PER_WEEK ->
        periodStreak(habit, completedDays, todayEpochDay, HabitFrequencyType.TIMES_PER_WEEK)
      HabitFrequencyType.TIMES_PER_MONTH ->
        periodStreak(habit, completedDays, todayEpochDay, HabitFrequencyType.TIMES_PER_MONTH)
      HabitFrequencyType.DAILY, HabitFrequencyType.SPECIFIC_DAYS ->
        dayStreak(habit, completedDays, todayEpochDay)
    }

  fun bestStreak(habit: Habit, completedDays: Set<Long>): Int = when (habit.frequencyType) {
    HabitFrequencyType.TIMES_PER_WEEK ->
      bestPeriodStreak(habit, completedDays, HabitFrequencyType.TIMES_PER_WEEK)
    HabitFrequencyType.TIMES_PER_MONTH ->
      bestPeriodStreak(habit, completedDays, HabitFrequencyType.TIMES_PER_MONTH)
    HabitFrequencyType.DAILY, HabitFrequencyType.SPECIFIC_DAYS ->
      bestDayStreak(habit, completedDays)
  }

  private fun dayStreak(habit: Habit, completedDays: Set<Long>, todayEpochDay: Long): Int {
    var cursor = todayEpochDay
    if (isScheduledOn(habit, cursor) && cursor !in completedDays) {
      cursor -= 1
    }
    var streak = 0
    while (cursor >= 0) {
      if (!isScheduledOn(habit, cursor)) {
        cursor -= 1
        continue
      }
      if (cursor !in completedDays) break
      streak += 1
      cursor -= 1
    }
    return streak
  }

  private fun bestDayStreak(habit: Habit, completedDays: Set<Long>): Int {
    if (completedDays.isEmpty()) return 0
    var best = 0
    var run = 0
    var previous: Long? = null
    for (day in completedDays.sorted()) {
      val prev = previous
      if (prev != null && day == prev) continue
      run = if (prev != null && day == nextScheduledDay(habit, prev)) run + 1 else 1
      if (run > best) best = run
      previous = day
    }
    return best
  }

  /** Next day after [epochDay] on which a check-in is expected. */
  private fun nextScheduledDay(habit: Habit, epochDay: Long): Long {
    var cursor = epochDay + 1
    var guard = 0
    while (!isScheduledOn(habit, cursor) && guard < DAYS_PER_WEEK) {
      cursor += 1
      guard += 1
    }
    return cursor
  }

  private fun periodStreak(
    habit: Habit,
    completedDays: Set<Long>,
    todayEpochDay: Long,
    type: HabitFrequencyType
  ): Int {
    val target = habit.targetTimesPerPeriod.coerceAtLeast(1)
    val counts = completedDays.groupingBy { periodIndex(it, type) }.eachCount()
    var cursor = periodIndex(todayEpochDay, type)
    // An unfinished current period is not a miss yet.
    if ((counts[cursor] ?: 0) < target) cursor -= 1
    var streak = 0
    while ((counts[cursor] ?: 0) >= target) {
      streak += 1
      cursor -= 1
    }
    return streak
  }

  private fun bestPeriodStreak(habit: Habit, completedDays: Set<Long>, type: HabitFrequencyType): Int {
    val target = habit.targetTimesPerPeriod.coerceAtLeast(1)
    val counts = completedDays.groupingBy { periodIndex(it, type) }.eachCount()
    var best = 0
    var run = 0
    var previous: Long? = null
    for (index in counts.keys.sorted()) {
      if ((counts[index] ?: 0) < target) continue
      run = if (previous != null && index == previous + 1) run + 1 else 1
      if (run > best) best = run
      previous = index
    }
    return best
  }
}
