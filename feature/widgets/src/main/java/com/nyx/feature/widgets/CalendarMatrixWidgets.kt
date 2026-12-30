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
import androidx.glance.layout.fillMaxHeight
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
import com.nyx.core.database.mapper.toDomain
import com.nyx.core.domain.engine.FilterEvaluator
import com.nyx.core.domain.model.MatrixQuadrantIndex
import com.nyx.core.domain.model.SmartListType
import com.nyx.core.domain.model.WidgetType
import kotlinx.coroutines.flow.firstOrNull
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

// 5. Calendar — Today's Calendar Split Widget
class CalendarTodaySplitWidget : GlanceAppWidget() {
  override suspend fun provideGlance(context: Context, id: GlanceId) {
    val config = loadWidgetConfig(context, id, WidgetType.CALENDAR_TODAY_SPLIT)
    val style = resolveWidgetStyle(config, context.isSystemDark())
    val todayTasks = loadTasksForWidget(context, config).take(6)
    val cal = Calendar.getInstance()
    val monthLabel = SimpleDateFormat("MMM yyyy", Locale.getDefault()).format(cal.time)
    val dayNum = cal.get(Calendar.DAY_OF_MONTH).toString()
    val dayName = SimpleDateFormat("EEEE", Locale.getDefault()).format(cal.time)

    provideContent {
      Row(
        modifier = GlanceModifier
          .fillMaxSize()
          .cornerRadius(style.cornerRadius)
          .background(style.bgColor)
          .padding(10.dp)
      ) {
        Column(
          modifier = GlanceModifier
            // Was a fixed 106dp column with fillMaxHeight(). At 200% "December 2025" wrapped to
            // three lines inside it and clipped, and the fixed height contributed nothing. Glance
            // has no widthIn, so weighting the two columns is what lets the date card scale with
            // the widget instead of being pinned to a pixel width.
            .defaultWeight()
            .cornerRadius(style.chipCorner)
            .background(style.cardColor)
            .padding(8.dp)
            .clickable(deepLinkAppAction(context, "CALENDAR")),
          horizontalAlignment = Alignment.CenterHorizontally,
          verticalAlignment = Alignment.CenterVertically
        ) {
          Text(monthLabel, style = TextStyle(color = ColorProvider(style.accentColor), fontSize = style.captionSize, fontWeight = FontWeight.Bold), maxLines = 1)
          Text(dayNum, style = TextStyle(color = ColorProvider(style.textColor), fontSize = style.titleSize, fontWeight = FontWeight.Bold))
          Text(dayName, style = TextStyle(color = ColorProvider(style.mutedTextColor), fontSize = style.captionSize), maxLines = 1)
        }
        Spacer(GlanceModifier.width(8.dp))
        Column(modifier = GlanceModifier.defaultWeight().fillMaxHeight()) {
          Text("Today (${todayTasks.size})", style = TextStyle(color = ColorProvider(style.textColor), fontSize = style.titleSize, fontWeight = FontWeight.Bold))
          Spacer(GlanceModifier.height(4.dp))
          todayTasks.forEach { t ->
            // The row used to be a single-line Text whose tap target was the text itself, about
            // 22dp tall. Glance's Text has no overflow parameter, so the title is capped at one
            // line inside a 48dp target instead.
            Box(
              modifier = GlanceModifier
                .fillMaxWidth()
                .height(style.minTouchTarget)
                .semantics { contentDescription = "Complete ${t.title}" }
                .clickable(
                  actionRunCallback<ToggleTaskCompleteAction>(actionParametersOf(TaskIdParamKey to t.id))
                ),
              contentAlignment = Alignment.CenterStart
            ) {
              Text(
                text = "☐ ${t.title}",
                style = TextStyle(color = ColorProvider(style.textColor), fontSize = style.bodySize),
                maxLines = 1
              )
            }
          }
        }
      }
    }
  }
}

class CalendarTodaySplitWidgetReceiver : NyxGlanceAppWidgetReceiver() {
  override val glanceAppWidget: GlanceAppWidget = CalendarTodaySplitWidget()
}

