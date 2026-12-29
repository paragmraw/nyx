package com.nyx.feature.focus

import android.Manifest
import android.annotation.SuppressLint
import android.app.Notification
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.SystemClock
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import com.nyx.core.domain.model.AmbientSoundscape
import com.nyx.core.domain.model.FocusMode
import com.nyx.core.domain.model.FocusSession
import com.nyx.core.domain.model.FocusWidgetSnapshot
import com.nyx.core.domain.repository.FocusRepository
import com.nyx.core.domain.repository.FocusWidgetSnapshotStore
import com.nyx.core.domain.repository.WidgetRefreshNotifier
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

data class LiveFocusState(
  val isRunning: Boolean = false,
  val isPaused: Boolean = false,
  val mode: FocusMode = FocusMode.POMODORO,
  val isBreakPhase: Boolean = false,
  val plannedSeconds: Int = 25 * 60,
  val elapsedSeconds: Int = 0,
  val overtimeSeconds: Int = 0,
  val completedCycles: Int = 0,
  val linkedTaskId: String? = null,
  val linkedTaskTitle: String = "",
  val soundscape: AmbientSoundscape = AmbientSoundscape.NONE,
  val strictMode: Boolean = false,
  val distractionCount: Int = 0,
  val sessionStartMillis: Long = 0L
) {
  val remainingSeconds: Int
    get() = if (mode == FocusMode.POMODORO) (plannedSeconds - elapsedSeconds).coerceAtLeast(0) else elapsedSeconds
}

@Singleton
class FocusTimerController @Inject constructor(
  private val focusRepository: FocusRepository,
  private val soundEngine: AmbientSoundEngine,
  private val widgetRefreshNotifier: WidgetRefreshNotifier,
  private val widgetSnapshotStore: FocusWidgetSnapshotStore
) {
  private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
  private val _state = MutableStateFlow(LiveFocusState())
  val state: StateFlow<LiveFocusState> = _state.asStateFlow()
  private var tickerJob: Job? = null

  // Elapsed time is derived from the monotonic clock, never by counting ticks: a `delay(1000)`
  // loop drifts, and with the screen off the CPU suspends so the count simply freezes.
  private var anchorElapsedRealtime: Long = 0L
  private var anchorElapsedSeconds: Int = 0

  fun configure(
    mode: FocusMode? = null,
    plannedMinutes: Int? = null,
    taskId: String? = null,
    taskTitle: String? = null,
    strictMode: Boolean? = null
  ) {
    _state.update { cur ->
      cur.copy(
        mode = mode ?: cur.mode,
        plannedSeconds = plannedMinutes?.let { it * 60 } ?: cur.plannedSeconds,
        linkedTaskId = taskId ?: cur.linkedTaskId,
        linkedTaskTitle = taskTitle ?: cur.linkedTaskTitle,
        strictMode = strictMode ?: cur.strictMode
      )
    }
    publishFocusSnapshot()
  }

  fun setSoundscape(soundscape: AmbientSoundscape) {
    _state.update { it.copy(soundscape = soundscape) }
    if (_state.value.isRunning && !_state.value.isPaused) {
      soundEngine.play(soundscape)
    }
  }

  fun startOrResume(context: Context) {
    val cur = _state.value
    if (cur.isRunning && !cur.isPaused) return
    val startMs = if (!cur.isRunning) System.currentTimeMillis() else cur.sessionStartMillis
    anchorElapsedSeconds = if (cur.isRunning) cur.elapsedSeconds else 0
    anchorElapsedRealtime = SystemClock.elapsedRealtime()
    _state.update {
      it.copy(
        isRunning = true,
        isPaused = false,
        sessionStartMillis = startMs
      )
    }
    if (_state.value.soundscape != AmbientSoundscape.NONE) {
      soundEngine.play(_state.value.soundscape)
    }
    startForegroundServiceSafe(context)
    startTicker()
    publishFocusSnapshot()
  }

  fun pause() {
    if (!_state.value.isRunning) return
    anchorElapsedSeconds = _state.value.elapsedSeconds
    _state.update { it.copy(isPaused = true) }
    tickerJob?.cancel()
    soundEngine.stop()
    publishFocusSnapshot()
  }

  fun addOvertime(extraMinutes: Int = 5) {
    _state.update {
      it.copy(
        plannedSeconds = it.plannedSeconds + extraMinutes * 60,
        overtimeSeconds = it.overtimeSeconds + extraMinutes * 60
      )
    }
    publishFocusSnapshot()
  }

  fun recordDistraction() {
    if (_state.value.isRunning && !_state.value.isPaused && _state.value.strictMode) {
      _state.update { it.copy(distractionCount = it.distractionCount + 1) }
    }
  }

  fun stopAndSave(context: Context, wasCompleted: Boolean = true) {
    tickerJob?.cancel()
    soundEngine.stop()
    val snap = _state.value
    val now = System.currentTimeMillis()
    if (snap.elapsedSeconds >= 5) {
      scope.launch {
        focusRepository.upsertSession(
          FocusSession(
            id = UUID.randomUUID().toString(),
            mode = snap.mode,
            taskId = snap.linkedTaskId,
            titleSnapshot = snap.linkedTaskTitle.ifBlank { "Deep Focus" },
            startMillis = snap.sessionStartMillis.takeIf { it > 0L } ?: (now - snap.elapsedSeconds * 1000L),
            endMillis = now,
            plannedDurationSeconds = snap.plannedSeconds,
            actualDurationSeconds = snap.elapsedSeconds,
            overtimeSeconds = snap.overtimeSeconds,
            soundscape = snap.soundscape,
            strictModeEnabled = snap.strictMode,
            distractionCount = snap.distractionCount,
            wasCompleted = wasCompleted
          )
        )
      }
    }
    _state.update {
      it.copy(
        isRunning = false,
        isPaused = false,
        elapsedSeconds = 0,
        overtimeSeconds = 0,
        distractionCount = 0,
        completedCycles = if (wasCompleted && snap.mode == FocusMode.POMODORO) it.completedCycles + 1 else it.completedCycles
      )
    }
    context.stopService(Intent(context, FocusTimerService::class.java))
    publishFocusSnapshot()
  }

  /**
   * Pushes the current session into the shared widget snapshot and asks the widgets to refresh.
   * Called on every meaningful transition and every 15th ticker second, which is what makes the
   * Focus Timer widget live without a second foreground alarm.
   */
  private fun publishFocusSnapshot() {
    val snap = _state.value
    widgetSnapshotStore.update(
      FocusWidgetSnapshot(
        isRunning = snap.isRunning,
        isPaused = snap.isPaused,
        remainingSeconds = snap.remainingSeconds,
        linkedTaskTitle = snap.linkedTaskTitle
      )
    )
    widgetRefreshNotifier.notifyDataChanged("FOCUS")
  }

  private fun startTicker() {
    tickerJob?.cancel()
    tickerJob = scope.launch {
      while (_state.value.isRunning && !_state.value.isPaused) {
        // Poll faster than 1s so whole-second boundaries are observed promptly, but only emit
        // when the derived value actually changes.
        delay(250L)
        val elapsed = anchorElapsedSeconds +
          ((SystemClock.elapsedRealtime() - anchorElapsedRealtime) / 1_000L).toInt()
        if (elapsed != _state.value.elapsedSeconds) {
          _state.update { it.copy(elapsedSeconds = elapsed) }
          if (elapsed % 15 == 0) {
            publishFocusSnapshot()
          }
        }
      }
    }
  }

  private fun startForegroundServiceSafe(context: Context) {
    runCatching {
      val intent = Intent(context, FocusTimerService::class.java)
      if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
        context.startForegroundService(intent)
      } else {
        context.startService(intent)
      }
    }
  }
}

