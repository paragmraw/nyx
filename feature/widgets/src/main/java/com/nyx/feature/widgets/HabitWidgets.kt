package com.nyx.feature.widgets

import android.content.Context
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.glance.GlanceId
import androidx.glance.GlanceModifier
import androidx.glance.action.actionParametersOf
import androidx.glance.action.clickable
import androidx.glance.appwidget.GlanceAppWidget

import androidx.glance.appwidget.action.actionRunCallback
import androidx.glance.appwidget.cornerRadius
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
import com.nyx.core.domain.engine.DayMath
import com.nyx.core.domain.engine.HabitScheduling
import com.nyx.core.domain.model.HabitGoalType
import com.nyx.core.domain.model.WidgetType
import kotlinx.coroutines.flow.firstOrNull

// 10. Habits — Today's Habits Widget (1-tap check-in or +1 numeric increment)
class HabitsTodayWidget : GlanceAppWidget() {
  override suspend fun provideGlance(context: Context, id: GlanceId) {
    val config = loadWidgetConfig(context, id, WidgetType.HABITS_TODAY)
    val style = resolveWidgetStyle(config, context.isSystemDark())
    val ep = widgetEntryPoint(context)
    val today = DayMath.todayEpochDay()
    val habits = ep.habitRepository().observeActiveHabits().firstOrNull().orEmpty()
      // Respect the day-of-week mask: a Mon/Wed/Fri habit should not sit on a Sunday widget.
      .filter { HabitScheduling.isScheduledOn(it, today) }
      .take(5)
    val logs = ep.habitRepository().observeLogsForDateRange(today, today).firstOrNull().orEmpty().associateBy { it.habitId }

    provideContent {
      Column(
        modifier = GlanceModifier
          .fillMaxSize()
          .cornerRadius(style.cornerRadius)
          .background(style.bgColor)
          .padding(12.dp)
      ) {
        Text(
          text = "Today's Habits",
          style = TextStyle(color = ColorProvider(style.textColor), fontSize = style.titleSize, fontWeight = FontWeight.Bold),
          modifier = GlanceModifier.clickable(deepLinkAppAction(context, "HABITS"))
        )
        Spacer(GlanceModifier.height(6.dp))
        habits.forEach { habit ->
          val done = logs[habit.id]?.isCompleted == true
          Row(
            modifier = GlanceModifier
              .fillMaxWidth()
              .padding(vertical = 3.dp)
              .cornerRadius(style.rowCorner)
              .background(style.cardColor)
              .padding(horizontal = 8.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically
          ) {
            Text(habit.name, style = TextStyle(color = ColorProvider(style.textColor), fontSize = style.bodySize), modifier = GlanceModifier.defaultWeight(), maxLines = 1)
            Box(
              modifier = GlanceModifier
                .cornerRadius(style.rowCorner)
                .background(if (done) Color(0xFF10B981) else style.accentColor)
                .padding(horizontal = 8.dp, vertical = 3.dp)
                .clickable(actionRunCallback<CheckInHabitAction>(actionParametersOf(HabitIdParamKey to habit.id)))
            ) {
              Text(
                text = if (done) "✓" else if (habit.goalType == HabitGoalType.NUMERIC) "+1" else "Go",
                // Derived from the fill instead of a hard-coded white: a pale custom accent, or
                // the bright "done" green, left this label at ~2.6:1.
                style = TextStyle(
                  color = ColorProvider(if (done) contentColorOn(Color(0xFF10B981)) else style.onAccent),
                  fontSize = style.captionSize,
                  fontWeight = FontWeight.Bold
                )
              )
            }
          }
        }
      }
    }
  }
}

class HabitsTodayWidgetReceiver : NyxGlanceAppWidgetReceiver() {
  override val glanceAppWidget: GlanceAppWidget = HabitsTodayWidget()
}

// 11. Habits — Weekly Habits Widget (7-day check-in dot grid)
class HabitsWeeklyWidget : GlanceAppWidget() {
  override suspend fun provideGlance(context: Context, id: GlanceId) {
    val config = loadWidgetConfig(context, id, WidgetType.HABITS_WEEKLY)
    val style = resolveWidgetStyle(config, context.isSystemDark())
    val ep = widgetEntryPoint(context)
    val today = DayMath.todayEpochDay()
    val habits = ep.habitRepository().observeActiveHabits().firstOrNull().orEmpty().take(4)
    val logs = ep.habitRepository().observeLogsForDateRange(today - 6L, today).firstOrNull().orEmpty()

    provideContent {
      Column(
        modifier = GlanceModifier
          .fillMaxSize()
          .cornerRadius(style.cornerRadius)
          .background(style.bgColor)
          .padding(12.dp)
          .clickable(deepLinkAppAction(context, "HABITS"))
      ) {
        Text("Weekly Habits", style = TextStyle(color = ColorProvider(style.textColor), fontSize = style.titleSize, fontWeight = FontWeight.Bold))
        Spacer(GlanceModifier.height(6.dp))
        habits.forEach { habit ->
          Row(modifier = GlanceModifier.fillMaxWidth().padding(vertical = 3.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(habit.name, style = TextStyle(color = ColorProvider(style.textColor), fontSize = style.captionSize), modifier = GlanceModifier.width(90.dp), maxLines = 1)
            (0..6).forEach { off ->
              val d = today - (6 - off)
              val completed = logs.any { it.habitId == habit.id && it.epochDay == d && it.isCompleted }
              Box(modifier = GlanceModifier.defaultWeight(), contentAlignment = Alignment.Center) {
                Text(
                  text = if (completed) "●" else "○",
                  style = TextStyle(color = ColorProvider(if (completed) Color(0xFF10B981) else style.mutedTextColor), fontSize = style.bodySize)
                )
              }
            }
          }
        }
      }
    }
  }
}

class HabitsWeeklyWidgetReceiver : NyxGlanceAppWidgetReceiver() {
  override val glanceAppWidget: GlanceAppWidget = HabitsWeeklyWidget()
}

// 12. Habits — Monthly Heat Map Widget
class HabitsMonthlyHeatmapWidget : GlanceAppWidget() {
  override suspend fun provideGlance(context: Context, id: GlanceId) {
    val config = loadWidgetConfig(context, id, WidgetType.HABITS_MONTHLY_HEATMAP)
    val style = resolveWidgetStyle(config, context.isSystemDark())
    val ep = widgetEntryPoint(context)
    val today = DayMath.todayEpochDay()
    val habits = ep.habitRepository().observeActiveHabits().firstOrNull().orEmpty()
    val logs = ep.habitRepository().observeLogsForDateRange(today - 27L, today).firstOrNull().orEmpty()
    val total = habits.size.coerceAtLeast(1)

    provideContent {
      Column(
        modifier = GlanceModifier
          .fillMaxSize()
          .cornerRadius(style.cornerRadius)
          .background(style.bgColor)
          .padding(10.dp)
          .clickable(deepLinkAppAction(context, "HABITS"))
      ) {
        Text("Habit Heatmap (28d)", style = TextStyle(color = ColorProvider(style.textColor), fontSize = style.titleSize, fontWeight = FontWeight.Bold))
        Spacer(GlanceModifier.height(6.dp))
        (0..27).chunked(7).forEach { week ->
          Row(modifier = GlanceModifier.fillMaxWidth().padding(vertical = 2.dp)) {
            week.forEach { idx ->
              val d = today - (27 - idx)
              val done = logs.count { it.epochDay == d && it.isCompleted }
              val alpha = if (done == 0) 0.14f else (0.3f + (done.toFloat() / total) * 0.7f).coerceIn(0.3f, 1f)
              Box(
                modifier = GlanceModifier
                  .defaultWeight()
                  .height(16.dp)
                  .padding(2.dp)
                  .cornerRadius(style.cellCorner)
                  .background(Color(0xFF10B981).copy(alpha = alpha))
              ) {}
            }
          }
        }
      }
    }
  }
}

class HabitsMonthlyHeatmapWidgetReceiver : NyxGlanceAppWidgetReceiver() {
  override val glanceAppWidget: GlanceAppWidget = HabitsMonthlyHeatmapWidget()
}
