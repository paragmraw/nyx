package com.nyx.feature.matrix

import androidx.compose.foundation.Canvas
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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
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
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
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

  // Which quadrant a dialog belongs to is remembered as its position, not as the config object:
  // a config is not saveable, so rotating the phone with a dialog open closed the dialog and threw
  // away whatever had been typed into it.
  var addTargetPosition by rememberSaveable { mutableStateOf<Int?>(null) }
  var editRulePosition by rememberSaveable { mutableStateOf<Int?>(null) }
  val quadrantConfigs = activeView?.quadrants.orEmpty()
  val addTargetQuadrant = addTargetPosition?.let { position ->
    quadrantConfigs.firstOrNull { it.quadrant.position == position }
  }
  val editQuadrant = editRulePosition?.let { position ->
    quadrantConfigs.firstOrNull { it.quadrant.position == position }
  }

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
                // The weight fixes the slot, and a Box takes it so the card inside can be capped
                // at 320dp. (Putting widthIn on the card next to the weight does nothing: a fill
                // weight hands the child a *fixed* width, which widthIn is not allowed to shrink.)
                // Without the cap an odd last card stretched across the whole row, and on a
                // tablet or in landscape all four cards grew to an unreadable width.
                Box(modifier = Modifier.weight(1f)) {
                  QuadrantCard(
                    quadrant = q,
                    allQuadrants = ordered,
                    tasks = qTasks,
                    accent = accent,
                    onAddClick = { addTargetPosition = q.quadrant.position },
                    onEditRuleClick = { editRulePosition = q.quadrant.position },
                    onCompleteTask = viewModel::completeTask,
                    onMoveTask = viewModel::moveTaskToQuadrant,
                    modifier = Modifier.widthIn(max = 320.dp).fillMaxWidth()
                  )
                }
              }
            }
          }
        }
      }
    }
  }

  addTargetQuadrant?.let { target ->
    var title by rememberSaveable { mutableStateOf("") }
    AlertDialog(
      onDismissRequest = { addTargetPosition = null },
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
          addTargetPosition = null
        }) { Text("Add") }
      },
      dismissButton = { TextButton(onClick = { addTargetPosition = null }) { Text("Cancel") } }
    )
  }

  editQuadrant?.let { q ->
    var title by rememberSaveable { mutableStateOf(q.title) }
    var scope by rememberSaveable { mutableStateOf(q.ruleSet.dateScope) }
    AlertDialog(
      onDismissRequest = { editRulePosition = null },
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
          editRulePosition = null
        }) { Text("Save") }
      },
      dismissButton = { TextButton(onClick = { editRulePosition = null }) { Text("Cancel") } }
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
    modifier = modifier
      // Only a floor, no cap. It used to be heightIn(min = 190.dp, max = 270.dp) so the 2x2 grid
      // would "fit a phone", but the cap clipped the quadrant's own content: a 48dp header plus 6dp
      // plus five 48dp rows needs 310dp, so the fifth row measured at ~0dp even at 100% text and
      // rows three to five vanished at 200%. The list below shows five rows plus a "+k more" line,
      // which is what keeps the card a sensible height now that it is allowed to grow.
      .heightIn(min = 190.dp)
      .testTag("matrix_quadrant_${quadrant.quadrant.position}"),
    contentPadding = PaddingValues(10.dp)
  ) {
    Row(
      modifier = Modifier.fillMaxWidth(),
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.SpaceBetween
    ) {
      Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.weight(1f)) {
        QuadrantGlyph(position = quadrant.quadrant.position, accent = accent)
        Text(
          text = quadrant.title,
          style = MaterialTheme.typography.titleSmall,
          // onSurface rather than the accent. The accent was doing two jobs at once — it marked
          // the quadrant and coloured its label — so the title read as a different kind of text
          // from the card body and, in the low-contrast palettes, sat below 4.5:1. The hue is
          // still carried by the glyph beside it.
          color = MaterialTheme.colorScheme.onSurface,
          // Three lines: the title is user-editable, and at 200% text "Urgent and important"
          // needs three lines inside the ~164dp the header shares with its overflow button.
          maxLines = 3,
          overflow = TextOverflow.Ellipsis
        )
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
          var showTaskMenu by remember { mutableStateOf(false) }
          Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
          ) {
            Text(
              text = task.title,
              style = MaterialTheme.typography.bodySmall,
              // Two lines, not one. A single line beside two 48dp icon buttons left ~68dp of a
              // 164dp card for the task's own name — about four characters at 411dp — so every
              // row read as an ellipsis. Both actions now live behind one 40dp overflow, which
              // hands the width back to the title.
              maxLines = 2,
              overflow = TextOverflow.Ellipsis,
              modifier = Modifier.weight(1f)
            )
            Box {
              IconButton(
                onClick = { showTaskMenu = true },
                modifier = Modifier.size(40.dp)
              ) {
                Icon(
                  imageVector = Icons.Rounded.MoreVert,
                  contentDescription = "Actions for ${task.title}",
                  modifier = Modifier.size(20.dp),
                  tint = MaterialTheme.colorScheme.onSurfaceVariant
                )
              }
              DropdownMenu(expanded = showTaskMenu, onDismissRequest = { showTaskMenu = false }) {
                // Completing is still one menu tap away rather than a tap on the row itself, and
                // it keeps the check glyph so the action is recognisable inside the menu. A real
                // actionable control instead of a checkbox that could never be checked.
                DropdownMenuItem(
                  text = { Text("Complete task") },
                  leadingIcon = {
                    Icon(
                      imageVector = Icons.Outlined.CheckCircleOutline,
                      contentDescription = null,
                      modifier = Modifier.size(18.dp)
                    )
                  },
                  onClick = {
                    showTaskMenu = false
                    onCompleteTask(task.id)
                  },
                  modifier = Modifier.testTag("matrix_complete_${task.id}")
                )
                allQuadrants.filter { it.id != quadrant.id }.forEach { dest ->
                  DropdownMenuItem(
                    text = { Text("Move → ${dest.title}") },
                    onClick = {
                      onMoveTask(task, dest)
                      showTaskMenu = false
                    }
                  )
                }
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

/**
 * A 2x2 grid glyph with the quadrant this card belongs to filled in.
 *
 * The quadrant a card stood for used to be said by its accent hue and nothing else, which is no
 * signal at all for the ~8% of men who cannot separate the four palette hues (and it was also the
 * title's colour, so the title carried no information of its own). A filled cell in a four-cell
 * grid answers "which quadrant" as a shape, for any hue, in either theme. Positions are 1-based
 * and run row-major from the top-left quadrant.
 */
@Composable
private fun QuadrantGlyph(
  position: Int,
  accent: Color,
  modifier: Modifier = Modifier
) {
  Canvas(modifier = modifier.size(14.dp)) {
    val stroke = 1.2.dp.toPx()
    // Two cells plus the gutter between them must land exactly on the glyph's edge.
    val cell = (size.minDimension - stroke) / 2f
    // Row-major, so the cell index is the quadrant's zero-based position.
    val mine = (position - 1).coerceIn(0, 3)
    for (index in 0 until 4) {
      val col = index % 2
      val row = index / 2
      val topLeft = Offset(col * (cell + stroke), row * (cell + stroke))
      if (index == mine) {
        drawRect(color = accent, topLeft = topLeft, size = Size(cell, cell))
      } else {
        drawRect(
          color = accent.copy(alpha = 0.4f),
          topLeft = topLeft,
          size = Size(cell, cell),
          style = Stroke(width = stroke)
        )
      }
    }
  }
}
