package com.nyx.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.nyx.core.database.dao.FocusDao
import com.nyx.core.database.dao.HabitDao
import com.nyx.core.database.dao.TaskDao
import com.nyx.core.database.mapper.toDomain
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.LocalFireDepartment
import androidx.compose.material.icons.rounded.Timer
import androidx.compose.material.icons.rounded.Verified
import com.nyx.core.designsystem.components.NyxMetricPill
import com.nyx.core.designsystem.components.NyxSectionHeader
import com.nyx.core.designsystem.components.NyxSurfaceCard
import com.nyx.core.designsystem.theme.NyxRadius
import com.nyx.core.designsystem.theme.rememberGrowProgress
import com.nyx.core.domain.engine.DayMath
import com.nyx.core.domain.model.TaskStatus
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.stateIn
import java.util.TimeZone
import javax.inject.Inject

data class AnalyticsUiState(
  val achievementScore: Int = 0,
  val level: Int = 1,
  val rankTitle: String = "Apprentice",
  val levelProgress: Float = 0f,
  val completedTasks30d: Int = 0,
  val onTimeCompletionRate: Int? = null,
  val focusMinutes7d: Int = 0,
  val habitCheckIns7d: Int = 0,
  val dailyCompletions30d: List<Int> = List(30) { 0 },
  val dailyFocusMinutes7d: List<Int> = List(7) { 0 },
  val listWorkload: List<Pair<String, Int>> = emptyList(),
  val tagWorkload: List<Pair<String, Int>> = emptyList()
)

@HiltViewModel
class AnalyticsViewModel @Inject constructor(
  private val taskDao: TaskDao,
  private val focusDao: FocusDao,
  private val habitDao: HabitDao
) : ViewModel() {

  /**
   * Emits now and again at every local midnight. The day windows used to be captured once when
   * the ViewModel was created, so an Analytics screen left open past midnight kept yesterday's
   * "today" and "last 7 days" buckets until the process restarted.
   */
  private val dayTick: Flow<Unit> = flow {
    while (true) {
      emit(Unit)
      val zone = TimeZone.getDefault()
      val now = System.currentTimeMillis()
      val nextMidnight = DayMath.startOfEpochDay(DayMath.epochDay(now, zone) + 1, zone)
      delay((nextMidnight - now).coerceAtLeast(1_000L))
    }
  }

  @OptIn(ExperimentalCoroutinesApi::class)
  val uiState: StateFlow<AnalyticsUiState> = dayTick
    .flatMapLatest { analyticsFlow() }
    .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), AnalyticsUiState())

  private fun analyticsFlow(): Flow<AnalyticsUiState> {
    val now = System.currentTimeMillis()
    val todayEpochDay = DayMath.epochDay(now)
    return combine(
      taskDao.observeTasksByStatus(TaskStatus.COMPLETED),
      taskDao.observeAllActiveTasks(),
      taskDao.observeLists(),
      focusDao.observeSessionsInRange(
        DayMath.startOfEpochDay(todayEpochDay - 6L),
        DayMath.endOfEpochDay(todayEpochDay)
      ),
      habitDao.observeLogsInRange(todayEpochDay - 6L, todayEpochDay)
    ) { completedEntities, activeEntities, listEntities, focusEntities, habitLogEntities ->
      val completed = completedEntities.map { it.toDomain() }
      val active = activeEntities.map { it.toDomain() }
      val listNames = listEntities.associate { it.id to it.name }

      // Single pass per series: these used to rescan the whole completed-task and focus tables
      // 30 and 7 times respectively on every database change.
      val completionsByDay = HashMap<Long, Int>()
      completed.forEach { task ->
        val completedAt = task.completedAtMillis ?: return@forEach
        val day = DayMath.epochDay(completedAt)
        if (day in (todayEpochDay - 29)..todayEpochDay) {
          completionsByDay[day] = (completionsByDay[day] ?: 0) + 1
        }
      }
      val daily30 = (29 downTo 0).map { back -> completionsByDay[todayEpochDay - back] ?: 0 }

      val focusMillisByDay = HashMap<Long, Int>()
      focusEntities.forEach { session ->
        val day = DayMath.epochDay(session.startMillis)
        if (day in (todayEpochDay - 6)..todayEpochDay) {
          focusMillisByDay[day] = (focusMillisByDay[day] ?: 0) +
            (session.actualDurationSeconds + session.overtimeSeconds)
        }
      }
      val dailyFocus7 = (6 downTo 0).map { back -> (focusMillisByDay[todayEpochDay - back] ?: 0) / 60 }

      val completed30d = daily30.sum()
      val withDue = completed.filter { it.dueMillis != null && it.completedAtMillis != null }
      val onTime = withDue.count { (it.completedAtMillis ?: Long.MAX_VALUE) <= (it.dueMillis ?: 0L) + 86_400_000L }
      // With nothing completed *and* due there is no rate to report. Defaulting to 100% claimed a
      // perfect record the user had not earned.
      val onTimeRate = if (withDue.isEmpty()) null else (onTime * 100) / withDue.size
      val focusMin7d = dailyFocus7.sum()
    val habitDone7d = habitLogEntities.count { it.isCompleted }

    // Achievement score calculation
    val score = (completed.size * 25) + (onTime * 10) + (focusMin7d * 2) + (habitDone7d * 15)
    val level = (score / 250) + 1
    val progress = (score % 250) / 250f
    val rank = when {
      level >= 20 -> "Grandmaster"
      level >= 12 -> "Master Planner"
      level >= 6 -> "Flow Architect"
      level >= 3 -> "Craftsman"
      else -> "Apprentice"
    }

    val allCombined = active + completed
    val byList = allCombined.groupBy { it.listId?.let { id -> listNames[id] } ?: "Inbox" }
      .mapValues { it.value.size }
      .entries.sortedByDescending { it.value }.take(5).map { it.key to it.value }

    val byTag = allCombined.flatMap { it.tags }
      .groupBy { it.name }
      .mapValues { it.value.size }
      .entries.sortedByDescending { it.value }.take(5).map { "#${it.key}" to it.value }

    AnalyticsUiState(
      achievementScore = score,
      level = level,
      rankTitle = rank,
      levelProgress = progress,
      completedTasks30d = completed30d,
      onTimeCompletionRate = onTimeRate,
      focusMinutes7d = focusMin7d,
      habitCheckIns7d = habitDone7d,
      dailyCompletions30d = daily30,
      dailyFocusMinutes7d = dailyFocus7,
      listWorkload = byList,
      tagWorkload = byTag
    )
    }
  }
}

