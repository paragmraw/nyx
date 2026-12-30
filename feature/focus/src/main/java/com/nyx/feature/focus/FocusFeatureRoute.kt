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
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Density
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
import com.nyx.core.designsystem.theme.NyxRadius
import com.nyx.core.designsystem.theme.NyxTimerDisplay
import com.nyx.core.designsystem.theme.cappedFontScale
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
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale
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
  // Saveable so a rotation in the middle of a flip-clock session or a manual log does not throw
  // the user back to the timer.
  var flipClockMode by rememberSaveable { mutableStateOf(false) }
  var showManualDialog by rememberSaveable { mutableStateOf(false) }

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
      // displayLarge.copy(fontSize = 84.sp) kept displayLarge's 50sp line box under 84sp glyphs, so
      // the timer's descenders collided with the title below it. NyxTimerDisplay is the mono timer
      // role: overriding both numbers from it keeps the line box derived from the size actually
      // drawn (84sp glyphs, 92sp line).
      // Deliberately NOT capped. Measured on device: a 56sp numeral grows only ~9% when the
      // system font scale doubles, because Android 14+ scales text non-linearly and damps the
      // biggest sizes for us. Applying our own cap on top (fontScale ≤ 1.25) divided the base
      // size down and shrank the digits by a quarter — worse for the user than leaving the
      // platform to it. The only real defect here was the line box, which NyxTimerDisplay fixes.
      Text(
        text = timerText,
        style = NyxTimerDisplay.copy(fontSize = 84.sp, lineHeight = 92.sp),
        color = MaterialTheme.colorScheme.primary,
        maxLines = 1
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
      // Two weighted pills on a 411dp phone leave ~183dp each, which at 200% wrapped
      // "Distractions" mid-word as "Distracti / ons". Stack them once the text is enlarged.
      if (LocalDensity.current.fontScale > 1.3f) {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
          NyxMetricPill(
            label = "Today Focus",
            value = "${state.todayMinutes}m",
            icon = Icons.Outlined.Timer,
            modifier = Modifier.fillMaxWidth()
          )
          NyxMetricPill(
            label = "Distractions",
            value = live.distractionCount.toString(),
            icon = Icons.Outlined.GraphicEq,
            modifier = Modifier.fillMaxWidth(),
            accentColor = MaterialTheme.colorScheme.tertiary
          )
        }
      } else {
        Row(
          modifier = Modifier.fillMaxWidth(),
          horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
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
                // The named timer role rather than displayLarge.copy(fontSize = 56.sp), which
                // carried displayLarge's 50sp line box under 56sp glyphs.
                style = NyxTimerDisplay,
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
          // FlowRow: up to three buttons (Pause / +5m / Finish) in an unweighted Row measured
          // ~500dp at 200% text against a 347dp card, so "Finish" ended up outside the card.
          FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.CenterHorizontally),
            verticalArrangement = Arrangement.spacedBy(8.dp)
          ) {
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
          // FlowRow: four chips fitted on a phone at 100% text and nowhere else.
          FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
          ) {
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
          // Weighted: without it the column measured first and claimed the full width, and on
          // device the Switch was pushed off the right edge of the card at 200% text.
          Column(modifier = Modifier.weight(1f)) {
            Text("Distraction tracking", style = MaterialTheme.typography.titleSmall)
            Text("Counts when you leave the app mid-session", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
          }
          Spacer(Modifier.width(12.dp))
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
              // maxLines alone truncates against the chip's edge without a visible sign, so a long
              // task name simply stopped mid-word. Ellipsis says there is more.
              label = { Text(task.title, maxLines = 1, overflow = TextOverflow.Ellipsis) }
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
      val weekMinutes = state.weeklyMinutesByDay
      // The buckets are the six days before today plus today, so the labels come from the real
      // dates in the user's locale. They were missing entirely: seven bars with no day names and no
      // values were a chart nobody could read, sighted or otherwise.
      val locale = LocalConfiguration.current.locales[0]
      val dayLabels = remember(locale) { weekDayInitials(locale) }
      val chartDescription = weekMinutes.mapIndexed { index, minutes ->
        "${dayLabels.getOrElse(index) { "" }} $minutes min"
      }.joinToString(", ")
      NyxSurfaceCard(modifier = Modifier.fillMaxWidth()) {
        NyxSectionHeader(
          title = "Weekly Focus Distribution (min)",
          // NyxSectionHeader weights its title column. A raw SpaceBetween Row measured the
          // unweighted Text first at its full intrinsic width, so at large text the "Manual Log"
          // chip was squeezed out of the card instead of the title wrapping.
          trailing = {
            AssistChip(
              onClick = { showManualDialog = true },
              label = { Text("Manual Log") },
              leadingIcon = { Icon(Icons.Outlined.Add, null, Modifier.size(16.dp)) }
            )
          }
        )
        Spacer(Modifier.height(14.dp))
        val chartGap = 12.dp
        // State, not a Float: the growth spring used to be read during composition, so every
        // frame of it recomposed this card. It is read inside the Canvas below instead.
        val growState = rememberGrowProgress()
        Canvas(
          modifier = Modifier
            .fillMaxWidth()
            .height(110.dp)
            // The bars are drawn, not laid out, so the numbers behind them are the only thing a
            // screen reader can be given: one sentence with every day and its minutes.
            .semantics { contentDescription = chartDescription }
        ) {
          val grow = growState.value
          val maxVal = (weekMinutes.maxOrNull() ?: 30).coerceAtLeast(30)
          val count = weekMinutes.size
          val gap = chartGap.toPx()
          val barW = (size.width - gap * (count - 1)) / count
          weekMinutes.forEachIndexed { idx, minutes ->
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
        Row(
          modifier = Modifier
            .fillMaxWidth()
            .padding(top = 4.dp)
            // The chart already announces every day and value; seven initials as separate nodes
            // would just repeat it.
            .clearAndSetSemantics { },
          // Seven weighted cells separated by the same gap the Canvas uses, so each initial lands
          // under the centre of its own bar.
          horizontalArrangement = Arrangement.spacedBy(chartGap)
        ) {
          dayLabels.forEach { label ->
            Text(
              text = label,
              style = MaterialTheme.typography.labelSmall,
              color = MaterialTheme.colorScheme.onSurfaceVariant,
              textAlign = TextAlign.Center,
              maxLines = 1,
              modifier = Modifier.weight(1f)
            )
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
          // FlowRow: five chips in an unweighted Row overflowed an AlertDialog at 200% text.
          FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
          ) {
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

/**
 * Narrow weekday initials for the seven days the weekly chart covers, oldest first.
 *
 * The ViewModel buckets sessions into the six days before today plus today, so these are derived
 * from the real dates in the user's locale. A hard-coded "M T W T F S S" is wrong anywhere the week
 * starts on another day, and a run of identical initials is unreadable even where it does not.
 */
private fun weekDayInitials(locale: Locale): List<String> {
  val format = SimpleDateFormat("EEEEE", locale)
  val calendar = Calendar.getInstance()
  calendar.add(Calendar.DAY_OF_YEAR, -6)
  return (0 until 7).map {
    val label = format.format(calendar.time)
    calendar.add(Calendar.DAY_OF_YEAR, 1)
    label
  }
}
