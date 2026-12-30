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
import androidx.glance.layout.width
import androidx.glance.semantics.contentDescription
import androidx.glance.semantics.semantics
import androidx.glance.text.FontWeight
import androidx.glance.text.Text
import androidx.glance.text.TextStyle
import androidx.glance.unit.ColorProvider
import com.nyx.core.domain.engine.DayMath
import com.nyx.core.domain.engine.FilterEvaluator
import com.nyx.core.domain.engine.HabitScheduling
import com.nyx.core.domain.model.CountdownDisplayUnit
import com.nyx.core.domain.model.CountdownMode
import com.nyx.core.domain.model.WidgetType
import kotlinx.coroutines.flow.firstOrNull
import kotlin.math.abs
import kotlin.math.round

// 13. Focus — Live Pomodoro Timer Widget
class FocusLivePomodoroWidget : GlanceAppWidget() {
  override suspend fun provideGlance(context: Context, id: GlanceId) {
    val config = loadWidgetConfig(context, id, WidgetType.FOCUS_LIVE_POMODORO)
    val style = resolveWidgetStyle(config, context.isSystemDark())
    // Reads the live session published by FocusTimerController. This used to be a literal
    // "25:00", so the widget advertised a timer it never actually displayed.
    val snapshot = widgetEntryPoint(context).focusWidgetSnapshotStore().snapshot.value
    // A Chronometer has no readable text of its own for a screen reader to summarise, so the
    // widget supplies the label that is announced in place of the ticking digits.
    val timerLabel = "Pomodoro timer, ${snapshot.statusLabel.lowercase()}, " +
      "%d:%02d remaining".format(snapshot.remainingSeconds / 60, snapshot.remainingSeconds % 60)

    provideContent {
      Column(
        modifier = GlanceModifier
          .fillMaxSize()
          .cornerRadius(style.cornerRadius)
          .background(style.bgColor)
          // Vertical padding trimmed from 12dp: caption + chronometer + caption + a 48dp pill
          // needs ~106dp, and the widget's declared height is 110dp. Raising minHeight instead
          // would round up to a third launcher row while targetCellHeight is 2.
          .padding(horizontal = 12.dp, vertical = 6.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalAlignment = Alignment.CenterVertically
      ) {
        Text(
          text = "POMODORO · ${snapshot.statusLabel}",
          style = TextStyle(color = ColorProvider(style.mutedTextColor), fontSize = style.captionSize, fontWeight = FontWeight.Bold)
        )
        Spacer(GlanceModifier.height(2.dp))
        // Ticks inside the launcher from a base timestamp, so the remaining time is correct at
        // every instant instead of only at the moment the service last pushed a snapshot.
        GlanceLiveTimer(
          remainingSeconds = snapshot.remainingSeconds,
          running = snapshot.isRunning && !snapshot.isPaused,
          color = style.accentColor,
          textSizeSp = style.titleSize.value,
          contentDescription = timerLabel
        )
        if (snapshot.linkedTaskTitle.isNotBlank()) {
          Spacer(GlanceModifier.height(2.dp))
          Text(
            text = snapshot.linkedTaskTitle,
            style = TextStyle(color = ColorProvider(style.mutedTextColor), fontSize = style.captionSize),
            maxLines = 1
          )
        }
        Spacer(GlanceModifier.height(4.dp))
        Row {
          Box(
            modifier = GlanceModifier
              // The pill was ~25dp tall and its "Start / Control" label was about 130dp wide at
              // Large scale — wider than the widget's 110dp minimum resize width. It is now a
              // 48dp target labelled with the verb alone, and the description says what it does.
              .height(style.minTouchTarget)
              .cornerRadius(style.chipCorner)
              .background(style.accentColor)
              .padding(horizontal = 16.dp)
              .semantics {
                contentDescription = if (snapshot.isRunning) "Open the running focus session" else "Start a focus session"
              }
              .clickable(deepLinkAppAction(context, "FOCUS", "START_FOCUS")),
            contentAlignment = Alignment.Center
          ) {
            Text(
              text = if (snapshot.isRunning) "Open" else "Start",
              style = TextStyle(color = ColorProvider(style.onAccent), fontSize = style.captionSize, fontWeight = FontWeight.Bold)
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
    // Day initials so each bar can be read without guessing, and so a bar can be announced as
    // "T: 40 minutes" rather than as a number with no context. 0 = Monday, the same week the
    // habit widgets use.
    val dayInitials = listOf("M", "T", "W", "T", "F", "S", "S")
    val buckets = (0..6).map { off ->
      val day = weekStartDay + off
      val dStart = DayMath.startOfEpochDay(day)
      val dEnd = DayMath.endOfEpochDay(day)
      val mins = sessions.filter { it.startMillis in dStart..dEnd }.sumOf { it.actualDurationSeconds + it.overtimeSeconds } / 60
      dayInitials[HabitScheduling.mondayBasedDayOfWeek(day)] to mins
    }
    val maxMin = (buckets.maxOfOrNull { it.second } ?: 30).coerceAtLeast(30)
    // "120m" in one of seven 33dp columns wraps at Large scale. Glance cannot measure the view it
    // is emitting (there is no widthIn, and LocalSize is not supplied to app widgets), so the fit
    // is calculated from the caption size and the launcher's font scale.
    val valueLabelsFit = style.captionFits(chars = 4, fontScale = context.resources.configuration.fontScale)

    provideContent {
      Column(
        modifier = GlanceModifier
          .fillMaxSize()
          .cornerRadius(style.cornerRadius)
          .background(style.bgColor)
          .padding(12.dp)
          .clickable(deepLinkAppAction(context, "FOCUS"))
      ) {
        Text("Weekly Focus (${buckets.sumOf { it.second }}m)", style = TextStyle(color = ColorProvider(style.textColor), fontSize = style.titleSize, fontWeight = FontWeight.Bold))
        Spacer(GlanceModifier.height(8.dp))
        Row(modifier = GlanceModifier.fillMaxSize(), verticalAlignment = Alignment.Bottom) {
          buckets.forEach { (dayInitial, mins) ->
            // A 0-minute day used to draw a visible 6dp bar, which was indistinguishable from a
            // day with a couple of minutes. It now draws a 2dp track that reads as "nothing".
            val barH = if (mins <= 0) 2 else ((mins.toFloat() / maxMin) * 52f).toInt().coerceIn(6, 52)
            Column(
              modifier = GlanceModifier.defaultWeight().semantics {
                contentDescription = "$dayInitial: $mins minutes focused"
              },
              horizontalAlignment = Alignment.CenterHorizontally
            ) {
              Box(
                modifier = GlanceModifier
                  .width(14.dp)
                  .height(barH.dp)
                  .cornerRadius(style.cellCorner)
                  .background(if (mins <= 0) style.hairlineColor else style.accentColor)
              ) {}
              Text(dayInitial, style = TextStyle(color = ColorProvider(style.mutedTextColor), fontSize = style.captionSize))
              if (valueLabelsFit) {
                Text("${mins}m", style = TextStyle(color = ColorProvider(style.mutedTextColor), fontSize = style.captionSize), maxLines = 1)
              }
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
            // Integer division showed "0mo" for a 29-day countdown and "0w" for 6 days.
            val amount = when (cd.displayUnit) {
              CountdownDisplayUnit.DAYS -> days
              CountdownDisplayUnit.WEEKS -> roundedCountdownUnit(days, 7)
              CountdownDisplayUnit.MONTHS -> roundedCountdownUnit(days, 30)
              CountdownDisplayUnit.YEARS -> roundedCountdownUnit(days, 365)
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
    // Six buttons in a 250dp bar gave each about 35dp: below the 48dp target and narrow enough
    // that "Habits" clipped. Four keeps every target at 55dp at the widget's declared minimum
    // width. The module ships no icon drawables, so each button keeps a short label and carries
    // its meaning in a semantics description instead.
    val buttons = listOf(
      QuickActionBarItem("Task", "Add a task", "TASKS", "QUICK_ADD"),
      QuickActionBarItem("Voice", "Add a task by voice", "TASKS", "VOICE_ADD"),
      QuickActionBarItem("Focus", "Start a focus session", "FOCUS", "START_FOCUS"),
      QuickActionBarItem("Habits", "Open today's habits", "HABITS", null)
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
        buttons.forEach { item ->
          Box(
            modifier = GlanceModifier
              .defaultWeight()
              .fillMaxSize()
              .padding(horizontal = 2.dp)
              .cornerRadius(style.chipCorner)
              .background(style.cardColor)
              .semantics { contentDescription = item.description }
              .clickable(deepLinkAppAction(context, item.route, item.action)),
            contentAlignment = Alignment.Center
          ) {
            Text(item.label, style = TextStyle(color = ColorProvider(style.textColor), fontSize = style.captionSize, fontWeight = FontWeight.Bold), maxLines = 1)
          }
        }
      }
    }
  }
}

class QuickActionsBarWidgetReceiver : NyxGlanceAppWidgetReceiver() {
  override val glanceAppWidget: GlanceAppWidget = QuickActionsBarWidget()
}

/** One button in the quick-actions bar: what it says, what it means, and where it goes. */
private data class QuickActionBarItem(
  val label: String,
  val description: String,
  val route: String,
  val action: String?
)

/**
 * Converts a day count to a coarser display unit.
 *
 * The plain integer division reported "0mo" for a 29-day countdown and "0w" for six days, so the
 * value is rounded to the nearest unit and never collapses to zero while days remain.
 */
private fun roundedCountdownUnit(days: Long, daysPerUnit: Int): Long {
  val units = round(days / daysPerUnit.toFloat()).toLong()
  return if (days > 0L) units.coerceAtLeast(1L) else units
}
