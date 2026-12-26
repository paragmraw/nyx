package com.nyx.assistant

import com.nyx.core.domain.engine.FilterEvaluator
import com.nyx.core.domain.model.AssistantConnectionMode
import com.nyx.core.domain.model.AssistantMessage
import com.nyx.core.domain.model.AssistantMode
import com.nyx.core.domain.model.AssistantProposal
import com.nyx.core.domain.model.AssistantRole
import com.nyx.core.domain.model.AssistantSession
import com.nyx.core.domain.model.ProposalStatus
import com.nyx.core.domain.model.ProposedTaskDraft
import com.nyx.core.domain.model.SmartListType
import com.nyx.core.domain.model.Tag
import com.nyx.core.domain.model.TaskItem
import com.nyx.core.domain.model.TaskPriority
import com.nyx.core.domain.model.TaskStatus
import com.nyx.core.domain.repository.AiProductivityAssistant
import com.nyx.core.domain.repository.FocusRepository
import com.nyx.core.domain.repository.HabitRepository
import com.nyx.core.domain.repository.HermesAssistantRepository
import com.nyx.core.domain.repository.TaskRepository
import com.nyx.core.network.CloudConfig
import com.nyx.core.network.assistant.AssistantApi
import com.nyx.core.network.assistant.AssistantMessageDto
import com.nyx.core.network.assistant.AssistantProposalDto
import com.nyx.core.network.assistant.AssistantSessionDetailDto
import com.nyx.core.network.assistant.AssistantSessionSummaryDto
import com.nyx.core.network.assistant.HermesResponseParser
import com.nyx.core.network.assistant.OllamaCredentialsStore
import com.nyx.core.network.assistant.OllamaDirectClient
import com.nyx.core.network.assistant.ParsedHermesResponse
import com.nyx.core.network.assistant.ProposedTaskItemDto
import com.nyx.core.network.assistant.SendMessageRequestDto
import com.nyx.core.network.assistant.UpdateProposalRequestDto
import com.nyx.core.network.assistant.WorkspaceContextSnapshotDto
import com.nyx.core.network.auth.SessionStore
import com.nyx.core.sync.SyncScheduler
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class HermesAssistantRepositoryImpl(
  private val assistantApi: AssistantApi,
  private val directOllamaChat: suspend (
    userMessage: String,
    mode: AssistantMode,
    history: List<AssistantMessage>,
    workspaceContext: WorkspaceContextSnapshotDto?
  ) -> ParsedHermesResponse,
  private val ollamaCredentialsStore: OllamaCredentialsStore,
  private val sessionStore: SessionStore,
  private val cloudConfig: CloudConfig,
  private val taskRepository: TaskRepository,
  private val habitRepository: HabitRepository,
  private val focusRepository: FocusRepository,
  private val requestImmediateSync: () -> Unit,
  private val localAssistant: AiProductivityAssistant,
  private val nowMillis: () -> Long = System::currentTimeMillis
) : HermesAssistantRepository {

  @Inject
  constructor(
    assistantApi: AssistantApi,
    ollamaDirectClient: OllamaDirectClient,
    ollamaCredentialsStore: OllamaCredentialsStore,
    sessionStore: SessionStore,
    cloudConfig: CloudConfig,
    taskRepository: TaskRepository,
    habitRepository: HabitRepository,
    focusRepository: FocusRepository,
    syncScheduler: SyncScheduler,
    localAssistant: AiProductivityAssistant
  ) : this(
    assistantApi = assistantApi,
    directOllamaChat = ollamaDirectClient::sendChat,
    ollamaCredentialsStore = ollamaCredentialsStore,
    sessionStore = sessionStore,
    cloudConfig = cloudConfig,
    taskRepository = taskRepository,
    habitRepository = habitRepository,
    focusRepository = focusRepository,
    requestImmediateSync = syncScheduler::requestImmediate,
    localAssistant = localAssistant,
    nowMillis = System::currentTimeMillis
  )

  private val mutex = Mutex()
  private val localSessions = LinkedHashMap<String, AssistantSession>()
  private val cloudSessions = LinkedHashMap<String, AssistantSession>()
  private val _sessions = MutableStateFlow<List<AssistantSession>>(emptyList())

  override val sessions: Flow<List<AssistantSession>> = _sessions.asStateFlow()

  override val connectionMode: Flow<AssistantConnectionMode> = combine(
    sessionStore.session,
    ollamaCredentialsStore.settings
  ) { session, ollamaSettings ->
    resolveConnectionMode(
      hasCloudSession = session != null,
      hasOllamaKey = ollamaSettings.hasApiKey
    )
  }

  private fun resolveConnectionMode(
    hasCloudSession: Boolean,
    hasOllamaKey: Boolean
  ): AssistantConnectionMode = when {
    hasCloudSession && cloudConfig.validationError() == null -> AssistantConnectionMode.CLOUD_BACKEND
    hasOllamaKey -> AssistantConnectionMode.DIRECT_OLLAMA
    else -> AssistantConnectionMode.OFFLINE_FALLBACK
  }

  private suspend fun currentMode(): AssistantConnectionMode {
    val hasCloudSession = sessionStore.session.value != null
    val hasOllamaKey = !ollamaCredentialsStore.readApiKey().isNullOrBlank()
    return resolveConnectionMode(hasCloudSession, hasOllamaKey)
  }

  override suspend fun refreshSessions(): Result<List<AssistantSession>> = runSafely {
    when (currentMode()) {
      AssistantConnectionMode.CLOUD_BACKEND -> {
        val summaries = assistantApi.listSessions()
        mutex.withLock {
          val next = LinkedHashMap<String, AssistantSession>(summaries.size)
          summaries.forEach { summaryDto ->
            val existing = cloudSessions[summaryDto.id]
            val mapped = summaryDto.toDomain()
            next[summaryDto.id] = if (existing != null) {
              mapped.copy(
                messages = existing.messages,
                proposals = existing.proposals
              )
            } else {
              mapped
            }
          }
          cloudSessions.clear()
          cloudSessions.putAll(next)
          val sorted = cloudSessions.values.sortedByDescending { it.updatedAtMillis }
          _sessions.value = sorted
          sorted
        }
      }

      AssistantConnectionMode.DIRECT_OLLAMA,
      AssistantConnectionMode.OFFLINE_FALLBACK -> mutex.withLock {
        val sorted = localSessions.values.sortedByDescending { it.updatedAtMillis }
        _sessions.value = sorted
        sorted
      }
    }
  }

  override suspend fun createSession(title: String?): Result<AssistantSession> = runSafely {
    val cleanTitle = title?.trim()?.takeIf { it.isNotEmpty() } ?: DEFAULT_SESSION_TITLE
    when (currentMode()) {
      AssistantConnectionMode.CLOUD_BACKEND -> {
        val created = assistantApi.createSession(title?.trim()?.takeIf { it.isNotEmpty() }).toDomain()
        mutex.withLock {
          cloudSessions[created.id] = created
          _sessions.value = cloudSessions.values.sortedByDescending { it.updatedAtMillis }
        }
        created
      }

      AssistantConnectionMode.DIRECT_OLLAMA,
      AssistantConnectionMode.OFFLINE_FALLBACK -> {
        val created = AssistantSession(
          id = UUID.randomUUID().toString(),
          title = cleanTitle,
          updatedAtMillis = nowMillis(),
          messages = emptyList(),
          proposals = emptyList(),
          pendingProposalCount = 0
        )
        mutex.withLock {
          localSessions[created.id] = created
          _sessions.value = localSessions.values.sortedByDescending { it.updatedAtMillis }
        }
        created
      }
    }
  }

  override suspend fun loadSession(sessionId: String): Result<AssistantSession> = runSafely {
    when (currentMode()) {
      AssistantConnectionMode.CLOUD_BACKEND -> {
        val loaded = assistantApi.getSession(sessionId).toDomain()
        mutex.withLock {
          cloudSessions[loaded.id] = loaded
          _sessions.value = cloudSessions.values.sortedByDescending { it.updatedAtMillis }
        }
        loaded
      }

      AssistantConnectionMode.DIRECT_OLLAMA,
      AssistantConnectionMode.OFFLINE_FALLBACK -> mutex.withLock {
        localSessions[sessionId]
          ?: throw NoSuchElementException("Assistant session not found.")
      }
    }
  }

  override suspend fun deleteSession(sessionId: String): Result<Unit> = runSafely {
    when (currentMode()) {
      AssistantConnectionMode.CLOUD_BACKEND -> {
        assistantApi.deleteSession(sessionId)
        mutex.withLock {
          cloudSessions.remove(sessionId)
          _sessions.value = cloudSessions.values.sortedByDescending { it.updatedAtMillis }
        }
      }

      AssistantConnectionMode.DIRECT_OLLAMA,
      AssistantConnectionMode.OFFLINE_FALLBACK -> mutex.withLock {
        localSessions.remove(sessionId)
        _sessions.value = localSessions.values.sortedByDescending { it.updatedAtMillis }
      }
    }
  }

  override suspend fun sendMessage(
    sessionId: String,
    content: String,
    mode: AssistantMode
  ): Result<AssistantSession> = runSafely {
    val cleanContent = content.trim()
    require(cleanContent.isNotEmpty()) { "Message cannot be empty." }
    val workspaceContext = buildWorkspaceContext()

    when (currentMode()) {
      AssistantConnectionMode.CLOUD_BACKEND -> {
        val response = assistantApi.sendMessage(
          sessionId = sessionId,
          request = SendMessageRequestDto(
            content = cleanContent,
            mode = mode.toApiValue(),
            workspaceContext = workspaceContext
          )
        )
        val userMsg = response.userMessage.toDomain()
        val assistantMsg = response.assistantMessage.toDomain()
        val newProposal = response.proposal?.toDomain()
        val updated = mutex.withLock {
          val existing = cloudSessions[sessionId] ?: AssistantSession(
            id = sessionId,
            title = deriveSessionTitle(cleanContent),
            updatedAtMillis = nowMillis()
          )
          val updatedMessages = (existing.messages + userMsg + assistantMsg).distinctBy { it.id }
          val updatedProposals = if (newProposal != null) {
            existing.proposals.filterNot { it.id == newProposal.id } + newProposal
          } else {
            existing.proposals
          }
          val nextSession = existing.copy(
            title = if (existing.messages.isEmpty() && isDefaultTitle(existing.title)) {
              deriveSessionTitle(cleanContent)
            } else {
              existing.title
            },
            updatedAtMillis = maxOf(assistantMsg.createdAtMillis, nowMillis()),
            messages = updatedMessages,
            proposals = updatedProposals,
            pendingProposalCount = updatedProposals.count { it.status == ProposalStatus.PENDING_REVIEW }
          )
          cloudSessions[sessionId] = nextSession
          _sessions.value = cloudSessions.values.sortedByDescending { it.updatedAtMillis }
          nextSession
        }
        updated
      }

      AssistantConnectionMode.DIRECT_OLLAMA -> {
        val existing = mutex.withLock {
          localSessions[sessionId]
            ?: throw NoSuchElementException("Assistant session not found.")
        }
        val parsed = directOllamaChat(
          cleanContent,
          mode,
          existing.messages,
          workspaceContext
        )
        val timestamp = nowMillis()
        val proposal = parsed.proposal?.let { parsedProposal ->
          val cleanItems = HermesResponseParser.sanitizeParentLinks(parsedProposal.items)
          if (cleanItems.isEmpty()) {
            null
          } else {
            AssistantProposal(
              id = UUID.randomUUID().toString(),
              sessionId = sessionId,
              title = parsedProposal.title,
              summary = parsedProposal.summary,
              status = ProposalStatus.PENDING_REVIEW,
              items = cleanItems,
              createdAtMillis = timestamp
            )
          }
        }
        appendLocalTurn(
          sessionId = sessionId,
          userContent = cleanContent,
          assistantReply = parsed.reply.ifBlank { "I reviewed your request." },
          proposal = proposal,
          timestamp = timestamp
        )
      }

      AssistantConnectionMode.OFFLINE_FALLBACK -> {
        mutex.withLock {
          if (!localSessions.containsKey(sessionId)) {
            throw NoSuchElementException("Assistant session not found.")
          }
        }
        val timestamp = nowMillis()
        val (reply, proposal) = buildOfflineResponse(
          sessionId = sessionId,
          content = cleanContent,
          mode = mode,
          timestamp = timestamp
        )
        appendLocalTurn(
          sessionId = sessionId,
          userContent = cleanContent,
          assistantReply = reply,
          proposal = proposal,
          timestamp = timestamp
        )
      }
    }
  }

  override suspend fun updateProposal(proposal: AssistantProposal): Result<AssistantProposal> = runSafely {
    require(proposal.status == ProposalStatus.PENDING_REVIEW) {
      "Only pending proposals can be edited."
    }
    val sanitizedItems = HermesResponseParser.sanitizeParentLinks(proposal.items)
    when (currentMode()) {
      AssistantConnectionMode.CLOUD_BACKEND -> {
        val updatedDto = assistantApi.updateProposal(
          proposalId = proposal.id,
          request = UpdateProposalRequestDto(
            title = proposal.title,
            summary = proposal.summary,
            items = sanitizedItems.map { it.toDto() }
          )
        )
        val updated = updatedDto.toDomain()
        mutex.withLock {
          replaceProposalInMap(cloudSessions, updated)
          _sessions.value = cloudSessions.values.sortedByDescending { it.updatedAtMillis }
        }
        updated
      }

      AssistantConnectionMode.DIRECT_OLLAMA,
      AssistantConnectionMode.OFFLINE_FALLBACK -> mutex.withLock {
        val (session, currentProposal) = findProposalInMap(localSessions, proposal.id)
          ?: throw NoSuchElementException("Proposal not found.")
        if (currentProposal.status != ProposalStatus.PENDING_REVIEW) {
          throw IllegalStateException("Only pending proposals can be edited.")
        }
        val updated = currentProposal.copy(
          title = proposal.title.trim().ifBlank { currentProposal.title },
          summary = proposal.summary.trim(),
          items = sanitizedItems
        )
        val updatedProposals = session.proposals.map { if (it.id == updated.id) updated else it }
        localSessions[session.id] = session.copy(
          updatedAtMillis = nowMillis(),
          proposals = updatedProposals,
          pendingProposalCount = updatedProposals.count { it.status == ProposalStatus.PENDING_REVIEW }
        )
        _sessions.value = localSessions.values.sortedByDescending { it.updatedAtMillis }
        updated
      }
    }
  }

  override suspend fun approveProposal(proposalId: String): Result<Int> = runSafely {
    when (currentMode()) {
      AssistantConnectionMode.CLOUD_BACKEND -> {
        val cached = mutex.withLock { findProposalInMap(cloudSessions, proposalId)?.second }
        if (cached != null && cached.status != ProposalStatus.PENDING_REVIEW) {
          throw IllegalStateException("Proposal is already ${cached.status.name.lowercase(Locale.US)}.")
        }
        val response = assistantApi.approveProposal(proposalId)
        val updatedProposal = response.proposal.toDomain()
        mutex.withLock {
          replaceProposalInMap(cloudSessions, updatedProposal)
          _sessions.value = cloudSessions.values.sortedByDescending { it.updatedAtMillis }
        }
        requestImmediateSync()
        response.committedTaskIds.size
      }

      AssistantConnectionMode.DIRECT_OLLAMA,
      AssistantConnectionMode.OFFLINE_FALLBACK -> {
        val (session, proposal) = mutex.withLock {
          findProposalInMap(localSessions, proposalId)
            ?: throw NoSuchElementException("Proposal not found.")
        }
        if (proposal.status != ProposalStatus.PENDING_REVIEW) {
          throw IllegalStateException("Proposal cannot be approved because its status is ${proposal.status}.")
        }
        val selectedItems = proposal.items
          .filter { it.isSelected && it.title.trim().isNotEmpty() }
        val orderedItems = orderParentsBeforeChildren(selectedItems)
        val existingLists = taskRepository.observeLists().firstOrNull().orEmpty()
        val listIdByName = existingLists.associate { it.name.trim().lowercase(Locale.US) to it.id }
        val tempIdToTaskId = LinkedHashMap<String, String>(orderedItems.size)
        val committedIds = mutableListOf<String>()
        val createdAt = nowMillis()

        orderedItems.forEachIndexed { index, draft ->
          val realId = UUID.randomUUID().toString()
          val resolvedParentId = draft.parentTempId?.let { tempIdToTaskId[it] }
          val resolvedListId = draft.listName
            ?.trim()
            ?.lowercase(Locale.US)
            ?.let { listIdByName[it] }
          val tags = draft.tags.mapNotNull { raw ->
            val clean = raw.trim()
            if (clean.isEmpty()) {
              null
            } else {
              Tag(
                id = "tag-${clean.lowercase(Locale.US).replace(Regex("[^a-z0-9]+"), "-").trim('-')}",
                name = clean
              )
            }
          }
          taskRepository.upsertTask(
            TaskItem(
              id = realId,
              listId = resolvedListId,
              parentTaskId = resolvedParentId,
              title = draft.title.trim(),
              markdownBody = draft.notes,
              priority = draft.priority,
              status = TaskStatus.ACTIVE,
              dueMillis = draft.dueMillis,
              estimatedPomodoros = draft.estimatedPomodoros.coerceAtLeast(0),
              sortOrder = index,
              createdAtMillis = createdAt,
              tags = tags
            )
          )
          tempIdToTaskId[draft.tempId] = realId
          committedIds.add(realId)
        }

        val committedProposal = proposal.copy(
          status = ProposalStatus.COMMITTED,
          committedTaskIds = committedIds
        )
        mutex.withLock {
          val latestSession = localSessions[session.id] ?: session
          val updatedProposals = latestSession.proposals.map {
            if (it.id == committedProposal.id) committedProposal else it
          }
          localSessions[latestSession.id] = latestSession.copy(
            updatedAtMillis = nowMillis(),
            proposals = updatedProposals,
            pendingProposalCount = updatedProposals.count { it.status == ProposalStatus.PENDING_REVIEW }
          )
          _sessions.value = localSessions.values.sortedByDescending { it.updatedAtMillis }
        }
        committedIds.size
      }
    }
  }

  override suspend fun rejectProposal(proposalId: String): Result<AssistantProposal> = runSafely {
    when (currentMode()) {
      AssistantConnectionMode.CLOUD_BACKEND -> {
        val rejected = assistantApi.rejectProposal(proposalId).toDomain()
        mutex.withLock {
          replaceProposalInMap(cloudSessions, rejected)
          _sessions.value = cloudSessions.values.sortedByDescending { it.updatedAtMillis }
        }
        rejected
      }

      AssistantConnectionMode.DIRECT_OLLAMA,
      AssistantConnectionMode.OFFLINE_FALLBACK -> mutex.withLock {
        val (session, proposal) = findProposalInMap(localSessions, proposalId)
          ?: throw NoSuchElementException("Proposal not found.")
        if (proposal.status != ProposalStatus.PENDING_REVIEW) {
          throw IllegalStateException("Proposal cannot be discarded because its status is ${proposal.status}.")
        }
        val rejected = proposal.copy(status = ProposalStatus.REJECTED)
        val updatedProposals = session.proposals.map { if (it.id == rejected.id) rejected else it }
        localSessions[session.id] = session.copy(
          updatedAtMillis = nowMillis(),
          proposals = updatedProposals,
          pendingProposalCount = updatedProposals.count { it.status == ProposalStatus.PENDING_REVIEW }
        )
        _sessions.value = localSessions.values.sortedByDescending { it.updatedAtMillis }
        rejected
      }
    }
  }

  private suspend fun appendLocalTurn(
    sessionId: String,
    userContent: String,
    assistantReply: String,
    proposal: AssistantProposal?,
    timestamp: Long
  ): AssistantSession = mutex.withLock {
    val existing = localSessions[sessionId]
      ?: throw NoSuchElementException("Assistant session not found.")
    val userMessage = AssistantMessage(
      id = UUID.randomUUID().toString(),
      sessionId = sessionId,
      role = AssistantRole.USER,
      content = userContent,
      createdAtMillis = timestamp
    )
    val assistantMessage = AssistantMessage(
      id = UUID.randomUUID().toString(),
      sessionId = sessionId,
      role = AssistantRole.ASSISTANT,
      content = assistantReply,
      proposalId = proposal?.id,
      createdAtMillis = timestamp + 1
    )
    val updatedProposals = if (proposal != null) existing.proposals + proposal else existing.proposals
    val updatedSession = existing.copy(
      title = if (existing.messages.isEmpty() && isDefaultTitle(existing.title)) {
        deriveSessionTitle(userContent)
      } else {
        existing.title
      },
      updatedAtMillis = timestamp + 1,
      messages = existing.messages + userMessage + assistantMessage,
      proposals = updatedProposals,
      pendingProposalCount = updatedProposals.count { it.status == ProposalStatus.PENDING_REVIEW }
    )
    localSessions[sessionId] = updatedSession
    _sessions.value = localSessions.values.sortedByDescending { it.updatedAtMillis }
    updatedSession
  }

  private suspend fun buildOfflineResponse(
    sessionId: String,
    content: String,
    mode: AssistantMode,
    timestamp: Long
  ): Pair<String, AssistantProposal?> = when (mode) {
    AssistantMode.BREAK_DOWN_PROJECT -> {
      val steps = localAssistant.breakDownProject(content).getOrThrow()
      val items = buildList {
        add(
          ProposedTaskDraft(
            tempId = "p1",
            parentTempId = null,
            title = content,
            notes = "Created with the Nyx offline assistant.",
            priority = TaskPriority.MEDIUM,
            estimatedPomodoros = 1,
            isSelected = true
          )
        )
        steps.forEachIndexed { index, step ->
          add(
            ProposedTaskDraft(
              tempId = "p${index + 2}",
              parentTempId = "p1",
              title = step,
              priority = TaskPriority.NONE,
              estimatedPomodoros = 1,
              isSelected = true
            )
          )
        }
      }
      val proposal = AssistantProposal(
        id = UUID.randomUUID().toString(),
        sessionId = sessionId,
        title = "Project: ${content.take(48)}",
        summary = "1 parent task and ${steps.size} nested milestone(s).",
        status = ProposalStatus.PENDING_REVIEW,
        items = items,
        createdAtMillis = timestamp
      )
      val reply = "I drafted a breakdown for \"$content\" with ${steps.size} milestones. " +
        "Review, edit, or uncheck anything in the proposal below before adding it to Nyx."
      reply to proposal
    }

    AssistantMode.BRAIN_DUMP -> {
      val extracted = localAssistant.extractTasksFromTranscript(content).getOrThrow()
      val items = extracted.mapIndexed { index, task ->
        ProposedTaskDraft(
          tempId = "p${index + 1}",
          parentTempId = null,
          title = task.title,
          notes = task.markdownBody,
          priority = task.priority,
          dueMillis = task.dueMillis,
          estimatedPomodoros = task.estimatedPomodoros.coerceAtLeast(0),
          tags = task.tags.map { it.name },
          isSelected = true
        )
      }
      val proposal = if (items.isNotEmpty()) {
        AssistantProposal(
          id = UUID.randomUUID().toString(),
          sessionId = sessionId,
          title = "Extracted Tasks",
          summary = "${items.size} task(s) parsed from your brain dump.",
          status = ProposalStatus.PENDING_REVIEW,
          items = items,
          createdAtMillis = timestamp
        )
      } else {
        null
      }
      val reply = if (items.isNotEmpty()) {
        "I extracted ${items.size} task(s) from your notes. Nothing is saved yet — approve the proposal below to add the ones you want."
      } else {
        "I couldn't find clear tasks in that note. Try separating items with commas, new lines, or action verbs."
      }
      reply to proposal
    }

    AssistantMode.PLAN_DAY -> {
      val now = nowMillis()
      val todayTasks = taskRepository.observeSmartList(SmartListType.TODAY, now).firstOrNull().orEmpty()
      val habits = habitRepository.observeActiveHabits().firstOrNull().orEmpty()
      val weekStart = FilterEvaluator.startOfDay(now) - 6 * DAY_MILLIS
      val focusMinutes = focusRepository.observeFocusSessions(weekStart, now).firstOrNull().orEmpty()
        .sumOf { it.actualDurationSeconds } / 60
      val schedule = localAssistant.recommendDailySchedule(todayTasks, habits, focusMinutes).getOrThrow()
      val reply = buildString {
        append(schedule.trimEnd())
        append("\n\n")
        append("Tip: Add your Ollama API key in Settings for personalized AI scheduling with deepseek-v4.1-flash.")
      }
      reply to null
    }

    AssistantMode.CHAT -> {
      val reply = "I'm running in offline mode right now. Try the **Plan My Day**, " +
        "**Break Down Project**, or **Brain Dump** skills below for structured proposals — " +
        "or add your Ollama API key in Settings to chat directly with deepseek-v4.1-flash."
      reply to null
    }
  }

  private suspend fun buildWorkspaceContext(): WorkspaceContextSnapshotDto {
    val now = nowMillis()
    val activeTasks = taskRepository.observeSmartList(SmartListType.ALL, now)
      .firstOrNull()
      .orEmpty()
      .filter { it.status == TaskStatus.ACTIVE && !it.isNote }
      .take(MAX_CONTEXT_TASKS)
      .map { task ->
        buildJsonObject {
          put("id", task.id)
          put("title", task.title)
          put("priority", task.priority.name)
          task.dueMillis?.let { put("dueDateIso", formatUtcDate(it)) }
          task.listId?.let { put("listId", it) }
          task.parentTaskId?.let { put("parentTaskId", it) }
          if (task.estimatedPomodoros > 0) {
            put("estimatedPomodoros", task.estimatedPomodoros)
          }
          if (task.tags.isNotEmpty()) {
            put("tags", buildJsonArray { task.tags.forEach { add(it.name) } })
          }
        }
      }
    val lists = taskRepository.observeLists()
      .firstOrNull()
      .orEmpty()
      .map { list ->
        buildJsonObject {
          put("id", list.id)
          put("name", list.name)
          put("kind", list.kind.name)
        }
      }
    val habits = habitRepository.observeActiveHabits()
      .firstOrNull()
      .orEmpty()
      .filter { !it.isArchived }
      .map { habit ->
        buildJsonObject {
          put("id", habit.id)
          put("name", habit.name)
          put("section", habit.section.name)
          put("streak", habit.currentStreak)
        }
      }
    val weekStart = FilterEvaluator.startOfDay(now) - 6 * DAY_MILLIS
    val focusMinutes = focusRepository.observeFocusSessions(weekStart, now)
      .firstOrNull()
      .orEmpty()
      .sumOf { it.actualDurationSeconds } / 60

    return WorkspaceContextSnapshotDto(
      activeTasks = activeTasks,
      lists = lists,
      habits = habits,
      recentFocusMinutes = focusMinutes
    )
  }

  private fun findProposalInMap(
    map: Map<String, AssistantSession>,
    proposalId: String
  ): Pair<AssistantSession, AssistantProposal>? {
    map.values.forEach { session ->
      val found = session.proposals.firstOrNull { it.id == proposalId }
      if (found != null) return session to found
    }
    return null
  }

  private fun replaceProposalInMap(
    map: MutableMap<String, AssistantSession>,
    updated: AssistantProposal
  ) {
    val existing = map[updated.sessionId] ?: map.values.firstOrNull { s ->
      s.proposals.any { it.id == updated.id }
    } ?: return
    val nextProposals = if (existing.proposals.any { it.id == updated.id }) {
      existing.proposals.map { if (it.id == updated.id) updated else it }
    } else {
      existing.proposals + updated
    }
    map[existing.id] = existing.copy(
      updatedAtMillis = nowMillis(),
      proposals = nextProposals,
      pendingProposalCount = nextProposals.count { it.status == ProposalStatus.PENDING_REVIEW }
    )
  }

  private suspend fun <T> runSafely(block: suspend () -> T): Result<T> = try {
    Result.success(block())
  } catch (cancelled: CancellationException) {
    throw cancelled
  } catch (error: Throwable) {
    Result.failure(error)
  }

  internal companion object {
    const val DEFAULT_SESSION_TITLE = "New planning session"
    const val MAX_CONTEXT_TASKS = 30
    const val DAY_MILLIS = 86_400_000L

    fun orderParentsBeforeChildren(items: List<ProposedTaskDraft>): List<ProposedTaskDraft> {
      val byId = items.associateBy { it.tempId }
      val visited = HashSet<String>(items.size)
      val visiting = HashSet<String>()
      val ordered = ArrayList<ProposedTaskDraft>(items.size)

      fun visit(item: ProposedTaskDraft) {
        if (item.tempId in visited || item.tempId in visiting) return
        visiting.add(item.tempId)
        val parentId = item.parentTempId
        if (parentId != null && parentId != item.tempId) {
          val parent = byId[parentId]
          if (parent != null) visit(parent)
        }
        visiting.remove(item.tempId)
        if (visited.add(item.tempId)) {
          ordered.add(item)
        }
      }

      items.forEach(::visit)
      return ordered
    }

    private fun isDefaultTitle(title: String): Boolean {
      val normalized = title.trim().lowercase(Locale.US)
      return normalized.isEmpty() ||
        normalized == DEFAULT_SESSION_TITLE.lowercase(Locale.US) ||
        normalized == "new chat" ||
        normalized == "new session"
    }

    private fun deriveSessionTitle(content: String): String {
      val collapsed = content.replace(Regex("\\s+"), " ").trim()
      if (collapsed.length <= 42) return collapsed
      return collapsed.take(39).trimEnd() + "..."
    }

    private fun AssistantMode.toApiValue(): String = when (this) {
      AssistantMode.CHAT -> "chat"
      AssistantMode.PLAN_DAY -> "plan_day"
      AssistantMode.BREAK_DOWN_PROJECT -> "break_down_project"
      AssistantMode.BRAIN_DUMP -> "brain_dump"
    }

    private fun ProposedTaskItemDto.toDomain(): ProposedTaskDraft = ProposedTaskDraft(
      tempId = tempId,
      parentTempId = parentTempId,
      title = title,
      notes = notes,
      priority = HermesResponseParser.normalizePriority(priority),
      dueMillis = dueMillis,
      estimatedPomodoros = estimatedPomodoros.coerceAtLeast(0),
      listName = listName,
      tags = tags,
      isSelected = selected
    )

    private fun ProposedTaskDraft.toDto(): ProposedTaskItemDto = ProposedTaskItemDto(
      tempId = tempId,
      parentTempId = parentTempId,
      title = title,
      notes = notes,
      priority = priority.name,
      dueMillis = dueMillis,
      estimatedPomodoros = estimatedPomodoros.coerceAtLeast(0),
      listName = listName,
      tags = tags,
      selected = isSelected
    )

    private fun AssistantProposalDto.toDomain(): AssistantProposal = AssistantProposal(
      id = id,
      sessionId = sessionId,
      title = title,
      summary = summary,
      status = parseProposalStatus(status),
      items = HermesResponseParser.sanitizeParentLinks(items.map { it.toDomain() }),
      committedTaskIds = committedEntityIds,
      createdAtMillis = parseIsoTimestampMillis(createdAt) ?: System.currentTimeMillis()
    )

    private fun AssistantMessageDto.toDomain(): AssistantMessage = AssistantMessage(
      id = id,
      sessionId = sessionId,
      role = if (role.equals("user", ignoreCase = true)) AssistantRole.USER else AssistantRole.ASSISTANT,
      content = content,
      proposalId = proposalId,
      createdAtMillis = parseIsoTimestampMillis(createdAt) ?: System.currentTimeMillis()
    )

    private fun AssistantSessionSummaryDto.toDomain(): AssistantSession = AssistantSession(
      id = id,
      title = title.ifBlank { DEFAULT_SESSION_TITLE },
      updatedAtMillis = parseIsoTimestampMillis(updatedAt)
        ?: parseIsoTimestampMillis(createdAt)
        ?: System.currentTimeMillis(),
      pendingProposalCount = pendingProposalCount
    )

    private fun AssistantSessionDetailDto.toDomain(): AssistantSession {
      val mappedProposals = proposals.map { it.toDomain() }
      return AssistantSession(
        id = id,
        title = title.ifBlank { DEFAULT_SESSION_TITLE },
        updatedAtMillis = parseIsoTimestampMillis(updatedAt)
          ?: parseIsoTimestampMillis(createdAt)
          ?: System.currentTimeMillis(),
        messages = messages.map { it.toDomain() },
        proposals = mappedProposals,
        pendingProposalCount = mappedProposals.count { it.status == ProposalStatus.PENDING_REVIEW }
      )
    }

    private fun parseProposalStatus(raw: String): ProposalStatus = when (raw.trim().lowercase(Locale.US)) {
      "committed" -> ProposalStatus.COMMITTED
      "rejected" -> ProposalStatus.REJECTED
      else -> ProposalStatus.PENDING_REVIEW
    }

    fun formatUtcDate(millis: Long): String {
      val formatter = SimpleDateFormat("yyyy-MM-dd", Locale.US).apply {
        timeZone = TimeZone.getTimeZone("UTC")
      }
      return formatter.format(Date(millis))
    }

    fun parseIsoTimestampMillis(raw: String?): Long? {
      val value = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return null
      val utc = TimeZone.getTimeZone("UTC")
      val patterns = listOf(
        "yyyy-MM-dd'T'HH:mm:ss.SSS'Z'",
        "yyyy-MM-dd'T'HH:mm:ss'Z'",
        "yyyy-MM-dd'T'HH:mm:ss.SSSZ",
        "yyyy-MM-dd'T'HH:mm:ssZ",
        "yyyy-MM-dd HH:mm:ss"
      )
      // Normalize trailing +00:00 / -05:00 colon offsets and >3 fractional digits for minSdk 24 SimpleDateFormat.
      val normalized = value
        .replace(Regex("(\\.\\d{3})\\d+"), "$1")
        .replace(Regex("([+-]\\d{2}):(\\d{2})$"), "$1$2")
      for (pattern in patterns) {
        val formatter = SimpleDateFormat(pattern, Locale.US).apply {
          isLenient = false
          timeZone = utc
        }
        val parsed = runCatching { formatter.parse(normalized)?.time }.getOrNull()
        if (parsed != null) return parsed
      }
      return null
    }
  }
}
