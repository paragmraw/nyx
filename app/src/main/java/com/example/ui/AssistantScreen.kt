package com.example.ui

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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.automirrored.rounded.PlaylistAdd
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.example.core.designsystem.components.MeridianSectionHeader
import com.example.core.designsystem.components.MeridianSurfaceCard
import com.example.core.domain.engine.FilterEvaluator
import com.example.core.domain.model.SmartListType
import com.example.core.domain.model.TaskItem
import com.example.core.domain.repository.AiProductivityAssistant
import com.example.core.domain.repository.FocusRepository
import com.example.core.domain.repository.HabitRepository
import com.example.core.domain.repository.TaskRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.util.UUID
import javax.inject.Inject

data class AssistantUiState(
  val goalPrompt: String = "",
  val breakdownSteps: List<String> = emptyList(),
  val dailyScheduleRecommendation: String = "",
  val transcriptInput: String = "",
  val extractedTasks: List<TaskItem> = emptyList(),
  val statusMessage: String? = null
)

@HiltViewModel
class AssistantViewModel @Inject constructor(
  private val assistant: AiProductivityAssistant,
  private val taskRepository: TaskRepository,
  private val habitRepository: HabitRepository,
  private val focusRepository: FocusRepository
) : ViewModel() {

  private val _state = MutableStateFlow(AssistantUiState())
  val state: StateFlow<AssistantUiState> = _state.asStateFlow()

  fun updateGoalPrompt(value: String) {
    _state.update { it.copy(goalPrompt = value, statusMessage = null) }
  }

  fun updateTranscript(value: String) {
    _state.update { it.copy(transcriptInput = value, statusMessage = null) }
  }

  fun generateBreakdown() {
    val goal = _state.value.goalPrompt.trim()
    if (goal.isEmpty()) return
    viewModelScope.launch {
      val steps = assistant.breakDownProject(goal).getOrDefault(emptyList())
      _state.update { it.copy(breakdownSteps = steps, statusMessage = "Generated ${steps.size} actionable milestones.") }
    }
  }

  fun saveBreakdownAsProject() {
    val goal = _state.value.goalPrompt.trim()
    val steps = _state.value.breakdownSteps
    if (goal.isEmpty() || steps.isEmpty()) return
    viewModelScope.launch {
      val parentId = UUID.randomUUID().toString()
      taskRepository.upsertTask(
        TaskItem(
          id = parentId,
          title = goal,
          markdownBody = "Created with the Daycraft assistant."
        )
      )
      steps.forEachIndexed { idx, step ->
        taskRepository.upsertTask(
          TaskItem(
            id = UUID.randomUUID().toString(),
            parentTaskId = parentId,
            title = step,
            sortOrder = idx
          )
        )
      }
      _state.update {
        it.copy(
          goalPrompt = "",
          breakdownSteps = emptyList(),
          statusMessage = "Saved '$goal' with ${steps.size} nested subtasks to Inbox."
        )
      }
    }
  }

  fun generateDailySchedule() {
    viewModelScope.launch {
      val now = System.currentTimeMillis()
      val tasks = taskRepository.observeSmartList(SmartListType.TODAY, now).firstOrNull().orEmpty()
      val habits = habitRepository.observeActiveHabits().firstOrNull().orEmpty()
      val weekStart = FilterEvaluator.startOfDay(now) - 6 * 86_400_000L
      val focusMin = focusRepository.observeFocusSessions(weekStart, now).firstOrNull().orEmpty()
        .sumOf { it.actualDurationSeconds } / 60
      val plan = assistant.recommendDailySchedule(tasks, habits, focusMin).getOrDefault("")
      _state.update { it.copy(dailyScheduleRecommendation = plan, statusMessage = "Your plan for today is ready.") }
    }
  }

  fun extractTasksFromTranscript() {
    val raw = _state.value.transcriptInput.trim()
    if (raw.isEmpty()) return
    viewModelScope.launch {
      val tasks = assistant.extractTasksFromTranscript(raw).getOrDefault(emptyList())
      _state.update { it.copy(extractedTasks = tasks, statusMessage = "Extracted ${tasks.size} structured task(s).") }
    }
  }

  fun saveExtractedTasks() {
    val list = _state.value.extractedTasks
    if (list.isEmpty()) return
    viewModelScope.launch {
      list.forEach { taskRepository.upsertTask(it) }
      _state.update {
        it.copy(
          transcriptInput = "",
          extractedTasks = emptyList(),
          statusMessage = "Saved ${list.size} extracted task(s) to Daycraft."
        )
      }
    }
  }
}

