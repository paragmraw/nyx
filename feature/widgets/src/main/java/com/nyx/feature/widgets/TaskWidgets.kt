package com.nyx.feature.widgets

import android.content.Context
import androidx.compose.ui.unit.dp
import androidx.glance.GlanceId
import androidx.glance.GlanceModifier
import androidx.glance.action.actionParametersOf
import androidx.glance.action.clickable
import androidx.glance.appwidget.GlanceAppWidget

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
import androidx.glance.layout.size
import androidx.glance.layout.width
import androidx.glance.semantics.contentDescription
import androidx.glance.semantics.semantics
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
          // The tap target is the whole header, not just the title text: the empty half of the row
          // looked tappable and was not.
          modifier = GlanceModifier.fillMaxWidth().clickable(deepLinkAppAction(context, "TASKS")),
          verticalAlignment = Alignment.CenterVertically
        ) {
          Text(
            text = "Nyx • ${SmartListType.entries.firstOrNull { it.name == config.sourceId }?.displayName ?: "Tasks"}",
            style = TextStyle(color = ColorProvider(style.textColor), fontSize = style.titleSize, fontWeight = FontWeight.Bold),
            modifier = GlanceModifier.defaultWeight()
          )
          Box(
            modifier = GlanceModifier
              .size(style.minTouchTarget)
              .semantics { contentDescription = "Quick add task" }
              .clickable(deepLinkAppAction(context, "TASKS", "QUICK_ADD")),
            contentAlignment = Alignment.Center
          ) {
            // The pill is ~24dp tall; the 48dp box around it is what is tappable, and the space it
            // already provides is why the header no longer needs a bottom padding of its own.
            Box(
              modifier = GlanceModifier
                .cornerRadius(style.chipCorner)
                .background(style.accentColor)
                .padding(horizontal = 10.dp, vertical = 4.dp)
            ) {
              Text("+", style = TextStyle(color = ColorProvider(style.onAccent), fontWeight = FontWeight.Bold, fontSize = style.bodySize))
            }
          }
        }
        if (tasks.isEmpty()) {
          Box(modifier = GlanceModifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Text("All clear! Tap + to capture.", style = TextStyle(color = ColorProvider(style.mutedTextColor), fontSize = style.bodySize))
          }
        } else {
          LazyColumn(modifier = GlanceModifier.fillMaxSize()) {
            items(tasks.take(15), itemId = { it.id.hashCode().toLong() }) { task ->
              val completed = task.status == TaskStatus.COMPLETED
              val pColor = when (task.priority) {
                // Theme-aware priority ramps shared with the app: the old literals put "medium"
                // (#F59E0B) at about 2.1:1 on the light card.
                TaskPriority.HIGH -> style.priorityHigh
                TaskPriority.MEDIUM -> style.priorityMedium
                TaskPriority.LOW -> style.priorityLow
                TaskPriority.NONE -> style.mutedTextColor
              }
              Row(
                modifier = GlanceModifier
                  .fillMaxWidth()
                  .padding(vertical = style.rowPadding / 2)
                  .cornerRadius(style.chipCorner)
                  .background(style.cardColor)
                  // Half the old vertical padding: the 48dp toggle below sets the row height now,
                  // so the extra 8dp only pushed the next task off the widget.
                  .padding(horizontal = 10.dp, vertical = style.rowPadding / 2),
                verticalAlignment = Alignment.CenterVertically
              ) {
                // The glyph used to be the entire tap target — about 18dp square and labelled
                // "☐" — so completing a task meant hitting a checkbox-sized dot.
                Box(
                  modifier = GlanceModifier
                    .size(style.minTouchTarget)
                    .semantics {
                      contentDescription = if (completed) "Reopen ${task.title}" else "Complete ${task.title}"
                    }
                    .clickable(
                      actionRunCallback<ToggleTaskCompleteAction>(actionParametersOf(TaskIdParamKey to task.id))
                    ),
                  contentAlignment = Alignment.Center
                ) {
                  Text(
                    text = if (completed) "☑" else "☐",
                    style = TextStyle(color = ColorProvider(pColor), fontSize = style.titleSize)
                  )
                }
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

class TasksStandardListWidgetReceiver : NyxGlanceAppWidgetReceiver() {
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
            // The whole row completes the task. The target used to be the "•" alone — about 10dp
            // square, which cannot be hit — and the 48dp row replaces the old 2dp row padding.
            modifier = GlanceModifier
              .fillMaxWidth()
              .height(style.minTouchTarget)
              .semantics { contentDescription = "Complete ${task.title}" }
              .clickable(
                actionRunCallback<ToggleTaskCompleteAction>(actionParametersOf(TaskIdParamKey to task.id))
              ),
            verticalAlignment = Alignment.CenterVertically
          ) {
            Text(
              text = "• ",
              style = TextStyle(color = ColorProvider(style.accentColor), fontSize = style.bodySize)
            )
            Text(
              text = task.title,
              style = TextStyle(color = ColorProvider(style.textColor), fontSize = style.bodySize),
              maxLines = 1,
              // Weighted so the title is measured against the leftover width instead of growing
              // past the row: Glance's Text exposes `maxLines` but no `overflow`, so this is what
              // stops a long title pushing the bullet off-screen.
              modifier = GlanceModifier.defaultWeight().clickable(deepLinkAppAction(context, "TASKS"))
            )
          }
        }
      }
    }
  }
}

class TasksCompactMinimalWidgetReceiver : NyxGlanceAppWidgetReceiver() {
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
          Text("+ Task", style = TextStyle(color = ColorProvider(style.onAccent), fontWeight = FontWeight.Bold, fontSize = style.bodySize))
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

class TasksQuickAddShortcutWidgetReceiver : NyxGlanceAppWidgetReceiver() {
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
          Column(modifier = GlanceModifier.defaultWeight()) {
            Text("$todayDone done today", style = TextStyle(color = ColorProvider(style.textColor), fontSize = style.bodySize))
            Text("$thirtyDayDone in last 30 days", style = TextStyle(color = ColorProvider(style.mutedTextColor), fontSize = style.captionSize))
          }
        }
      }
    }
  }
}

class TasksCompletionStatsWidgetReceiver : NyxGlanceAppWidgetReceiver() {
  override val glanceAppWidget: GlanceAppWidget = TasksCompletionStatsWidget()
}
