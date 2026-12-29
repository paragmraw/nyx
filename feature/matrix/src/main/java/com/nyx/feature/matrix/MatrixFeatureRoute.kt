package com.nyx.feature.matrix

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CheckCircleOutline
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.nyx.core.designsystem.components.NyxSurfaceCard
import com.nyx.core.designsystem.theme.LocalNyxColors
import com.nyx.core.domain.engine.DayMath
import com.nyx.core.domain.engine.FilterEvaluator
import com.nyx.core.domain.model.EisenhowerMatrixView
import com.nyx.core.domain.model.FilterDateScope
import com.nyx.core.domain.model.MatrixQuadrantConfig
import com.nyx.core.domain.model.MatrixQuadrantIndex
import com.nyx.core.domain.model.SmartListType
import com.nyx.core.domain.model.TaskItem
import com.nyx.core.domain.model.TaskPriority
import com.nyx.core.domain.model.TaskStatus
import com.nyx.core.domain.repository.FilterAndMatrixRepository
import com.nyx.core.domain.repository.TaskRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.util.UUID
import javax.inject.Inject

data class MatrixUiState(
  val views: List<EisenhowerMatrixView> = emptyList(),
  val selectedViewId: String? = null,
  val tasksByQuadrant: Map<MatrixQuadrantIndex, List<TaskItem>> = emptyMap()
) {
  val activeView: EisenhowerMatrixView?
    get() = views.firstOrNull { it.id == selectedViewId } ?: views.firstOrNull()
}

@HiltViewModel
class MatrixViewModel @Inject constructor(
  private val filterMatrixRepository: FilterAndMatrixRepository,
  private val taskRepository: TaskRepository,
  private val filterEvaluator: FilterEvaluator
) : ViewModel() {

  private val _selectedViewId = MutableStateFlow<String?>(null)

  val uiState: StateFlow<MatrixUiState> = combine(
    filterMatrixRepository.observeMatrixViews(),
    _selectedViewId,
    taskRepository.observeSmartList(SmartListType.ALL, System.currentTimeMillis())
  ) { views, selectedId, allTasks ->
    val active = views.firstOrNull { it.id == selectedId } ?: views.firstOrNull()
    val now = System.currentTimeMillis()
    // Quadrants are user-editable filters, so they can overlap. Assign exclusively instead of
    // evaluating each rule independently, otherwise one task renders in several quadrants.
    val grouped = active?.quadrants
      ?.map { it.quadrant to it.ruleSet }
      ?.let { filterEvaluator.assignQuadrants(allTasks, it, now) }
      .orEmpty()
    MatrixUiState(views = views, selectedViewId = active?.id, tasksByQuadrant = grouped)
  }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), MatrixUiState())

  fun selectView(viewId: String) { _selectedViewId.value = viewId }

  fun addTaskInQuadrant(title: String, quadrant: MatrixQuadrantConfig) {
    if (title.isBlank()) return
    viewModelScope.launch {
      val now = System.currentTimeMillis()
      val due = quadrant.autoAssignDueOffsetDays?.let {
        DayMath.endOfEpochDay(DayMath.epochDay(now) + it)
      }
      taskRepository.upsertTask(
        TaskItem(
          id = UUID.randomUUID().toString(),
          listId = quadrant.autoAssignListId,
          title = title.trim(),
          priority = quadrant.autoAssignPriority ?: TaskPriority.NONE,
          dueMillis = due
        )
      )
    }
  }

  fun moveTaskToQuadrant(task: TaskItem, target: MatrixQuadrantConfig) {
    viewModelScope.launch {
      val now = System.currentTimeMillis()
      val nextDue = target.autoAssignDueOffsetDays?.let {
        DayMath.endOfEpochDay(DayMath.epochDay(now) + it)
      }
      taskRepository.upsertTask(
        task.copy(
          priority = target.autoAssignPriority ?: task.priority,
          // Keep the existing due date when the target quadrant has no auto-assign offset:
          // dragging a scheduled task into "Eliminate / Later" silently erased its due date.
          dueMillis = nextDue ?: task.dueMillis
        )
      )
    }
  }

  fun completeTask(taskId: String) {
    viewModelScope.launch { taskRepository.updateTaskStatus(taskId, TaskStatus.COMPLETED) }
  }

  fun updateQuadrantTitleAndRule(quadrant: MatrixQuadrantConfig, newTitle: String, newScope: FilterDateScope) {
    viewModelScope.launch {
      filterMatrixRepository.updateQuadrantConfig(
        quadrant.copy(
          title = newTitle.ifBlank { quadrant.title },
          ruleSet = quadrant.ruleSet.copy(dateScope = newScope)
        )
      )
    }
  }
}

