package com.nyx.feature.widgets

import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.glance.GlanceId
import androidx.glance.action.Action
import androidx.glance.action.ActionParameters
import androidx.glance.appwidget.GlanceAppWidgetManager
import androidx.glance.appwidget.GlanceAppWidgetReceiver
import androidx.glance.appwidget.action.ActionCallback
import androidx.glance.appwidget.action.actionStartActivity
import com.nyx.core.database.dao.CalendarDao
import com.nyx.core.database.dao.CountdownDao
import com.nyx.core.database.dao.FilterMatrixDao
import com.nyx.core.database.dao.FocusDao
import com.nyx.core.database.dao.HabitDao
import com.nyx.core.database.dao.TaskDao
import com.nyx.core.database.dao.WidgetConfigDao
import com.nyx.core.database.mapper.toDomain
import com.nyx.core.designsystem.theme.concentricRadius
import com.nyx.core.domain.engine.DayMath
import com.nyx.core.domain.engine.FilterEvaluator
import com.nyx.core.domain.model.CountdownDisplayUnit
import com.nyx.core.domain.model.HabitGoalType
import com.nyx.core.domain.model.HabitLog
import com.nyx.core.domain.model.SmartListType
import com.nyx.core.domain.model.TaskItem
import com.nyx.core.domain.model.TaskStatus
import com.nyx.core.domain.model.WidgetConfig
import com.nyx.core.domain.model.WidgetDataSourceKind
import com.nyx.core.domain.model.WidgetDensity
import com.nyx.core.domain.model.WidgetFontScale
import com.nyx.core.domain.model.WidgetSortBy
import com.nyx.core.domain.model.WidgetThemeMode
import com.nyx.core.domain.model.WidgetType
import com.nyx.core.domain.repository.CountdownRepository
import com.nyx.core.domain.repository.FocusWidgetSnapshotStore
import com.nyx.core.domain.repository.HabitRepository
import com.nyx.core.domain.repository.TaskRepository
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.runBlocking
import java.util.UUID

@EntryPoint
@InstallIn(SingletonComponent::class)
interface WidgetEntryPoint {
  fun taskDao(): TaskDao
  fun filterMatrixDao(): FilterMatrixDao
  fun habitDao(): HabitDao
  fun focusDao(): FocusDao
  fun countdownDao(): CountdownDao
  fun calendarDao(): CalendarDao
  fun widgetConfigDao(): WidgetConfigDao
  fun taskRepository(): TaskRepository
  fun habitRepository(): HabitRepository
  fun countdownRepository(): CountdownRepository
  fun filterEvaluator(): FilterEvaluator
  fun focusWidgetSnapshotStore(): FocusWidgetSnapshotStore
}

internal fun widgetEntryPoint(context: Context): WidgetEntryPoint =
  EntryPointAccessors.fromApplication(context.applicationContext, WidgetEntryPoint::class.java)

internal fun Context.isSystemDark(): Boolean =
  (resources.configuration.uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK) ==
    android.content.res.Configuration.UI_MODE_NIGHT_YES

internal data class ResolvedWidgetStyle(
  val bgColor: Color,
  val cardColor: Color,
  val textColor: Color,
  val mutedTextColor: Color,
  val accentColor: Color,
  /** Content colour for text and glyphs drawn on an [accentColor] fill. */
  val onAccent: Color,
  val titleSize: TextUnit,
  val bodySize: TextUnit,
  val captionSize: TextUnit,
  val rowPadding: Dp,
  val cornerRadius: Dp,
  /** Radius for a row nested directly in the widget shell. */
  val rowCorner: Dp,
  /** Radius for badges and pill-shaped controls. */
  val chipCorner: Dp,
  /** Radius for heatmap cells and chart bar caps. */
  val cellCorner: Dp
)

/**
 * Picks near-black or near-white for content drawn on [background].
 *
 * The threshold is the WCAG crossover (~0.179 luminance) where black and white give equal
 * contrast, not the naive 0.5 midpoint. A mid-tone accent such as the default amber
 * (#D97706, L≈0.29) is far more legible with dark text (5.8:1) than with white (3.1:1), and a
 * pale user-chosen accent — which a hard-coded `Color.White` made unreadable — flips cleanly.
 */
