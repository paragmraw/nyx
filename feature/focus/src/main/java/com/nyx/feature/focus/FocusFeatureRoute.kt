package com.nyx.feature.focus

import android.app.Activity
import android.view.WindowManager
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Fullscreen
import androidx.compose.material.icons.outlined.GraphicEq
import androidx.compose.material.icons.outlined.Timer
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.nyx.core.designsystem.components.NyxMetricPill
import com.nyx.core.designsystem.components.NyxProgressRing
import com.nyx.core.designsystem.components.NyxRollingDigits
import com.nyx.core.designsystem.components.NyxSectionHeader
import com.nyx.core.designsystem.components.NyxSurfaceCard
import com.nyx.core.designsystem.theme.NyxMonoFont
import com.nyx.core.designsystem.theme.NyxRadius
import com.nyx.core.designsystem.theme.rememberGrowProgress
import com.nyx.core.designsystem.theme.rememberPaperShape
import com.nyx.core.domain.engine.FilterEvaluator
import com.nyx.core.domain.model.AmbientSoundscape
import com.nyx.core.domain.model.FocusMode
import com.nyx.core.domain.model.FocusSession
import com.nyx.core.domain.model.SmartListType
import com.nyx.core.domain.model.TaskItem
import com.nyx.core.domain.repository.FocusRepository
import com.nyx.core.domain.repository.TaskRepository
import com.nyx.core.platform.NotificationPermission
import com.nyx.core.platform.rememberNotificationPermissionRequester
import com.nyx.feature.focus.ambient.FocusAmbientLayer
import com.nyx.feature.focus.ambient.toAmbientSession
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.util.UUID
import javax.inject.Inject

data class FocusUiState(
  val live: LiveFocusState = LiveFocusState(),
  val todayMinutes: Int = 0,
  val weeklyMinutesByDay: List<Int> = List(7) { 0 },
  val recentSessions: List<FocusSession> = emptyList(),
  val linkableTasks: List<TaskItem> = emptyList()
)