// 6. Calendar — Daily / 3-Day Timeline Widget
class CalendarTimelineWidget : GlanceAppWidget() {
  override suspend fun provideGlance(context: Context, id: GlanceId) {
    val config = loadWidgetConfig(context, id, WidgetType.CALENDAR_TIMELINE)
    val style = resolveWidgetStyle(config, context.isSystemDark())
    val ep = widgetEntryPoint(context)
    val now = System.currentTimeMillis()
    val start = FilterEvaluator.startOfDay(now)
    val end = start + config.timelineDaysCount.coerceIn(1, 3) * 86_400_000L
    val tasks = ep.taskRepository().observeSmartList(SmartListType.NEXT_7_DAYS, now).firstOrNull().orEmpty()
      .filter { (it.startMillis ?: it.dueMillis) in start..end }
    val events = ep.calendarDao().observeEventsInRange(start, end).firstOrNull().orEmpty()
    val timeFmt = SimpleDateFormat("HH:mm", Locale.getDefault())

    provideContent {
      Column(
        modifier = GlanceModifier
          .fillMaxSize()
          .cornerRadius(style.cornerRadius)
          .background(style.bgColor)
          .padding(12.dp)
          .clickable(deepLinkAppAction(context, "CALENDAR"))
      ) {
        Text(
          text = if (config.timelineDaysCount > 1) "3-Day Timeline" else "Daily Timeline",
          style = TextStyle(color = ColorProvider(style.accentColor), fontSize = style.titleSize, fontWeight = FontWeight.Bold)
        )
        Spacer(GlanceModifier.height(6.dp))
        tasks.take(5).forEach { t ->
          val time = t.startMillis?.let { timeFmt.format(Date(it)) } ?: "All day"
          Text("$time • ${t.title}", style = TextStyle(color = ColorProvider(style.textColor), fontSize = style.bodySize), maxLines = 1)
        }
        events.take(3).forEach { e ->
          Text("${timeFmt.format(Date(e.startMillis))} • ${e.title}", style = TextStyle(color = ColorProvider(style.mutedTextColor), fontSize = style.captionSize), maxLines = 1)
        }
      }
    }
  }
}

class CalendarTimelineWidgetReceiver : NyxGlanceAppWidgetReceiver() {
  override val glanceAppWidget: GlanceAppWidget = CalendarTimelineWidget()
}

// 7. Calendar — Weekly View Widget
class CalendarWeeklyWidget : GlanceAppWidget() {
  override suspend fun provideGlance(context: Context, id: GlanceId) {
    val config = loadWidgetConfig(context, id, WidgetType.CALENDAR_WEEKLY)
    val style = resolveWidgetStyle(config, context.isSystemDark())
    val ep = widgetEntryPoint(context)
    val now = System.currentTimeMillis()
    val startOfToday = FilterEvaluator.startOfDay(now)
    // Anchor to the Monday of the current week. This used to be a rolling 7 days starting today,
    // which made the "This Week" title wrong.
    val dayOfWeek = Calendar.getInstance().apply { timeInMillis = startOfToday }.get(Calendar.DAY_OF_WEEK)
    val weekStart = startOfToday - ((dayOfWeek - Calendar.MONDAY + 7) % 7) * 86_400_000L
    val tasks = ep.taskRepository().observeSmartList(SmartListType.NEXT_7_DAYS, now).firstOrNull().orEmpty()
    val fmt = SimpleDateFormat("EEE", Locale.getDefault())
    // Seven columns of a 250dp widget leave about 32dp each, which is not enough for a 3-letter
    // day label plus 6dp of padding at Large scale. Glance cannot measure the view it emits (there
    // is no widthIn, and LocalSize is not supplied to the app-widget surface), so the fit is
    // calculated from the caption size and the launcher's font scale rather than measured.
    val dayLabelsFit = style.captionFits(chars = 3, fontScale = context.resources.configuration.fontScale)

    provideContent {
      Column(
        modifier = GlanceModifier
          .fillMaxSize()
          .cornerRadius(style.cornerRadius)
          .background(style.bgColor)
          .padding(10.dp)
          .clickable(deepLinkAppAction(context, "CALENDAR"))
      ) {
        Text("This Week", style = TextStyle(color = ColorProvider(style.textColor), fontSize = style.titleSize, fontWeight = FontWeight.Bold))
        Spacer(GlanceModifier.height(6.dp))
        Row(modifier = GlanceModifier.fillMaxSize()) {
          (0..6).forEach { offset ->
            val dayStart = weekStart + offset * 86_400_000L
            val dayEnd = FilterEvaluator.endOfDay(dayStart)
            val count = tasks.count { (it.startMillis ?: it.dueMillis) in dayStart..dayEnd }
            val label = fmt.format(Date(dayStart))
            Column(
              // The whole column carries the day and the count, so dropping the visible label when
              // the widget is narrow no longer drops the information.
              modifier = GlanceModifier.defaultWeight().padding(2.dp).semantics {
                contentDescription = "$label: $count ${if (count == 1) "task" else "tasks"}"
              },
              horizontalAlignment = Alignment.CenterHorizontally
            ) {
              if (dayLabelsFit) {
                Text(label, style = TextStyle(color = ColorProvider(style.mutedTextColor), fontSize = style.captionSize), maxLines = 1)
                Spacer(GlanceModifier.height(4.dp))
              }
              Box(
                modifier = GlanceModifier.cornerRadius(style.rowCorner).background(if (count > 0) style.accentColor else style.cardColor).padding(6.dp),
                contentAlignment = Alignment.Center
              ) {
                Text("$count", style = TextStyle(color = ColorProvider(if (count > 0) style.onAccent else style.textColor), fontSize = style.bodySize))
              }
            }
          }
        }
      }
    }
  }
}

