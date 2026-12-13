package com.nyx.feature.widgets

import android.content.Context
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.glance.GlanceId
import androidx.glance.GlanceModifier
import androidx.glance.action.actionParametersOf
import androidx.glance.action.clickable
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetReceiver
import androidx.glance.appwidget.action.actionRunCallback
import androidx.glance.appwidget.cornerRadius
import androidx.glance.appwidget.lazy.LazyColumn
import androidx.glance.appwidget.lazy.items
import androidx.glance.appwidget.provideContent
import androidx.glance.background
import androidx.glance.layout.Alignment
import androidx.glance.layout.Box
import androidx.glance.layout.Column
import androidx.glance.layout.Row
import androidx.glance.layout.Spacer
import androidx.glance.layout.fillMaxSize
import androidx.glance.layout.fillMaxWidth
import androidx.glance.layout.height
import androidx.glance.layout.padding
import androidx.glance.layout.width
import androidx.glance.text.FontWeight
import androidx.glance.text.Text
import androidx.glance.text.TextStyle
import androidx.glance.unit.ColorProvider
import com.nyx.core.domain.engine.FilterEvaluator
import com.nyx.core.domain.model.SmartListType
import com.nyx.core.domain.model.TaskPriority
import com.nyx.core.domain.model.TaskStatus
import com.nyx.core.domain.model.WidgetType
import kotlinx.coroutines.flow.firstOrNull
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

// 1. Tasks — Standard Scrollable List Widget
class TasksStandardListWidget : GlanceAppWidget() {
  override suspend fun provideGlance(context: Context, id: GlanceId) {
    val config = loadWidgetConfig(context, id, WidgetType.TASKS_STANDARD_LIST)
    val style = resolveWidgetStyle(config, context.isSystemDark())
    val tasks = loadTasksForWidget(context, config)
    val dateFmt = SimpleDateFormat("MMM d", Locale.getDefault())

    provideContent {
      Column(
        modifier = GlanceModifier
          .fillMaxSize()
          .cornerRadius(style.cornerRadius)
          .background(style.bgColor)
          .padding(12.dp)
      ) {
        Row(
          modifier = GlanceModifier.fillMaxWidth().padding(bottom = 8.dp),
          verticalAlignment = Alignment.CenterVertically
        ) {
          Text(
            text = "Nyx • ${SmartListType.entries.firstOrNull { it.name == config.sourceId }?.displayName ?: "Tasks"}",
            style = TextStyle(color = ColorProvider(style.textColor), fontSize = style.titleSize, fontWeight = FontWeight.Bold),
            modifier = GlanceModifier.defaultWeight().clickable(deepLinkAppAction(context, "TASKS"))
          )
          Box(
            modifier = GlanceModifier
              .cornerRadius(style.chipCorner)
              .background(style.accentColor)
              .padding(horizontal = 10.dp, vertical = 4.dp)
              .clickable(deepLinkAppAction(context, "TASKS", "QUICK_ADD"))
          ) {
            Text("+", style = TextStyle(color = ColorProvider(Color.White), fontWeight = FontWeight.Bold, fontSize = style.bodySize))
          }
        }
        if (tasks.isEmpty()) {
          Box(modifier = GlanceModifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Text("All clear! Tap + to capture.", style = TextStyle(color = ColorProvider(style.mutedTextColor), fontSize = style.bodySize))
          }
        } else {
          LazyColumn(modifier = GlanceModifier.fillMaxSize()) {
            items(tasks.take(15), itemId = { it.id.hashCode().toLong() }) { task ->
              val pColor = when (task.priority) {
                TaskPriority.HIGH -> Color(0xFFEF4444)
                TaskPriority.MEDIUM -> Color(0xFFF59E0B)
                TaskPriority.LOW -> Color(0xFF3B82F6)
                TaskPriority.NONE -> style.mutedTextColor
              }
              Row(
                modifier = GlanceModifier
                  .fillMaxWidth()
                  .padding(vertical = style.rowPadding / 2)
                  .cornerRadius(style.chipCorner)
                  .background(style.cardColor)
                  .padding(horizontal = 10.dp, vertical = style.rowPadding),
                verticalAlignment = Alignment.CenterVertically
              ) {
                Text(
                  text = if (task.status == TaskStatus.COMPLETED) "☑" else "☐",
                  style = TextStyle(color = ColorProvider(pColor), fontSize = style.titleSize),
                  modifier = GlanceModifier.clickable(
                    actionRunCallback<ToggleTaskCompleteAction>(actionParametersOf(TaskIdParamKey to task.id))
                  )
                )
                Spacer(GlanceModifier.width(8.dp))
                Column(modifier = GlanceModifier.defaultWeight().clickable(deepLinkAppAction(context, "TASKS"))) {
                  Text(
                    text = task.title,
                    style = TextStyle(color = ColorProvider(style.textColor), fontSize = style.bodySize),
                    maxLines = 1
                  )
                  if (config.showDates && task.dueMillis != null) {
                    Text(
                      text = dateFmt.format(Date(task.dueMillis!!)),
                      style = TextStyle(color = ColorProvider(style.mutedTextColor), fontSize = style.captionSize)
                    )
                  }
                }
              }
            }
          }
        }
      }
    }
  }
}

