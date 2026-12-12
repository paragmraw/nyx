package com.example.core.domain.model

import kotlinx.serialization.Serializable

@Serializable
enum class BooleanOperator(val displayName: String) {
  AND("Match all"),
  OR("Match any")
}

@Serializable
enum class FilterDateScope(val displayName: String) {
  ANY("Any date"),
  TODAY("Today"),
  TOMORROW("Tomorrow"),
  NEXT_7_DAYS("Next 7 days"),
  OVERDUE("Overdue"),
  NO_DATE("No date"),
  THIS_WEEK("This week"),
  THIS_MONTH("This month"),
  CUSTOM_RANGE("Custom range")
}

@Serializable
data class FilterRuleSet(
  val operator: BooleanOperator = BooleanOperator.AND,
  val listIds: Set<String> = emptySet(),
  val excludedListIds: Set<String> = emptySet(),
  val tagIds: Set<String> = emptySet(),
  val priorities: Set<TaskPriority> = emptySet(),
  val dateScope: FilterDateScope = FilterDateScope.ANY,
  val customStartMillis: Long? = null,
  val customEndMillis: Long? = null,
  val keyword: String? = null,
  val includeCompleted: Boolean = false,
  val includeNotes: Boolean = false,
  val onlyPinned: Boolean = false,
  val assignedToMeOnly: Boolean = false
)

@Serializable
data class CustomFilter(
  val id: String,
  val name: String,
  val iconName: String = "filter_list",
  val colorHex: String = "#8B5CF6",
  val ruleSet: FilterRuleSet = FilterRuleSet(),
  val sortOrder: Int = 0,
  val sync: SyncMetadata = SyncMetadata()
)

@Serializable
enum class MatrixQuadrantIndex(val position: Int) {
  URGENT_IMPORTANT(1),
  NOT_URGENT_IMPORTANT(2),
  URGENT_UNIMPORTANT(3),
  NOT_URGENT_UNIMPORTANT(4)
}

@Serializable
data class MatrixQuadrantConfig(
  val id: String,
  val matrixViewId: String,
  val quadrant: MatrixQuadrantIndex,
  val title: String,
  val subtitle: String = "",
  val accentColorHex: String,
  val ruleSet: FilterRuleSet = FilterRuleSet(),
  /** Attributes auto-applied when a task is dragged into or created inside this quadrant */
  val autoAssignPriority: TaskPriority? = null,
  val autoAssignDueOffsetDays: Int? = null,
  val autoAssignListId: String? = null,
  val autoAssignTagIds: Set<String> = emptySet()
)

@Serializable
data class EisenhowerMatrixView(
  val id: String,
  val name: String,
  val isDefault: Boolean = false,
  val quadrants: List<MatrixQuadrantConfig> = emptyList(),
  val sortOrder: Int = 0,
  val sync: SyncMetadata = SyncMetadata()
)
