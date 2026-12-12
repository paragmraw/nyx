package com.example.feature.widgets

import android.content.Context
import android.content.Intent
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.glance.GlanceId
import androidx.glance.action.Action
import androidx.glance.action.ActionParameters
import androidx.glance.appwidget.GlanceAppWidgetManager
import androidx.glance.appwidget.action.ActionCallback
import androidx.glance.appwidget.action.actionStartActivity
import com.example.core.database.dao.CalendarDao
import com.example.core.database.dao.CountdownDao
import com.example.core.database.dao.FilterMatrixDao
import com.example.core.database.dao.FocusDao
import com.example.core.database.dao.HabitDao
import com.example.core.database.dao.TaskDao
import com.example.core.database.dao.WidgetConfigDao
import com.example.core.database.mapper.toDomain
import com.example.core.domain.engine.FilterEvaluator
import com.example.core.domain.model.CountdownDisplayUnit
import com.example.core.domain.model.HabitGoalType
import com.example.core.domain.model.HabitLog
import com.example.core.domain.model.SmartListType
import com.example.core.domain.model.TaskItem
import com.example.core.domain.model.TaskStatus
import com.example.core.domain.model.WidgetConfig
import com.example.core.domain.model.WidgetDataSourceKind
import com.example.core.domain.model.WidgetDensity
import com.example.core.domain.model.WidgetFontScale
import com.example.core.domain.model.WidgetSortBy
import com.example.core.domain.model.WidgetThemeMode
import com.example.core.domain.model.WidgetType
import com.example.core.domain.repository.CountdownRepository
import com.example.core.domain.repository.FocusWidgetSnapshotStore
import com.example.core.domain.repository.HabitRepository
import com.example.core.domain.repository.TaskRepository
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.flow.firstOrNull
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
  val titleSize: TextUnit,
  val bodySize: TextUnit,
  val captionSize: TextUnit,
  val rowPadding: Dp,
  val cornerRadius: Dp
)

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
  val bgBase = when (config.themeMode) {
    WidgetThemeMode.LIGHT -> Color(0xFFFAF9F5)
    WidgetThemeMode.DARK, WidgetThemeMode.SYSTEM -> Color(0xFF0F172A)
    WidgetThemeMode.CUSTOM_ACCENT -> accent
  }
  val cardBase = when (config.themeMode) {
    WidgetThemeMode.LIGHT -> Color(0xFFFFFFFF)
    WidgetThemeMode.DARK, WidgetThemeMode.SYSTEM -> Color(0xFF1E293B)
    WidgetThemeMode.CUSTOM_ACCENT -> Color(0xFF0F172A)
  }
  val text = if (config.themeMode == WidgetThemeMode.LIGHT) Color(0xFF0F172A) else Color(0xFFF8FAFC)
  val muted = if (config.themeMode == WidgetThemeMode.LIGHT) Color(0xFF475569) else Color(0xFF94A3B8)

  val (titleSp, bodySp, captionSp) = when (config.fontScale) {
    WidgetFontScale.SMALL -> Triple(13.sp, 11.sp, 9.5.sp)
    WidgetFontScale.MEDIUM -> Triple(15.sp, 13.sp, 11.sp)
    WidgetFontScale.LARGE -> Triple(17.sp, 15.sp, 12.sp)
  }
  val rowPad = if (config.density == WidgetDensity.COMPACT) 4.dp else 8.dp
  return ResolvedWidgetStyle(
    bgColor = bgBase.copy(alpha = alpha),
    cardColor = cardBase.copy(alpha = (alpha * 0.92f).coerceIn(0.15f, 1f)),
    textColor = text,
    mutedTextColor = muted,
    accentColor = accent,
    titleSize = titleSp,
    bodySize = bodySp,
    captionSize = captionSp,
    rowPadding = rowPad,
    cornerRadius = config.cornerRadiusDp.coerceIn(8, 32).dp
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
    putExtra("daycraft_route", route)
    if (action != null) putExtra("daycraft_action", action)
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
    val today = System.currentTimeMillis() / 86_400_000L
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