@Composable
fun AssistantScreen(
  modifier: Modifier = Modifier,
  viewModel: AssistantViewModel = hiltViewModel()
) {
  val state by viewModel.state.collectAsStateWithLifecycle()

  LazyColumn(
    modifier = modifier
      .fillMaxSize()
      .wrapContentWidth(Alignment.CenterHorizontally)
      .widthIn(max = 720.dp)
      .testTag("assistant_screen"),
    contentPadding = PaddingValues(16.dp),
    verticalArrangement = Arrangement.spacedBy(16.dp)
  ) {
    item {
      MeridianSectionHeader(
        title = "Assistant",
        subtitle = "Turn a goal into a plan, or plan your day"
      )
    }

    if (state.statusMessage != null) {
      item {
        MeridianSurfaceCard(modifier = Modifier.fillMaxWidth()) {
          Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Icon(Icons.Rounded.CheckCircle, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
            Text(state.statusMessage!!, style = MaterialTheme.typography.bodyMedium)
          }
        }
      }
    }

    // 1. Project Breakdown -> Subtasks
    item {
      MeridianSurfaceCard(modifier = Modifier.fillMaxWidth()) {
        Text("Project Breakdown", style = MaterialTheme.typography.titleMedium)
        Spacer(Modifier.height(6.dp))
        OutlinedTextField(
          value = state.goalPrompt,
          onValueChange = viewModel::updateGoalPrompt,
          label = { Text("Enter a project or goal (e.g. Launch v2 release)") },
          modifier = Modifier.fillMaxWidth().testTag("assistant_goal_input")
        )
        Spacer(Modifier.height(10.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
          Button(
            onClick = viewModel::generateBreakdown,
            modifier = Modifier.testTag("assistant_breakdown_button")
          ) {
            Icon(Icons.Rounded.AutoAwesome, contentDescription = null)
            Spacer(Modifier.height(0.dp))
            Text(" Break Down")
          }
          if (state.breakdownSteps.isNotEmpty()) {
            OutlinedButton(
              onClick = viewModel::saveBreakdownAsProject,
              modifier = Modifier.testTag("assistant_save_breakdown_button")
            ) {
              Icon(Icons.AutoMirrored.Rounded.PlaylistAdd, contentDescription = null)
              Text(" Save as Subtasks")
            }
          }
        }
        if (state.breakdownSteps.isNotEmpty()) {
          Spacer(Modifier.height(10.dp))
          state.breakdownSteps.forEachIndexed { i, step ->
            Text("${i + 1}. $step", style = MaterialTheme.typography.bodyMedium)
            Spacer(Modifier.height(4.dp))
          }
        }
      }
    }

    // 2. Daily Schedule Recommendation
    item {
      MeridianSurfaceCard(modifier = Modifier.fillMaxWidth()) {
        Row(
          modifier = Modifier.fillMaxWidth(),
          horizontalArrangement = Arrangement.SpaceBetween,
          verticalAlignment = Alignment.CenterVertically
        ) {
          Column(modifier = Modifier.weight(1f)) {
            Text("Smart Daily Plan", style = MaterialTheme.typography.titleMedium)
            Text(
              "Prioritizes today's tasks, habits & recent focus cadence",
              style = MaterialTheme.typography.bodySmall,
              color = MaterialTheme.colorScheme.onSurfaceVariant
            )
          }
          Button(
            onClick = viewModel::generateDailySchedule,
            modifier = Modifier.testTag("assistant_schedule_button")
          ) {
            Icon(Icons.Rounded.Schedule, contentDescription = null)
            Text(" Plan Day")
          }
        }
        if (state.dailyScheduleRecommendation.isNotBlank()) {
          Spacer(Modifier.height(12.dp))
          Text(
            text = state.dailyScheduleRecommendation,
            style = MaterialTheme.typography.bodyMedium
          )
        }
      }
    }

    // 3. Brain Dump / Voice Transcript Extractor
    item {
      MeridianSurfaceCard(modifier = Modifier.fillMaxWidth()) {
        Text("Brain Dump & Transcript Extractor", style = MaterialTheme.typography.titleMedium)
        Spacer(Modifier.height(6.dp))
        OutlinedTextField(
          value = state.transcriptInput,
          onValueChange = viewModel::updateTranscript,
          label = { Text("Paste notes or voice transcript (e.g. Call dentist tomorrow 9am !high, Buy groceries #home)") },
          minLines = 3,
          modifier = Modifier.fillMaxWidth().testTag("assistant_transcript_input")
        )
        Spacer(Modifier.height(10.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
          Button(
            onClick = viewModel::extractTasksFromTranscript,
            modifier = Modifier.testTag("assistant_extract_button")
          ) { Text("Extract Tasks") }
          if (state.extractedTasks.isNotEmpty()) {
            OutlinedButton(
              onClick = viewModel::saveExtractedTasks,
              modifier = Modifier.testTag("assistant_save_extracted_button")
            ) { Text("Save ${state.extractedTasks.size} Tasks") }
          }
        }
        if (state.extractedTasks.isNotEmpty()) {
          Spacer(Modifier.height(10.dp))
          state.extractedTasks.forEach { t ->
            Text("• ${t.title} [${t.priority.name}]", style = MaterialTheme.typography.bodyMedium)
          }
        }
      }
    }
  }
}
