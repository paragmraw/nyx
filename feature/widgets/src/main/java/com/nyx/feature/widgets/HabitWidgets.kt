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
import androidx.glance.semantics.contentDescription
import androidx.glance.semantics.semantics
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
        if (habits.isEmpty()) {
          // A day with nothing scheduled used to render the heading and then a blank card.
          Text(
            text = "No habits scheduled today",
            style = TextStyle(color = ColorProvider(style.mutedTextColor), fontSize = style.bodySize)
          )
        }
        habits.forEach { habit ->
          val done = logs[habit.id]?.isCompleted == true
          Row(
            modifier = GlanceModifier
              .fillMaxWidth()
              .padding(vertical = 2.dp)
              .cornerRadius(style.rowCorner)
              .background(style.cardColor)
              // Trimmed from 6dp: the 48dp check-in target below sets the row height now, and the
              // padding on top of it only cost the widget a habit's worth of space.
              .padding(horizontal = 8.dp, vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically
          ) {
            Text(habit.name, style = TextStyle(color = ColorProvider(style.textColor), fontSize = style.bodySize), modifier = GlanceModifier.defaultWeight(), maxLines = 1)
            Box(
              modifier = GlanceModifier
                .size(style.minTouchTarget)
                .semantics { contentDescription = "Check in ${habit.name}" }
                .clickable(actionRunCallback<CheckInHabitAction>(actionParametersOf(HabitIdParamKey to habit.id))),
              contentAlignment = Alignment.Center
            ) {
              // The pill is ~22dp tall and its label ("Go" / "+1" / "✓") names nothing, so the
              // 48dp box is the target and the description above is the label.
              Box(
                modifier = GlanceModifier
                  .cornerRadius(style.rowCorner)
                  // The design system's "done" role, not a hard-coded #10B981: emerald on a white
                  // card sat at about 2.3:1 and belonged to no accent palette.
                  .background(if (done) style.doneColor else style.accentColor)
                  .padding(horizontal = 8.dp, vertical = 3.dp)
              ) {
                Text(
                  text = if (done) "✓" else if (habit.goalType == HabitGoalType.NUMERIC) "+1" else "Go",
                  // Derived from the fill instead of a hard-coded white: a pale custom accent, or
                  // the bright "done" green, left this label at ~2.6:1.
                  style = TextStyle(
                    color = ColorProvider(if (done) contentColorOn(style.doneColor) else style.onAccent),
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
        if (habits.isEmpty()) {
          // Same as the Today widget: a bare heading was all an unscheduled day produced.
          Text(
            text = "No habits scheduled today",
            style = TextStyle(color = ColorProvider(style.mutedTextColor), fontSize = style.bodySize)
          )
        }
        habits.forEach { habit ->
          Row(modifier = GlanceModifier.fillMaxWidth().padding(vertical = 3.dp), verticalAlignment = Alignment.CenterVertically) {
            // The name was a fixed 90dp column. In a 250dp widget that left about 19dp per day at
            // Large scale, so the dots clipped and the name fitted about five characters. Two
            // weighted halves — the name, then the seven dots — scale with the widget instead.
            Text(
              habit.name,
              style = TextStyle(color = ColorProvider(style.textColor), fontSize = style.captionSize),
              modifier = GlanceModifier.defaultWeight().padding(end = 4.dp),
              maxLines = 1
            )
            Row(modifier = GlanceModifier.defaultWeight(), verticalAlignment = Alignment.CenterVertically) {
              (0..6).forEach { off ->
                val d = today - (6 - off)
                val completed = logs.any { it.habitId == habit.id && it.epochDay == d && it.isCompleted }
                Box(modifier = GlanceModifier.defaultWeight(), contentAlignment = Alignment.Center) {
                  Text(
                    text = if (completed) "●" else "○",
                    style = TextStyle(color = ColorProvider(if (completed) style.doneColor else style.mutedTextColor), fontSize = style.bodySize)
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
          // 1dp instead of 2dp: the cells grew from 16dp to 20dp so the tick below fits, and the
          // tighter row keeps all four weeks inside the declared 140dp widget height.
          Row(modifier = GlanceModifier.fillMaxWidth().padding(vertical = 1.dp)) {
            week.forEach { idx ->
              val d = today - (27 - idx)
              val done = logs.count { it.epochDay == d && it.isCompleted }
              // Three discrete levels instead of one continuous ramp. Alpha carried the entire
              // value, and the 0.14 "empty" cell was invisible on both backgrounds. An empty day
              // now floors at 0.25 alpha behind a hairline ring and a full day is opaque with a
              // tick, so the level survives a greyscale or low-vision reading.
              val level = when {
                done == 0 -> 0
                done >= total -> 2
                else -> 1
              }
              val fill = when (level) {
                0 -> style.doneColor.copy(alpha = 0.25f)
                1 -> style.doneColor.copy(alpha = 0.6f)
                else -> style.doneColor
              }
              // Glance has no border modifier, so the hairline is a 1dp ring: an outer box in the
              // ring colour with the fill inset by the ring width. A full cell uses its own
              // colour for the ring, so the solid block reads as one shape.
              Box(
                modifier = GlanceModifier
                  .defaultWeight()
                  .height(20.dp)
                  .padding(2.dp)
                  .cornerRadius(style.cellCorner)
                  .background(if (level == 2) style.doneColor else style.hairlineColor)
                  .padding(1.dp),
                contentAlignment = Alignment.Center
              ) {
                Box(
                  modifier = GlanceModifier
                    .fillMaxSize()
                    .cornerRadius(style.cellCorner)
                    .background(fill),
                  contentAlignment = Alignment.Center
                ) {
                  if (level == 2) {
                    Text(
                      text = "✓",
                      style = TextStyle(color = ColorProvider(contentColorOn(style.doneColor)), fontSize = style.captionSize)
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

class HabitsMonthlyHeatmapWidgetReceiver : NyxGlanceAppWidgetReceiver() {
  override val glanceAppWidget: GlanceAppWidget = HabitsMonthlyHeatmapWidget()
}
