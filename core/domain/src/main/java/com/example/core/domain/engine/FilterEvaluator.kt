package com.example.core.domain.engine

import com.example.core.domain.model.BooleanOperator
import com.example.core.domain.model.FilterDateScope
import com.example.core.domain.model.FilterRuleSet
import com.example.core.domain.model.MatrixQuadrantIndex
import com.example.core.domain.model.TaskItem
import com.example.core.domain.model.TaskStatus
import java.util.Calendar
import java.util.TimeZone
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class FilterEvaluator @Inject constructor() {

  fun evaluate(
    tasks: List<TaskItem>,
    ruleSet: FilterRuleSet,
    nowMillis: Long = System.currentTimeMillis(),
    timeZone: TimeZone = TimeZone.getDefault()
  ): List<TaskItem> = tasks.filter { matches(it, ruleSet, nowMillis, timeZone) }

  /**
   * Assigns each task to at most one Eisenhower quadrant.
   *
   * Quadrant rules are user-editable, so they can be made to overlap. Evaluating each rule
   * independently renders the same task in several quadrants at once. Walking the quadrants in
   * ascending [MatrixQuadrantIndex.position] and claiming each task the first time it matches
   * keeps the four columns mutually exclusive regardless of how the rules are configured.
   * The lowest [MatrixQuadrantIndex.position] wins on a tie (Urgent & Important first).
   */
  fun assignQuadrants(
    tasks: List<TaskItem>,
    quadrants: List<Pair<MatrixQuadrantIndex, FilterRuleSet>>,
    nowMillis: Long = System.currentTimeMillis(),
    timeZone: TimeZone = TimeZone.getDefault()
  ): Map<MatrixQuadrantIndex, List<TaskItem>> {
    val claimed = HashSet<String>(tasks.size)
    val result = LinkedHashMap<MatrixQuadrantIndex, MutableList<TaskItem>>()
    quadrants.sortedBy { it.first.position }.forEach { (index, ruleSet) ->
      val bucket = result.getOrPut(index) { mutableListOf() }
      tasks.forEach { task ->
        if (task.id !in claimed && matches(task, ruleSet, nowMillis, timeZone)) {
          claimed.add(task.id)
          bucket.add(task)
        }
      }
    }
    return result
  }

  fun matches(
    task: TaskItem,
    ruleSet: FilterRuleSet,
    nowMillis: Long = System.currentTimeMillis(),
    timeZone: TimeZone = TimeZone.getDefault()
  ): Boolean {
    if (task.status == TaskStatus.TRASHED) return false
    if (!ruleSet.includeCompleted && (task.status == TaskStatus.COMPLETED || task.status == TaskStatus.WONT_DO)) {
      return false
    }
    if (!ruleSet.includeNotes && task.isNote) return false
    if (ruleSet.onlyPinned && !task.isPinned) return false
    if (ruleSet.assignedToMeOnly && task.assigneeId == null) return false
    if (ruleSet.excludedListIds.isNotEmpty() && task.listId in ruleSet.excludedListIds) return false

    val clauses = mutableListOf<Boolean>()

    if (ruleSet.listIds.isNotEmpty()) {
      clauses.add(task.listId != null && task.listId in ruleSet.listIds)
    }
    if (ruleSet.tagIds.isNotEmpty()) {
      val taskTagIds = task.tags.map { it.id }.toSet()
      clauses.add(ruleSet.tagIds.any { it in taskTagIds })
    }
    if (ruleSet.priorities.isNotEmpty()) {
      clauses.add(task.priority in ruleSet.priorities)
    }
    if (ruleSet.dateScope != FilterDateScope.ANY) {
      clauses.add(matchesDateScope(task.dueMillis, ruleSet, nowMillis, timeZone))
    }
    val keyword = ruleSet.keyword?.trim()
    if (!keyword.isNullOrEmpty()) {
      val match = task.title.contains(keyword, ignoreCase = true) ||
        task.markdownBody.contains(keyword, ignoreCase = true) ||
        task.tags.any { it.name.contains(keyword, ignoreCase = true) }
      clauses.add(match)
    }

    if (clauses.isEmpty()) return true
    return when (ruleSet.operator) {
      BooleanOperator.AND -> clauses.all { it }
      BooleanOperator.OR -> clauses.any { it }
    }
  }

  private fun matchesDateScope(
    dueMillis: Long?,
    ruleSet: FilterRuleSet,
    nowMillis: Long,
    timeZone: TimeZone
  ): Boolean {
    if (ruleSet.dateScope == FilterDateScope.NO_DATE) return dueMillis == null
    if (dueMillis == null) return false

    val startOfToday = startOfDay(nowMillis, timeZone)
    val endOfToday = endOfDay(nowMillis, timeZone)
    val dayMillis = 86_400_000L

    return when (ruleSet.dateScope) {
      FilterDateScope.ANY -> true
      FilterDateScope.NO_DATE -> false
      FilterDateScope.OVERDUE -> dueMillis < startOfToday
      FilterDateScope.TODAY -> dueMillis <= endOfToday
      FilterDateScope.TOMORROW -> dueMillis in (endOfToday + 1)..(endOfToday + dayMillis)
      // Lower-bounded so a task overdue by weeks no longer counts as "next 7 days".
      // Without this, forward-looking scopes become a superset of TODAY and any two
      // rule sets built on them overlap (see Matrix assignQuadrants).
      FilterDateScope.NEXT_7_DAYS -> dueMillis in startOfToday..(endOfToday + 7 * dayMillis)
      FilterDateScope.THIS_WEEK -> dueMillis in startOfToday..(endOfToday + 6 * dayMillis)
      FilterDateScope.THIS_MONTH -> dueMillis in startOfToday..(endOfToday + 30 * dayMillis)
      FilterDateScope.CUSTOM_RANGE -> {
        val start = ruleSet.customStartMillis ?: Long.MIN_VALUE
        val end = ruleSet.customEndMillis ?: Long.MAX_VALUE
        dueMillis in start..end
      }
    }
  }

  companion object {
    fun startOfDay(millis: Long, tz: TimeZone = TimeZone.getDefault()): Long =
      Calendar.getInstance(tz).apply {
        timeInMillis = millis
        set(Calendar.HOUR_OF_DAY, 0)
        set(Calendar.MINUTE, 0)
        set(Calendar.SECOND, 0)
        set(Calendar.MILLISECOND, 0)
      }.timeInMillis

    fun endOfDay(millis: Long, tz: TimeZone = TimeZone.getDefault()): Long =
      Calendar.getInstance(tz).apply {
        timeInMillis = millis
        set(Calendar.HOUR_OF_DAY, 23)
        set(Calendar.MINUTE, 59)
        set(Calendar.SECOND, 59)
        set(Calendar.MILLISECOND, 999)
      }.timeInMillis
  }
}