internal fun contentColorOn(background: Color): Color =
  if (background.luminance() > 0.179f) Color(0xFF15171B) else Color(0xFFF5F5F3)

internal fun resolveWidgetStyle(config: WidgetConfig, systemDark: Boolean = false): ResolvedWidgetStyle {
  val accent = runCatching { Color(android.graphics.Color.parseColor(config.accentColorHex)) }
    .getOrDefault(Color(0xFFD97706))
  val alpha = config.backgroundOpacity.coerceIn(0f, 1f)
  // SYSTEM used to be folded into DARK, so "Match system" was permanently dark on a light device.
  val isDark = when (config.themeMode) {
    WidgetThemeMode.DARK -> true
    WidgetThemeMode.LIGHT, WidgetThemeMode.CUSTOM_ACCENT -> false
    WidgetThemeMode.SYSTEM -> systemDark
  }
  // These are the same warm neutrals as NyxColors.kt. The widgets previously used a slate palette
  // (0xFF0F172A / 0xFF1E293B) that appears nowhere in the app, so in dark mode a Nyx widget read as
  // a different product sitting on the home screen.
  val bgBase = when (config.themeMode) {
    WidgetThemeMode.CUSTOM_ACCENT -> accent
    else -> if (isDark) Color(0xFF000000) else Color(0xFFF4F3EF)
  }
  val cardBase = when (config.themeMode) {
    WidgetThemeMode.CUSTOM_ACCENT -> Color(0xFF101010)
    else -> if (isDark) Color(0xFF181816) else Color(0xFFFFFFFF)
  }
  // A custom accent can be any hue, so the on-accent text is derived from its luminance instead
  // of being hard-coded light: a pale accent with white text was unreadable.
  val text = when {
    config.themeMode == WidgetThemeMode.CUSTOM_ACCENT -> contentColorOn(accent)
    isDark -> Color(0xFFF5F5F3)
    else -> Color(0xFF15171B)
  }
  val muted = if (isDark) Color(0xFFA8A8A2) else Color(0xFF4C5058)

  val (titleSp, bodySp, captionSp) = when (config.fontScale) {
    WidgetFontScale.SMALL -> Triple(13.sp, 11.sp, 9.5.sp)
    WidgetFontScale.MEDIUM -> Triple(15.sp, 13.sp, 11.sp)
    WidgetFontScale.LARGE -> Triple(17.sp, 15.sp, 12.sp)
  }
  val rowPad = if (config.density == WidgetDensity.COMPACT) 4.dp else 8.dp
  val radius = config.cornerRadiusDp.coerceIn(8, 32).dp
  return ResolvedWidgetStyle(
    bgColor = bgBase.copy(alpha = alpha),
    cardColor = cardBase.copy(alpha = (alpha * 0.92f).coerceIn(0.15f, 1f)),
    textColor = text,
    mutedTextColor = muted,
    accentColor = accent,
    onAccent = contentColorOn(accent),
    titleSize = titleSp,
    bodySize = bodySp,
    captionSize = captionSp,
    rowPadding = rowPad,
    cornerRadius = radius,
    // Inner radii are derived from the user's corner slider, so moving it now reshapes the whole
    // widget coherently. Before this, thirteen inner elements hard-coded 4/6/8/10/12dp and only the
    // outer shell responded — the widget looked less consistent the further the slider moved.
    rowCorner = concentricRadius(radius, 8.dp),
    chipCorner = concentricRadius(radius, 6.dp),
    cellCorner = concentricRadius(radius, 10.dp)
  )
}

internal suspend fun loadWidgetConfig(context: Context, id: GlanceId, type: WidgetType): WidgetConfig {
  val appWidgetId = runCatching { GlanceAppWidgetManager(context).getAppWidgetId(id) }.getOrDefault(-1)
  val existing = if (appWidgetId >= 0) {
    widgetEntryPoint(context).widgetConfigDao().getConfigOnce(appWidgetId)?.toDomain()
  } else null
  return existing ?: WidgetConfig(appWidgetId = appWidgetId, widgetType = type)
}

