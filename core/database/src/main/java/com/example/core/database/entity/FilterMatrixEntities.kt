package com.example.core.database.entity

import androidx.room.Embedded
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey
import androidx.room.Relation
import com.example.core.domain.model.FilterRuleSet
import com.example.core.domain.model.MatrixQuadrantIndex
import com.example.core.domain.model.TaskPriority

@Entity(tableName = "custom_filters")
data class CustomFilterEntity(
  @PrimaryKey val id: String,
  val name: String,
  val iconName: String = "filter_list",
  val colorHex: String = "#8B5CF6",
  val ruleSet: FilterRuleSet = FilterRuleSet(),
  val sortOrder: Int = 0,
  @Embedded val sync: SyncColumns = SyncColumns()
)

@Entity(tableName = "eisenhower_matrix_views")
data class EisenhowerMatrixViewEntity(
  @PrimaryKey val id: String,
  val name: String,
  val isDefault: Boolean = false,
  val sortOrder: Int = 0,
  @Embedded val sync: SyncColumns = SyncColumns()
)

@Entity(
  tableName = "matrix_quadrant_configs",
  foreignKeys = [
    ForeignKey(
      entity = EisenhowerMatrixViewEntity::class,
      parentColumns = ["id"],
      childColumns = ["matrixViewId"],
      onDelete = ForeignKey.CASCADE
    )
  ],
  indices = [Index("matrixViewId"), Index(value = ["matrixViewId", "quadrant"], unique = true)]
)
data class MatrixQuadrantConfigEntity(
  @PrimaryKey val id: String,
  val matrixViewId: String,
  val quadrant: MatrixQuadrantIndex,
  val title: String,
  val subtitle: String = "",
  val accentColorHex: String,
  val ruleSet: FilterRuleSet = FilterRuleSet(),
  val autoAssignPriority: TaskPriority? = null,
  val autoAssignDueOffsetDays: Int? = null,
  val autoAssignListId: String? = null,
  val autoAssignTagIds: Set<String> = emptySet()
)

data class MatrixViewWithQuadrants(
  @Embedded val view: EisenhowerMatrixViewEntity,
  @Relation(parentColumn = "id", entityColumn = "matrixViewId")
  val quadrants: List<MatrixQuadrantConfigEntity>
)