@Composable
fun AnalyticsScreen(
  modifier: Modifier = Modifier,
  viewModel: AnalyticsViewModel = hiltViewModel()
) {
  val state by viewModel.uiState.collectAsStateWithLifecycle()
  val primaryColor = MaterialTheme.colorScheme.primary
  val secondaryColor = MaterialTheme.colorScheme.tertiary
  val trackColor = MaterialTheme.colorScheme.surfaceContainerHighest

  LazyColumn(
    modifier = modifier
      .fillMaxSize()
      .wrapContentWidth(Alignment.CenterHorizontally)
      .widthIn(max = 720.dp)
      .testTag("analytics_screen"),
    contentPadding = PaddingValues(16.dp),
    verticalArrangement = Arrangement.spacedBy(16.dp)
  ) {
    // Achievement Score & Level Card
    item {
      NyxSurfaceCard(modifier = Modifier.fillMaxWidth()) {
        Row(
          modifier = Modifier.fillMaxWidth(),
          horizontalArrangement = Arrangement.SpaceBetween,
          verticalAlignment = Alignment.CenterVertically
        ) {
          Column {
            Text(
              text = "LEVEL ${state.level} • ${state.rankTitle.uppercase()}",
              style = MaterialTheme.typography.labelMedium,
              color = MaterialTheme.colorScheme.primary
            )
            Text(
              text = "${state.achievementScore} pts",
              style = MaterialTheme.typography.displaySmall
            )
          }
          NyxMetricPill(
            label = "On-Time",
            value = state.onTimeCompletionRate?.let { "$it%" } ?: "—",
            icon = Icons.Rounded.Verified
          )
        }
        Spacer(Modifier.height(10.dp))
        LinearProgressIndicator(
          progress = { state.levelProgress },
          modifier = Modifier.fillMaxWidth().height(8.dp),
          strokeCap = StrokeCap.Round,
          // M3 draws a full-width track, which at 0 points read as a completed bar.
          trackColor = MaterialTheme.colorScheme.surfaceVariant
        )
        Spacer(Modifier.height(6.dp))
        Text(
          text = "Earn points by finishing tasks on time, focusing, and checking in on habits.",
          style = MaterialTheme.typography.bodySmall,
          color = MaterialTheme.colorScheme.onSurfaceVariant
        )
      }
    }

    // KPI Summary Row
    item {
      Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(10.dp)
      ) {
        NyxMetricPill(
          label = "30d Tasks",
          value = "${state.completedTasks30d}",
          icon = Icons.Rounded.CheckCircle,
          modifier = Modifier.weight(1f)
        )
        NyxMetricPill(
          label = "7d Focus",
          value = "${state.focusMinutes7d}m",
          icon = Icons.Rounded.Timer,
          modifier = Modifier.weight(1f)
        )
        NyxMetricPill(
          label = "7d Habits",
          value = "${state.habitCheckIns7d}",
          icon = Icons.Rounded.LocalFireDepartment,
          modifier = Modifier.weight(1f)
        )
      }
    }

    // 30-Day Task Completion Bar Chart
    item {
      NyxSectionHeader(
        title = "30-Day Task Completion Trend",
        subtitle = "Daily completed tasks over the past month"
      )
      Spacer(Modifier.height(8.dp))
      NyxSurfaceCard(modifier = Modifier.fillMaxWidth()) {
        val maxVal = (state.dailyCompletions30d.maxOrNull() ?: 1).coerceAtLeast(1)
        if (state.dailyCompletions30d.none { it > 0 }) {
          ChartEmptyState(
            message = "No completions in the last 30 days yet. Finish a task to start your trend.",
            testTag = "analytics_30d_chart"
          )
        } else {
          val grow = rememberGrowProgress()
          Canvas(
            modifier = Modifier
              .fillMaxWidth()
              .height(140.dp)
              .testTag("analytics_30d_chart")
          ) {
          val count = state.dailyCompletions30d.size
          val gap = 4.dp.toPx()
          val barWidth = ((size.width - gap * (count - 1)) / count).coerceAtLeast(2f)
          state.dailyCompletions30d.forEachIndexed { idx, value ->
            val ratio = value.toFloat() / maxVal
            val barH = (size.height * ratio).coerceAtLeast(if (value > 0) 8f else 3f) * grow
            val left = idx * (barWidth + gap)
            drawRoundRect(
              color = if (value > 0) primaryColor else trackColor,
              topLeft = Offset(left, size.height - barH),
              size = Size(barWidth, barH),
              cornerRadius = CornerRadius(minOf(barWidth / 2f, NyxRadius.cell.toPx()))
            )
          }
          }
        }
      }
    }

    // 7-Day Focus Trend Chart
    item {
      NyxSectionHeader(
        title = "7-Day Focus Minutes",
        subtitle = "Deep work & Pomodoro duration distribution"
      )
      Spacer(Modifier.height(8.dp))
      NyxSurfaceCard(modifier = Modifier.fillMaxWidth()) {
        val maxFocus = (state.dailyFocusMinutes7d.maxOrNull() ?: 30).coerceAtLeast(30)
        if (state.dailyFocusMinutes7d.none { it > 0 }) {
          ChartEmptyState(
            message = "No focus sessions logged this week. Start a timer to see your rhythm.",
            testTag = "analytics_focus_7d_chart"
          )
        } else {
          val grow = rememberGrowProgress()
          Canvas(
            modifier = Modifier
              .fillMaxWidth()
              .height(120.dp)
              .testTag("analytics_focus_7d_chart")
          ) {
          val count = state.dailyFocusMinutes7d.size
          val gap = 12.dp.toPx()
          val barWidth = ((size.width - gap * (count - 1)) / count).coerceAtLeast(8f)
          state.dailyFocusMinutes7d.forEachIndexed { idx, mins ->
            val ratio = mins.toFloat() / maxFocus
            val barH = (size.height * ratio).coerceAtLeast(6f) * grow
            val left = idx * (barWidth + gap)
            drawRoundRect(
              color = if (mins > 0) secondaryColor else trackColor,
              topLeft = Offset(left, size.height - barH),
              size = Size(barWidth, barH),
              cornerRadius = CornerRadius(minOf(barWidth / 2f, NyxRadius.cell.toPx()))
            )
          }
          }
        }
      }
    }

    // Breakdown by List & Tag
    item {
      NyxSectionHeader(
        title = "Workload Breakdown",
        subtitle = "Distribution across your Lists and Tags"
      )
      Spacer(Modifier.height(8.dp))
      Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(12.dp)
      ) {
        NyxSurfaceCard(modifier = Modifier.weight(1f)) {
          Text("By List", style = MaterialTheme.typography.titleSmall)
          Spacer(Modifier.height(8.dp))
          if (state.listWorkload.isEmpty()) {
            Text("No tasks yet", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
          } else {
            state.listWorkload.forEach { (name, count) ->
              Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text(name, style = MaterialTheme.typography.bodySmall)
                Text("$count", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
              }
              Spacer(Modifier.height(4.dp))
            }
          }
        }
        NyxSurfaceCard(modifier = Modifier.weight(1f)) {
          Text("By Tag", style = MaterialTheme.typography.titleSmall)
          Spacer(Modifier.height(8.dp))
          if (state.tagWorkload.isEmpty()) {
            Text("No tagged tasks", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
          } else {
            state.tagWorkload.forEach { (name, count) ->
              Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text(name, style = MaterialTheme.typography.bodySmall)
                Text("$count", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.tertiary)
              }
              Spacer(Modifier.height(4.dp))
            }
          }
        }
      }
    }
  }
}

/**
 * Placeholder for a chart with nothing to plot. Without it an empty series rendered as a large
 * blank card containing only a baseline, which read as a broken chart rather than "no data".
 */
@Composable
private fun ChartEmptyState(message: String, testTag: String) {
  Column(
    modifier = Modifier
      .fillMaxWidth()
      .height(120.dp)
      .testTag(testTag),
    verticalArrangement = Arrangement.Center,
    horizontalAlignment = Alignment.CenterHorizontally
  ) {
    Text(
      text = message,
      style = MaterialTheme.typography.bodySmall,
      color = MaterialTheme.colorScheme.onSurfaceVariant
    )
  }
}
