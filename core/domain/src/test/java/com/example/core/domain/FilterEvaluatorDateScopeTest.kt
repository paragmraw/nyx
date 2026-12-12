package com.example.core.domain

import com.example.core.domain.engine.FilterEvaluator
import com.example.core.domain.model.FilterDateScope
import com.example.core.domain.model.FilterRuleSet
import com.example.core.domain.model.TaskItem
import com.example.core.domain.model.TaskPriority
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar
import java.util.TimeZone

/**
 * Pins the boundaries of every [FilterDateScope]. These scopes are the building blocks of both the
 * smart lists and the Eisenhower quadrants, so an unbounded scope silently makes two different
 * rule sets match the same task.
 */
class FilterEvaluatorDateScopeTest {

  private val utc = TimeZone.getTimeZone("UTC")
  private val evaluator = FilterEvaluator()
  private val dayMillis = 86_400_000L

  /** 2026-03-09 10:00 UTC, a Monday. */
  private val anchor: Long = Calendar.getInstance(utc).apply {
    set(2026, Calendar.MARCH, 9, 10, 0, 0)
    set(Calendar.MILLISECOND, 0)
  }.timeInMillis

  private val startOfToday = FilterEvaluator.startOfDay(anchor, utc)
  private val endOfToday = FilterEvaluator.endOfDay(anchor, utc)

  private fun task(dueMillis: Long?) = TaskItem(id = "t", title = "Task", dueMillis = dueMillis)

  private fun matches(scope: FilterDateScope, dueMillis: Long?): Boolean =
    evaluator.matches(
      task = task(dueMillis),
      ruleSet = FilterRuleSet(dateScope = scope),
      nowMillis = anchor,
      timeZone = utc
    )

  private val overdue = startOfToday - 2 * dayMillis
  private val laterToday = endOfToday
  private val tomorrow = endOfToday + dayMillis
  private val inThreeDays = endOfToday + 3 * dayMillis
  private val inTenDays = endOfToday + 10 * dayMillis

  @Test
  fun `overdue task is excluded from forward looking scopes`() {
    assertTrue("overdue belongs to OVERDUE", matches(FilterDateScope.OVERDUE, overdue))
    assertTrue("TODAY intentionally keeps overdue visible", matches(FilterDateScope.TODAY, overdue))
    assertFalse("NEXT_7_DAYS must not reach backwards", matches(FilterDateScope.NEXT_7_DAYS, overdue))
    assertFalse(matches(FilterDateScope.THIS_WEEK, overdue))
    assertFalse(matches(FilterDateScope.THIS_MONTH, overdue))
  }

  @Test
  fun `today boundaries are inclusive`() {
    assertTrue(matches(FilterDateScope.TODAY, startOfToday))
    assertTrue(matches(FilterDateScope.TODAY, laterToday))
    assertFalse(matches(FilterDateScope.TODAY, tomorrow))
  }

  @Test
  fun `tomorrow is exactly one day`() {
    assertTrue(matches(FilterDateScope.TOMORROW, tomorrow))
    assertFalse("today is not tomorrow", matches(FilterDateScope.TOMORROW, laterToday))
    assertFalse(matches(FilterDateScope.TOMORROW, endOfToday + 2 * dayMillis))
  }

  @Test
  fun `next 7 days is bounded on both ends`() {
    assertTrue(matches(FilterDateScope.NEXT_7_DAYS, laterToday))
    assertTrue(matches(FilterDateScope.NEXT_7_DAYS, tomorrow))
    assertTrue(matches(FilterDateScope.NEXT_7_DAYS, inThreeDays))
    assertTrue(matches(FilterDateScope.NEXT_7_DAYS, endOfToday + 7 * dayMillis))
    assertFalse(matches(FilterDateScope.NEXT_7_DAYS, inTenDays))
  }

  @Test
  fun `only no date scope matches a task without a due date`() {
    assertTrue(matches(FilterDateScope.NO_DATE, null))
    listOf(
      FilterDateScope.TODAY,
      FilterDateScope.TOMORROW,
      FilterDateScope.NEXT_7_DAYS,
      FilterDateScope.OVERDUE,
      FilterDateScope.THIS_WEEK,
      FilterDateScope.THIS_MONTH
    ).forEach { scope ->
      assertFalse("$scope should not match a null due date", matches(scope, null))
    }
  }

  @Test
  fun `any date scope ignores the due date entirely`() {
    assertTrue(matches(FilterDateScope.ANY, null))
    assertTrue(matches(FilterDateScope.ANY, overdue))
    assertTrue(matches(FilterDateScope.ANY, inTenDays))
  }

  @Test
  fun `priority filter is preserved alongside the date scope`() {
    val highToday = task(laterToday).copy(priority = TaskPriority.HIGH)
    assertTrue(
      evaluator.matches(
        task = highToday,
        ruleSet = FilterRuleSet(
          priorities = setOf(TaskPriority.HIGH),
          dateScope = FilterDateScope.TODAY
        ),
        nowMillis = anchor,
        timeZone = utc
      )
    )
    assertFalse(
      evaluator.matches(
        task = highToday,
        ruleSet = FilterRuleSet(
          priorities = setOf(TaskPriority.LOW),
          dateScope = FilterDateScope.TODAY
        ),
        nowMillis = anchor,
        timeZone = utc
      )
    )
  }
}