class TasksStandardListWidgetReceiver : GlanceAppWidgetReceiver() {
  override val glanceAppWidget: GlanceAppWidget = TasksStandardListWidget()
}

// 2. Tasks — Compact / Minimalist Transparent Widget
class TasksCompactMinimalWidget : GlanceAppWidget() {
  override suspend fun provideGlance(context: Context, id: GlanceId) {
    val config = loadWidgetConfig(context, id, WidgetType.TASKS_COMPACT_MINIMAL)
    val style = resolveWidgetStyle(config.copy(backgroundOpacity = config.backgroundOpacity.coerceAtMost(0.55f)), context.isSystemDark())
    val tasks = loadTasksForWidget(context, config).take(6)

    provideContent {
      Column(
        modifier = GlanceModifier
          .fillMaxSize()
          .cornerRadius(style.cornerRadius)
          .background(style.bgColor)
          .padding(10.dp)
      ) {
        Text(
          text = "TODAY (${tasks.size})",
          style = TextStyle(color = ColorProvider(style.accentColor), fontSize = style.captionSize, fontWeight = FontWeight.Bold)
        )
        Spacer(GlanceModifier.height(4.dp))
        tasks.forEach { task ->
          Row(
            modifier = GlanceModifier.fillMaxWidth().padding(vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically
          ) {
            Text(
              text = "• ",
              style = TextStyle(color = ColorProvider(style.accentColor), fontSize = style.bodySize),
              modifier = GlanceModifier.clickable(
                actionRunCallback<ToggleTaskCompleteAction>(actionParametersOf(TaskIdParamKey to task.id))
              )
            )
            Text(
              text = task.title,
              style = TextStyle(color = ColorProvider(style.textColor), fontSize = style.bodySize),
              maxLines = 1,
              modifier = GlanceModifier.clickable(deepLinkAppAction(context, "TASKS"))
            )
          }
        }
      }
    }
  }
}

class TasksCompactMinimalWidgetReceiver : GlanceAppWidgetReceiver() {
  override val glanceAppWidget: GlanceAppWidget = TasksCompactMinimalWidget()
}

// 3. Tasks — Quick-Add & Voice-Add Shortcut Widget
class TasksQuickAddShortcutWidget : GlanceAppWidget() {
  override suspend fun provideGlance(context: Context, id: GlanceId) {
    val config = loadWidgetConfig(context, id, WidgetType.TASKS_QUICK_ADD_SHORTCUT)
    val style = resolveWidgetStyle(config, context.isSystemDark())

    provideContent {
      Row(
        modifier = GlanceModifier
          .fillMaxSize()
          .cornerRadius(style.cornerRadius)
          .background(style.bgColor)
          .padding(8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalAlignment = Alignment.CenterHorizontally
      ) {
        Box(
          modifier = GlanceModifier
            .defaultWeight()
            .fillMaxSize()
            .cornerRadius(style.chipCorner)
            .background(style.accentColor)
            .clickable(deepLinkAppAction(context, "TASKS", "QUICK_ADD")),
          contentAlignment = Alignment.Center
        ) {
          Text("+ Task", style = TextStyle(color = ColorProvider(Color.White), fontWeight = FontWeight.Bold, fontSize = style.bodySize))
        }
        Spacer(GlanceModifier.width(6.dp))
        Box(
          modifier = GlanceModifier
            .defaultWeight()
            .fillMaxSize()
            .cornerRadius(style.chipCorner)
            .background(style.cardColor)
            .clickable(deepLinkAppAction(context, "TASKS", "VOICE_ADD")),
          contentAlignment = Alignment.Center
        ) {
          Text("Voice", style = TextStyle(color = ColorProvider(style.textColor), fontWeight = FontWeight.Medium, fontSize = style.bodySize))
        }
      }
    }
  }
}

class TasksQuickAddShortcutWidgetReceiver : GlanceAppWidgetReceiver() {
  override val glanceAppWidget: GlanceAppWidget = TasksQuickAddShortcutWidget()
}

// 4. Tasks — Completion Statistics Widget (Daily progress + 30-day completion trend)
class TasksCompletionStatsWidget : GlanceAppWidget() {
  override suspend fun provideGlance(context: Context, id: GlanceId) {
    val config = loadWidgetConfig(context, id, WidgetType.TASKS_COMPLETION_STATS)
    val style = resolveWidgetStyle(config, context.isSystemDark())
    val ep = widgetEntryPoint(context)
    val now = System.currentTimeMillis()
    val todayStart = FilterEvaluator.startOfDay(now)
    val todayDone = ep.taskDao().observeCompletedCountInRange(todayStart, now).firstOrNull() ?: 0
    val thirtyDayDone = ep.taskDao().observeCompletedCountInRange(todayStart - 29 * 86_400_000L, now).firstOrNull() ?: 0
    // The denominator must be today-scoped. It used to add the *global* active-task count, so the
    // percentage collapsed as soon as the user had any backlog anywhere.
    val openToday = ep.taskRepository().observeSmartList(SmartListType.TODAY, now).firstOrNull()
      .orEmpty().count { it.status == TaskStatus.ACTIVE }
    val totalToday = (todayDone + openToday).coerceAtLeast(1)
    val pct = (todayDone * 100) / totalToday

    provideContent {
      Column(
        modifier = GlanceModifier
          .fillMaxSize()
          .cornerRadius(style.cornerRadius)
          .background(style.bgColor)
          .padding(12.dp)
          .clickable(deepLinkAppAction(context, "ANALYTICS"))
      ) {
        Text("COMPLETION STATS", style = TextStyle(color = ColorProvider(style.mutedTextColor), fontSize = style.captionSize, fontWeight = FontWeight.Bold))
        Spacer(GlanceModifier.height(6.dp))
        Row(modifier = GlanceModifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
          Text("$pct%", style = TextStyle(color = ColorProvider(style.accentColor), fontSize = style.titleSize, fontWeight = FontWeight.Bold))
          Spacer(GlanceModifier.width(10.dp))
          Column {
            Text("$todayDone done today", style = TextStyle(color = ColorProvider(style.textColor), fontSize = style.bodySize))
            Text("$thirtyDayDone in last 30 days", style = TextStyle(color = ColorProvider(style.mutedTextColor), fontSize = style.captionSize))
          }
        }
      }
    }
  }
}

class TasksCompletionStatsWidgetReceiver : GlanceAppWidgetReceiver() {
  override val glanceAppWidget: GlanceAppWidget = TasksCompletionStatsWidget()
}
