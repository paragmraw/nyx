package com.example.core.database.entity

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import com.example.core.domain.model.SmartListType
import com.example.core.domain.model.WidgetDataSourceKind
import com.example.core.domain.model.WidgetDensity
import com.example.core.domain.model.WidgetFontScale
import com.example.core.domain.model.WidgetSortBy
import com.example.core.domain.model.WidgetThemeMode
import com.example.core.domain.model.WidgetType

@Entity(tableName = "widget_configs", indices = [Index("widgetType")])
data class WidgetConfigEntity(
  @PrimaryKey val appWidgetId: Int,
  val widgetType: WidgetType,
  val themeMode: WidgetThemeMode = WidgetThemeMode.SYSTEM,
  val accentColorHex: String = "#F59E0B",
  val backgroundOpacity: Float = 0.92f,
  val cornerRadiusDp: Int = 20,
  val fontScale: WidgetFontScale = WidgetFontScale.MEDIUM,
  val density: WidgetDensity = WidgetDensity.COMFORTABLE,
  val sourceKind: WidgetDataSourceKind = WidgetDataSourceKind.SMART_LIST,
  val sourceId: String = SmartListType.TODAY.name,
  val showCompleted: Boolean = false,
  val showOverdue: Boolean = true,
  val showDates: Boolean = true,
  val showChecklists: Boolean = false,
  val sortBy: WidgetSortBy = WidgetSortBy.DUE_DATE,
  val timelineDaysCount: Int = 1,
  val quickActions: List<String> = listOf("ADD_TASK", "VOICE_ADD", "FOCUS", "HABITS", "COUNTDOWN", "AI"),
  val updatedAtMillis: Long = System.currentTimeMillis()
)
