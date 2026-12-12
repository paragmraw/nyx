package com.example.core.domain.model

import kotlinx.serialization.Serializable

@Serializable
enum class WidgetType {
  TASKS_STANDARD_LIST,
  TASKS_COMPACT_MINIMAL,
  TASKS_QUICK_ADD_SHORTCUT,
  TASKS_COMPLETION_STATS,
  CALENDAR_TODAY_SPLIT,
  CALENDAR_TIMELINE,
  CALENDAR_WEEKLY,
  CALENDAR_MONTHLY_GRID,
  EISENHOWER_MATRIX,
  HABITS_TODAY,
  HABITS_WEEKLY,
  HABITS_MONTHLY_HEATMAP,
  FOCUS_LIVE_POMODORO,
  FOCUS_TODAY_SUMMARY,
  FOCUS_WEEKLY_DISTRIBUTION,
  COUNTDOWN,
  QUICK_ACTIONS_BAR
}

@Serializable
enum class WidgetThemeMode {
  LIGHT,
  DARK,
  SYSTEM,
  CUSTOM_ACCENT
}

@Serializable
enum class WidgetFontScale {
  SMALL,
  MEDIUM,
  LARGE
}

@Serializable
enum class WidgetDensity {
  COMFORTABLE,
  COMPACT
}

@Serializable
enum class WidgetDataSourceKind {
  SMART_LIST,
  USER_LIST,
  TAG,
  CUSTOM_FILTER,
  ALL_HABITS,
  SINGLE_HABIT,
  PINNED_COUNTDOWNS,
  SINGLE_COUNTDOWN,
  MATRIX_VIEW
}

@Serializable
enum class WidgetSortBy {
  DUE_DATE,
  PRIORITY,
  MANUAL_ORDER,
  TITLE,
  CREATED_AT
}

@Serializable
data class WidgetConfig(
  val appWidgetId: Int,
  val widgetType: WidgetType,
  val themeMode: WidgetThemeMode = WidgetThemeMode.SYSTEM,
  val accentColorHex: String = "#F59E0B",
  /** 0.0f (fully transparent) to 1.0f (opaque) */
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

@Serializable
enum class AppThemeMode {
  LIGHT,
  DARK,
  AMOLED_DARK,
  SYSTEM
}

@Serializable
enum class AccentPalette(val displayName: String, val primaryHex: Long) {
  AMBER_MERIDIAN("Meridian Amber", 0xFFD97706),
  COBALT_FOCUS("Cobalt Focus", 0xFF2563EB),
  EMERALD_FLOW("Emerald Flow", 0xFF059669),
  CORAL_PULSE("Coral Pulse", 0xFFE11D48),
  VIOLET_DUSK("Violet Dusk", 0xFF7C3AED),
  SLATE_MONO("Graphite Slate", 0xFF334155)
}

@Serializable
enum class AppModuleTab(val label: String) {
  TASKS("Tasks"),
  CALENDAR("Calendar"),
  MATRIX("Matrix"),
  FOCUS("Focus"),
  HABITS("Habits"),
  COUNTDOWN("Countdowns"),
  SEARCH("Search")
}

@Serializable
data class UserPreferences(
  val themeMode: AppThemeMode = AppThemeMode.SYSTEM,
  val accentPalette: AccentPalette = AccentPalette.AMBER_MERIDIAN,
  val useDynamicColor: Boolean = false,
  val translucentSurfaces: Boolean = true,
  val enabledTabs: List<AppModuleTab> = listOf(
    AppModuleTab.TASKS,
    AppModuleTab.CALENDAR,
    AppModuleTab.MATRIX,
    AppModuleTab.FOCUS,
    AppModuleTab.HABITS
  ),
  /** ISO-8601 day of week: 1 = Monday, 7 = Sunday */
  val startOfWeek: Int = 1,
  val use24HourFormat: Boolean = false,
  val smartNlpEnabled: Boolean = true,
  val biometricLockEnabled: Boolean = false,
  val morningBriefingMinutes: Int? = 8 * 60,
  val eveningBriefingMinutes: Int? = 21 * 60,
  val quickAddNotificationEnabled: Boolean = false,
  val defaultPomodoroMinutes: Int = 25,
  val shortBreakMinutes: Int = 5,
  val longBreakMinutes: Int = 15,
  val pomodorosBeforeLongBreak: Int = 4
)
