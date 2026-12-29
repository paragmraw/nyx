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
import androidx.glance.text.FontWeight
import androidx.glance.text.Text
import androidx.glance.text.TextStyle
import androidx.glance.unit.ColorProvider
import com.nyx.core.database.mapper.toDomain
import com.nyx.core.domain.engine.FilterEvaluator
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
            .width(106.dp)
            .fillMaxHeight()
            .cornerRadius(style.chipCorner)
            .background(style.cardColor)
            .padding(8.dp)
            .clickable(deepLinkAppAction(context, "CALENDAR")),
          horizontalAlignment = Alignment.CenterHorizontally,
          verticalAlignment = Alignment.CenterVertically
        ) {
          Text(monthLabel, style = TextStyle(color = ColorProvider(style.accentColor), fontSize = style.captionSize, fontWeight = FontWeight.Bold))
          Text(dayNum, style = TextStyle(color = ColorProvider(style.textColor), fontSize = style.titleSize, fontWeight = FontWeight.Bold))
          Text(dayName, style = TextStyle(color = ColorProvider(style.mutedTextColor), fontSize = style.captionSize))
        }
        Spacer(GlanceModifier.width(8.dp))
        Column(modifier = GlanceModifier.defaultWeight().fillMaxHeight()) {
          Text("Today (${todayTasks.size})", style = TextStyle(color = ColorProvider(style.textColor), fontSize = style.titleSize, fontWeight = FontWeight.Bold))
          Spacer(GlanceModifier.height(4.dp))
          todayTasks.forEach { t ->
            Text(
              text = "☐ ${t.title}",
              style = TextStyle(color = ColorProvider(style.textColor), fontSize = style.bodySize),
              maxLines = 1,
              modifier = GlanceModifier.padding(vertical = 2.dp).clickable(
                actionRunCallback<ToggleTaskCompleteAction>(actionParametersOf(TaskIdParamKey to t.id))
              )
            )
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
            Column(
              modifier = GlanceModifier.defaultWeight().padding(2.dp),
              horizontalAlignment = Alignment.CenterHorizontally
            ) {
              Text(fmt.format(Date(dayStart)), style = TextStyle(color = ColorProvider(style.mutedTextColor), fontSize = style.captionSize))
              Spacer(GlanceModifier.height(4.dp))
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
              Box(
                modifier = GlanceModifier
                  .defaultWeight()
                  .cornerRadius(style.cellCorner)
                  .background(if (d == todayDom) style.accentColor else Color.Transparent)
                  .padding(vertical = 3.dp),
                contentAlignment = Alignment.Center
              ) {
                Text(
                  text = d.toString(),
                  style = TextStyle(color = ColorProvider(if (d == todayDom) style.onAccent else style.textColor), fontSize = style.captionSize)
                )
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
    val qColors = listOf(Color(0xFFEF4444), Color(0xFFF59E0B), Color(0xFF3B82F6), Color(0xFF10B981))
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
        quadrants.chunked(2).forEachIndexed { rowIdx, pair ->
          Row(modifier = GlanceModifier.fillMaxWidth().defaultWeight()) {
            pair.forEachIndexed { colIdx, q ->
              val qColor = qColors.getOrElse(rowIdx * 2 + colIdx) { style.accentColor }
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
                Text(q.subtitle.ifBlank { q.title }, style = TextStyle(color = ColorProvider(qColor), fontSize = style.captionSize, fontWeight = FontWeight.Bold), maxLines = 1)
                matches.forEach { t ->
                  Text(
                    text = "☐ ${t.title}",
                    style = TextStyle(color = ColorProvider(style.textColor), fontSize = style.captionSize),
                    maxLines = 1,
                    modifier = GlanceModifier.clickable(
                      actionRunCallback<ToggleTaskCompleteAction>(actionParametersOf(TaskIdParamKey to t.id))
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

class EisenhowerMatrixWidgetReceiver : NyxGlanceAppWidgetReceiver() {
  override val glanceAppWidget: GlanceAppWidget = EisenhowerMatrixWidget()
}