@Composable
fun MatrixFeatureRoute(
  modifier: Modifier = Modifier,
  viewModel: MatrixViewModel = hiltViewModel()
) {
  val state by viewModel.uiState.collectAsStateWithLifecycle()
  val activeView = state.activeView
  val semantic = LocalNyxColors.current

  var addTargetQuadrant by remember { mutableStateOf<MatrixQuadrantConfig?>(null) }
  var editQuadrant by remember { mutableStateOf<MatrixQuadrantConfig?>(null) }

  LazyColumn(
    modifier = modifier.fillMaxSize(),
    contentPadding = PaddingValues(16.dp),
    verticalArrangement = Arrangement.spacedBy(12.dp)
  ) {
    if (state.views.size > 1) {
      item {
        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
          items(state.views, key = { it.id }) { v ->
            FilterChip(selected = v.id == activeView?.id, onClick = { viewModel.selectView(v.id) }, label = { Text(v.name) })
          }
        }
      }
    }

    if (activeView != null) {
      val ordered = activeView.quadrants.sortedBy { it.quadrant.position }
      item {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
          ordered.chunked(2).forEach { pair ->
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
              pair.forEach { q ->
                val accent = when (q.quadrant) {
                  MatrixQuadrantIndex.URGENT_IMPORTANT -> semantic.quadrantUrgentImportant
                  MatrixQuadrantIndex.NOT_URGENT_IMPORTANT -> semantic.quadrantNotUrgentImportant
                  MatrixQuadrantIndex.URGENT_UNIMPORTANT -> semantic.quadrantUrgentUnimportant
                  MatrixQuadrantIndex.NOT_URGENT_UNIMPORTANT -> semantic.quadrantNotUrgentUnimportant
                }
                val qTasks = state.tasksByQuadrant[q.quadrant].orEmpty()
                QuadrantCard(
                  quadrant = q,
                  allQuadrants = ordered,
                  tasks = qTasks,
                  accent = accent,
                  onAddClick = { addTargetQuadrant = q },
                  onEditRuleClick = { editQuadrant = q },
                  onCompleteTask = viewModel::completeTask,
                  onMoveTask = viewModel::moveTaskToQuadrant,
                  modifier = Modifier.weight(1f)
                )
              }
            }
          }
        }
      }
    }
  }

  addTargetQuadrant?.let { target ->
    var title by remember { mutableStateOf("") }
    AlertDialog(
      onDismissRequest = { addTargetQuadrant = null },
      title = { Text("Add to ${target.title}") },
      text = {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
          OutlinedTextField(
            value = title,
            onValueChange = { title = it },
            label = { Text("Task title") },
            singleLine = true,
            modifier = Modifier.testTag("matrix_quick_add_input")
          )
          // Make the invisible auto-assign rules visible before the user commits.
          val effects = buildList {
            target.autoAssignPriority?.let { add("${it.displayName} priority") }
            target.autoAssignDueOffsetDays?.let { days ->
              add(if (days == 1) "due in 1 day" else "due in $days days")
            }
          }
          if (effects.isNotEmpty()) {
            Text(
              text = "Will set " + effects.joinToString(" · "),
              style = MaterialTheme.typography.bodySmall,
              color = MaterialTheme.colorScheme.onSurfaceVariant
            )
          }
        }
      },
      confirmButton = {
        TextButton(onClick = {
          viewModel.addTaskInQuadrant(title, target)
          addTargetQuadrant = null
        }) { Text("Add") }
      },
      dismissButton = { TextButton(onClick = { addTargetQuadrant = null }) { Text("Cancel") } }
    )
  }

  editQuadrant?.let { q ->
    var title by remember { mutableStateOf(q.title) }
    var scope by remember { mutableStateOf(q.ruleSet.dateScope) }
    AlertDialog(
      onDismissRequest = { editQuadrant = null },
      title = { Text("Customize Quadrant") },
      text = {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
          OutlinedTextField(value = title, onValueChange = { title = it }, label = { Text("Quadrant Name") }, singleLine = true)
          LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            items(listOf(FilterDateScope.TODAY, FilterDateScope.NEXT_7_DAYS, FilterDateScope.NO_DATE, FilterDateScope.ANY)) { s ->
              FilterChip(selected = scope == s, onClick = { scope = s }, label = { Text(s.name) })
            }
          }
        }
      },
      confirmButton = {
        TextButton(onClick = {
          viewModel.updateQuadrantTitleAndRule(q, title, scope)
          editQuadrant = null
        }) { Text("Save") }
      },
      dismissButton = { TextButton(onClick = { editQuadrant = null }) { Text("Cancel") } }
    )
  }
}

