package com.nyx.feature.habits

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.LocalFireDepartment
import androidx.compose.material.icons.outlined.TrackChanges
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.nyx.core.designsystem.components.NyxCheckInButton
import com.nyx.core.designsystem.components.NyxEmptyState
import com.nyx.core.designsystem.components.NyxMetricPill
import com.nyx.core.designsystem.components.NyxScrollAwareFab
import com.nyx.core.designsystem.components.NyxSectionHeader
import com.nyx.core.designsystem.components.NyxSurfaceCard
import com.nyx.core.designsystem.theme.NyxMonoFont
import com.nyx.core.designsystem.theme.NyxMotion
import com.nyx.core.designsystem.theme.NyxRadius
import com.nyx.core.domain.engine.DayMath
import com.nyx.core.domain.engine.HabitScheduling
import com.nyx.core.domain.model.Habit
import com.nyx.core.domain.model.HabitFrequencyType
import com.nyx.core.domain.model.HabitGoalType
import com.nyx.core.domain.model.HabitLog
import com.nyx.core.domain.model.HabitSection
import com.nyx.core.domain.model.MoodRating
import com.nyx.core.domain.repository.HabitRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.util.UUID
import javax.inject.Inject

data class HabitsUiState(
  val habits: List<Habit> = emptyList(),
  val todayLogsByHabitId: Map<String, HabitLog> = emptyMap(),
  val heatmapIntensityByOffset: List<Float> = List(28) { 0f },
  val todayCompletionPct: Int = 0,
  val todayEpochDay: Long = DayMath.todayEpochDay(),
  /** Completions so far in the current week/month, for habits with a period target. */
  val periodProgressByHabitId: Map<String, Int> = emptyMap()
)

@HiltViewModel
class HabitsViewModel @Inject constructor(
  private val habitRepository: HabitRepository
) : ViewModel() {

  private val todayEpochDay: Long
    get() = DayMath.todayEpochDay()

  val uiState: StateFlow<HabitsUiState> = combine(
    habitRepository.observeActiveHabits(),
    habitRepository.observeLogsForDateRange(todayEpochDay - 27L, todayEpochDay)
  ) { habits, logs ->
    val today = todayEpochDay
    val todayLogs = logs.filter { it.epochDay == today }.associateBy { it.habitId }
    val completedDaysByHabit = logs.filter { it.isCompleted }
      .groupBy({ it.habitId }, { it.epochDay })
      .mapValues { entry -> entry.value.toSet() }
    // Only habits that are actually due today count towards today's progress: a Mon/Wed/Fri habit
    // is not an unfinished task on a Sunday, and a weekly habit that already hit its target is not
    // either.
    val dueToday = habits.filter { habit ->
      HabitScheduling.isDueOn(habit, completedDaysByHabit[habit.id].orEmpty(), today)
    }
    val completedToday = dueToday.count { todayLogs[it.id]?.isCompleted == true }
    val pct = if (dueToday.isEmpty()) 0 else (completedToday * 100) / dueToday.size
    val periodProgress = habits.mapNotNull { habit ->
      val type = habit.frequencyType
      if (type != HabitFrequencyType.TIMES_PER_WEEK && type != HabitFrequencyType.TIMES_PER_MONTH) {
        null
      } else {
        habit.id to HabitScheduling.completedInPeriod(completedDaysByHabit[habit.id].orEmpty(), today, type)
      }
    }.toMap()

    val heatmap = (0..27).map { idx ->
      val day = today - (27 - idx)
      if (habits.isEmpty()) 0f
      else {
        val doneCount = logs.count { it.epochDay == day && it.isCompleted }
        (doneCount.toFloat() / habits.size).coerceIn(0f, 1f)
      }
    }
    HabitsUiState(
      habits = habits,
      todayLogsByHabitId = todayLogs,
      heatmapIntensityByOffset = heatmap,
      todayCompletionPct = pct,
      todayEpochDay = today,
      periodProgressByHabitId = periodProgress
    )
  }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), HabitsUiState())

  fun createHabit(
    name: String,
    quote: String,
    section: HabitSection,
    goalType: HabitGoalType,
    numericTarget: Float,
    numericUnit: String
  ) {
    if (name.isBlank()) return
    viewModelScope.launch {
      habitRepository.upsertHabit(
        Habit(
          id = UUID.randomUUID().toString(),
          name = name.trim(),
          motivationalQuote = quote.trim(),
          section = section,
          goalType = goalType,
          numericTarget = if (goalType == HabitGoalType.NUMERIC) numericTarget.coerceAtLeast(1f) else 1f,
          numericUnit = numericUnit.trim()
        )
      )
    }
  }

  fun checkIn(habit: Habit, journalNote: String = "", mood: MoodRating? = null) {
    viewModelScope.launch {
      val today = todayEpochDay
      val existing = uiState.value.todayLogsByHabitId[habit.id]
      val nextValue = when (habit.goalType) {
        HabitGoalType.BINARY -> if (existing?.isCompleted == true) 0f else 1f
        HabitGoalType.NUMERIC -> ((existing?.value ?: 0f) + 1f).coerceAtMost(habit.numericTarget * 2f)
      }
      val isComplete = nextValue >= habit.numericTarget
      habitRepository.recordCheckIn(
        HabitLog(
          id = existing?.id ?: UUID.randomUUID().toString(),
          habitId = habit.id,
          epochDay = today,
          value = nextValue,
          targetValue = habit.numericTarget,
          isCompleted = isComplete,
          journalNote = journalNote.ifBlank { existing?.journalNote.orEmpty() },
          mood = mood ?: existing?.mood
        )
      )
    }
  }
}