class CalendarWeeklyWidgetReceiver : NyxGlanceAppWidgetReceiver() {
  override val glanceAppWidget: GlanceAppWidget = CalendarWeeklyWidget()
}

// 8. Calendar — Monthly Calendar Grid Widget
class CalendarMonthlyGridWidget : GlanceAppWidget() {
  override suspend fun provideGlance(context: Context, id: GlanceId) {
    val config = loadWidgetConfig(context, id, WidgetType.CALENDAR_MONTHLY_GRID)
    val style = resolveWidgetStyle(config, context.isSystemDark())
    val cal = Calendar.getInstance()
    val monthTitle = SimpleDateFormat("MMMM yyyy", Locale.getDefault()).format(cal.time)
    val daysInMonth = cal.getActualMaximum(Calendar.DAY_OF_MONTH)
    val todayDom = cal.get(Calendar.DAY_OF_MONTH)
    // Leading blanks so day 1 sits under its real weekday. Both the offset and the row count are
    // derived from the 1st of the month: using *today's* weekday shifted the whole grid by up to
    // six columns for the rest of the month.
    val firstOfMonth = (cal.clone() as Calendar).apply { set(Calendar.DAY_OF_MONTH, 1) }
    val firstOffset = (firstOfMonth.get(Calendar.DAY_OF_WEEK) - Calendar.MONDAY + 7) % 7
    val totalCells = ((firstOffset + daysInMonth + 6) / 7) * 7
    val monthRows = (0 until totalCells).chunked(7)

    provideContent {
      Column(
        modifier = GlanceModifier
          .fillMaxSize()
          .cornerRadius(style.cornerRadius)
          .background(style.bgColor)
          .padding(10.dp)
          .clickable(deepLinkAppAction(context, "CALENDAR"))
      ) {
        Row(modifier = GlanceModifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
          Text(monthTitle, style = TextStyle(color = ColorProvider(style.textColor), fontSize = style.titleSize, fontWeight = FontWeight.Bold), modifier = GlanceModifier.defaultWeight())
          Text("+", style = TextStyle(color = ColorProvider(style.accentColor), fontSize = style.titleSize, fontWeight = FontWeight.Bold), modifier = GlanceModifier.clickable(deepLinkAppAction(context, "TASKS", "QUICK_ADD")))
        }
        Spacer(GlanceModifier.height(6.dp))
        monthRows.forEach { week ->
          Row(modifier = GlanceModifier.fillMaxWidth().padding(vertical = 2.dp)) {
            week.forEach { cellIdx ->
              val d = cellIdx - firstOffset + 1
              if (d !in 1..daysInMonth) {
                Box(modifier = GlanceModifier.defaultWeight()) {}
                return@forEach
              }
              val isToday = d == todayDom
              // Today was signalled by the accent fill alone. The ring is a second, shape-based
              // channel, so the date still reads as "today" without comparing two hues. Glance has
              // no border modifier, so the ring is an outer box in the contrast colour with the
              // fill inset by its width.
              Box(
                modifier = GlanceModifier
                  .defaultWeight()
                  .cornerRadius(style.cellCorner)
                  .background(if (isToday) style.textColor else Color.Transparent)
                  .padding(if (isToday) 1.5.dp else 0.dp),
                contentAlignment = Alignment.Center
              ) {
                Box(
                  modifier = GlanceModifier
                    .fillMaxWidth()
                    .cornerRadius(style.cellCorner)
                    .background(if (isToday) style.accentColor else Color.Transparent)
                    .padding(vertical = 3.dp),
                  contentAlignment = Alignment.Center
                ) {
                  Text(
                    text = d.toString(),
                    style = TextStyle(
                      color = ColorProvider(if (isToday) style.onAccent else style.textColor),
                      fontSize = style.captionSize,
                      fontWeight = if (isToday) FontWeight.Bold else null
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
}

class CalendarMonthlyGridWidgetReceiver : NyxGlanceAppWidgetReceiver() {
  override val glanceAppWidget: GlanceAppWidget = CalendarMonthlyGridWidget()
}

// 9. Eisenhower Matrix Widget (2x2 Color-Coded Quadrant Grid)
class EisenhowerMatrixWidget : GlanceAppWidget() {
  override suspend fun provideGlance(context: Context, id: GlanceId) {
    val config = loadWidgetConfig(context, id, WidgetType.EISENHOWER_MATRIX)
    val style = resolveWidgetStyle(config, context.isSystemDark())
    val ep = widgetEntryPoint(context)
    val now = System.currentTimeMillis()
    val matrix = ep.filterMatrixDao().observeMatrixViews().firstOrNull().orEmpty().firstOrNull()?.toDomain()
    val allTasks = ep.taskRepository().observeSmartList(SmartListType.ALL, now).firstOrNull().orEmpty()
    val quadrants = matrix?.quadrants?.sortedBy { it.quadrant.position }.orEmpty()
    // Quadrant rule sets overlap by design (quad_2 is a superset of quad_1), so evaluating each
    // one independently rendered the same task in two quadrants. Assign exclusively instead.
    val assigned = ep.filterEvaluator().assignQuadrants(
      allTasks,
      quadrants.map { it.quadrant to it.ruleSet },
      now
    )

    provideContent {
      Column(
        modifier = GlanceModifier
          .fillMaxSize()
          .cornerRadius(style.cornerRadius)
          .background(style.bgColor)
          .padding(8.dp)
          .clickable(deepLinkAppAction(context, "MATRIX"))
      ) {
        if (quadrants.isEmpty()) {
          // No matrix configured: the grid used to render as a blank rectangle with no title and
          // nothing to explain the emptiness.
          Box(modifier = GlanceModifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Text(
              text = "No matrix yet — create one in Nyx",
              style = TextStyle(color = ColorProvider(style.mutedTextColor), fontSize = style.bodySize)
            )
          }
        }
        quadrants.chunked(2).forEach { pair ->
          Row(modifier = GlanceModifier.fillMaxWidth().defaultWeight()) {
            pair.forEach { q ->
              // The colour used to be picked from a positional list of four literals, so adding or
              // removing a quadrant shifted every colour by one, and hue was the only encoding.
              // It is now keyed off the quadrant itself (the same ramps as NyxSemanticColors) and
              // each cell is prefixed with a word that says which quadrant it is.
              val (qColor, qLabel) = when (q.quadrant) {
                MatrixQuadrantIndex.URGENT_IMPORTANT -> style.priorityHigh to "Do"
                MatrixQuadrantIndex.NOT_URGENT_IMPORTANT -> style.priorityMedium to "Plan"
                MatrixQuadrantIndex.URGENT_UNIMPORTANT -> style.priorityLow to "Delegate"
                MatrixQuadrantIndex.NOT_URGENT_UNIMPORTANT -> style.doneColor to "Drop"
              }
              val matches = assigned[q.quadrant].orEmpty().take(3)
              Column(
                modifier = GlanceModifier
                  .defaultWeight()
                  .fillMaxHeight()
                  .padding(3.dp)
                  .cornerRadius(style.chipCorner)
                  .background(style.cardColor)
                  .padding(6.dp)
              ) {
                Text("$qLabel · ${q.subtitle.ifBlank { q.title }}", style = TextStyle(color = ColorProvider(qColor), fontSize = style.captionSize, fontWeight = FontWeight.Bold), maxLines = 1)
                matches.forEach { t ->
                  // Was a single-line Text whose tap target was the text itself (about 22dp).
                  Box(
                    modifier = GlanceModifier
                      .fillMaxWidth()
                      .height(style.minTouchTarget)
                      .semantics { contentDescription = "Complete ${t.title}" }
                      .clickable(
                        actionRunCallback<ToggleTaskCompleteAction>(actionParametersOf(TaskIdParamKey to t.id))
                      ),
                    contentAlignment = Alignment.CenterStart
                  ) {
                    Text(
                      text = "☐ ${t.title}",
                      style = TextStyle(color = ColorProvider(style.textColor), fontSize = style.captionSize),
                      maxLines = 1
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

class EisenhowerMatrixWidgetReceiver : NyxGlanceAppWidgetReceiver() {
  override val glanceAppWidget: GlanceAppWidget = EisenhowerMatrixWidget()
}
