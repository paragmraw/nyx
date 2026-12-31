package com.nyx.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.nyx.assistant.ActionExecutionOutcome
import com.nyx.assistant.AssistantActionExecutor
import com.nyx.assistant.AssistantNavigationTarget
import com.nyx.core.domain.engine.DayMath
import com.nyx.core.domain.model.ActionExecutionStatus
import com.nyx.core.domain.model.AssistantActionType
import com.nyx.core.domain.model.AssistantConnectionMode
import com.nyx.core.domain.model.AssistantControlAction
import com.nyx.core.domain.model.AssistantMemoryItem
import com.nyx.core.domain.model.AssistantMode
import com.nyx.core.domain.model.AssistantProposal
import com.nyx.core.domain.model.AssistantSession
import com.nyx.core.domain.model.ProposalStatus
import com.nyx.core.domain.model.ProposedTaskDraft
import com.nyx.core.domain.model.SmartListType
import com.nyx.core.domain.model.TaskPriority
import com.nyx.core.domain.model.TaskStatus
import com.nyx.core.domain.repository.CountdownRepository
import com.nyx.core.domain.repository.FocusRepository
import com.nyx.core.domain.repository.HabitRepository
import com.nyx.core.domain.repository.NyxAiRepository
import com.nyx.core.domain.repository.TaskRepository
import com.nyx.feature.focus.FocusTimerController
import com.nyx.feature.focus.LiveFocusState
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.util.TimeZone
import java.util.UUID
import javax.inject.Inject

/** Live, at-a-glance snapshot of the user's workspace shown in the Nyx AI pulse bar. */
data class WorkspacePulse(
  val todayTaskCount: Int = 0,
  val overdueTaskCount: Int = 0,
  val completedHabitsToday: Int = 0,
  val totalHabits: Int = 0,
  val todayFocusMinutes: Int = 0,
  val countdownCount: Int = 0,
  val liveFocus: LiveFocusState = LiveFocusState(),
  val pendingProposalCount: Int = 0
)

/** A composer slash command surfaced as a tappable suggestion. */
data class SlashCommandOption(
  val command: String,
  val label: String,
  val description: String,
  val template: String
)

/** Slash commands understood by both the offline engine and the cloud Nyx AI agent. */
val NyxAiSlashCommands: List<SlashCommandOption> = listOf(
  SlashCommandOption("/plan", "Plan my day", "Build today's plan from tasks, habits and focus", "/plan"),
  SlashCommandOption("/calendar", "Calendar", "Unified Google Calendar & task schedule for today and tomorrow", "/calendar"),
  SlashCommandOption("/free", "Free windows", "Find open focus windows in today's schedule", "/free"),
  SlashCommandOption("/conflicts", "Conflicts", "Check overlapping events and merged duplicates", "/conflicts"),
  SlashCommandOption("/sync-calendars", "Sync calendars", "Refresh Google Calendar & ICS feeds and deduplicate", "/sync-calendars"),
  SlashCommandOption("/focus", "Start focus", "Start a sprint, e.g. /focus 25 Write report", "/focus 25 "),
  SlashCommandOption("/habit", "New habit", "Create a habit or get habit coaching", "/habit "),
  SlashCommandOption("/checkin", "Check in habit", "Log today's completion for a habit", "/checkin "),
  SlashCommandOption("/countdown", "New countdown", "e.g. /countdown Launch 14d or 2026-12-31", "/countdown "),
  SlashCommandOption("/complete", "Complete task", "Mark a task as done by name", "/complete "),
  SlashCommandOption("/audit", "Audit backlog", "Find overdue and stale tasks to clean up", "/audit"),
  SlashCommandOption("/review", "Weekly review", "Review the week and stage next priorities", "/review"),
  SlashCommandOption("/open", "Open screen", "Jump to tasks, focus, habits, settings", "/open "),
  SlashCommandOption("/theme", "Change theme", "/theme dark, light or system", "/theme ")
)