internal suspend fun loadTasksForWidget(context: Context, config: WidgetConfig): List<TaskItem> {
  val ep = widgetEntryPoint(context)
  val now = System.currentTimeMillis()
  val raw = when (config.sourceKind) {
    WidgetDataSourceKind.SMART_LIST -> {
      val smart = runCatching { SmartListType.valueOf(config.sourceId) }.getOrDefault(SmartListType.TODAY)
      ep.taskRepository().observeSmartList(smart, now).firstOrNull().orEmpty()
    }
    WidgetDataSourceKind.USER_LIST -> ep.taskRepository().observeTasksByList(config.sourceId).firstOrNull().orEmpty()
    WidgetDataSourceKind.TAG -> ep.taskRepository().observeSmartList(SmartListType.ALL, now).firstOrNull().orEmpty()
      .filter { t -> t.tags.any { it.id == config.sourceId } }
    WidgetDataSourceKind.CUSTOM_FILTER -> {
      val filter = ep.filterMatrixDao().observeCustomFilters().firstOrNull().orEmpty()
        .firstOrNull { it.id == config.sourceId }
      val all = ep.taskRepository().observeSmartList(SmartListType.ALL, now).firstOrNull().orEmpty()
      if (filter != null) ep.filterEvaluator().evaluate(all, filter.ruleSet, now) else all
    }
    else -> ep.taskRepository().observeSmartList(SmartListType.TODAY, now).firstOrNull().orEmpty()
  }

  val filtered = raw.filter { task ->
    if (!config.showCompleted && task.status == TaskStatus.COMPLETED) return@filter false
    if (!config.showOverdue && task.dueMillis != null && task.dueMillis!! < FilterEvaluator.startOfDay(now)) return@filter false
    true
  }

  return when (config.sortBy) {
    WidgetSortBy.DUE_DATE -> filtered.sortedBy { it.dueMillis ?: Long.MAX_VALUE }
    WidgetSortBy.PRIORITY -> filtered.sortedByDescending { it.priority.weight }
    WidgetSortBy.TITLE -> filtered.sortedBy { it.title.lowercase() }
    WidgetSortBy.CREATED_AT -> filtered.sortedByDescending { it.createdAtMillis }
    WidgetSortBy.MANUAL_ORDER -> filtered.sortedBy { it.sortOrder }
  }
}

internal fun deepLinkAppAction(context: Context, route: String, action: String? = null): Action {
  val intent = (context.packageManager.getLaunchIntentForPackage(context.packageName) ?: Intent()).apply {
    flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
    putExtra("nyx_route", route)
    if (action != null) putExtra("nyx_action", action)
  }
  return actionStartActivity(intent)
}

val TaskIdParamKey = ActionParameters.Key<String>("task_id")
val HabitIdParamKey = ActionParameters.Key<String>("habit_id")
val CountdownIdParamKey = ActionParameters.Key<String>("countdown_id")

class ToggleTaskCompleteAction : ActionCallback {
  override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
    val taskId = parameters[TaskIdParamKey] ?: return
    val ep = widgetEntryPoint(context)
    val task = ep.taskRepository().observeTaskById(taskId).firstOrNull() ?: return
    val next = if (task.status == TaskStatus.COMPLETED) TaskStatus.ACTIVE else TaskStatus.COMPLETED
    ep.taskRepository().updateTaskStatus(taskId, next)
  }
}

class CheckInHabitAction : ActionCallback {
  override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
    val habitId = parameters[HabitIdParamKey] ?: return
    val ep = widgetEntryPoint(context)
    val habit = ep.habitDao().observeHabitById(habitId).firstOrNull()?.toDomain() ?: return
    val today = DayMath.todayEpochDay()
    val existing = ep.habitRepository().observeLogsForDateRange(today, today).firstOrNull().orEmpty()
      .firstOrNull { it.habitId == habitId }
    val nextVal = if (habit.goalType == HabitGoalType.NUMERIC) (existing?.value ?: 0f) + 1f
    else if (existing?.isCompleted == true) 0f else 1f
    ep.habitRepository().recordCheckIn(
      HabitLog(
        id = existing?.id ?: UUID.randomUUID().toString(),
        habitId = habit.id,
        epochDay = today,
        value = nextVal,
        targetValue = habit.numericTarget,
        isCompleted = nextVal >= habit.numericTarget
      )
    )
  }
}