@Composable
private fun QuadrantCard(
  quadrant: MatrixQuadrantConfig,
  allQuadrants: List<MatrixQuadrantConfig>,
  tasks: List<TaskItem>,
  accent: Color,
  onAddClick: () -> Unit,
  onEditRuleClick: () -> Unit,
  onCompleteTask: (String) -> Unit,
  onMoveTask: (TaskItem, MatrixQuadrantConfig) -> Unit,
  modifier: Modifier = Modifier
) {
  NyxSurfaceCard(
    // Capped so the 2x2 grid still fits on a phone without scrolling.
    modifier = modifier
      .heightIn(min = 190.dp, max = 270.dp)
      .testTag("matrix_quadrant_${quadrant.quadrant.position}"),
    contentPadding = PaddingValues(10.dp)
  ) {
    Row(
      modifier = Modifier.fillMaxWidth(),
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.SpaceBetween
    ) {
      Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.weight(1f)) {
        Box(modifier = Modifier.size(9.dp).clip(CircleShape).background(accent))
        Text(quadrant.title, style = MaterialTheme.typography.titleSmall, color = accent, maxLines = 2, overflow = TextOverflow.Ellipsis)
      }
      Row {
        var showHeaderMenu by remember { mutableStateOf(false) }
        Box {
          IconButton(onClick = { showHeaderMenu = true }, modifier = Modifier.size(48.dp)) {
            Icon(
              Icons.Rounded.MoreVert,
              contentDescription = "${quadrant.title} options",
              modifier = Modifier.size(20.dp),
              tint = MaterialTheme.colorScheme.onSurfaceVariant
            )
          }
          DropdownMenu(expanded = showHeaderMenu, onDismissRequest = { showHeaderMenu = false }) {
            DropdownMenuItem(
              text = { Text("Add task") },
              onClick = {
                showHeaderMenu = false
                onAddClick()
              }
            )
            DropdownMenuItem(
              text = { Text("Edit quadrant rule") },
              onClick = {
                showHeaderMenu = false
                onEditRuleClick()
              }
            )
          }
        }
      }
    }
    Spacer(Modifier.height(6.dp))
    if (tasks.isEmpty()) {
      Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Text("No matching tasks", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
      }
    } else {
      Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        tasks.take(5).forEach { task ->
          var showMoveMenu by remember { mutableStateOf(false) }
          Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
          ) {
            // A real actionable control instead of a checkbox that could never be checked.
            IconButton(
              onClick = { onCompleteTask(task.id) },
              modifier = Modifier.size(48.dp).testTag("matrix_complete_${task.id}")
            ) {
              Icon(
                imageVector = Icons.Outlined.CheckCircleOutline,
                contentDescription = "Complete ${task.title}",
                modifier = Modifier.size(20.dp),
                tint = MaterialTheme.colorScheme.onSurfaceVariant
              )
            }
            Text(
              text = task.title,
              style = MaterialTheme.typography.bodySmall,
              maxLines = 1,
              overflow = TextOverflow.Ellipsis,
              modifier = Modifier.weight(1f)
            )
            IconButton(
              onClick = { showMoveMenu = true },
              modifier = Modifier.size(48.dp)
            ) {
              Icon(
                imageVector = Icons.Rounded.MoreVert,
                contentDescription = "Move ${task.title} to another quadrant",
                modifier = Modifier.size(20.dp),
                tint = MaterialTheme.colorScheme.onSurfaceVariant
              )
            }
            DropdownMenu(expanded = showMoveMenu, onDismissRequest = { showMoveMenu = false }) {
              allQuadrants.filter { it.id != quadrant.id }.forEach { dest ->
                DropdownMenuItem(
                  text = { Text("Move → ${dest.title}") },
                  onClick = {
                    onMoveTask(task, dest)
                    showMoveMenu = false
                  }
                )
              }
            }
          }
        }
        if (tasks.size > 5) {
          Text(
            text = "+${tasks.size - 5} more",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(start = 12.dp, top = 2.dp)
          )
        }
      }
    }
  }
}