@Composable
fun HabitsFeatureRoute(
  modifier: Modifier = Modifier,
  viewModel: HabitsViewModel = hiltViewModel()
) {
  val state by viewModel.uiState.collectAsStateWithLifecycle()
  var showCreateDialog by remember { mutableStateOf(false) }
  var journalTargetHabit by remember { mutableStateOf<Habit?>(null) }

  val listState = rememberLazyListState()

  Scaffold(
    modifier = modifier.fillMaxSize(),
    containerColor = Color.Transparent,
    contentWindowInsets = WindowInsets(0, 0, 0, 0),
    floatingActionButton = {
      NyxScrollAwareFab(listState = listState) {
        FloatingActionButton(
          onClick = { showCreateDialog = true },
          containerColor = MaterialTheme.colorScheme.primary,
          contentColor = MaterialTheme.colorScheme.onPrimary,
          modifier = Modifier.testTag("habits_add_fab")
        ) { Icon(Icons.Rounded.Add, contentDescription = "Create habit") }
      }
    }
  ) { innerPadding ->
    LazyColumn(
      state = listState,
      modifier = Modifier
        .fillMaxSize()
        .padding(innerPadding)
        .wrapContentWidth(Alignment.CenterHorizontally)
        .widthIn(max = 640.dp),
      contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 96.dp),
      verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
      // First run shows the empty state, not a wall of zeroed metrics and grey heatmap cells.
      if (state.habits.isEmpty()) {
        item {
          NyxSurfaceCard(modifier = Modifier.fillMaxWidth()) {
            NyxEmptyState(
              icon = Icons.Outlined.LocalFireDepartment,
              title = "Start your first habit",
              subtitle = "Track daily check-ins or numeric goals like \"Read 20 pages\", and build a streak over time.",
              actionLabel = "Create a habit",
              onAction = { showCreateDialog = true }
            )
          }
        }
      } else {
        item {
          Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            NyxMetricPill(
              label = "Today",
              value = "${state.todayCompletionPct}%",
              icon = Icons.Outlined.TrackChanges,
              modifier = Modifier.weight(1f)
            )
            NyxMetricPill(
              label = "Best streak",
              value = "${state.habits.maxOfOrNull { it.bestStreak } ?: 0}d",
              icon = Icons.Outlined.LocalFireDepartment,
              modifier = Modifier.weight(1f),
              accentColor = MaterialTheme.colorScheme.tertiary
            )
          }
        }

        item {
          NyxSurfaceCard(modifier = Modifier.fillMaxWidth()) {
            NyxSectionHeader(
              title = "Last 4 weeks",
              subtitle = "Each column is a day; darker means more habits completed"
            )
          Spacer(Modifier.height(10.dp))
          state.heatmapIntensityByOffset.chunked(7).forEach { week ->
            Row(modifier = Modifier.fillMaxWidth().padding(vertical = 3.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
              week.forEach { intensity ->
                // The cell fades between intensities rather than snapping, so logging a habit blooms
                // today's square out of its previous value. On first composition the same lerp
                // doubles as a calm fill-in across the grid.
                val animatedIntensity by animateFloatAsState(
                  targetValue = intensity,
                  animationSpec = NyxMotion.slowEffects(),
                  label = "heatCell"
                )
                val cellColor = if (animatedIntensity <= 0.01f) MaterialTheme.colorScheme.surfaceVariant
                else MaterialTheme.colorScheme.tertiary.copy(alpha = (0.25f + animatedIntensity * 0.75f).coerceIn(0.25f, 1f))
                Box(
                  modifier = Modifier
                    .weight(1f)
                    .aspectRatio(1.4f)
                    .clip(RoundedCornerShape(NyxRadius.cell))
                    .background(cellColor)
                )
              }
            }
          }
        }
      }

        HabitSection.entries.forEach { section ->
          val sectionHabits = state.habits.filter { it.section == section }
          if (sectionHabits.isNotEmpty()) {
            item {
              Text(
                text = section.displayName,
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.primary
              )
            }
            items(sectionHabits, key = { it.id }) { habit ->
              val log = state.todayLogsByHabitId[habit.id]
              val isDone = log?.isCompleted == true
              NyxSurfaceCard(
                modifier = Modifier.fillMaxWidth().testTag("habit_card_${habit.id}"),
                onClick = { journalTargetHabit = habit }
              ) {
                Row(
                  modifier = Modifier.fillMaxWidth(),
                  verticalAlignment = Alignment.CenterVertically,
                  horizontalArrangement = Arrangement.SpaceBetween
                ) {
                  Column(modifier = Modifier.weight(1f)) {
                    Text(habit.name, style = MaterialTheme.typography.titleMedium)
                    val progressText = if (habit.goalType == HabitGoalType.NUMERIC) {
                      "${(log?.value ?: 0f).toInt()} / ${habit.numericTarget.toInt()} ${habit.numericUnit}"
                    } else if (isDone) "Completed today" else "Tap button to check in"
                    Text(
                      text = "$progressText • Streak ${habit.currentStreak}d",
                      style = MaterialTheme.typography.bodySmall,
                      color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    if (habit.motivationalQuote.isNotBlank()) {
                      Text("\"${habit.motivationalQuote}\"", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
                    }
                    val scheduleHint: String? = when (habit.frequencyType) {
                      HabitFrequencyType.SPECIFIC_DAYS ->
                        if (!HabitScheduling.isScheduledOn(habit, state.todayEpochDay)) {
                          "Not scheduled today"
                        } else {
                          null
                        }
                      HabitFrequencyType.TIMES_PER_WEEK ->
                        "${state.periodProgressByHabitId[habit.id] ?: 0} of ${habit.targetTimesPerPeriod} this week"
                      HabitFrequencyType.TIMES_PER_MONTH ->
                        "${state.periodProgressByHabitId[habit.id] ?: 0} of ${habit.targetTimesPerPeriod} this month"
                      HabitFrequencyType.DAILY -> null
                    }
                    if (scheduleHint != null) {
                      Text(
                        text = scheduleHint,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.testTag("habit_schedule_hint_${habit.id}")
                      )
                    }
                  }
                  Spacer(Modifier.width(10.dp))
                  // A real button with an explicit role and state. The previous unstyled Box was
                  // announced as a plain container with no indication of whether the habit was
                  // already done. Shape (circle -> squircle) now carries that state as well as
                  // colour, which is the accessible channel.
                  NyxCheckInButton(
                    checked = isDone,
                    onClickLabel = if (isDone) "Mark not done" else "Check in",
                    onClick = { viewModel.checkIn(habit) },
                    modifier = Modifier.testTag("habit_checkin_${habit.id}")
                  ) {
                    if (habit.goalType == HabitGoalType.NUMERIC && !isDone) {
                      Text("+1", style = MaterialTheme.typography.titleSmall.copy(fontFamily = NyxMonoFont))
                    } else {
                      Icon(
                        imageVector = Icons.Rounded.Check,
                        contentDescription = null,
                        tint = if (isDone) MaterialTheme.colorScheme.onTertiary else MaterialTheme.colorScheme.onPrimaryContainer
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

  if (showCreateDialog) {
    var name by remember { mutableStateOf("") }
    var quote by remember { mutableStateOf("") }
    var section by remember { mutableStateOf(HabitSection.MORNING) }
    var goalType by remember { mutableStateOf(HabitGoalType.BINARY) }
    var targetStr by remember { mutableStateOf("8") }
    var unit by remember { mutableStateOf("glasses") }

    AlertDialog(
      onDismissRequest = { showCreateDialog = false },
      title = { Text("New Habit") },
      text = {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
          OutlinedTextField(value = name, onValueChange = { name = it }, label = { Text("Habit name") }, singleLine = true, modifier = Modifier.testTag("habit_name_input"))
          OutlinedTextField(value = quote, onValueChange = { quote = it }, label = { Text("Motivational quote (optional)") }, singleLine = true)
          FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            HabitSection.entries.forEach { s ->
              FilterChip(selected = section == s, onClick = { section = s }, label = { Text(s.displayName) })
            }
          }
          // FlowRow so "Numeric Target" wraps to its own line instead of breaking mid-label
          // inside a chip and leaving the two chips at different heights.
          FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(selected = goalType == HabitGoalType.BINARY, onClick = { goalType = HabitGoalType.BINARY }, label = { Text("Done / Not Done") })
            FilterChip(selected = goalType == HabitGoalType.NUMERIC, onClick = { goalType = HabitGoalType.NUMERIC }, label = { Text("Numeric Target") })
          }
          if (goalType == HabitGoalType.NUMERIC) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
              OutlinedTextField(value = targetStr, onValueChange = { targetStr = it }, label = { Text("Target") }, modifier = Modifier.weight(1f), singleLine = true)
              OutlinedTextField(value = unit, onValueChange = { unit = it }, label = { Text("Unit") }, modifier = Modifier.weight(1f), singleLine = true)
            }
          }
        }
      },
      confirmButton = {
        TextButton(onClick = {
          viewModel.createHabit(name, quote, section, goalType, targetStr.toFloatOrNull() ?: 1f, unit)
          showCreateDialog = false
        }, modifier = Modifier.testTag("habit_save_button")) { Text("Save") }
      },
      dismissButton = { TextButton(onClick = { showCreateDialog = false }) { Text("Cancel") } }
    )
  }

  journalTargetHabit?.let { habit ->
    var note by remember { mutableStateOf(state.todayLogsByHabitId[habit.id]?.journalNote.orEmpty()) }
    var mood by remember { mutableStateOf(state.todayLogsByHabitId[habit.id]?.mood ?: MoodRating.GOOD) }
    AlertDialog(
      onDismissRequest = { journalTargetHabit = null },
      title = { Text("Check-In Journal: ${habit.name}") },
      text = {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
          FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            MoodRating.entries.forEach { m ->
              FilterChip(selected = mood == m, onClick = { mood = m }, label = { Text(m.displayName) })
            }
          }
          OutlinedTextField(value = note, onValueChange = { note = it }, label = { Text("Quick journal reflection") }, minLines = 2)
        }
      },
      confirmButton = {
        TextButton(onClick = {
          viewModel.checkIn(habit, journalNote = note, mood = mood)
          journalTargetHabit = null
        }) { Text("Save Check-In") }
      },
      dismissButton = { TextButton(onClick = { journalTargetHabit = null }) { Text("Cancel") } }
    )
  }
}