@HiltViewModel
class FocusViewModel @Inject constructor(
  val controller: FocusTimerController,
  private val focusRepository: FocusRepository,
  taskRepository: TaskRepository
) : ViewModel() {

  private val now = System.currentTimeMillis()
  private val sevenDaysAgo = FilterEvaluator.startOfDay(now) - 6 * 86_400_000L

  val uiState: StateFlow<FocusUiState> = combine(
    controller.state,
    focusRepository.observeFocusSessions(sevenDaysAgo, Long.MAX_VALUE),
    taskRepository.observeSmartList(SmartListType.ALL, now)
  ) { live, sessions, tasks ->
    val todayStart = FilterEvaluator.startOfDay(System.currentTimeMillis())
    val todaySecs = sessions.filter { it.startMillis >= todayStart }.sumOf { it.actualDurationSeconds + it.overtimeSeconds }
    val buckets = (0..6).map { dayOffset ->
      val dayStart = sevenDaysAgo + dayOffset * 86_400_000L
      val dayEnd = FilterEvaluator.endOfDay(dayStart)
      sessions.filter { it.startMillis in dayStart..dayEnd }.sumOf { it.actualDurationSeconds + it.overtimeSeconds } / 60
    }
    FocusUiState(
      live = live,
      todayMinutes = todaySecs / 60,
      weeklyMinutesByDay = buckets,
      recentSessions = sessions.take(15),
      linkableTasks = tasks.filter { !it.isNote }.take(15)
    )
  }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), FocusUiState())

  fun addManualSession(title: String, minutes: Int) {
    val nowMs = System.currentTimeMillis()
    val durSec = minutes.coerceIn(1, 480) * 60
    viewModelScope.launch {
      focusRepository.upsertSession(
        FocusSession(
          id = UUID.randomUUID().toString(),
          mode = FocusMode.POMODORO,
          titleSnapshot = title.ifBlank { "Manual Focus Log" },
          startMillis = nowMs - durSec * 1000L,
          endMillis = nowMs,
          plannedDurationSeconds = durSec,
          actualDurationSeconds = durSec,
          wasCompleted = true
        )
      )
    }
  }

  fun deleteSession(id: String) {
    viewModelScope.launch { focusRepository.deleteSessions(listOf(id)) }
  }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun FocusFeatureRoute(
  modifier: Modifier = Modifier,
  startOnOpen: Boolean = false,
  onStartHandled: () -> Unit = {},
  viewModel: FocusViewModel = hiltViewModel()
) {
  val state by viewModel.uiState.collectAsStateWithLifecycle()
  val context = LocalContext.current
  val lifecycleOwner = LocalLifecycleOwner.current
  var flipClockMode by remember { mutableStateOf(false) }
  var showManualDialog by remember { mutableStateOf(false) }

  // Starting a session without POST_NOTIFICATIONS leaves the foreground notification invisible,
  // so the user gets no timer in the shade and no reminder delivery. Ask at the point of use.
  var notificationGranted by remember { mutableStateOf(NotificationPermission.isGranted(context)) }
  var startSessionAfterGrant by remember { mutableStateOf(false) }
  val requestNotificationPermission = rememberNotificationPermissionRequester { granted ->
    notificationGranted = granted
    if (startSessionAfterGrant) {
      startSessionAfterGrant = false
      viewModel.controller.startOrResume(context)
    }
  }

  // Reached from the Focus widget or a reminder notification's "START_FOCUS" action.
  LaunchedEffect(startOnOpen) {
    if (!startOnOpen) return@LaunchedEffect
    if (NotificationPermission.isGranted(context)) {
      viewModel.controller.startOrResume(context)
      onStartHandled()
    } else {
      startSessionAfterGrant = true
      requestNotificationPermission()
      onStartHandled()
    }
  }

  // Strict Mode distraction observer when user backgrounds the app mid-session
  DisposableEffect(lifecycleOwner) {
    val observer = LifecycleEventObserver { _, event ->
      when (event) {
        Lifecycle.Event.ON_STOP -> viewModel.controller.recordDistraction()
        Lifecycle.Event.ON_RESUME ->
          notificationGranted = NotificationPermission.isGranted(context)
        else -> Unit
      }
    }
    lifecycleOwner.lifecycle.addObserver(observer)
    onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
  }

  // Screen Always On during Flip-Clock mode
  DisposableEffect(flipClockMode) {
    val window = (context as? Activity)?.window
    if (flipClockMode) window?.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    onDispose { window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) }
  }

  val live = state.live
  val mins = live.remainingSeconds / 60
  val secs = live.remainingSeconds % 60
  val timerText = "%02d:%02d".format(mins, secs)

  if (flipClockMode) {
    Column(
      modifier = modifier.fillMaxSize().padding(24.dp),
      horizontalAlignment = Alignment.CenterHorizontally,
      verticalArrangement = Arrangement.Center
    ) {
      Text(
        text = timerText,
        style = MaterialTheme.typography.displayLarge.copy(fontFamily = NyxMonoFont, fontSize = 84.sp),
        color = MaterialTheme.colorScheme.primary
      )
      Spacer(Modifier.height(12.dp))
      Text(live.linkedTaskTitle.ifBlank { "Deep Focus • Screen Kept On" }, style = MaterialTheme.typography.titleMedium)
      Spacer(Modifier.height(24.dp))
      OutlinedButton(onClick = { flipClockMode = false }) { Text("Exit Flip-Clock") }
    }
    return
  }

  LazyColumn(
    modifier = modifier.fillMaxSize(),
    contentPadding = PaddingValues(16.dp),
    verticalArrangement = Arrangement.spacedBy(16.dp)
  ) {
    item {
      Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        NyxMetricPill(
          label = "Today Focus",
          value = "${state.todayMinutes}m",
          icon = Icons.Outlined.Timer,
          modifier = Modifier.weight(1f)
        )
        NyxMetricPill(
          label = "Distractions",
          value = live.distractionCount.toString(),
          icon = Icons.Outlined.GraphicEq,
          modifier = Modifier.weight(1f),
          accentColor = MaterialTheme.colorScheme.tertiary
        )
      }
    }

    if (!notificationGranted) {
      item {
        NyxSurfaceCard(modifier = Modifier.fillMaxWidth()) {
          Text("Notifications are off", style = MaterialTheme.typography.titleSmall)
          Spacer(Modifier.height(4.dp))
          Text(
            "The timer still runs, but it won't show in the notification shade and reminders won't be delivered.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
          )
          Spacer(Modifier.height(8.dp))
          TextButton(
            onClick = {
              startSessionAfterGrant = false
              requestNotificationPermission()
            },
            modifier = Modifier.testTag("focus_allow_notifications_button")
          ) { Text("Allow notifications") }
        }
      }
    }

    // Mode Selector & Timer Card
    item {
      // The one hero surface on the screen, so it is the one place a continuously-curved
      // (squircle) corner is legible. List rows stay on the cheap analytic rounded rect.
      val timerCardShape = rememberPaperShape(NyxRadius.hero)
      NyxSurfaceCard(modifier = Modifier.fillMaxWidth(), shape = timerCardShape) {
        Row(
          modifier = Modifier.fillMaxWidth(),
          horizontalArrangement = Arrangement.SpaceBetween,
          verticalAlignment = Alignment.CenterVertically
        ) {
          Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(
              selected = live.mode == FocusMode.POMODORO,
              onClick = { viewModel.controller.configure(mode = FocusMode.POMODORO) },
              label = { Text("Pomodoro") },
              modifier = Modifier.testTag("focus_mode_pomodoro")
            )
            FilterChip(
              selected = live.mode == FocusMode.STOPWATCH,
              onClick = { viewModel.controller.configure(mode = FocusMode.STOPWATCH) },
              label = { Text("Stopwatch") },
              modifier = Modifier.testTag("focus_mode_stopwatch")
            )
          }
          IconButton(onClick = { flipClockMode = true }) {
            Icon(Icons.Outlined.Fullscreen, contentDescription = "Flip-clock always-on screen")
          }
        }

        Spacer(Modifier.height(16.dp))
        Column(modifier = Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
          // The ring answers "how far through am I?" at a glance: "14:37" needs arithmetic, a 40%
          // arc does not. Only shown for a fixed-length session — a stopwatch has no meaningful
          // proportion, so it gets the bare track.
          val ringProgress = if (live.mode == FocusMode.POMODORO && live.plannedSeconds > 0) {
            (1f - live.remainingSeconds.toFloat() / live.plannedSeconds.toFloat()).coerceIn(0f, 1f)
          } else {
            null
          }
          // The ambient layer lives behind the dial on its own 296dp stage: the progress ring is
          // 216dp across, so the Verlet halo (43% of the stage) circles it with room to breathe,
          // and the spark field orbits outside the ring without crossing the digits.
          Box(
            modifier = Modifier.fillMaxWidth().height(296.dp),
            contentAlignment = Alignment.Center
          ) {
            FocusAmbientLayer(
              session = remember(live) { live.toAmbientSession() },
              modifier = Modifier.matchParentSize()
            )
            Box(modifier = Modifier.size(216.dp), contentAlignment = Alignment.Center) {
              NyxProgressRing(progress = ringProgress, modifier = Modifier.fillMaxSize())
              // Digits roll rather than being swapped, so a running timer reads as a mechanism
              // instead of a label that occasionally changes. Cheap: at one tick per second only the
              // seconds' digits actually differ, so only those animate.
              NyxRollingDigits(
                text = timerText,
                style = MaterialTheme.typography.displayLarge.copy(fontFamily = NyxMonoFont, fontSize = 56.sp),
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.testTag("focus_timer_display")
              )
            }
          }
          if (live.linkedTaskTitle.isNotBlank()) {
            Spacer(Modifier.height(4.dp))
            Text("Linked: ${live.linkedTaskTitle}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.secondary)
          }
          Spacer(Modifier.height(16.dp))
          Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            if (!live.isRunning || live.isPaused) {
              Button(
                onClick = {
                  if (notificationGranted) {
                    viewModel.controller.startOrResume(context)
                  } else {
                    // Ask first, then start regardless so a denial doesn't block the timer.
                    startSessionAfterGrant = true
                    requestNotificationPermission()
                  }
                },
                modifier = Modifier.testTag("focus_start_button")
              ) {
                Icon(Icons.Rounded.PlayArrow, null)
                Spacer(Modifier.width(4.dp))
                Text(if (live.isPaused) "Resume" else "Start")
              }
            } else {
              OutlinedButton(
                onClick = { viewModel.controller.pause() },
                modifier = Modifier.testTag("focus_pause_button")
              ) {
                Icon(Icons.Rounded.Pause, null)
                Spacer(Modifier.width(4.dp))
                Text("Pause")
              }
            }
            if (live.isRunning) {
              OutlinedButton(onClick = { viewModel.controller.addOvertime(5) }) { Text("+5m") }
              Button(
                onClick = { viewModel.controller.stopAndSave(context, wasCompleted = true) },
                modifier = Modifier.testTag("focus_stop_button")
              ) {
                Icon(Icons.Rounded.Stop, null)
                Spacer(Modifier.width(4.dp))
                Text("Finish")
              }
            }
          }
        }

        if (!live.isRunning && live.mode == FocusMode.POMODORO) {
          Spacer(Modifier.height(14.dp))
          Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf(15, 25, 45, 60).forEach { m ->
              FilterChip(
                selected = live.plannedSeconds == m * 60,
                onClick = { viewModel.controller.configure(plannedMinutes = m) },
                label = { Text("${m}m") }
              )
            }
          }
        }

        Spacer(Modifier.height(12.dp))
        Row(
          modifier = Modifier.fillMaxWidth(),
          horizontalArrangement = Arrangement.SpaceBetween,
          verticalAlignment = Alignment.CenterVertically
        ) {
          Column {
            Text("Distraction tracking", style = MaterialTheme.typography.titleSmall)
            Text("Counts when you leave the app mid-session", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
          }
          Switch(
            checked = live.strictMode,
            onCheckedChange = { viewModel.controller.configure(strictMode = it) },
            modifier = Modifier.semantics {
              contentDescription = "Distraction tracking"
              stateDescription = if (live.strictMode) "On" else "Off"
            }
          )
        }
      }
    }

    // Link to Active Task
    if (state.linkableTasks.isNotEmpty()) {
      item {
        NyxSectionHeader(title = "Link Focus to Task")
        Spacer(Modifier.height(8.dp))
        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
          items(state.linkableTasks, key = { it.id }) { task ->
            FilterChip(
              selected = live.linkedTaskId == task.id,
              onClick = { viewModel.controller.configure(taskId = task.id, taskTitle = task.title) },
              label = { Text(task.title, maxLines = 1) }
            )
          }
        }
      }
    }

    // Built-In Procedural Ambient White Noise Generator
    item {
      NyxSectionHeader(title = "Ambient sound", subtitle = "Looping audio that plays offline")
      Spacer(Modifier.height(8.dp))
      FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        AmbientSoundscape.entries.forEach { sound ->
          FilterChip(
            selected = live.soundscape == sound,
            onClick = { viewModel.controller.setSoundscape(sound) },
            label = { Text(sound.displayName) }
          )
        }
      }
    }

    // Weekly Focus Distribution Bar Chart
    item {
      val barColor = MaterialTheme.colorScheme.primary
      val trackColor = MaterialTheme.colorScheme.surfaceVariant
      NyxSurfaceCard(modifier = Modifier.fillMaxWidth()) {
        Row(
          modifier = Modifier.fillMaxWidth(),
          horizontalArrangement = Arrangement.SpaceBetween,
          verticalAlignment = Alignment.CenterVertically
        ) {
          Text("Weekly Focus Distribution (min)", style = MaterialTheme.typography.titleMedium)
          AssistChip(
            onClick = { showManualDialog = true },
            label = { Text("Manual Log") },
            leadingIcon = { Icon(Icons.Outlined.Add, null, Modifier.size(16.dp)) }
          )
        }
        Spacer(Modifier.height(14.dp))
        val grow = rememberGrowProgress()
        Canvas(modifier = Modifier.fillMaxWidth().height(110.dp)) {
          val maxVal = (state.weeklyMinutesByDay.maxOrNull() ?: 30).coerceAtLeast(30)
          val count = state.weeklyMinutesByDay.size
          val gap = 12.dp.toPx()
          val barW = (size.width - gap * (count - 1)) / count
          state.weeklyMinutesByDay.forEachIndexed { idx, minutes ->
            val left = idx * (barW + gap)
            drawRoundRect(
              color = trackColor,
              topLeft = Offset(left, 0f),
              size = Size(barW, size.height),
              cornerRadius = CornerRadius(minOf(barW / 2f, NyxRadius.cell.toPx()))
            )
            val h = (minutes.toFloat() / maxVal) * size.height * grow
            if (h > 0f) {
              drawRoundRect(
                color = barColor,
                topLeft = Offset(left, size.height - h),
                size = Size(barW, h),
                cornerRadius = CornerRadius(minOf(barW / 2f, NyxRadius.cell.toPx()))
              )
            }
          }
        }
      }
    }

    // Focus History Records
    if (state.recentSessions.isNotEmpty()) {
      item { NyxSectionHeader(title = "Recent Focus Records") }
      items(state.recentSessions, key = { it.id }) { session ->
        NyxSurfaceCard(modifier = Modifier.fillMaxWidth(), contentPadding = PaddingValues(12.dp)) {
          Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
          ) {
            Column(modifier = Modifier.weight(1f)) {
              Text(session.titleSnapshot, style = MaterialTheme.typography.titleSmall)
              Text(
                text = "${session.actualDurationSeconds / 60}m ${session.actualDurationSeconds % 60}s • ${session.mode.name}",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
              )
            }
            IconButton(onClick = { viewModel.deleteSession(session.id) }) {
              Icon(Icons.Outlined.Delete, contentDescription = "Delete session")
            }
          }
        }
      }
    }
  }

  if (showManualDialog) {
    var title by remember { mutableStateOf("") }
    var minsInput by remember { mutableIntStateOf(25) }
    AlertDialog(
      onDismissRequest = { showManualDialog = false },
      title = { Text("Add Manual Focus Log") },
      text = {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
          OutlinedTextField(value = title, onValueChange = { title = it }, label = { Text("Session label") }, singleLine = true)
          Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf(15, 25, 45, 60, 90).forEach { m ->
              FilterChip(selected = minsInput == m, onClick = { minsInput = m }, label = { Text("${m}m") })
            }
          }
        }
      },
      confirmButton = {
        TextButton(onClick = {
          viewModel.addManualSession(title, minsInput)
          showManualDialog = false
        }) { Text("Save") }
      },
      dismissButton = { TextButton(onClick = { showManualDialog = false }) { Text("Cancel") } }
    )
  }
}