class CycleCountdownUnitAction : ActionCallback {
  override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
    val id = parameters[CountdownIdParamKey] ?: return
    val ep = widgetEntryPoint(context)
    val item = ep.countdownRepository().observeCountdowns().firstOrNull().orEmpty().firstOrNull { it.id == id } ?: return
    val units = CountdownDisplayUnit.entries
    val next = units[(units.indexOf(item.displayUnit) + 1) % units.size]
    ep.countdownRepository().upsertCountdown(item.copy(displayUnit = next))
  }
}

/**
 * Shared receiver base for all Nyx widgets. The launcher never notifies an app when a widget is
 * removed, so without [onDeleted] the `widget_configs` rows leaked forever and a recycled
 * appWidgetId inherited the previous widget's configuration.
 */
abstract class NyxGlanceAppWidgetReceiver : GlanceAppWidgetReceiver() {
  override fun onDeleted(context: Context, appWidgetIds: IntArray) {
    super.onDeleted(context, appWidgetIds)
    if (appWidgetIds.isEmpty()) return
    val dao = widgetEntryPoint(context).widgetConfigDao()
    runCatching {
      runBlocking { appWidgetIds.forEach { id -> dao.deleteConfig(id) } }
    }
  }
}

internal fun WidgetType.receiverClassName(): String = when (this) {
  WidgetType.TASKS_STANDARD_LIST -> TasksStandardListWidgetReceiver::class.java.name
  WidgetType.TASKS_COMPACT_MINIMAL -> TasksCompactMinimalWidgetReceiver::class.java.name
  WidgetType.TASKS_QUICK_ADD_SHORTCUT -> TasksQuickAddShortcutWidgetReceiver::class.java.name
  WidgetType.TASKS_COMPLETION_STATS -> TasksCompletionStatsWidgetReceiver::class.java.name
  WidgetType.CALENDAR_TODAY_SPLIT -> CalendarTodaySplitWidgetReceiver::class.java.name
  WidgetType.CALENDAR_TIMELINE -> CalendarTimelineWidgetReceiver::class.java.name
  WidgetType.CALENDAR_WEEKLY -> CalendarWeeklyWidgetReceiver::class.java.name
  WidgetType.CALENDAR_MONTHLY_GRID -> CalendarMonthlyGridWidgetReceiver::class.java.name
  WidgetType.EISENHOWER_MATRIX -> EisenhowerMatrixWidgetReceiver::class.java.name
  WidgetType.HABITS_TODAY -> HabitsTodayWidgetReceiver::class.java.name
  WidgetType.HABITS_WEEKLY -> HabitsWeeklyWidgetReceiver::class.java.name
  WidgetType.HABITS_MONTHLY_HEATMAP -> HabitsMonthlyHeatmapWidgetReceiver::class.java.name
  WidgetType.FOCUS_LIVE_POMODORO -> FocusLivePomodoroWidgetReceiver::class.java.name
  WidgetType.FOCUS_TODAY_SUMMARY -> FocusTodaySummaryWidgetReceiver::class.java.name
  WidgetType.FOCUS_WEEKLY_DISTRIBUTION -> FocusWeeklyDistributionWidgetReceiver::class.java.name
  WidgetType.COUNTDOWN -> CountdownWidgetReceiver::class.java.name
  WidgetType.QUICK_ACTIONS_BAR -> QuickActionsBarWidgetReceiver::class.java.name
}

internal fun widgetTypeForReceiver(receiverClassName: String?): WidgetType? =
  WidgetType.entries.firstOrNull { it.receiverClassName() == receiverClassName }

/**
 * Asks the launcher to pin the widget straight to the home screen. Returns false below Android 8
 * (or when the launcher does not support pinning) so the caller can explain what to do instead.
 */
internal fun pinWidgetToHomeScreen(context: Context, type: WidgetType): Boolean {
  if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return false
  val manager = AppWidgetManager.getInstance(context) ?: return false
  if (!manager.isRequestPinAppWidgetSupported) return false
  val provider = ComponentName(context, type.receiverClassName())
  return manager.requestPinAppWidget(provider, null, null)
}
