package com.nyx.core.domain.engine

import com.nyx.core.domain.model.Habit
import com.nyx.core.domain.model.HabitFrequencyType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 2024-01-01 is a Monday (epoch day 19723), which makes the weekday helpers easy to reason about:
 * Mon 19723, Tue 19724, Wed 19725, Thu 19726, Fri 19727, Sat 19728, Sun 19729.
 */
class HabitSchedulingTest {

  private val monday = 19723L
  private val tuesday = 19724L
  private val wednesday = 19725L
  private val friday = 19727L
  private val sunday = 19729L

  private fun habit(
    frequency: HabitFrequencyType = HabitFrequencyType.DAILY,
    mask: Int = 0b1111111,
    target: Int = 7
  ) = Habit(
    id = "habit-1",
    name = "Stretch",
    frequencyType = frequency,
    daysOfWeekMask = mask,
    targetTimesPerPeriod = target
  )

  @Test
  fun `monday based weekday matches the documented bit layout`() {
    assertEquals(0, HabitScheduling.mondayBasedDayOfWeek(monday))
    assertEquals(1, HabitScheduling.mondayBasedDayOfWeek(tuesday))
    assertEquals(6, HabitScheduling.mondayBasedDayOfWeek(sunday))
  }

  @Test
  fun `daily streak decays to zero when a day is missed`() {
    val daily = habit()
    // Checked in the two days before today, nothing today: the streak is still alive.
    assertEquals(2, HabitScheduling.currentStreak(daily, setOf(sunday - 1, sunday - 2), sunday))
    // Last check-in was three days ago: the streak is dead, which the old write-time counters
    // never noticed.
    assertEquals(0, HabitScheduling.currentStreak(daily, setOf(sunday - 3, sunday - 4), sunday))
    // Checked in today: counts immediately.
    assertEquals(1, HabitScheduling.currentStreak(daily, setOf(sunday), sunday))
  }

  @Test
  fun `specific days streak skips unscheduled days but breaks on a missed scheduled day`() {
    // Monday / Wednesday / Friday.
    val mwf = habit(frequency = HabitFrequencyType.SPECIFIC_DAYS, mask = 0b0010101)
    val fullWeek = setOf(monday, wednesday, friday)
    assertEquals(3, HabitScheduling.currentStreak(mwf, fullWeek, sunday))
    assertEquals(3, HabitScheduling.bestStreak(mwf, fullWeek))

    // Missing Monday breaks the run even though Tue/Thu/Sat/Sun were never scheduled.
    assertEquals(2, HabitScheduling.currentStreak(mwf, setOf(wednesday, friday), sunday))
  }

  @Test
  fun `weekly target counts complete weeks and ignores the week in progress`() {
    val weekly = habit(frequency = HabitFrequencyType.TIMES_PER_WEEK, target = 3)
    // This week (Mon/Wed/Fri) and last week each reached the target of 3.
    val completed = setOf(monday, wednesday, friday, monday - 7, wednesday - 7, friday - 7)
    assertEquals(2, HabitScheduling.currentStreak(weekly, completed, sunday))
    // Monday of the following week: the new week has no check-ins yet, so the streak carries.
    assertEquals(2, HabitScheduling.currentStreak(weekly, completed, sunday + 1))
    assertEquals(2, HabitScheduling.bestStreak(weekly, completed))

    // A week with only two check-ins breaks the run.
    val broken = setOf(monday, wednesday, monday - 7, wednesday - 7, friday - 7)
    assertEquals(1, HabitScheduling.currentStreak(weekly, broken, sunday))
  }

  @Test
  fun `weekly habit stops being due once the period target is met`() {
    val weekly = habit(frequency = HabitFrequencyType.TIMES_PER_WEEK, target = 2)
    val oneDone = setOf(monday)
    assertTrue(HabitScheduling.isDueOn(weekly, oneDone, wednesday))
    val targetMet = setOf(monday, tuesday)
    assertFalse(HabitScheduling.isDueOn(weekly, targetMet, wednesday))
    // Next Monday starts a fresh week, so the habit is due again.
    assertTrue(HabitScheduling.isDueOn(weekly, targetMet, monday + 7))
  }

  @Test
  fun `specific day habit is due only on its scheduled weekdays`() {
    val mwf = habit(frequency = HabitFrequencyType.SPECIFIC_DAYS, mask = 0b0010101)
    assertTrue(HabitScheduling.isDueOn(mwf, emptySet(), monday))
    assertFalse(HabitScheduling.isDueOn(mwf, emptySet(), tuesday))
    assertTrue(HabitScheduling.isDueOn(mwf, emptySet(), wednesday))
    assertFalse(HabitScheduling.isDueOn(mwf, emptySet(), sunday))
  }

  @Test
  fun `a zero day mask is treated as every day rather than never`() {
    val zeroMask = habit(frequency = HabitFrequencyType.SPECIFIC_DAYS, mask = 0)
    assertTrue(HabitScheduling.isScheduledOn(zeroMask, monday))
    assertTrue(HabitScheduling.isScheduledOn(zeroMask, sunday))
  }
}