@AndroidEntryPoint
class FocusTimerService : Service() {

  @Inject lateinit var controller: FocusTimerController

  private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
  private var notificationJob: Job? = null

  override fun onBind(intent: Intent?): IBinder? = null

  override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
    // A sticky restart after process death arrives with a null intent and a fresh, idle
    // controller. Posting a fabricated "25:00" foreground notification that nothing ever stops is
    // worse than ending the service.
    if (intent == null && !controller.state.value.isRunning) {
      stopSelf()
      return START_NOT_STICKY
    }

    when (intent?.action) {
      ACTION_PAUSE -> controller.pause()
      ACTION_RESUME -> controller.startOrResume(this)
      ACTION_STOP -> {
        controller.stopAndSave(this, wasCompleted = false)
        stopSelf()
        return START_NOT_STICKY
      }
    }

    val notification = buildNotification()
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
      startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
    } else {
      startForeground(NOTIFICATION_ID, notification)
    }
    observeStateForNotification()
    return START_STICKY
  }

  /** Keeps the foreground notification's countdown live while the timer ticks. */
  // The POST_NOTIFICATIONS check lives inside the collector; lint cannot see it through the
  // TIRAMISU branch, so it is suppressed here rather than removing a real runtime guard.
  @SuppressLint("MissingPermission")
  private fun observeStateForNotification() {
    if (notificationJob?.isActive == true) return
    notificationJob = serviceScope.launch {
      controller.state.collect { state ->
        if (!state.isRunning) return@collect
        // Posting a normal notification on Android 13+ needs POST_NOTIFICATIONS; the foreground
        // entry itself does not, so the live refresh is skipped when the user denied it.
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
          checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
        ) {
          NotificationManagerCompat.from(this@FocusTimerService)
            .notify(NOTIFICATION_ID, buildNotification())
        }
      }
    }
  }

  override fun onDestroy() {
    notificationJob?.cancel()
    serviceScope.cancel()
    super.onDestroy()
  }

  private fun buildNotification(): Notification {
    val st = controller.state.value
    val mins = st.remainingSeconds / 60
    val secs = st.remainingSeconds % 60
    val formatted = "%02d:%02d".format(mins, secs)

    val pauseOrResumeAction = if (st.isPaused) ACTION_RESUME else ACTION_PAUSE
    val pauseOrResumeLabel = if (st.isPaused) "Resume" else "Pause"

    val togglePending = PendingIntent.getService(
      this, 101,
      Intent(this, FocusTimerService::class.java).apply { action = pauseOrResumeAction },
      PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
    )
    val stopPending = PendingIntent.getService(
      this, 102,
      Intent(this, FocusTimerService::class.java).apply { action = ACTION_STOP },
      PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
    )

    return NotificationCompat.Builder(this, "nyx_focus")
      .setSmallIcon(android.R.drawable.ic_lock_idle_alarm)
      .setContentTitle("Nyx Focus • $formatted")
      .setContentText(
        buildString {
          append(st.linkedTaskTitle.ifBlank { st.mode.name })
          if (st.soundscape != AmbientSoundscape.NONE) append(" • ${st.soundscape.displayName}")
        }
      )
      .setOngoing(true)
      .setOnlyAlertOnce(true)
      .addAction(0, pauseOrResumeLabel, togglePending)
      .addAction(0, "Stop", stopPending)
      .build()
  }

  companion object {
    const val NOTIFICATION_ID = 7701
    const val ACTION_PAUSE = "com.nyx.FOCUS_PAUSE"
    const val ACTION_RESUME = "com.nyx.FOCUS_RESUME"
    const val ACTION_STOP = "com.nyx.FOCUS_STOP"
  }
}
