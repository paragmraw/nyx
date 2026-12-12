package com.example.core.domain

import com.example.core.domain.engine.FilterEvaluator
import com.example.core.domain.model.FilterDateScope
import com.example.core.domain.model.FilterRuleSet
import com.example.core.domain.model.MatrixQuadrantIndex
import com.example.core.domain.model.TaskItem
import com.example.core.domain.model.TaskPriority
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar
import java.util.TimeZone

/**
 * Regression cover for the audit finding where a single task rendered in two Eisenhower quadrants
 * at once. The four quadrants are independent, user-editable filter rule sets, so overlap is
 * expected at the rule level — [FilterEvaluator.assignQuadrants] must still hand out each task
 * exactly once.
 */
class MatrixQuadrantExclusivityTest {

  private val utc = TimeZone.getTimeZone("UTC")
  private val evaluator = FilterEvaluator()
  private val dayMillis = 86_400_000L

  /** 2026-03-09 10:00 UTC, a Monday. */
  private val anchor: Long = Calendar.getInstance(utc).apply {
    set(2026, Calendar.MARCH, 9, 10, 0, 0)
    set(Calendar.MILLISECOND, 0)
  }.timeInMillis

  private val endOfToday = FilterEvaluator.endOfDay(anchor, utc)

  /** The shipped defaults: quad_2 is a strict superset of quad_1 by construction. */
  private val defaultQuadrants = listOf(
    MatrixQuadrantIndex.URGENT_IMPORTANT to FilterRuleSet(
      priorities = setOf(TaskPriority.HIGH),
      dateScope = FilterDateScope.TODAY
    ),
    MatrixQuadrantIndex.NOT_URGENT_IMPORTANT to FilterRuleSet(
      priorities = setOf(TaskPriority.HIGH, TaskPriority.MEDIUM),
      dateScope = FilterDateScope.NEXT_7_DAYS
    ),
    MatrixQuadrantIndex.URGENT_UNIMPORTANT to FilterRuleSet(
      priorities = setOf(TaskPriority.LOW),
      dateScope = FilterDateScope.TODAY
    ),
    MatrixQuadrantIndex.NOT_URGENT_UNIMPORTANT to FilterRuleSet(
      priorities = setOf(TaskPriority.NONE),
      dateScope = FilterDateScope.NO_DATE
    )
  )

  private fun task(id: String, priority: TaskPriority, dueMillis: Long?) =
    TaskItem(id = id, title = id, priority = priority, dueMillis = dueMillis)

  @Test
  fun `high priority task due today is claimed by urgent and important only`() {
    val payBills = task("pay-bills", TaskPriority.HIGH, endOfToday)

    val grouped = evaluator.assignQuadrants(
      tasks = listOf(payBills),
      quadrants = defaultQuadrants,
      nowMillis = anchor,
      timeZone = utc
    )

    val owners = grouped.filterValues { bucket -> bucket.any { it.id == "pay-bills" } }.keys
    assertEquals("task must live in exactly one quadrant, found $owners", 1, owners.size)
    assertEquals(setOf(MatrixQuadrantIndex.URGENT_IMPORTANT), owners)
  }

  @Test
  fun `no task is ever assigned to more than one quadrant`() {
    val tasks = listOf(
      task("high-today", TaskPriority.HIGH, endOfToday),
      task("high-in-3-days", TaskPriority.HIGH, endOfToday + 3 * dayMillis),
      task("medium-tomorrow", TaskPriority.MEDIUM, endOfToday + dayMillis),
      task("low-today", TaskPriority.LOW, endOfToday),
      task("none-no-date", TaskPriority.NONE, null)
    )
    // Matches no default quadrant rule (MEDIUM, three weeks out) — must simply be left out.
    val unclassified = task("medium-in-20-days", TaskPriority.MEDIUM, endOfToday + 20 * dayMillis)

    val grouped = evaluator.assignQuadrants(tasks + unclassified, defaultQuadrants, anchor, utc)

    val assignedIds = grouped.values.flatten().map { it.id }
    assertEquals("each task appears at most once", assignedIds.size, assignedIds.toSet().size)
    assertTrue("every classifiable task lands somewhere", assignedIds.containsAll(tasks.map { it.id }))
    assertFalse(
      "a task matching no quadrant must not be force-assigned",
      assignedIds.contains(unclassified.id)
    )
  }

  @Test
  fun `identical rules in two quadrants claim the task once, lowest position wins`() {
    val identical = FilterRuleSet(
      priorities = setOf(TaskPriority.HIGH),
      dateScope = FilterDateScope.TODAY
    )
    val overlapping = listOf(
      MatrixQuadrantIndex.URGENT_UNIMPORTANT to identical,
      MatrixQuadrantIndex.URGENT_IMPORTANT to identical
    )
    val payBills = task("pay-bills", TaskPriority.HIGH, endOfToday)

    val grouped = evaluator.assignQuadrants(
      tasks = listOf(payBills),
      quadrants = overlapping,
      nowMillis = anchor,
      timeZone = utc
    )

    val owners = grouped.filterValues { bucket -> bucket.any { it.id == "pay-bills" } }.keys
    assertEquals(1, owners.size)
    assertEquals(
      "position 1 outranks position 3 even when the list is unordered",
      setOf(MatrixQuadrantIndex.URGENT_IMPORTANT),
      owners
    )
  }

  @Test
  fun `empty input produces empty buckets, not errors`() {
    val grouped = evaluator.assignQuadrants(emptyList(), defaultQuadrants, anchor, utc)
    assertEquals(4, grouped.size)
    assertTrue(grouped.values.all { it.isEmpty() })
  }
}
