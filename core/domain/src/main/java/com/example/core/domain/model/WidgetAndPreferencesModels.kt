package com.example.core.domain.model

import kotlinx.serialization.Serializable

@Serializable
enum class WidgetType(
  val displayName: String,
  val description: String,
  val group: WidgetGroup
) {
  TASKS_STANDARD_LIST(
    "Task list",
    "A scrollable list of your tasks with checkboxes",
    WidgetGroup.TASKS
  ),
  TASKS_COMPACT_MINIMAL(
    "Compact tasks",
    "Three tasks, tightly packed",
    WidgetGroup.TASKS
  ),
  TASKS_QUICK_ADD_SHORTCUT(
    "Quick add",
    "One tap to capture a task or start voice input",
    WidgetGroup.TASKS
  ),
  TASKS_COMPLETION_STATS(
    "Task stats",
    "How many tasks you have finished recently",
    WidgetGroup.TASKS
  ),
  CALENDAR_TODAY_SPLIT(
    "Today split",
    "Today's schedule next to what's left to do",
    WidgetGroup.CALENDAR
  ),
  CALENDAR_TIMELINE(
    "Timeline",
    "Your day laid out hour by hour",
    WidgetGroup.CALENDAR
  ),
  CALENDAR_WEEKLY(
    "Weekly",
    "The current week at a glance",
    WidgetGroup.CALENDAR
  ),
  CALENDAR_MONTHLY_GRID(
    "Monthly grid",
    "A full month with busy days highlighted",
    WidgetGroup.CALENDAR
  ),
  EISENHOWER_MATRIX(
    "Matrix",
    "Your four priority quadrants side by side",
    WidgetGroup.CALENDAR
  ),
  HABITS_TODAY(
    "Today's habits",
    "Check off today's habits without opening the app",
    WidgetGroup.HABITS
  ),
  HABITS_WEEKLY(
    "Weekly habits",
    "The past seven days for each habit",
    WidgetGroup.HABITS
  ),
  HABITS_MONTHLY_HEATMAP(
    "Habit heatmap",
    "A month of consistency as a colour grid",
    WidgetGroup.HABITS
  ),
  FOCUS_LIVE_POMODORO(
    "Focus timer",
    "Start and watch a running focus session",
    WidgetGroup.FOCUS
  ),
  FOCUS_TODAY_SUMMARY(
    "Focus today",
    "Minutes focused so far today",
    WidgetGroup.FOCUS
  ),
  FOCUS_WEEKLY_DISTRIBUTION(
    "Focus week",
    "How your focus time spread across the week",
    WidgetGroup.FOCUS
  ),
  COUNTDOWN(
    "Countdowns",
    "Days remaining until the events you're tracking",
    WidgetGroup.COUNTDOWN
  ),
  QUICK_ACTIONS_BAR(
    "Quick actions",
    "A row of shortcuts to every part of Daycraft",
    WidgetGroup.QUICK_ACTIONS
  )
}

/** Groups the 17 widgets by the feature they belong to. */
@Serializable
enum class WidgetGroup(val displayName: String) {
  TASKS("Tasks"),
  CALENDAR("Calendar & Planning"),
  HABITS("Habits"),
  FOCUS("Focus"),
  COUNTDOWN("Countdowns"),
  QUICK_ACTIONS("Shortcuts")
}

@Serializable
enum class WidgetThemeMode(val displayName: String) {
  LIGHT("Light"),
  DARK("Dark"),
  SYSTEM("Match system"),
  CUSTOM_ACCENT("Custom accent")
}

@Serializable
enum class WidgetFontScale(val displayName: String) {
  SMALL("Small"),
  MEDIUM("Medium"),
  LARGE("Large")
}

@Serializable
enum class WidgetDensity(val displayName: String) {
  COMFORTABLE("Comfortable"),
  COMPACT("Compact")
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
enum class WidgetSortBy(val displayName: String) {
  DUE_DATE("Due date"),
  PRIORITY("Priority"),
  MANUAL_ORDER("Manual order"),
  TITLE("Title"),
  CREATED_AT("Date created")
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
enum class AppThemeMode(val displayName: String) {
  LIGHT("Light"),
  DARK("Dark"),
  AMOLED_DARK("AMOLED"),
  SYSTEM("System")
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
data class UserPreferences(
  val themeMode: AppThemeMode = AppThemeMode.SYSTEM,
  val accentPalette: AccentPalette = AccentPalette.AMBER_MERIDIAN,
  val useDynamicColor: Boolean = false,
  /**
   * Opt-in glassmorphism. Defaults to false: translucent cards over a gradient reduce
   * text contrast, so the crisp opaque surface is the safer default.
   */
  val translucentSurfaces: Boolean = false,
  val biometricLockEnabled: Boolean = false,
  val morningBriefingMinutes: Int? = 8 * 60,
  val eveningBriefingMinutes: Int? = 21 * 60,
  val quickAddNotificationEnabled: Boolean = false
)