data class AssistantUiState(
  val sessions: List<AssistantSession> = emptyList(),
  val activeSession: AssistantSession? = null,
  val composerText: String = "",
  val selectedMode: AssistantMode = AssistantMode.CHAT,
  val isThinking: Boolean = false,
  val isLoadingSessions: Boolean = false,
  val isMutatingProposal: Boolean = false,
  val connectionMode: AssistantConnectionMode = AssistantConnectionMode.OFFLINE_FALLBACK,
  val reviewingProposal: AssistantProposal? = null,
  val statusMessage: String? = null,
  val errorMessage: String? = null,
  val showSessionDrawer: Boolean = false,
  val workspacePulse: WorkspacePulse = WorkspacePulse(),
  val memories: List<AssistantMemoryItem> = emptyList(),
  val showMemorySheet: Boolean = false,
  val isLoadingMemories: Boolean = false,
  val showWorkspacePulse: Boolean = true,
  val slashSuggestions: List<SlashCommandOption> = emptyList(),
  val executingActionId: String? = null
)

@HiltViewModel
class AssistantViewModel private constructor(
  private val nyxAiRepository: NyxAiRepository,
  private val taskRepository: TaskRepository?,
  private val habitRepository: HabitRepository?,
  private val focusRepository: FocusRepository?,
  private val countdownRepository: CountdownRepository?,
  private val focusTimerController: FocusTimerController?,
  private val actionExecutor: AssistantActionExecutor?,
  @Suppress("UNUSED_PARAMETER") marker: Unit
) : ViewModel() {

  @Inject
  constructor(
    nyxAiRepository: NyxAiRepository,
    taskRepository: TaskRepository,
    habitRepository: HabitRepository,
    focusRepository: FocusRepository,
    countdownRepository: CountdownRepository,
    focusTimerController: FocusTimerController,
    actionExecutor: AssistantActionExecutor
  ) : this(
    nyxAiRepository,
    taskRepository,
    habitRepository,
    focusRepository,
    countdownRepository,
    focusTimerController,
    actionExecutor,
    Unit
  )

  /** Chat-only construction (no live workspace pulse or action execution). */
  constructor(nyxAiRepository: NyxAiRepository) : this(
    nyxAiRepository, null, null, null, null, null, null, Unit
  )

  private val _state = MutableStateFlow(AssistantUiState())
  val state: StateFlow<AssistantUiState> = _state.asStateFlow()

  private val _navigationEvents = MutableSharedFlow<AssistantNavigationTarget>(
    extraBufferCapacity = 8
  )
  val navigationEvents: SharedFlow<AssistantNavigationTarget> = _navigationEvents.asSharedFlow()

  init {
    viewModelScope.launch {
      nyxAiRepository.sessions.collect { sessions ->
        _state.update { current ->
          val activeId = current.activeSession?.id
          val updatedActive = if (activeId != null) {
            val fromList = sessions.firstOrNull { it.id == activeId }
            when {
              fromList == null -> null
              fromList.messages.isEmpty() && current.activeSession.messages.isNotEmpty() -> {
                fromList.copy(
                  messages = current.activeSession.messages,
                  proposals = current.activeSession.proposals
                )
              }
              else -> fromList
            }
          } else {
            current.activeSession
          }
          current.copy(
            sessions = sessions,
            activeSession = updatedActive,
            workspacePulse = current.workspacePulse.copy(
              pendingProposalCount = sessions.sumOf { it.pendingProposalCount }
            )
          )
        }
      }
    }
    viewModelScope.launch {
      nyxAiRepository.connectionMode.collect { mode ->
        _state.update { it.copy(connectionMode = mode) }
      }
    }
    viewModelScope.launch {
      nyxAiRepository.memories.collect { memories ->
        _state.update { it.copy(memories = memories) }
      }
    }
    observeWorkspacePulse()
    refreshSessions()
  }

  @OptIn(ExperimentalCoroutinesApi::class)
  private fun observeWorkspacePulse() {
    // Emits immediately, then again at every local midnight: the day window used to be captured
    // once when the ViewModel was created, so an app left in Recents overnight kept yesterday's
    // "today" counts and habit check-ins.
    val epochDayTick: Flow<Long> = flow {
      while (true) {
        emit(DayMath.todayEpochDay())
        val zone = TimeZone.getDefault()
        val now = System.currentTimeMillis()
        val nextMidnight = DayMath.startOfEpochDay(DayMath.epochDay(now, zone) + 1, zone)
        delay((nextMidnight - now).coerceAtLeast(1_000L))
      }
    }

    taskRepository?.let { repo ->
      viewModelScope.launch {
        epochDayTick.flatMapLatest { epochDay ->
          repo.observeSmartList(SmartListType.ALL, System.currentTimeMillis())
            .catch { emit(emptyList()) }
            .map { tasks -> epochDay to tasks }
        }.collect { (epochDay, tasks) ->
          val dayStart = DayMath.startOfEpochDay(epochDay)
          val dayEnd = DayMath.endOfEpochDay(epochDay) + 1
          val active = tasks.filter { it.status == TaskStatus.ACTIVE && !it.isNote }
          val todayCount = active.count { (it.dueMillis ?: Long.MAX_VALUE) in dayStart until dayEnd }
          val overdue = active.count { (it.dueMillis ?: Long.MAX_VALUE) < dayStart }
          updatePulse { it.copy(todayTaskCount = todayCount, overdueTaskCount = overdue) }
        }
      }
    }
    habitRepository?.let { repo ->
      viewModelScope.launch {
        repo.observeActiveHabits().catch { }.collect { habits ->
          updatePulse { it.copy(totalHabits = habits.count { h -> !h.isArchived }) }
        }
      }
      viewModelScope.launch {
        epochDayTick.flatMapLatest { epochDay ->
          repo.observeLogsForDateRange(epochDay, epochDay).catch { emit(emptyList()) }
        }.collect { logs ->
          val done = logs.filter { it.isCompleted }.map { it.habitId }.distinct().size
          updatePulse { it.copy(completedHabitsToday = done) }
        }
      }
    }
    focusRepository?.let { repo ->
      viewModelScope.launch {
        epochDayTick.flatMapLatest { epochDay ->
          repo.observeFocusSessions(
            DayMath.startOfEpochDay(epochDay),
            DayMath.endOfEpochDay(epochDay) + 1
          ).catch { emit(emptyList()) }
        }.collect { sessions ->
          val minutes = sessions.sumOf { it.actualDurationSeconds } / 60
          updatePulse { it.copy(todayFocusMinutes = minutes) }
        }
      }
    }
    countdownRepository?.let { repo ->
      viewModelScope.launch {
        repo.observeCountdowns().catch { }.collect { items ->
          updatePulse { it.copy(countdownCount = items.size) }
        }
      }
    }
    focusTimerController?.let { controller ->
      viewModelScope.launch {
        controller.state.collect { live -> updatePulse { it.copy(liveFocus = live) } }
      }
    }
  }

  private fun updatePulse(transform: (WorkspacePulse) -> WorkspacePulse) {
    _state.update { it.copy(workspacePulse = transform(it.workspacePulse)) }
  }

  fun refreshSessions() {
    viewModelScope.launch {
      _state.update { it.copy(isLoadingSessions = true) }
      nyxAiRepository.refreshSessions()
        .onSuccess { list ->
          _state.update { current ->
            val currentActiveId = current.activeSession?.id
            val nextActive = currentActiveId?.let { id ->
              list.firstOrNull { it.id == id }
            } ?: list.firstOrNull()
            current.copy(
              sessions = list,
              activeSession = if (
                nextActive != null &&
                nextActive.id == currentActiveId &&
                nextActive.messages.isEmpty() &&
                current.activeSession.messages.isNotEmpty()
              ) {
                nextActive.copy(
                  messages = current.activeSession.messages,
                  proposals = current.activeSession.proposals
                )
              } else {
                nextActive
              },
              isLoadingSessions = false
            )
          }
          val active = _state.value.activeSession
          if (active != null && active.messages.isEmpty()) {
            nyxAiRepository.loadSession(active.id)
              .onSuccess { loaded ->
                _state.update { current ->
                  if (current.activeSession?.id == loaded.id) {
                    current.copy(activeSession = loaded)
                  } else {
                    current
                  }
                }
              }
          }
        }
        .onFailure { error ->
          _state.update {
            it.copy(
              isLoadingSessions = false,
              errorMessage = error.message ?: "Could not load assistant sessions."
            )
          }
        }
    }
  }

  fun startNewSession() {
    viewModelScope.launch {
      _state.update { it.copy(errorMessage = null, statusMessage = null, showSessionDrawer = false) }
      nyxAiRepository.createSession()
        .onSuccess { session ->
          _state.update {
            it.copy(
              activeSession = session,
              composerText = "",
              selectedMode = AssistantMode.CHAT,
              reviewingProposal = null
            )
          }
        }
        .onFailure { error ->
          _state.update {
            it.copy(errorMessage = error.message ?: "Could not start a new session.")
          }
        }
    }
  }

  fun selectSession(sessionId: String) {
    viewModelScope.launch {
      _state.update { it.copy(showSessionDrawer = false, errorMessage = null, reviewingProposal = null) }
      nyxAiRepository.loadSession(sessionId)
        .onSuccess { session ->
          _state.update { it.copy(activeSession = session) }
        }
        .onFailure { error ->
          _state.update { it.copy(errorMessage = error.message ?: "Could not open session.") }
        }
    }
  }

  fun deleteSession(sessionId: String) {
    viewModelScope.launch {
      nyxAiRepository.deleteSession(sessionId)
        .onSuccess {
          _state.update { current ->
            val remaining = current.sessions.filterNot { it.id == sessionId }
            val nextActive = if (current.activeSession?.id == sessionId) {
              remaining.firstOrNull()
            } else {
              current.activeSession
            }
            val clearedReview = if (current.reviewingProposal?.sessionId == sessionId) {
              null
            } else {
              current.reviewingProposal
            }
            current.copy(
              sessions = remaining,
              activeSession = nextActive,
              reviewingProposal = clearedReview,
              statusMessage = "Session deleted."
            )
          }
        }
        .onFailure { error ->
          _state.update { it.copy(errorMessage = error.message ?: "Could not delete session.") }
        }
    }
  }

  fun setSessionDrawerVisible(visible: Boolean) {
    _state.update { it.copy(showSessionDrawer = visible) }
  }

  fun updateComposerText(text: String) {
    _state.update {
      it.copy(
        composerText = text,
        errorMessage = null,
        slashSuggestions = computeSlashSuggestions(text)
      )
    }
  }

  private fun computeSlashSuggestions(text: String): List<SlashCommandOption> {
    if (!text.startsWith("/")) return emptyList()
    // Once the user is typing arguments (a space after the command) the menu has done its job.
    if (text.any { it.isWhitespace() }) return emptyList()
    val prefix = text.lowercase()
    return NyxAiSlashCommands.filter { it.command.startsWith(prefix) }
  }

  fun applySlashSuggestion(option: SlashCommandOption) {
    _state.update {
      it.copy(
        composerText = option.template,
        slashSuggestions = emptyList(),
        errorMessage = null
      )
    }
  }

  fun selectMode(mode: AssistantMode) {
    _state.update { it.copy(selectedMode = mode) }
  }

  fun sendMessage(
    modeOverride: AssistantMode? = null,
    contentOverride: String? = null
  ) {
    val snapshot = _state.value
    if (snapshot.isThinking) return
    val mode = modeOverride ?: snapshot.selectedMode
    val content = (contentOverride ?: snapshot.composerText).trim()
    if (content.isEmpty()) return

    val clearedComposer = contentOverride == null
    // Claim the send before leaving the caller's frame. Setting `isThinking` inside the coroutine
    // let two taps in the same frame both pass the guard and issue duplicate requests.
    _state.update {
      it.copy(
        isThinking = true,
        errorMessage = null,
        statusMessage = null,
        composerText = if (clearedComposer) "" else it.composerText,
        slashSuggestions = emptyList(),
        selectedMode = mode
      )
    }
    viewModelScope.launch {
      val sessionId = _state.value.activeSession?.id ?: run {
        val created = nyxAiRepository.createSession()
        created.getOrElse { error ->
          _state.update {
            it.copy(
              isThinking = false,
              composerText = if (clearedComposer && it.composerText.isEmpty()) content else it.composerText,
              errorMessage = error.message ?: "Could not create a planning session."
            )
          }
          return@launch
        }.also { session ->
          _state.update { it.copy(activeSession = session) }
        }.id
      }

      nyxAiRepository.sendMessage(sessionId = sessionId, content = content, mode = mode)
        .onSuccess { updatedSession ->
          _state.update {
            it.copy(
              activeSession = updatedSession,
              isThinking = false,
              selectedMode = AssistantMode.CHAT
            )
          }
        }
        .onFailure { error ->
          _state.update {
            it.copy(
              isThinking = false,
              composerText = if (clearedComposer && it.composerText.isEmpty()) content else it.composerText,
              errorMessage = error.message ?: "Nyx AI couldn't respond right now."
            )
          }
        }
    }
  }

  fun triggerQuickAction(mode: AssistantMode) {
    when (mode) {
      AssistantMode.PLAN_DAY -> {
        sendMessage(
          modeOverride = AssistantMode.PLAN_DAY,
          contentOverride = "Plan my day using my active tasks, habits, and recent focus cadence."
        )
      }

      AssistantMode.FOCUS_SPRINT -> {
        sendMessage(
          modeOverride = AssistantMode.FOCUS_SPRINT,
          contentOverride = "Pick my highest-leverage task and set me up for a focus sprint."
        )
      }

      AssistantMode.BACKLOG_AUDIT -> {
        sendMessage(
          modeOverride = AssistantMode.BACKLOG_AUDIT,
          contentOverride = "Audit my backlog: surface overdue and stale tasks and suggest what to complete, reschedule, or drop."
        )
      }

      AssistantMode.HABIT_COACH -> {
        sendMessage(
          modeOverride = AssistantMode.HABIT_COACH,
          contentOverride = "Coach me on my habits: review streaks and what I still haven't done today."
        )
      }

      AssistantMode.WEEKLY_REVIEW -> {
        sendMessage(
          modeOverride = AssistantMode.WEEKLY_REVIEW,
          contentOverride = "Run my weekly review across tasks, habits, focus time, and countdowns, then stage next week's priorities."
        )
      }

      AssistantMode.BREAK_DOWN_PROJECT -> {
        _state.update { current ->
          val starter = if (current.composerText.isBlank()) {
            "Break down this project: "
          } else {
            current.composerText
          }
          current.copy(
            selectedMode = AssistantMode.BREAK_DOWN_PROJECT,
            composerText = starter,
            statusMessage = "Describe your project or goal, then tap Send."
          )
        }
      }

      AssistantMode.BRAIN_DUMP -> {
        _state.update { current ->
          current.copy(
            selectedMode = AssistantMode.BRAIN_DUMP,
            statusMessage = "Paste messy notes or a transcript, then tap Send."
          )
        }
      }

      AssistantMode.CHAT -> {
        selectMode(AssistantMode.CHAT)
      }
    }
  }

  // ── Control actions ──────────────────────────────────────────────────────────────────────

  fun executeAction(messageId: String, action: AssistantControlAction) {
    val executor = actionExecutor ?: run {
      _state.update { it.copy(errorMessage = "Actions are unavailable right now.") }
      return
    }
    val snapshot = _state.value
    if (snapshot.executingActionId != null) return
    val sessionId = snapshot.activeSession?.id ?: return
    // Same race as sendMessage: claim the action synchronously so a double tap cannot run twice.
    _state.update { it.copy(executingActionId = action.id, errorMessage = null) }
    viewModelScope.launch {
      val outcome = try {
        executor.execute(action)
      } catch (cancelled: CancellationException) {
        throw cancelled
      } catch (error: Throwable) {
        ActionExecutionOutcome.Failure(error.message ?: "Action failed.")
      }
      when (outcome) {
        is ActionExecutionOutcome.Success -> {
          persistActionStatus(sessionId, messageId, action.id, ActionExecutionStatus.EXECUTED, outcome.message)
          _state.update { it.copy(executingActionId = null, statusMessage = outcome.message) }
          outcome.navigationTarget?.let { _navigationEvents.emit(it) }
        }

        is ActionExecutionOutcome.Failure -> {
          persistActionStatus(sessionId, messageId, action.id, ActionExecutionStatus.FAILED, outcome.error)
          _state.update { it.copy(executingActionId = null, errorMessage = outcome.error) }
        }
      }
    }
  }

  fun dismissAction(messageId: String, action: AssistantControlAction) {
    val sessionId = _state.value.activeSession?.id ?: return
    viewModelScope.launch {
      persistActionStatus(sessionId, messageId, action.id, ActionExecutionStatus.DISMISSED, null)
    }
  }

  private suspend fun persistActionStatus(
    sessionId: String,
    messageId: String,
    actionId: String,
    status: ActionExecutionStatus,
    resultMessage: String?
  ) {
    // Reflect the change immediately; the repository flow re-confirms it moments later.
    _state.update { current ->
      val session = current.activeSession ?: return@update current
      if (session.id != sessionId) return@update current
      current.copy(
        activeSession = session.copy(
          messages = session.messages.map { message ->
            if (message.id != messageId) {
              message
            } else {
              message.copy(
                actions = message.actions.map { action ->
                  if (action.id == actionId) {
                    action.copy(status = status, resultMessage = resultMessage)
                  } else {
                    action
                  }
                }
              )
            }
          }
        )
      )
    }
    try {
      nyxAiRepository.updateActionStatus(sessionId, messageId, actionId, status, resultMessage)
    } catch (cancelled: CancellationException) {
      throw cancelled
    } catch (_: Throwable) {
      // Status is cosmetic history; the action itself has already run.
    }
  }

  fun toggleFocusPauseResume() {
    val live = _state.value.workspacePulse.liveFocus
    if (!live.isRunning) return
    val type = if (live.isPaused) AssistantActionType.RESUME_FOCUS else AssistantActionType.PAUSE_FOCUS
    runFocusControl(type, if (live.isPaused) "Resume focus" else "Pause focus")
  }

  fun startQuickFocus(minutes: Int = 25) {
    if (_state.value.workspacePulse.liveFocus.isRunning) {
      toggleFocusPauseResume()
      return
    }
    val executor = actionExecutor ?: return
    viewModelScope.launch {
      val outcome = executor.execute(
        AssistantControlAction(
          id = "quick-focus-${UUID.randomUUID()}",
          type = AssistantActionType.START_FOCUS,
          label = "Start ${minutes}m Focus",
          payload = mapOf("durationMinutes" to minutes.toString())
        )
      )
      when (outcome) {
        is ActionExecutionOutcome.Success -> _state.update {
          it.copy(statusMessage = outcome.message, errorMessage = null)
        }
        is ActionExecutionOutcome.Failure -> _state.update {
          it.copy(errorMessage = outcome.error)
        }
      }
    }
  }

  fun stopFocus() {
    if (!_state.value.workspacePulse.liveFocus.isRunning) return
    runFocusControl(AssistantActionType.STOP_FOCUS, "Stop focus")
  }

  private fun runFocusControl(type: AssistantActionType, label: String) {
    val executor = actionExecutor ?: return
    viewModelScope.launch {
      val outcome = executor.execute(
        AssistantControlAction(id = "pulse-${UUID.randomUUID()}", type = type, label = label)
      )
      if (outcome is ActionExecutionOutcome.Failure) {
        _state.update { it.copy(errorMessage = outcome.error) }
      }
    }
  }

  // ── Memories ─────────────────────────────────────────────────────────────────────────────

  fun openMemorySheet() {
    _state.update { it.copy(showMemorySheet = true) }
    refreshMemories()
  }

  fun dismissMemorySheet() {
    _state.update { it.copy(showMemorySheet = false) }
  }

  fun refreshMemories() {
    viewModelScope.launch {
      _state.update { it.copy(isLoadingMemories = true) }
      nyxAiRepository.refreshMemories()
        .onSuccess { list -> _state.update { it.copy(memories = list, isLoadingMemories = false) } }
        .onFailure { _state.update { it.copy(isLoadingMemories = false) } }
    }
  }

  fun addMemory(key: String, content: String, category: String) {
    val cleanKey = key.trim()
    val cleanContent = content.trim()
    if (cleanKey.isEmpty() || cleanContent.isEmpty()) return
    viewModelScope.launch {
      nyxAiRepository.saveMemory(cleanKey, cleanContent, category)
        .onSuccess { saved ->
          _state.update { current ->
            current.copy(
              memories = current.memories.filterNot { it.id == saved.id } + saved,
              statusMessage = "Saved to Nyx AI memory."
            )
          }
        }
        .onFailure { error ->
          _state.update { it.copy(errorMessage = error.message ?: "Could not save memory.") }
        }
    }
  }

  fun deleteMemory(memoryId: String) {
    viewModelScope.launch {
      nyxAiRepository.deleteMemory(memoryId)
        .onSuccess {
          _state.update { current ->
            current.copy(memories = current.memories.filterNot { it.id == memoryId })
          }
        }
        .onFailure { error ->
          _state.update { it.copy(errorMessage = error.message ?: "Could not delete memory.") }
        }
    }
  }

  fun openReview(proposal: AssistantProposal) {
    _state.update { it.copy(reviewingProposal = proposal, errorMessage = null) }
  }

  fun dismissReview() {
    _state.update { it.copy(reviewingProposal = null) }
  }

  fun toggleProposalItem(tempId: String) {
    mutateReviewingProposal { proposal ->
      proposal.copy(
        items = proposal.items.map { item ->
          if (item.tempId == tempId) item.copy(isSelected = !item.isSelected) else item
        }
      )
    }
  }

  fun updateProposalItem(
    tempId: String,
    title: String? = null,
    notes: String? = null,
    priority: TaskPriority? = null,
    estimatedPomodoros: Int? = null
  ) {
    mutateReviewingProposal { proposal ->
      proposal.copy(
        items = proposal.items.map { item ->
          if (item.tempId == tempId) {
            item.copy(
              title = title ?: item.title,
              notes = notes ?: item.notes,
              priority = priority ?: item.priority,
              estimatedPomodoros = estimatedPomodoros?.coerceAtLeast(0) ?: item.estimatedPomodoros
            )
          } else {
            item
          }
        }
      )
    }
  }

  fun addCustomProposalItem(title: String) {
    val cleanTitle = title.trim()
    if (cleanTitle.isEmpty()) return
    mutateReviewingProposal { proposal ->
      val newTempId = "custom-${UUID.randomUUID().toString().take(8)}"
      proposal.copy(
        items = proposal.items + ProposedTaskDraft(
          tempId = newTempId,
          parentTempId = null,
          title = cleanTitle,
          priority = TaskPriority.NONE,
          estimatedPomodoros = 1,
          isSelected = true
        )
      )
    }
  }

  fun removeProposalItem(tempId: String) {
    mutateReviewingProposal { proposal ->
      val remaining = proposal.items
        .filterNot { it.tempId == tempId }
        .map { item ->
          if (item.parentTempId == tempId) item.copy(parentTempId = null) else item
        }
      proposal.copy(items = remaining)
    }
  }

  fun saveProposalEdits() {
    val reviewing = _state.value.reviewingProposal ?: return
    if (reviewing.status != ProposalStatus.PENDING_REVIEW) return
    viewModelScope.launch {
      _state.update { it.copy(isMutatingProposal = true, errorMessage = null) }
      nyxAiRepository.updateProposal(reviewing)
        .onSuccess { updated ->
          _state.update { current ->
            current.copy(
              reviewingProposal = updated,
              activeSession = current.activeSession?.replaceProposal(updated),
              isMutatingProposal = false,
              statusMessage = "Proposal edits saved."
            )
          }
        }
        .onFailure { error ->
          _state.update {
            it.copy(
              isMutatingProposal = false,
              errorMessage = error.message ?: "Could not save proposal edits."
            )
          }
        }
    }
  }

  fun approveProposal(proposalId: String) {
    viewModelScope.launch {
      _state.update { it.copy(isMutatingProposal = true, errorMessage = null) }
      val reviewing = _state.value.reviewingProposal
      if (reviewing != null && reviewing.id == proposalId && reviewing.status == ProposalStatus.PENDING_REVIEW) {
        val updateResult = nyxAiRepository.updateProposal(reviewing)
        if (updateResult.isFailure) {
          _state.update {
            it.copy(
              isMutatingProposal = false,
              errorMessage = updateResult.exceptionOrNull()?.message
                ?: "Could not save your edits before approving."
            )
          }
          return@launch
        }
      }

      nyxAiRepository.approveProposal(proposalId)
        .onSuccess { count ->
          _state.update { current ->
            current.copy(
              reviewingProposal = if (current.reviewingProposal?.id == proposalId) {
                null
              } else {
                current.reviewingProposal
              },
              isMutatingProposal = false,
              statusMessage = if (count == 1) {
                "Added 1 task to Nyx."
              } else {
                "Added $count tasks to Nyx."
              }
            )
          }
        }
        .onFailure { error ->
          _state.update {
            it.copy(
              isMutatingProposal = false,
              errorMessage = error.message ?: "Could not approve proposal."
            )
          }
        }
    }
  }

  fun rejectProposal(proposalId: String) {
    viewModelScope.launch {
      _state.update { it.copy(isMutatingProposal = true, errorMessage = null) }
      nyxAiRepository.rejectProposal(proposalId)
        .onSuccess { rejected ->
          _state.update { current ->
            current.copy(
              reviewingProposal = if (current.reviewingProposal?.id == proposalId) {
                null
              } else {
                current.reviewingProposal
              },
              activeSession = current.activeSession?.replaceProposal(rejected),
              isMutatingProposal = false,
              statusMessage = "Proposal discarded. No tasks were added."
            )
          }
        }
        .onFailure { error ->
          _state.update {
            it.copy(
              isMutatingProposal = false,
              errorMessage = error.message ?: "Could not discard proposal."
            )
          }
        }
    }
  }

  fun requestRevision(proposal: AssistantProposal, feedback: String) {
    val cleanFeedback = feedback.trim()
    if (cleanFeedback.isEmpty()) return
    _state.update { it.copy(reviewingProposal = null) }
    sendMessage(
      modeOverride = AssistantMode.CHAT,
      contentOverride = "Please revise the proposal \"${proposal.title}\": $cleanFeedback"
    )
  }

  fun dismissError() {
    _state.update { it.copy(errorMessage = null) }
  }

  fun dismissStatus() {
    _state.update { it.copy(statusMessage = null) }
  }

  private fun mutateReviewingProposal(transform: (AssistantProposal) -> AssistantProposal) {
    _state.update { current ->
      val proposal = current.reviewingProposal ?: return@update current
      if (proposal.status != ProposalStatus.PENDING_REVIEW) return@update current
      current.copy(reviewingProposal = transform(proposal))
    }
  }

  private fun AssistantSession.replaceProposal(updated: AssistantProposal): AssistantSession {
    val nextProposals = proposals.map { if (it.id == updated.id) updated else it }
    return copy(
      proposals = nextProposals,
      pendingProposalCount = nextProposals.count { it.status == ProposalStatus.PENDING_REVIEW }
    )
  }
}
