package com.nyx.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.nyx.core.domain.model.AssistantConnectionMode
import com.nyx.core.domain.model.AssistantMode
import com.nyx.core.domain.model.AssistantProposal
import com.nyx.core.domain.model.AssistantSession
import com.nyx.core.domain.model.OllamaSettingsSummary
import com.nyx.core.domain.model.ProposalStatus
import com.nyx.core.domain.model.ProposedTaskDraft
import com.nyx.core.domain.model.TaskPriority
import com.nyx.core.domain.repository.HermesAssistantRepository
import com.nyx.core.network.assistant.OllamaCredentialsStore
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.util.UUID
import javax.inject.Inject

data class AssistantUiState(
  val sessions: List<AssistantSession> = emptyList(),
  val activeSession: AssistantSession? = null,
  val composerText: String = "",
  val selectedMode: AssistantMode = AssistantMode.CHAT,
  val isThinking: Boolean = false,
  val isLoadingSessions: Boolean = false,
  val isMutatingProposal: Boolean = false,
  val connectionMode: AssistantConnectionMode = AssistantConnectionMode.OFFLINE_FALLBACK,
  val ollamaSettings: OllamaSettingsSummary = OllamaSettingsSummary(),
  val reviewingProposal: AssistantProposal? = null,
  val statusMessage: String? = null,
  val errorMessage: String? = null,
  val showSessionDrawer: Boolean = false
)

@HiltViewModel
class AssistantViewModel @Inject constructor(
  private val assistantRepository: HermesAssistantRepository,
  private val ollamaCredentialsStore: OllamaCredentialsStore
) : ViewModel() {

  private val _state = MutableStateFlow(
    AssistantUiState(ollamaSettings = ollamaCredentialsStore.settings.value)
  )
  val state: StateFlow<AssistantUiState> = _state.asStateFlow()

  init {
    viewModelScope.launch {
      assistantRepository.sessions.collect { sessions ->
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
          current.copy(sessions = sessions, activeSession = updatedActive)
        }
      }
    }
    viewModelScope.launch {
      assistantRepository.connectionMode.collect { mode ->
        _state.update { it.copy(connectionMode = mode) }
      }
    }
    viewModelScope.launch {
      ollamaCredentialsStore.settings.collect { settings ->
        _state.update { it.copy(ollamaSettings = settings) }
      }
    }
    refreshSessions()
  }

  fun refreshSessions() {
    viewModelScope.launch {
      _state.update { it.copy(isLoadingSessions = true) }
      assistantRepository.refreshSessions()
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
            assistantRepository.loadSession(active.id)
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
      assistantRepository.createSession()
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
      assistantRepository.loadSession(sessionId)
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
      assistantRepository.deleteSession(sessionId)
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
    _state.update { it.copy(composerText = text, errorMessage = null) }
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
    viewModelScope.launch {
      _state.update {
        it.copy(
          isThinking = true,
          errorMessage = null,
          statusMessage = null,
          composerText = if (clearedComposer) "" else it.composerText,
          selectedMode = mode
        )
      }
      val sessionId = _state.value.activeSession?.id ?: run {
        val created = assistantRepository.createSession()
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

      assistantRepository.sendMessage(sessionId = sessionId, content = content, mode = mode)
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
              errorMessage = error.message ?: "Hermes couldn't respond right now."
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
      assistantRepository.updateProposal(reviewing)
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
        val updateResult = assistantRepository.updateProposal(reviewing)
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

      assistantRepository.approveProposal(proposalId)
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
      assistantRepository.rejectProposal(proposalId)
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
