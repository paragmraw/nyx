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
import com.nyx.core.domain.engine.FilterEvaluator
import com.nyx.core.domain.model.CountdownDisplayUnit
import com.nyx.core.domain.model.CountdownMode
import com.nyx.core.domain.model.WidgetType
import kotlinx.coroutines.flow.firstOrNull
import kotlin.math.abs

// 13. Focus — Live Pomodoro Timer Widget
class FocusLivePomodoroWidget : GlanceAppWidget() {
  override suspend fun provideGlance(context: Context, id: GlanceId) {
    val config = loadWidgetConfig(context, id, WidgetType.FOCUS_LIVE_POMODORO)
    val style = resolveWidgetStyle(config, context.isSystemDark())
    // Reads the live session published by FocusTimerController. This used to be a literal
    // "25:00", so the widget advertised a timer it never actually displayed.
    val snapshot = widgetEntryPoint(context).focusWidgetSnapshotStore().snapshot.value

    provideContent {
      Column(
        modifier = GlanceModifier
          .fillMaxSize()
          .cornerRadius(style.cornerRadius)
          .background(style.bgColor)
          .padding(12.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalAlignment = Alignment.CenterVertically
      ) {
        Text(
          text = "POMODORO · ${snapshot.statusLabel}",
          style = TextStyle(color = ColorProvider(style.mutedTextColor), fontSize = style.captionSize, fontWeight = FontWeight.Bold)
        )
        Spacer(GlanceModifier.height(4.dp))
        // Ticks inside the launcher from a base timestamp, so the remaining time is correct at
        // every instant instead of only at the moment the service last pushed a snapshot.
        GlanceLiveTimer(
          remainingSeconds = snapshot.remainingSeconds,
          running = snapshot.isRunning && !snapshot.isPaused,
          color = style.accentColor,
          textSizeSp = style.titleSize.value
        )
        if (snapshot.linkedTaskTitle.isNotBlank()) {
          Spacer(GlanceModifier.height(2.dp))
          Text(
            text = snapshot.linkedTaskTitle,
            style = TextStyle(color = ColorProvider(style.mutedTextColor), fontSize = style.captionSize),
            maxLines = 1
          )
        }
        Spacer(GlanceModifier.height(8.dp))
        Row {
          Box(
            modifier = GlanceModifier
              .cornerRadius(style.chipCorner)
              .background(style.accentColor)
              .padding(horizontal = 12.dp, vertical = 6.dp)
              .clickable(deepLinkAppAction(context, "FOCUS", "START_FOCUS"))
          ) {
            Text(
              text = if (snapshot.isRunning) "Open" else "Start / Control",
              style = TextStyle(color = ColorProvider(Color.White), fontSize = style.captionSize, fontWeight = FontWeight.Bold)
            )
          }
        }
      }
    }
  }
}

class FocusLivePomodoroWidgetReceiver : NyxGlanceAppWidgetReceiver() {
  override val glanceAppWidget: GlanceAppWidget = FocusLivePomodoroWidget()
}

// 14. Focus — Today Focus Summary Widget
class FocusTodaySummaryWidget : GlanceAppWidget() {
  override suspend fun provideGlance(context: Context, id: GlanceId) {
    val config = loadWidgetConfig(context, id, WidgetType.FOCUS_TODAY_SUMMARY)
    val style = resolveWidgetStyle(config, context.isSystemDark())
    val ep = widgetEntryPoint(context)
    val now = System.currentTimeMillis()
    val start = FilterEvaluator.startOfDay(now)
    val sessions = ep.focusDao().observeSessionsInRange(start, now).firstOrNull().orEmpty()
    val totalMin = sessions.sumOf { it.actualDurationSeconds + it.overtimeSeconds } / 60

    provideContent {
      Column(
        modifier = GlanceModifier
          .fillMaxSize()
          .cornerRadius(style.cornerRadius)
          .background(style.bgColor)
          .padding(12.dp)
          .clickable(deepLinkAppAction(context, "FOCUS")),
        verticalAlignment = Alignment.CenterVertically
      ) {
        Text("TODAY FOCUS", style = TextStyle(color = ColorProvider(style.mutedTextColor), fontSize = style.captionSize, fontWeight = FontWeight.Bold))
        Spacer(GlanceModifier.height(6.dp))
        Text("${totalMin}m", style = TextStyle(color = ColorProvider(style.accentColor), fontSize = style.titleSize, fontWeight = FontWeight.Bold))
        Text("${sessions.size} Pomodoros completed", style = TextStyle(color = ColorProvider(style.textColor), fontSize = style.captionSize))
      }
    }
  }
}

class FocusTodaySummaryWidgetReceiver : NyxGlanceAppWidgetReceiver() {
  override val glanceAppWidget: GlanceAppWidget = FocusTodaySummaryWidget()
}

// 15. Focus — Weekly Focus Distribution Widget
class FocusWeeklyDistributionWidget : GlanceAppWidget() {
  override suspend fun provideGlance(context: Context, id: GlanceId) {
    val config = loadWidgetConfig(context, id, WidgetType.FOCUS_WEEKLY_DISTRIBUTION)
    val style = resolveWidgetStyle(config, context.isSystemDark())
    val ep = widgetEntryPoint(context)
    val now = System.currentTimeMillis()
    // DST-correct local day boundaries: adding a literal 24h to a start-of-day shifted the
    // buckets by an hour (and dropped the last hour of a 25-hour day) twice a year.
    val weekStartDay = DayMath.epochDay(now) - 6
    val weekStart = DayMath.startOfEpochDay(weekStartDay)
    val sessions = ep.focusDao().observeSessionsInRange(weekStart, now).firstOrNull().orEmpty()
    val buckets = (0..6).map { off ->
      val dStart = DayMath.startOfEpochDay(weekStartDay + off)
      val dEnd = DayMath.endOfEpochDay(weekStartDay + off)
      sessions.filter { it.startMillis in dStart..dEnd }.sumOf { it.actualDurationSeconds + it.overtimeSeconds } / 60
    }
    val maxMin = (buckets.maxOrNull() ?: 30).coerceAtLeast(30)

    provideContent {
      Column(
        modifier = GlanceModifier
          .fillMaxSize()
          .cornerRadius(style.cornerRadius)
          .background(style.bgColor)
          .padding(12.dp)
          .clickable(deepLinkAppAction(context, "FOCUS"))
      ) {
        Text("Weekly Focus (${buckets.sum()}m)", style = TextStyle(color = ColorProvider(style.textColor), fontSize = style.titleSize, fontWeight = FontWeight.Bold))
        Spacer(GlanceModifier.height(8.dp))
        Row(modifier = GlanceModifier.fillMaxSize(), verticalAlignment = Alignment.Bottom) {
          buckets.forEach { mins ->
            val barH = ((mins.toFloat() / maxMin) * 52f).toInt().coerceIn(6, 52)
            Column(modifier = GlanceModifier.defaultWeight(), horizontalAlignment = Alignment.CenterHorizontally) {
              Box(modifier = GlanceModifier.width(14.dp).height(barH.dp).cornerRadius(style.cellCorner).background(style.accentColor)) {}
              Text("${mins}m", style = TextStyle(color = ColorProvider(style.mutedTextColor), fontSize = style.captionSize))
            }
          }
        }
      }
    }
  }
}

class FocusWeeklyDistributionWidgetReceiver : NyxGlanceAppWidgetReceiver() {
  override val glanceAppWidget: GlanceAppWidget = FocusWeeklyDistributionWidget()
}

// 16. Countdown Widget
class CountdownWidget : GlanceAppWidget() {
  override suspend fun provideGlance(context: Context, id: GlanceId) {
    val config = loadWidgetConfig(context, id, WidgetType.COUNTDOWN)
    val style = resolveWidgetStyle(config, context.isSystemDark())
    val ep = widgetEntryPoint(context)
    val pinned = ep.countdownRepository().observeCountdowns().firstOrNull().orEmpty().take(3)

    provideContent {
      Column(
        modifier = GlanceModifier
          .fillMaxSize()
          .cornerRadius(style.cornerRadius)
          .background(style.bgColor)
          .padding(12.dp)
          .clickable(deepLinkAppAction(context, "COUNTDOWN"))
      ) {
        Text("COUNTDOWNS", style = TextStyle(color = ColorProvider(style.mutedTextColor), fontSize = style.captionSize, fontWeight = FontWeight.Bold))
        Spacer(GlanceModifier.height(6.dp))
        if (pinned.isEmpty()) {
          Text("Pin a countdown in Nyx", style = TextStyle(color = ColorProvider(style.textColor), fontSize = style.bodySize))
        } else {
          pinned.forEach { cd ->
            // Ceil: flooring showed "0d" the instant a 1-day countdown was created.
            val diff = Math.floorDiv(
              cd.targetEpochMillis - System.currentTimeMillis() + 86_399_999L,
              86_400_000L
            )
            val days = if (cd.mode == CountdownMode.COUNT_UP) abs(diff) else diff
            // The tap action cycles displayUnit but the value was hardcoded to days, so tapping
            // appeared to do nothing.
            val amount = when (cd.displayUnit) {
              CountdownDisplayUnit.DAYS -> days
              CountdownDisplayUnit.WEEKS -> days / 7
              CountdownDisplayUnit.MONTHS -> days / 30
              CountdownDisplayUnit.YEARS -> days / 365
            }
            val suffix = when (cd.displayUnit) {
              CountdownDisplayUnit.DAYS -> "d"
              CountdownDisplayUnit.WEEKS -> "w"
              CountdownDisplayUnit.MONTHS -> "mo"
              CountdownDisplayUnit.YEARS -> "y"
            }
            Row(
              modifier = GlanceModifier
                .fillMaxWidth()
                .padding(vertical = 3.dp)
                .cornerRadius(style.rowCorner)
                .background(style.cardColor)
                .padding(8.dp)
                .clickable(actionRunCallback<CycleCountdownUnitAction>(actionParametersOf(CountdownIdParamKey to cd.id))),
              verticalAlignment = Alignment.CenterVertically
            ) {
              Text(cd.title, style = TextStyle(color = ColorProvider(style.textColor), fontSize = style.bodySize), modifier = GlanceModifier.defaultWeight(), maxLines = 1)
              Text("$amount$suffix", style = TextStyle(color = ColorProvider(style.accentColor), fontSize = style.titleSize, fontWeight = FontWeight.Bold))
            }
          }
        }
      }
    }
  }
}

class CountdownWidgetReceiver : NyxGlanceAppWidgetReceiver() {
  override val glanceAppWidget: GlanceAppWidget = CountdownWidget()
}

// 17. Quick Actions / Assistant Bar Widget (4x1)
class QuickActionsBarWidget : GlanceAppWidget() {
  override suspend fun provideGlance(context: Context, id: GlanceId) {
    val config = loadWidgetConfig(context, id, WidgetType.QUICK_ACTIONS_BAR)
    val style = resolveWidgetStyle(config, context.isSystemDark())
    val buttons = listOf(
      Triple("+Task", "TASKS", "QUICK_ADD"),
      Triple("Voice", "TASKS", "VOICE_ADD"),
      Triple("Focus", "FOCUS", "START_FOCUS"),
      Triple("Habits", "HABITS", null),
      Triple("Days", "COUNTDOWN", null),
      Triple("AI", "ASSISTANT", null)
    )

    provideContent {
      Row(
        modifier = GlanceModifier
          .fillMaxSize()
          .cornerRadius(style.cornerRadius)
          .background(style.bgColor)
          .padding(horizontal = 6.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically
      ) {
        buttons.forEach { (label, route, action) ->
          Box(
            modifier = GlanceModifier
              .defaultWeight()
              .fillMaxSize()
              .padding(horizontal = 2.dp)
              .cornerRadius(style.chipCorner)
              .background(style.cardColor)
              .clickable(deepLinkAppAction(context, route, action)),
            contentAlignment = Alignment.Center
          ) {
            Text(label, style = TextStyle(color = ColorProvider(style.textColor), fontSize = style.captionSize, fontWeight = FontWeight.Bold), maxLines = 1)
          }
        }
      }
    }
  }
}

class QuickActionsBarWidgetReceiver : NyxGlanceAppWidgetReceiver() {
  override val glanceAppWidget: GlanceAppWidget = QuickActionsBarWidget()
}
