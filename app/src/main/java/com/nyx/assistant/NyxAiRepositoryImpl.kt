package com.nyx.assistant

import com.nyx.core.domain.engine.DayMath
import com.nyx.core.database.Transactor
import com.nyx.core.database.dao.AssistantDao
import com.nyx.core.database.entity.AssistantMemoryEntity
import com.nyx.core.database.entity.AssistantSessionEntity
import com.nyx.core.domain.engine.FilterEvaluator
import com.nyx.core.domain.engine.FreeSlotCalculator
import com.nyx.core.domain.model.ActionExecutionStatus
import com.nyx.core.domain.model.AppThemeMode
import com.nyx.core.domain.model.AssistantActionType
import com.nyx.core.domain.model.AssistantArtifact
import com.nyx.core.domain.model.AssistantArtifactItem
import com.nyx.core.domain.model.AssistantArtifactTone
import com.nyx.core.domain.model.AssistantArtifactType
import com.nyx.core.domain.model.AssistantConnectionMode
import com.nyx.core.domain.model.AssistantControlAction
import com.nyx.core.domain.model.AssistantMemoryItem
import com.nyx.core.domain.model.AssistantMessage
import com.nyx.core.domain.model.AssistantMode
import com.nyx.core.domain.model.AssistantProposal
import com.nyx.core.domain.model.AssistantRole
import com.nyx.core.domain.model.AssistantSession
import com.nyx.core.domain.model.CalendarProviderType
import com.nyx.core.domain.model.CalendarResponseStatus
import com.nyx.core.domain.model.MergedCalendarEvent
import com.nyx.core.domain.model.ProposalStatus
import com.nyx.core.domain.model.ProposedTaskDraft
import com.nyx.core.domain.model.SmartListType
import com.nyx.core.domain.model.Tag
import com.nyx.core.domain.model.TaskItem
import com.nyx.core.domain.model.TaskPriority
import com.nyx.core.domain.model.TaskStatus
import com.nyx.core.domain.repository.AiProductivityAssistant
import com.nyx.core.domain.repository.CalendarRepository
import com.nyx.core.domain.repository.CountdownRepository
import com.nyx.core.domain.repository.FocusRepository
import com.nyx.core.domain.repository.HabitRepository
import com.nyx.core.domain.repository.NyxAiRepository
import com.nyx.core.domain.repository.PreferencesRepository
import com.nyx.core.domain.repository.TaskRepository
import com.nyx.core.network.CloudConfig
import com.nyx.core.network.assistant.AssistantApi
import com.nyx.core.network.assistant.AssistantControlActionDto
import com.nyx.core.network.assistant.AssistantMemoryDto
import com.nyx.core.network.assistant.AssistantMessageDto
import com.nyx.core.network.assistant.AssistantProposalDto
import com.nyx.core.network.assistant.AssistantSessionDetailDto
import com.nyx.core.network.assistant.AssistantSessionSummaryDto
import com.nyx.core.network.assistant.NyxAiResponseParser
import com.nyx.core.network.assistant.ProposedTaskItemDto
import com.nyx.core.network.assistant.SendMessageRequestDto
import com.nyx.core.network.assistant.UpdateProposalRequestDto
import com.nyx.core.network.assistant.UpsertMemoryRequestDto
import com.nyx.core.network.assistant.WorkspaceContextSnapshotDto
import com.nyx.core.network.auth.SessionStore
import com.nyx.core.sync.SyncScheduler
import com.nyx.feature.focus.FocusTimerController
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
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
class NyxAiRepositoryImpl(
  private val assistantApi: AssistantApi,
  private val sessionStore: SessionStore,
  private val cloudConfig: CloudConfig,
  private val taskRepository: TaskRepository,
  private val habitRepository: HabitRepository,
  private val focusRepository: FocusRepository,
  private val requestImmediateSync: () -> Unit,
  private val localAssistant: AiProductivityAssistant,
  private val nowMillis: () -> Long = System::currentTimeMillis,
  private val countdownRepository: CountdownRepository? = null,
  private val preferencesRepository: PreferencesRepository? = null,
  private val focusTimerController: FocusTimerController? = null,
  private val calendarRepository: CalendarRepository? = null,
  private val assistantDao: AssistantDao? = null,
  private val transactor: Transactor? = null
) : NyxAiRepository {

  @Inject
  constructor(
    assistantApi: AssistantApi,
    sessionStore: SessionStore,
    cloudConfig: CloudConfig,
    taskRepository: TaskRepository,
    habitRepository: HabitRepository,
    focusRepository: FocusRepository,
    countdownRepository: CountdownRepository,
    preferencesRepository: PreferencesRepository,
    focusTimerController: FocusTimerController,
    calendarRepository: CalendarRepository,
    syncScheduler: SyncScheduler,
    localAssistant: AiProductivityAssistant,
    assistantDao: AssistantDao,
    transactor: Transactor
  ) : this(
    assistantApi = assistantApi,
    sessionStore = sessionStore,
    cloudConfig = cloudConfig,
    taskRepository = taskRepository,
    habitRepository = habitRepository,
    focusRepository = focusRepository,
    requestImmediateSync = syncScheduler::requestImmediate,
    localAssistant = localAssistant,
    nowMillis = System::currentTimeMillis,
    countdownRepository = countdownRepository,
    preferencesRepository = preferencesRepository,
    focusTimerController = focusTimerController,
    calendarRepository = calendarRepository,
    assistantDao = assistantDao,
    transactor = transactor
  )

  private val mutex = Mutex()
  private val json = Json {
    ignoreUnknownKeys = true
    encodeDefaults = true
  }
  /** True once the persisted offline sessions/memories have been loaded into the maps below. */
  private var localHydrated = false
  private val localSessions = LinkedHashMap<String, AssistantSession>()
  private val cloudSessions = LinkedHashMap<String, AssistantSession>()
  private val localMemories = LinkedHashMap<String, AssistantMemoryItem>()
  private val cloudMemories = LinkedHashMap<String, AssistantMemoryItem>()
  private val _sessions = MutableStateFlow<List<AssistantSession>>(emptyList())
  private val _memories = MutableStateFlow<List<AssistantMemoryItem>>(emptyList())

  override val sessions: Flow<List<AssistantSession>> = _sessions.asStateFlow()

  override val memories: Flow<List<AssistantMemoryItem>> = _memories.asStateFlow()

  override val connectionMode: Flow<AssistantConnectionMode> = sessionStore.session.map { session ->
    resolveConnectionMode(hasCloudSession = session != null)
  }

  private fun resolveConnectionMode(hasCloudSession: Boolean): AssistantConnectionMode =
    if (hasCloudSession && cloudConfig.validationError() == null) {
      AssistantConnectionMode.CLOUD_BACKEND
    } else {
      AssistantConnectionMode.OFFLINE_FALLBACK
    }

  private fun currentMode(): AssistantConnectionMode =
    resolveConnectionMode(hasCloudSession = sessionStore.session.value != null)

  // ── Offline persistence ───────────────────────────────────────────────────────────────────

  /** Loads persisted offline sessions/memories into memory once per process. */
  private suspend fun ensureLocalHydrated() {
    if (localHydrated) return
    mutex.withLock {
      if (localHydrated) return
      val dao = assistantDao
      if (dao != null) {
        val sessions = try {
          dao.getAllSessions()
        } catch (cancelled: CancellationException) {
          throw cancelled
        } catch (_: Throwable) {
          emptyList()
        }
        sessions.forEach { row ->
          decodeLocalSession(row.payloadJson)?.let { localSessions[it.id] = it }
        }
        val memories = try {
          dao.getAllMemories()
        } catch (cancelled: CancellationException) {
          throw cancelled
        } catch (_: Throwable) {
          emptyList()
        }
        memories.forEach { row ->
          decodeLocalMemory(row.payloadJson)?.let { localMemories[it.id] = it }
        }
      }
      localHydrated = true
      if (currentMode() == AssistantConnectionMode.OFFLINE_FALLBACK) {
        _sessions.value = localSessions.values.sortedByDescending { it.updatedAtMillis }
        _memories.value = localMemories.values.sortedByDescending { it.updatedAtMillis }
      }
    }
  }

  private fun decodeLocalSession(payloadJson: String): AssistantSession? = try {
    json.decodeFromString(AssistantSession.serializer(), payloadJson)
  } catch (_: Throwable) {
    null
  }

  private fun decodeLocalMemory(payloadJson: String): AssistantMemoryItem? = try {
    json.decodeFromString(AssistantMemoryItem.serializer(), payloadJson)
  } catch (_: Throwable) {
    null
  }

  private suspend fun persistSession(session: AssistantSession) {
    val dao = assistantDao ?: return
    dao.upsertSession(
      AssistantSessionEntity(
        id = session.id,
        payloadJson = json.encodeToString(AssistantSession.serializer(), session),
        updatedAtMillis = session.updatedAtMillis
      )
    )
  }

  private suspend fun deletePersistedSession(sessionId: String) {
    assistantDao?.deleteSession(sessionId)
  }

  private suspend fun persistMemory(memory: AssistantMemoryItem) {
    val dao = assistantDao ?: return
    dao.upsertMemory(
      AssistantMemoryEntity(
        id = memory.id,
        payloadJson = json.encodeToString(AssistantMemoryItem.serializer(), memory),
        updatedAtMillis = memory.updatedAtMillis
      )
    )
  }

  private suspend fun deletePersistedMemory(memoryId: String) {
    assistantDao?.deleteMemory(memoryId)
  }

  override suspend fun refreshSessions(): Result<List<AssistantSession>> = runSafely {
    ensureLocalHydrated()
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

      AssistantConnectionMode.OFFLINE_FALLBACK -> mutex.withLock {
        val sorted = localSessions.values.sortedByDescending { it.updatedAtMillis }
        _sessions.value = sorted
        sorted
      }
    }
  }

  override suspend fun createSession(title: String?): Result<AssistantSession> = runSafely {
    ensureLocalHydrated()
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
          persistSession(created)
          _sessions.value = localSessions.values.sortedByDescending { it.updatedAtMillis }
        }
        created
      }
    }
  }

  override suspend fun loadSession(sessionId: String): Result<AssistantSession> = runSafely {
    ensureLocalHydrated()
    when (currentMode()) {
      AssistantConnectionMode.CLOUD_BACKEND -> {
        val loaded = assistantApi.getSession(sessionId).toDomain()
        mutex.withLock {
          cloudSessions[loaded.id] = loaded
          _sessions.value = cloudSessions.values.sortedByDescending { it.updatedAtMillis }
        }
        loaded
      }

      AssistantConnectionMode.OFFLINE_FALLBACK -> mutex.withLock {
        localSessions[sessionId]
          ?: throw NoSuchElementException("Assistant session not found.")
      }
    }
  }

  override suspend fun deleteSession(sessionId: String): Result<Unit> = runSafely {
    ensureLocalHydrated()
    when (currentMode()) {
      AssistantConnectionMode.CLOUD_BACKEND -> {
        assistantApi.deleteSession(sessionId)
        mutex.withLock {
          cloudSessions.remove(sessionId)
          _sessions.value = cloudSessions.values.sortedByDescending { it.updatedAtMillis }
        }
      }

      AssistantConnectionMode.OFFLINE_FALLBACK -> mutex.withLock {
        localSessions.remove(sessionId)
        deletePersistedSession(sessionId)
        _sessions.value = localSessions.values.sortedByDescending { it.updatedAtMillis }
      }
    }
  }

  override suspend fun sendMessage(
    sessionId: String,
    content: String,
    mode: AssistantMode
  ): Result<AssistantSession> = runSafely {
    ensureLocalHydrated()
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
        val mappedActions = response.actions.mapNotNull { it.toDomainOrNull() }
        val assistantMsg = response.assistantMessage.toDomain().copy(
          actions = mappedActions,
          toolsUsed = response.toolsUsed
        )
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

      AssistantConnectionMode.OFFLINE_FALLBACK -> {
        mutex.withLock {
          if (!localSessions.containsKey(sessionId)) {
            throw NoSuchElementException("Assistant session not found.")
          }
        }
        val timestamp = nowMillis()
        val offlineReply = buildOfflineResponse(
          sessionId = sessionId,
          content = cleanContent,
          mode = mode,
          timestamp = timestamp
        )
        appendLocalTurn(
          sessionId = sessionId,
          userContent = cleanContent,
          offlineReply = offlineReply,
          timestamp = timestamp
        )
      }
    }
  }

  override suspend fun updateProposal(proposal: AssistantProposal): Result<AssistantProposal> = runSafely {
    ensureLocalHydrated()
    require(proposal.status == ProposalStatus.PENDING_REVIEW) {
      "Only pending proposals can be edited."
    }
    val sanitizedItems = NyxAiResponseParser.sanitizeParentLinks(proposal.items)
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
        val nextSession = session.copy(
          updatedAtMillis = nowMillis(),
          proposals = updatedProposals,
          pendingProposalCount = updatedProposals.count { it.status == ProposalStatus.PENDING_REVIEW }
        )
        localSessions[session.id] = nextSession
        persistSession(nextSession)
        _sessions.value = localSessions.values.sortedByDescending { it.updatedAtMillis }
        updated
      }
    }
  }

  override suspend fun approveProposal(proposalId: String): Result<Int> = runSafely {
    ensureLocalHydrated()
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
        val tasksToCommit = ArrayList<TaskItem>(orderedItems.size)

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
          tasksToCommit.add(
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
        val nextSession = mutex.withLock {
          val latestSession = localSessions[session.id] ?: session
          val updatedProposals = latestSession.proposals.map {
            if (it.id == committedProposal.id) committedProposal else it
          }
          latestSession.copy(
            updatedAtMillis = nowMillis(),
            proposals = updatedProposals,
            pendingProposalCount = updatedProposals.count { it.status == ProposalStatus.PENDING_REVIEW }
          )
        }
        // Tasks and the proposal's new status commit together. Previously each insert was its own
        // write, so a failure part-way through left half the tasks created with the proposal still
        // PENDING_REVIEW - and tapping Approve again duplicated the rest.
        val commitWorks = suspend {
          taskRepository.upsertTasks(tasksToCommit)
          persistSession(nextSession)
        }
        val tx = transactor
        if (tx != null) {
          tx.transaction { commitWorks() }
        } else {
          commitWorks()
        }
        mutex.withLock {
          localSessions[nextSession.id] = nextSession
          _sessions.value = localSessions.values.sortedByDescending { it.updatedAtMillis }
        }
        committedIds.size
      }
    }
  }

  override suspend fun rejectProposal(proposalId: String): Result<AssistantProposal> = runSafely {
    ensureLocalHydrated()
    when (currentMode()) {
      AssistantConnectionMode.CLOUD_BACKEND -> {
        val rejected = assistantApi.rejectProposal(proposalId).toDomain()
        mutex.withLock {
          replaceProposalInMap(cloudSessions, rejected)
          _sessions.value = cloudSessions.values.sortedByDescending { it.updatedAtMillis }
        }
        rejected
      }

      AssistantConnectionMode.OFFLINE_FALLBACK -> mutex.withLock {
        val (session, proposal) = findProposalInMap(localSessions, proposalId)
          ?: throw NoSuchElementException("Proposal not found.")
        if (proposal.status != ProposalStatus.PENDING_REVIEW) {
          throw IllegalStateException("Proposal cannot be discarded because its status is ${proposal.status}.")
        }
        val rejected = proposal.copy(status = ProposalStatus.REJECTED)
        val updatedProposals = session.proposals.map { if (it.id == rejected.id) rejected else it }
        val nextSession = session.copy(
          updatedAtMillis = nowMillis(),
          proposals = updatedProposals,
          pendingProposalCount = updatedProposals.count { it.status == ProposalStatus.PENDING_REVIEW }
        )
        localSessions[session.id] = nextSession
        persistSession(nextSession)
        _sessions.value = localSessions.values.sortedByDescending { it.updatedAtMillis }
        rejected
      }
    }
  }

  override suspend fun refreshMemories(): Result<List<AssistantMemoryItem>> = runSafely {
    ensureLocalHydrated()
    when (currentMode()) {
      AssistantConnectionMode.CLOUD_BACKEND -> {
        val fetched = assistantApi.listMemories().map { it.toDomain() }
        mutex.withLock {
          cloudMemories.clear()
          fetched.forEach { cloudMemories[it.id] = it }
          val sorted = cloudMemories.values.sortedByDescending { it.updatedAtMillis }
          _memories.value = sorted
          sorted
        }
      }

      AssistantConnectionMode.OFFLINE_FALLBACK -> mutex.withLock {
        val sorted = localMemories.values.sortedByDescending { it.updatedAtMillis }
        _memories.value = sorted
        sorted
      }
    }
  }

  override suspend fun saveMemory(
    key: String,
    content: String,
    category: String
  ): Result<AssistantMemoryItem> = runSafely {
    ensureLocalHydrated()
    val cleanKey = key.trim()
    val cleanContent = content.trim()
    val cleanCategory = category.trim().ifEmpty { "context" }
    require(cleanKey.isNotEmpty()) { "Memory key cannot be empty." }
    require(cleanContent.isNotEmpty()) { "Memory content cannot be empty." }

    when (currentMode()) {
      AssistantConnectionMode.CLOUD_BACKEND -> {
        val saved = assistantApi.upsertMemory(
          UpsertMemoryRequestDto(
            key = cleanKey,
            content = cleanContent,
            category = cleanCategory
          )
        ).toDomain()
        mutex.withLock {
          cloudMemories.entries.removeAll { it.value.key.equals(saved.key, ignoreCase = true) && it.key != saved.id }
          cloudMemories[saved.id] = saved
          _memories.value = cloudMemories.values.sortedByDescending { it.updatedAtMillis }
        }
        saved
      }

      AssistantConnectionMode.OFFLINE_FALLBACK -> mutex.withLock {
        val existing = localMemories.values.firstOrNull { it.key.equals(cleanKey, ignoreCase = true) }
        val saved = AssistantMemoryItem(
          id = existing?.id ?: UUID.randomUUID().toString(),
          key = cleanKey,
          content = cleanContent,
          category = cleanCategory,
          updatedAtMillis = nowMillis()
        )
        localMemories[saved.id] = saved
        persistMemory(saved)
        _memories.value = localMemories.values.sortedByDescending { it.updatedAtMillis }
        saved
      }
    }
  }

  override suspend fun deleteMemory(memoryId: String): Result<Unit> = runSafely {
    ensureLocalHydrated()
    when (currentMode()) {
      AssistantConnectionMode.CLOUD_BACKEND -> {
        assistantApi.deleteMemory(memoryId)
        mutex.withLock {
          cloudMemories.remove(memoryId)
          _memories.value = cloudMemories.values.sortedByDescending { it.updatedAtMillis }
        }
      }

      AssistantConnectionMode.OFFLINE_FALLBACK -> mutex.withLock {
        localMemories.remove(memoryId)
        deletePersistedMemory(memoryId)
        _memories.value = localMemories.values.sortedByDescending { it.updatedAtMillis }
      }
    }
  }

  override suspend fun updateActionStatus(
    sessionId: String,
    messageId: String,
    actionId: String,
    status: ActionExecutionStatus,
    resultMessage: String?
  ) {
    ensureLocalHydrated()
    mutex.withLock {
      val map = when {
        cloudSessions.containsKey(sessionId) -> cloudSessions
        localSessions.containsKey(sessionId) -> localSessions
        else -> return@withLock
      }
      val session = map[sessionId] ?: return@withLock
      val updatedMessages = session.messages.map { msg ->
        if (msg.id != messageId) {
          msg
        } else {
          msg.copy(
            actions = msg.actions.map { action ->
              if (action.id == actionId) {
                action.copy(status = status, resultMessage = resultMessage ?: action.resultMessage)
              } else {
                action
              }
            }
          )
        }
      }
      val updatedSession = session.copy(messages = updatedMessages)
      map[sessionId] = updatedSession
      if (map === localSessions) {
        persistSession(updatedSession)
      }
      _sessions.value = map.values.sortedByDescending { it.updatedAtMillis }
    }
  }

  private suspend fun appendLocalTurn(
    sessionId: String,
    userContent: String,
    offlineReply: OfflineReply,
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
      content = offlineReply.text,
      proposalId = offlineReply.proposal?.id,
      actions = offlineReply.actions,
      toolsUsed = offlineReply.toolsUsed,
      artifacts = offlineReply.artifacts.take(NyxAiResponseParser.MAX_ARTIFACTS),
      createdAtMillis = timestamp + 1
    )
    val updatedProposals = if (offlineReply.proposal != null) {
      existing.proposals + offlineReply.proposal
    } else {
      existing.proposals
    }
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
    persistSession(updatedSession)
    _sessions.value = localSessions.values.sortedByDescending { it.updatedAtMillis }
    updatedSession
  }

  private data class OfflineReply(
    val text: String,
    val proposal: AssistantProposal? = null,
    val actions: List<AssistantControlAction> = emptyList(),
    val toolsUsed: List<String> = emptyList(),
    val artifacts: List<AssistantArtifact> = emptyList()
  )

  private suspend fun buildOfflineResponse(
    sessionId: String,
    content: String,
    mode: AssistantMode,
    timestamp: Long
  ): OfflineReply {
    if (content.startsWith("/")) {
      handleSlashCommand(sessionId = sessionId, content = content, timestamp = timestamp)?.let {
        return it
      }
    }

    return when (mode) {
      AssistantMode.BREAK_DOWN_PROJECT -> buildBreakdownReply(sessionId, content, timestamp)
      AssistantMode.BRAIN_DUMP -> buildBrainDumpReply(sessionId, content, timestamp)
      AssistantMode.PLAN_DAY -> buildPlanDayReply()
      AssistantMode.BACKLOG_AUDIT -> buildBacklogAuditReply()
      AssistantMode.HABIT_COACH -> buildHabitCoachReply()
      AssistantMode.FOCUS_SPRINT -> buildFocusSprintReply(content)
      AssistantMode.WEEKLY_REVIEW -> buildWeeklyReviewReply(sessionId, timestamp)
      AssistantMode.CHAT -> buildChatIntentReply(sessionId, content, timestamp)
    }
  }

  private suspend fun handleSlashCommand(
    sessionId: String,
    content: String,
    timestamp: Long
  ): OfflineReply? {
    val parts = content.trim().split(Regex("\\s+"), limit = 2)
    val cmd = parts[0].lowercase(Locale.US)
    val arg = parts.getOrNull(1)?.trim().orEmpty()

    return when (cmd) {
      "/plan" -> buildPlanDayReply()
      "/audit" -> buildBacklogAuditReply()
      "/review" -> buildWeeklyReviewReply(sessionId, timestamp)
      "/calendar", "/agenda" -> buildCalendarScheduleReply()
      "/free" -> buildFreeSlotsReply()
      "/conflicts" -> buildConflictsReply()
      "/sync-calendars" -> OfflineReply(
        text = "Ready to sync your connected Google & Outlook calendars and re-run deduplication.",
        actions = listOf(
          newControlAction(
            type = AssistantActionType.SYNC_CALENDARS,
            label = "Sync Google & Outlook calendars",
            description = "Refresh events across connected accounts and merge duplicates."
          )
        ),
        toolsUsed = listOf("queue_control_action")
      )
      "/focus" -> {
        val tokens = arg.split(Regex("\\s+"), limit = 2).filter { it.isNotEmpty() }
        val maybeMinutes = tokens.firstOrNull()?.removeSuffix("m")?.removeSuffix("min")?.toIntOrNull()
        val minutes = maybeMinutes?.coerceIn(1, 180) ?: 25
        val titleHint = if (maybeMinutes != null) tokens.getOrNull(1).orEmpty() else arg
        val allTasks = taskRepository.observeSmartList(SmartListType.ALL, nowMillis())
          .firstOrNull().orEmpty().filter { it.status == TaskStatus.ACTIVE && !it.isNote }
        val matchedTask = if (titleHint.isNotBlank()) {
          allTasks.firstOrNull { it.title.contains(titleHint, ignoreCase = true) }
        } else {
          pickTopPriorityTask(allTasks)
        }
        val taskTitle = matchedTask?.title ?: titleHint.takeIf { it.isNotBlank() }
        val payload = buildMap {
          put("durationMinutes", minutes.toString())
          matchedTask?.id?.let { put("taskId", it) }
          taskTitle?.let { put("taskTitle", it) }
        }
        val label = if (taskTitle != null) "Start ${minutes}m focus: $taskTitle" else "Start ${minutes}m focus"
        OfflineReply(
          text = "Ready to launch a ${minutes}-minute focus sprint${taskTitle?.let { " on \"$it\"" }.orEmpty()}. Tap below to start.",
          actions = listOf(
            newControlAction(
              type = AssistantActionType.START_FOCUS,
              label = label,
              description = "Configure and start the Nyx focus timer.",
              payload = payload
            )
          ),
          toolsUsed = listOf("list_active_tasks", "queue_control_action")
        )
      }
      "/habit" -> {
        if (arg.isBlank()) {
          buildHabitCoachReply()
        } else {
          OfflineReply(
            text = "Staged a new habit \"$arg\". Tap below to add it to your tracker.",
            actions = listOf(
              newControlAction(
                type = AssistantActionType.CREATE_HABIT,
                label = "Create habit: $arg",
                description = "Adds a daily habit to your Morning section.",
                payload = mapOf("name" to arg, "section" to "MORNING")
              )
            ),
            toolsUsed = listOf("queue_control_action")
          )
        }
      }
      "/checkin" -> {
        val habits = habitRepository.observeActiveHabits().firstOrNull().orEmpty().filter { !it.isArchived }
        val match = if (arg.isNotBlank()) {
          habits.firstOrNull { it.name.contains(arg, ignoreCase = true) }
        } else {
          habits.firstOrNull()
        }
        if (match == null && arg.isBlank()) {
          buildHabitCoachReply()
        } else {
          val targetName = match?.name ?: arg
          val payload = buildMap {
            match?.id?.let { put("habitId", it) }
            put("name", targetName)
          }
          OfflineReply(
            text = "Ready to check in \"$targetName\" for today.",
            actions = listOf(
              newControlAction(
                type = AssistantActionType.CHECK_IN_HABIT,
                label = "Check in: $targetName",
                description = "Logs today's completion for this habit.",
                payload = payload
              )
            ),
            toolsUsed = listOf("list_habits", "queue_control_action")
          )
        }
      }
      "/countdown" -> {
        if (arg.isBlank()) {
          OfflineReply(
            text = "Usage: `/countdown <title> <YYYY-MM-DD>` or `/countdown <title> <Nd>` (for example, `/countdown Launch 14d`).",
            toolsUsed = listOf("queue_control_action")
          )
        } else {
          val dateMatch = Regex("(\\d{4}-\\d{2}-\\d{2})$").find(arg)
          val daysMatch = Regex("(\\d+)d$", RegexOption.IGNORE_CASE).find(arg)
          val (title, payload) = when {
            dateMatch != null -> {
              val dateIso = dateMatch.groupValues[1]
              val t = arg.removeSuffix(dateMatch.value).trim().ifBlank { "Countdown" }
              t to mapOf("title" to t, "targetDateIso" to dateIso)
            }
            daysMatch != null -> {
              val days = daysMatch.groupValues[1].toIntOrNull()?.coerceAtLeast(1) ?: 7
              val t = arg.removeSuffix(daysMatch.value).trim().ifBlank { "Countdown" }
              t to mapOf("title" to t, "daysFromNow" to days.toString())
            }
            else -> arg to mapOf("title" to arg, "daysFromNow" to "7")
          }
          OfflineReply(
            text = "Staged countdown \"$title\". Tap below to create it.",
            actions = listOf(
              newControlAction(
                type = AssistantActionType.CREATE_COUNTDOWN,
                label = "Create countdown: $title",
                description = payload["targetDateIso"]?.let { "Target date: $it" }
                  ?: "In ${payload["daysFromNow"]} day(s)",
                payload = payload
              )
            ),
            toolsUsed = listOf("queue_control_action")
          )
        }
      }
      "/complete" -> {
        val activeTasks = taskRepository.observeSmartList(SmartListType.ALL, nowMillis())
          .firstOrNull().orEmpty().filter { it.status == TaskStatus.ACTIVE && !it.isNote }
        val match = if (arg.isNotBlank()) {
          activeTasks.firstOrNull { it.title.contains(arg, ignoreCase = true) }
        } else {
          pickTopPriorityTask(activeTasks)
        }
        if (match == null) {
          OfflineReply(
            text = if (arg.isBlank()) "No active tasks found to complete." else "I couldn't find an active task matching \"$arg\".",
            toolsUsed = listOf("list_active_tasks")
          )
        } else {
          OfflineReply(
            text = "Ready to complete \"${match.title}\".",
            actions = listOf(
              newControlAction(
                type = AssistantActionType.COMPLETE_TASK,
                label = "Complete: ${match.title}",
                description = "Marks this task as completed.",
                payload = mapOf("taskId" to match.id, "title" to match.title)
              )
            ),
            toolsUsed = listOf("list_active_tasks", "queue_control_action")
          )
        }
      }
      "/open" -> {
        val dest = arg.lowercase(Locale.US).ifBlank { "tasks" }
        val label = dest.replaceFirstChar { it.uppercase(Locale.US) }
        OfflineReply(
          text = "Tap below to open $label.",
          actions = listOf(
            newControlAction(
              type = AssistantActionType.NAVIGATE,
              label = "Open $label",
              description = "Jump straight to $label.",
              payload = mapOf("destination" to dest)
            )
          ),
          toolsUsed = listOf("queue_control_action")
        )
      }
      "/theme" -> {
        val normalized = when (arg.lowercase(Locale.US)) {
          "dark", "night" -> AppThemeMode.DARK
          "light", "day" -> AppThemeMode.LIGHT
          "system", "auto", "default" -> AppThemeMode.SYSTEM
          else -> null
        }
        if (normalized == null) {
          OfflineReply(
            text = "Usage: `/theme dark`, `/theme light`, or `/theme system`."
          )
        } else {
          OfflineReply(
            text = "Ready to switch Nyx to ${normalized.displayName} theme.",
            actions = listOf(
              newControlAction(
                type = AssistantActionType.UPDATE_PREFERENCE,
                label = "Use ${normalized.displayName} theme",
                description = "Updates app appearance preference.",
                payload = mapOf("themeMode" to normalized.name)
              )
            ),
            toolsUsed = listOf("queue_control_action")
          )
        }
      }
      else -> null
    }
  }

  private suspend fun buildBreakdownReply(
    sessionId: String,
    content: String,
    timestamp: Long
  ): OfflineReply {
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
    return OfflineReply(
      text = "I drafted a breakdown for \"$content\" with ${steps.size} milestones. " +
        "Review, edit, or uncheck anything in the proposal below before adding it to Nyx.",
      proposal = proposal,
      toolsUsed = listOf("project_breakdown")
    )
  }

  private suspend fun buildBrainDumpReply(
    sessionId: String,
    content: String,
    timestamp: Long
  ): OfflineReply {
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
    return OfflineReply(
      text = reply,
      proposal = proposal,
      toolsUsed = listOf("extract_tasks")
    )
  }

  private suspend fun buildPlanDayReply(): OfflineReply {
    val now = nowMillis()
    val todayTasks = taskRepository.observeSmartList(SmartListType.TODAY, now)
      .firstOrNull().orEmpty().filter { it.status == TaskStatus.ACTIVE && !it.isNote }
    val habits = habitRepository.observeActiveHabits().firstOrNull().orEmpty().filter { !it.isArchived }
    val weekStart = FilterEvaluator.startOfDay(now) - 6 * DAY_MILLIS
    val focusMinutes = focusRepository.observeFocusSessions(weekStart, now).firstOrNull().orEmpty()
      .sumOf { it.actualDurationSeconds } / 60
    val schedule = localAssistant.recommendDailySchedule(todayTasks, habits, focusMinutes).getOrThrow()

    val actions = mutableListOf<AssistantControlAction>()
    val topTask = pickTopPriorityTask(todayTasks)
    if (topTask != null) {
      actions.add(
        newControlAction(
          type = AssistantActionType.START_FOCUS,
          label = "Start 25m focus: ${topTask.title.take(28)}",
          description = "Begin deep work on your highest-priority task.",
          payload = mapOf("durationMinutes" to "25", "taskId" to topTask.id, "taskTitle" to topTask.title)
        )
      )
    }
    val todayEpochDay = DayMath.todayEpochDay(nowMillis = now)
    val completedHabitIds = habitRepository.observeLogsForDateRange(todayEpochDay, todayEpochDay)
      .firstOrNull().orEmpty().filter { it.isCompleted }.map { it.habitId }.toSet()
    val nextHabit = habits.firstOrNull { it.id !in completedHabitIds }
    if (nextHabit != null) {
      actions.add(
        newControlAction(
          type = AssistantActionType.CHECK_IN_HABIT,
          label = "Check in: ${nextHabit.name.take(28)}",
          description = "Keep your ${nextHabit.currentStreak}-day streak moving.",
          payload = mapOf("habitId" to nextHabit.id, "name" to nextHabit.name)
        )
      )
    }

    val artifacts = mutableListOf<AssistantArtifact>()
    val reply = buildString {
      append(schedule.trimEnd())
      calendarRepository?.let { calRepo ->
        val dayStart = FilterEvaluator.startOfDay(now)
        val dayEnd = FilterEvaluator.endOfDay(dayStart)
        val dedup = calRepo.observeMergedEvents(dayStart, dayEnd).firstOrNull()
        val events = dedup?.mergedEvents
          ?.filter { it.primary.responseStatus != CalendarResponseStatus.DECLINED }
          .orEmpty()
        if (events.isNotEmpty() || (dedup?.suppressedCount ?: 0) > 0) {
          val conflicts = FreeSlotCalculator.detectConflicts(events)
          val freeSlots = FreeSlotCalculator.findFreeSlots(dayStart, events, todayTasks)
          val timelineEntries = buildList {
            events.forEach { merged ->
              val ev = merged.primary
              val timeText = if (ev.isAllDay) {
                "All day"
              } else {
                "${formatLocalTime(ev.startMillis)}–${formatLocalTime(ev.endMillis)}"
              }
              val providers = merged.sources
                .map { shortProviderLabel(it.providerType) }
                .distinct()
                .joinToString("+")
              val hasOverlap = conflicts.any {
                it.eventA.primary.id == ev.id || it.eventB.primary.id == ev.id
              }
              add(
                ev.startMillis to AssistantArtifactItem(
                  label = ev.title.take(120),
                  value = timeText,
                  subtitle = listOf(ev.category.displayName, providers)
                    .filter { it.isNotBlank() }
                    .joinToString(" • ")
                    .take(200),
                  badge = if (hasOverlap) "Overlap" else providers.take(40),
                  tone = if (hasOverlap) AssistantArtifactTone.WARNING else AssistantArtifactTone.ACCENT,
                  isHighlighted = hasOverlap
                )
              )
            }
            freeSlots.forEach { slot ->
              add(
                slot.startMillis to AssistantArtifactItem(
                  label = "Open focus window",
                  value = "${formatLocalTime(slot.startMillis)}–${formatLocalTime(slot.endMillis)}",
                  subtitle = "Unscheduled block for deep work",
                  badge = "${slot.durationMinutes}m",
                  tone = AssistantArtifactTone.POSITIVE
                )
              )
            }
          }.sortedBy { it.first }
            .map { it.second }
            .take(NyxAiResponseParser.MAX_ARTIFACT_ITEMS)

          if (timelineEntries.isNotEmpty()) {
            val suppressed = dedup?.suppressedCount ?: 0
            artifacts.add(
              AssistantArtifact(
                id = "plan-day-timeline",
                type = AssistantArtifactType.TIMELINE,
                title = "Today's Timeline",
                subtitle = buildString {
                  append("${events.size} event(s), ${freeSlots.size} open window(s)")
                  if (suppressed > 0) append(" • $suppressed dup merged")
                }.take(200),
                tone = AssistantArtifactTone.ACCENT,
                items = timelineEntries
              )
            )
          }

          append("\n\n**Calendar commitments today (${events.size})**")
          if ((dedup?.suppressedCount ?: 0) > 0) {
            append(" — ${dedup?.suppressedCount} duplicate(s) merged")
          }
          events.take(6).forEach { merged ->
            append("\n• ${formatEventLine(merged)}")
          }
          if (conflicts.isNotEmpty()) {
            artifacts.add(
              AssistantArtifact(
                id = "plan-day-conflicts",
                type = AssistantArtifactType.CALLOUT,
                title = "${conflicts.size} schedule overlap(s)",
                tone = AssistantArtifactTone.WARNING,
                body = conflicts.take(3).joinToString("; ") { c ->
                  "${c.eventA.primary.title} ↔ ${c.eventB.primary.title} (${formatLocalTime(c.overlapStartMillis)}–${formatLocalTime(c.overlapEndMillis)})"
                }.take(1000)
              )
            )
            append("\n\n⚠️ **${conflicts.size} schedule overlap(s)** detected today — run `/conflicts` for details.")
          }
          if (freeSlots.isNotEmpty()) {
            append("\n\n**Open focus windows:** ")
            append(freeSlots.take(3).joinToString(", ") { "${formatLocalTime(it.startMillis)}–${formatLocalTime(it.endMillis)} (${it.durationMinutes}m)" })
          }
        }
      }
      append("\n\n")
      append("Tip: Sign in to Nyx Cloud for live Nyx AI planning with memory and tools.")
    }
    return OfflineReply(
      text = reply,
      actions = actions,
      toolsUsed = listOf("list_active_tasks", "list_habits", "list_calendar_events", "focus_summary", "queue_control_action"),
      artifacts = artifacts
    )
  }

  private suspend fun buildBacklogAuditReply(): OfflineReply {
    val now = nowMillis()
    val startOfToday = FilterEvaluator.startOfDay(now)
    val todayIso = formatUtcDate(startOfToday)
    val activeTasks = taskRepository.observeSmartList(SmartListType.ALL, now)
      .firstOrNull().orEmpty().filter { it.status == TaskStatus.ACTIVE && !it.isNote }
    val overdue = activeTasks.filter { it.dueMillis != null && it.dueMillis!! < startOfToday }
    val stale = activeTasks.filter {
      it.dueMillis == null && (now - it.createdAtMillis) > 7 * DAY_MILLIS
    }

    val actions = mutableListOf<AssistantControlAction>()
    overdue.take(3).forEach { task ->
      actions.add(
        newControlAction(
          type = AssistantActionType.UPDATE_TASK,
          label = "Reschedule to today: ${task.title.take(24)}",
          description = "Was due ${task.dueMillis?.let(::formatUtcDate) ?: "earlier"}.",
          payload = mapOf("taskId" to task.id, "dueDateIso" to todayIso)
        )
      )
    }
    stale.take(2).forEach { task ->
      actions.add(
        newControlAction(
          type = AssistantActionType.DELETE_TASK,
          label = "Trash stale: ${task.title.take(26)}",
          description = "No due date, older than 7 days.",
          payload = mapOf("taskId" to task.id, "title" to task.title),
          requiresConfirmation = true
        )
      )
    }
    if (actions.isEmpty() && activeTasks.isNotEmpty()) {
      pickTopPriorityTask(activeTasks)?.let { top ->
        actions.add(
          newControlAction(
            type = AssistantActionType.COMPLETE_TASK,
            label = "Complete: ${top.title.take(28)}",
            description = "Backlog looks clean — knock out your top task.",
            payload = mapOf("taskId" to top.id, "title" to top.title)
          )
        )
      }
    }

    val artifacts = buildList {
      add(
        AssistantArtifact(
          id = "backlog-metrics",
          type = AssistantArtifactType.METRIC_GRID,
          title = "Backlog Health",
          tone = when {
            overdue.isNotEmpty() -> AssistantArtifactTone.DANGER
            stale.isNotEmpty() -> AssistantArtifactTone.WARNING
            else -> AssistantArtifactTone.POSITIVE
          },
          items = listOf(
            AssistantArtifactItem(
              label = "Active",
              value = activeTasks.size.toString(),
              tone = AssistantArtifactTone.NEUTRAL
            ),
            AssistantArtifactItem(
              label = "Overdue",
              value = overdue.size.toString(),
              tone = if (overdue.isNotEmpty()) AssistantArtifactTone.DANGER else AssistantArtifactTone.POSITIVE,
              isHighlighted = overdue.isNotEmpty()
            ),
            AssistantArtifactItem(
              label = "Stale",
              value = stale.size.toString(),
              tone = if (stale.isNotEmpty()) AssistantArtifactTone.WARNING else AssistantArtifactTone.POSITIVE
            )
          )
        )
      )
      val checklistItems = buildList {
        overdue.forEach { task ->
          add(
            AssistantArtifactItem(
              label = task.title.take(120),
              subtitle = task.dueMillis?.let { "Due ${formatUtcDate(it)}" } ?: "Past due",
              badge = "Overdue",
              checked = false,
              tone = AssistantArtifactTone.DANGER,
              isHighlighted = true
            )
          )
        }
        stale.forEach { task ->
          add(
            AssistantArtifactItem(
              label = task.title.take(120),
              subtitle = "No due date • 7d+ old",
              badge = "Stale",
              checked = false,
              tone = AssistantArtifactTone.WARNING
            )
          )
        }
      }.take(NyxAiResponseParser.MAX_ARTIFACT_ITEMS)
      if (checklistItems.isNotEmpty()) {
        add(
          AssistantArtifact(
            id = "backlog-items",
            type = AssistantArtifactType.CHECKLIST,
            title = "Needs Attention",
            subtitle = "Top overdue & stale tasks",
            tone = if (overdue.isNotEmpty()) AssistantArtifactTone.DANGER else AssistantArtifactTone.WARNING,
            items = checklistItems
          )
        )
      }
    }

    val text = when {
      activeTasks.isEmpty() -> "Your backlog is completely clear. Zero overdue or stale tasks found."
      overdue.isEmpty() && stale.isEmpty() ->
        "Backlog audit complete: **${activeTasks.size}** active task(s), **0** overdue, **0** stale. Great hygiene!"
      else -> buildString {
        append("Backlog audit found **${activeTasks.size}** active task(s): ")
        append("**${overdue.size}** overdue and **${stale.size}** stale (no due date, 7+ days old).")
        if (overdue.isNotEmpty()) {
          append("\n\n**Overdue:**")
          overdue.take(5).forEach { append("\n• ${it.title}") }
        }
        if (stale.isNotEmpty()) {
          append("\n\n**Stale:**")
          stale.take(5).forEach { append("\n• ${it.title}") }
        }
        append("\n\nUse the action cards below to reschedule or prune items.")
      }
    }
    return OfflineReply(
      text = text,
      actions = actions,
      toolsUsed = listOf("list_active_tasks", "queue_control_action"),
      artifacts = artifacts
    )
  }

  private suspend fun buildHabitCoachReply(): OfflineReply {
    val now = nowMillis()
    val todayEpochDay = DayMath.todayEpochDay(nowMillis = now)
    val habits = habitRepository.observeActiveHabits().firstOrNull().orEmpty().filter { !it.isArchived }
    val completedIds = habitRepository.observeLogsForDateRange(todayEpochDay, todayEpochDay)
      .firstOrNull().orEmpty().filter { it.isCompleted }.map { it.habitId }.toSet()
    val pending = habits.filter { it.id !in completedIds }
    val completedCount = habits.size - pending.size

    val actions = mutableListOf<AssistantControlAction>()
    if (habits.isEmpty()) {
      actions.add(
        newControlAction(
          type = AssistantActionType.CREATE_HABIT,
          label = "Create habit: Daily Focus",
          description = "Start a simple morning habit to build momentum.",
          payload = mapOf("name" to "Daily Focus", "section" to "MORNING")
        )
      )
      return OfflineReply(
        text = "You don't have any active habits yet. Start small — try creating a single daily anchor habit below.",
        actions = actions,
        toolsUsed = listOf("list_habits", "list_habit_logs", "queue_control_action"),
        artifacts = listOf(
          AssistantArtifact(
            id = "habit-empty",
            type = AssistantArtifactType.CALLOUT,
            title = "Start with one anchor habit",
            tone = AssistantArtifactTone.INFO,
            body = "A 5-minute daily habit builds consistency faster than tracking five at once."
          )
        )
      )
    }

    pending.take(4).forEach { habit ->
      actions.add(
        newControlAction(
          type = AssistantActionType.CHECK_IN_HABIT,
          label = "Check in: ${habit.name.take(28)}",
          description = "Current streak: ${habit.currentStreak} day(s).",
          payload = mapOf("habitId" to habit.id, "name" to habit.name)
        )
      )
    }
    val topHabit = habits.maxByOrNull { it.currentStreak }
    val topStreak = topHabit?.currentStreak ?: 0
    val artifacts = listOf(
      AssistantArtifact(
        id = "habit-metrics",
        type = AssistantArtifactType.METRIC_GRID,
        title = "Today's Habits",
        tone = if (pending.isEmpty()) AssistantArtifactTone.POSITIVE else AssistantArtifactTone.ACCENT,
        items = listOf(
          AssistantArtifactItem(
            label = "Done Today",
            value = completedCount.toString(),
            tone = AssistantArtifactTone.POSITIVE,
            isHighlighted = completedCount > 0 && pending.isEmpty()
          ),
          AssistantArtifactItem(
            label = "Pending",
            value = pending.size.toString(),
            tone = if (pending.isNotEmpty()) AssistantArtifactTone.WARNING else AssistantArtifactTone.POSITIVE
          ),
          AssistantArtifactItem(
            label = "Top Streak",
            value = "${topStreak}d",
            subtitle = topHabit?.name?.take(40).orEmpty(),
            tone = AssistantArtifactTone.ACCENT
          )
        )
      ),
      AssistantArtifact(
        id = "habit-checklist",
        type = AssistantArtifactType.CHECKLIST,
        title = "Daily Check-In",
        subtitle = "$completedCount of ${habits.size} completed",
        tone = if (pending.isEmpty()) AssistantArtifactTone.POSITIVE else AssistantArtifactTone.NEUTRAL,
        items = habits.take(NyxAiResponseParser.MAX_ARTIFACT_ITEMS).map { habit ->
          val isDone = habit.id in completedIds
          AssistantArtifactItem(
            label = habit.name.take(120),
            value = if (habit.currentStreak > 0) "${habit.currentStreak}d" else "",
            subtitle = habit.section.name.lowercase(Locale.US).replaceFirstChar { it.uppercase(Locale.US) },
            badge = if (isDone) "Done" else "Pending",
            checked = isDone,
            tone = if (isDone) AssistantArtifactTone.POSITIVE else AssistantArtifactTone.NEUTRAL
          )
        }
      )
    )
    val text = buildString {
      append("Habit check-in: **$completedCount/${habits.size}** completed today.")
      if (topHabit != null && topHabit.currentStreak > 0) {
        append(" Top streak: **${topHabit.name}** (${topHabit.currentStreak} days).")
      }
      if (pending.isNotEmpty()) {
        append("\n\n**Pending today:**")
        pending.take(5).forEach { append("\n• ${it.name} (${it.currentStreak}d streak)") }
        append("\n\nTap a card below to log it instantly.")
      } else {
        append("\n\nAll active habits are complete for today — nice consistency!")
      }
    }
    return OfflineReply(
      text = text,
      actions = actions,
      toolsUsed = listOf("list_habits", "list_habit_logs", "queue_control_action"),
      artifacts = artifacts
    )
  }

  private suspend fun buildFocusSprintReply(content: String): OfflineReply {
    val now = nowMillis()
    val activeTasks = taskRepository.observeSmartList(SmartListType.ALL, now)
      .firstOrNull().orEmpty().filter { it.status == TaskStatus.ACTIVE && !it.isNote }
    val live = focusTimerController?.state?.value
    val requestedMinutes = Regex("\\b(\\d{1,3})\\s*(?:m|min|mins|minutes?)\\b", RegexOption.IGNORE_CASE)
      .find(content)?.groupValues?.get(1)?.toIntOrNull()?.coerceIn(1, 180) ?: 25
    val topTask = pickTopPriorityTask(activeTasks)

    val actions = mutableListOf<AssistantControlAction>()
    val text = if (live != null && live.isRunning) {
      if (live.isPaused) {
        actions.add(
          newControlAction(
            type = AssistantActionType.RESUME_FOCUS,
            label = "Resume focus timer",
            description = "${live.remainingSeconds / 60}m remaining."
          )
        )
      } else {
        actions.add(
          newControlAction(
            type = AssistantActionType.PAUSE_FOCUS,
            label = "Pause focus timer",
            description = "${live.remainingSeconds / 60}m remaining."
          )
        )
      }
      actions.add(
        newControlAction(
          type = AssistantActionType.STOP_FOCUS,
          label = "Stop & save session",
          description = "Saves elapsed focus minutes."
        )
      )
      val statusWord = if (live.isPaused) "paused" else "running"
      "A focus session is currently **$statusWord** (${live.remainingSeconds / 60}m left" +
        (if (live.linkedTaskTitle.isNotBlank()) " on \"${live.linkedTaskTitle}\"" else "") +
        "). Use the controls below."
    } else {
      val payload = buildMap {
        put("durationMinutes", requestedMinutes.toString())
        topTask?.id?.let { put("taskId", it) }
        topTask?.title?.let { put("taskTitle", it) }
      }
      actions.add(
        newControlAction(
          type = AssistantActionType.START_FOCUS,
          label = if (topTask != null) {
            "Start ${requestedMinutes}m: ${topTask.title.take(24)}"
          } else {
            "Start ${requestedMinutes}m deep focus"
          },
          description = "Launches a Pomodoro sprint.",
          payload = payload
        )
      )
      if (topTask != null) {
        "Best next sprint: **${topTask.title}** (${topTask.priority.displayName} priority) for **${requestedMinutes} minutes**. Tap below to launch."
      } else {
        "No active tasks queued — start an open **${requestedMinutes}-minute** focus sprint below."
      }
    }
    var openWindowLabel: String? = null
    val calendarNote = calendarRepository?.let { calRepo ->
      val dayStart = FilterEvaluator.startOfDay(now)
      val dayEnd = FilterEvaluator.endOfDay(dayStart)
      val events = calRepo.observeMergedEvents(dayStart, dayEnd).firstOrNull()?.mergedEvents
        ?.filter { it.primary.responseStatus != CalendarResponseStatus.DECLINED }
        .orEmpty()
      val freeSlots = FreeSlotCalculator.findFreeSlots(dayStart, events, activeTasks)
      val upcomingSlot = freeSlots.firstOrNull { it.endMillis > now && it.durationMinutes >= requestedMinutes }
        ?: freeSlots.firstOrNull()
      val conflicts = FreeSlotCalculator.detectConflicts(events)
      if (upcomingSlot != null) {
        openWindowLabel = "${formatLocalTime(upcomingSlot.startMillis)}–${formatLocalTime(upcomingSlot.endMillis)} (${upcomingSlot.durationMinutes}m)"
      }
      buildString {
        if (upcomingSlot != null) {
          append("\n\nOpen window: **${formatLocalTime(upcomingSlot.startMillis)}–${formatLocalTime(upcomingSlot.endMillis)}** (${upcomingSlot.durationMinutes}m free).")
        }
        if (conflicts.isNotEmpty()) {
          append(" Note: ${conflicts.size} calendar overlap(s) today.")
        }
      }.takeIf { it.isNotBlank() }
    }.orEmpty()
    val sprintItems = buildList {
      if (live != null && live.isRunning) {
        add(
          AssistantArtifactItem(
            label = "Status",
            value = if (live.isPaused) "Paused" else "Running",
            tone = if (live.isPaused) AssistantArtifactTone.WARNING else AssistantArtifactTone.POSITIVE,
            isHighlighted = true
          )
        )
        add(
          AssistantArtifactItem(
            label = "Remaining",
            value = "${live.remainingSeconds / 60}m",
            tone = AssistantArtifactTone.ACCENT
          )
        )
        if (live.linkedTaskTitle.isNotBlank()) {
          add(
            AssistantArtifactItem(
              label = "Target Task",
              value = live.linkedTaskTitle.take(120)
            )
          )
        }
      } else {
        add(
          AssistantArtifactItem(
            label = "Target Task",
            value = (topTask?.title ?: "Open focus").take(120),
            tone = AssistantArtifactTone.ACCENT,
            isHighlighted = topTask != null
          )
        )
        add(
          AssistantArtifactItem(
            label = "Duration",
            value = "${requestedMinutes}m",
            tone = AssistantArtifactTone.NEUTRAL
          )
        )
        add(
          AssistantArtifactItem(
            label = "Priority",
            value = topTask?.priority?.displayName ?: "Open",
            tone = when (topTask?.priority) {
              TaskPriority.HIGH -> AssistantArtifactTone.DANGER
              TaskPriority.MEDIUM -> AssistantArtifactTone.WARNING
              TaskPriority.LOW -> AssistantArtifactTone.INFO
              else -> AssistantArtifactTone.NEUTRAL
            }
          )
        )
      }
      openWindowLabel?.let { window ->
        add(
          AssistantArtifactItem(
            label = "Open Window",
            value = window.take(120),
            tone = AssistantArtifactTone.POSITIVE
          )
        )
      }
    }
    return OfflineReply(
      text = text + calendarNote,
      actions = actions,
      toolsUsed = listOf("list_active_tasks", "list_calendar_events", "live_focus", "queue_control_action"),
      artifacts = listOf(
        AssistantArtifact(
          id = "focus-sprint-brief",
          type = AssistantArtifactType.KEY_VALUE,
          title = if (live != null && live.isRunning) "Active Focus Session" else "Sprint Brief",
          tone = AssistantArtifactTone.ACCENT,
          items = sprintItems
        )
      )
    )
  }

  private suspend fun buildWeeklyReviewReply(
    sessionId: String,
    timestamp: Long
  ): OfflineReply {
    val now = nowMillis()
    val weekStart = FilterEvaluator.startOfDay(now) - 6 * DAY_MILLIS
    val activeTasks = taskRepository.observeSmartList(SmartListType.ALL, now)
      .firstOrNull().orEmpty().filter { it.status == TaskStatus.ACTIVE && !it.isNote }
    val completedWeek = taskRepository.observeSmartList(SmartListType.COMPLETED, now)
      .firstOrNull().orEmpty().filter {
        it.status == TaskStatus.COMPLETED && (it.completedAtMillis ?: 0L) >= weekStart
      }
    val habits = habitRepository.observeActiveHabits().firstOrNull().orEmpty().filter { !it.isArchived }
    val focusMinutes = focusRepository.observeFocusSessions(weekStart, now).firstOrNull().orEmpty()
      .sumOf { it.actualDurationSeconds } / 60
    val countdowns = countdownRepository?.observeCountdowns()?.firstOrNull().orEmpty()

    val topPriorities = activeTasks
      .sortedWith(compareByDescending<TaskItem> { it.priority.weight }.thenBy { it.dueMillis ?: Long.MAX_VALUE })
      .take(3)
    val proposal = if (topPriorities.isNotEmpty()) {
      AssistantProposal(
        id = UUID.randomUUID().toString(),
        sessionId = sessionId,
        title = "Next Week Focus Priorities",
        summary = "Top ${topPriorities.size} active task(s) carried into next week.",
        status = ProposalStatus.PENDING_REVIEW,
        items = topPriorities.mapIndexed { idx, t ->
          ProposedTaskDraft(
            tempId = "w${idx + 1}",
            title = "Advance: ${t.title}",
            priority = if (t.priority == TaskPriority.NONE) TaskPriority.HIGH else t.priority,
            estimatedPomodoros = maxOf(1, t.estimatedPomodoros),
            isSelected = true
          )
        },
        createdAtMillis = timestamp
      )
    } else {
      null
    }

    val nextCountdown = countdowns.minByOrNull { it.targetEpochMillis }
    val artifacts = buildList {
      add(
        AssistantArtifact(
          id = "weekly-review-metrics",
          type = AssistantArtifactType.METRIC_GRID,
          title = "Weekly Snapshot",
          subtitle = "Last 7 days",
          tone = AssistantArtifactTone.ACCENT,
          items = listOf(
            AssistantArtifactItem(
              label = "Completed 7d",
              value = completedWeek.size.toString(),
              tone = if (completedWeek.isNotEmpty()) AssistantArtifactTone.POSITIVE else AssistantArtifactTone.NEUTRAL,
              isHighlighted = completedWeek.isNotEmpty()
            ),
            AssistantArtifactItem(
              label = "Active",
              value = activeTasks.size.toString(),
              tone = AssistantArtifactTone.NEUTRAL
            ),
            AssistantArtifactItem(
              label = "Focus min",
              value = "${focusMinutes}m",
              tone = if (focusMinutes > 0) AssistantArtifactTone.ACCENT else AssistantArtifactTone.NEUTRAL
            ),
            AssistantArtifactItem(
              label = "Habits",
              value = habits.size.toString(),
              tone = AssistantArtifactTone.INFO
            )
          )
        )
      )
      if (nextCountdown != null) {
        val daysLeft = ((nextCountdown.targetEpochMillis - now) / DAY_MILLIS).toInt()
        add(
          AssistantArtifact(
            id = "weekly-review-countdown",
            type = AssistantArtifactType.KEY_VALUE,
            title = "Next Countdown",
            tone = if (daysLeft <= 7) AssistantArtifactTone.WARNING else AssistantArtifactTone.INFO,
            items = listOf(
              AssistantArtifactItem(
                label = "Event",
                value = nextCountdown.title.take(120),
                isHighlighted = true
              ),
              AssistantArtifactItem(
                label = "Days Left",
                value = "${daysLeft}d",
                tone = if (daysLeft <= 7) AssistantArtifactTone.WARNING else AssistantArtifactTone.INFO
              ),
              AssistantArtifactItem(
                label = "Target Date",
                value = formatUtcDate(nextCountdown.targetEpochMillis)
              )
            )
          )
        )
      }
    }

    val text = buildString {
      append("**Weekly Review**")
      append("\n• Completed tasks (7d): **${completedWeek.size}**")
      append("\n• Active backlog: **${activeTasks.size}**")
      append("\n• Focus time (7d): **${focusMinutes}m**")
      append("\n• Active habits: **${habits.size}**")
      if (nextCountdown != null) {
        val daysLeft = ((nextCountdown.targetEpochMillis - now) / DAY_MILLIS).toInt()
        append("\n• Next countdown: **${nextCountdown.title}** (${daysLeft}d)")
      }
      if (proposal != null) {
        append("\n\nI staged a review proposal for your top next-week priorities below.")
      }
    }
    return OfflineReply(
      text = text,
      proposal = proposal,
      actions = listOf(
        newControlAction(
          type = AssistantActionType.NAVIGATE,
          label = "Open Analytics",
          description = "Inspect charts for tasks, focus, and habits.",
          payload = mapOf("destination" to "analytics")
        )
      ),
      toolsUsed = listOf("list_active_tasks", "list_habits", "focus_summary", "list_countdowns"),
      artifacts = artifacts
    )
  }

  private suspend fun buildChatIntentReply(
    sessionId: String,
    content: String,
    timestamp: Long
  ): OfflineReply {
    val lower = content.lowercase(Locale.US)
    return when {
      lower.contains("start focus") || lower.contains("focus timer") ||
        lower.contains("pomodoro") || lower.contains("deep work") ->
        buildFocusSprintReply(content)
      lower.contains("audit backlog") || lower.contains("backlog") ||
        lower.contains("overdue") || lower.contains("prune") || lower.contains("clean up tasks") ->
        buildBacklogAuditReply()
      lower.contains("weekly review") || lower.contains("week review") || lower.contains("week summary") ->
        buildWeeklyReviewReply(sessionId, timestamp)
      lower.contains("check in") || lower.contains("habits") || lower.contains("streak") ->
        buildHabitCoachReply()
      lower.contains("plan my day") || lower.contains("plan today") || lower.contains("what should i do") ->
        buildPlanDayReply()
      lower.contains("when am i free") || lower.contains("free time") || lower.contains("free slot") ||
        lower.contains("open window") || lower.contains("open slot") ->
        buildFreeSlotsReply()
      lower.contains("conflict") || lower.contains("double booked") || lower.contains("double-booked") ||
        lower.contains("overlap") || lower.contains("duplicate") ->
        buildConflictsReply()
      lower.contains("sync google") || lower.contains("sync outlook") ||
        lower.contains("sync calendar") || lower.contains("sync my calendar") -> OfflineReply(
        text = "Ready to sync your connected Google & Outlook calendars and merge duplicates.",
        actions = listOf(
          newControlAction(
            type = AssistantActionType.SYNC_CALENDARS,
            label = "Sync Google & Outlook calendars",
            description = "Refresh events across connected accounts."
          )
        ),
        toolsUsed = listOf("queue_control_action")
      )
      (lower.contains("promote") || lower.contains("convert")) && lower.contains("event") ->
        buildPromoteEventIntentReply(content)
      (lower.contains("add event") || lower.contains("schedule meeting") ||
        lower.contains("schedule event") || lower.contains("create calendar event") ||
        lower.contains("add meeting") || lower.contains("new meeting")) ->
        buildCreateEventIntentReply(content)
      lower.contains("my calendar") || lower.contains("my schedule") || lower.contains("meetings today") ||
        lower.contains("events today") || lower.contains("agenda") || lower.contains("calendar today") ->
        buildCalendarScheduleReply()
      lower.contains("dark mode") -> OfflineReply(
        text = "Ready to switch Nyx to Dark mode.",
        actions = listOf(
          newControlAction(
            type = AssistantActionType.UPDATE_PREFERENCE,
            label = "Switch to Dark theme",
            description = "Updates app theme preference.",
            payload = mapOf("themeMode" to AppThemeMode.DARK.name)
          )
        ),
        toolsUsed = listOf("queue_control_action")
      )
      lower.contains("light mode") -> OfflineReply(
        text = "Ready to switch Nyx to Light mode.",
        actions = listOf(
          newControlAction(
            type = AssistantActionType.UPDATE_PREFERENCE,
            label = "Switch to Light theme",
            description = "Updates app theme preference.",
            payload = mapOf("themeMode" to AppThemeMode.LIGHT.name)
          )
        ),
        toolsUsed = listOf("queue_control_action")
      )
      lower.contains("system theme") -> OfflineReply(
        text = "Ready to match your system theme.",
        actions = listOf(
          newControlAction(
            type = AssistantActionType.UPDATE_PREFERENCE,
            label = "Switch to System theme",
            description = "Follows Android theme setting.",
            payload = mapOf("themeMode" to AppThemeMode.SYSTEM.name)
          )
        ),
        toolsUsed = listOf("queue_control_action")
      )
      lower.contains("open calendar") -> navReply("calendar", "Calendar")
      lower.contains("open matrix") -> navReply("matrix", "Matrix")
      lower.contains("open habits") -> navReply("habits", "Habits")
      lower.contains("open focus") -> navReply("focus", "Focus")
      lower.contains("open countdown") -> navReply("countdown", "Countdowns")
      lower.contains("open analytics") -> navReply("analytics", "Analytics")
      lower.contains("open settings") -> navReply("settings", "Settings")
      lower.contains("open widgets") -> navReply("widgets", "Widgets")
      lower.contains("open search") -> navReply("search", "Search")
      lower.contains("open tasks") -> navReply("tasks", "Tasks")
      else -> OfflineReply(
        text = "I'm running in offline mode with live access to your local workspace. " +
          "Try skills like **Plan Day**, **Backlog Audit**, **Habit Coach**, **Focus Sprint**, or **Weekly Review** — " +
          "or type slash commands like `/calendar`, `/free`, `/conflicts`, `/sync-calendars`, `/focus 25`, `/habit Read`, `/checkin`, `/countdown`, `/complete`, `/audit`, `/review`, `/theme dark`, or `/open matrix`."
      )
    }
  }

  private suspend fun buildCalendarScheduleReply(): OfflineReply {
    val repo = calendarRepository ?: return OfflineReply(
      text = "Calendar access isn't connected in this session yet. Tap below to open Calendar.",
      actions = listOf(
        newControlAction(
          type = AssistantActionType.NAVIGATE,
          label = "Open Calendar",
          payload = mapOf("destination" to "calendar")
        )
      )
    )
    val now = nowMillis()
    val todayStart = FilterEvaluator.startOfDay(now)
    val todayEnd = FilterEvaluator.endOfDay(todayStart)
    val tomorrowStart = todayStart + DAY_MILLIS
    val tomorrowEnd = FilterEvaluator.endOfDay(tomorrowStart)

    val dedup = repo.observeMergedEvents(todayStart, tomorrowEnd).firstOrNull()
    val allEvents = dedup?.mergedEvents
      ?.filter { it.primary.responseStatus != CalendarResponseStatus.DECLINED }
      .orEmpty()
    val todayEvents = allEvents.filter { it.primary.startMillis <= todayEnd && it.primary.endMillis >= todayStart }
    val tomorrowEvents = allEvents.filter { it.primary.startMillis <= tomorrowEnd && it.primary.endMillis >= tomorrowStart }

    val tasks = taskRepository.observeSmartList(SmartListType.ALL, now)
      .firstOrNull().orEmpty().filter { it.status == TaskStatus.ACTIVE && !it.isNote }
    val todayTasks = tasks.filter { (it.startMillis ?: it.dueMillis) in todayStart..todayEnd }
    val tomorrowTasks = tasks.filter { (it.startMillis ?: it.dueMillis) in tomorrowStart..tomorrowEnd }

    val suppressed = dedup?.suppressedCount ?: 0
    val text = buildString {
      append("**Unified Calendar (Google & Outlook)**")
      if (suppressed > 0) append(" • $suppressed duplicate(s) merged")
      append("\n\n**Today** (${todayEvents.size} event(s), ${todayTasks.size} task(s))")
      if (todayEvents.isEmpty() && todayTasks.isEmpty()) {
        append("\n• Completely open today.")
      } else {
        todayEvents.forEach { append("\n• [Event] ${formatEventLine(it)}") }
        todayTasks.forEach { append("\n• [Task] ${it.title}") }
      }
      append("\n\n**Tomorrow** (${tomorrowEvents.size} event(s), ${tomorrowTasks.size} task(s))")
      if (tomorrowEvents.isEmpty() && tomorrowTasks.isEmpty()) {
        append("\n• Open tomorrow.")
      } else {
        tomorrowEvents.take(6).forEach { append("\n• [Event] ${formatEventLine(it)}") }
        tomorrowTasks.take(6).forEach { append("\n• [Task] ${it.title}") }
      }
    }

    val actions = mutableListOf<AssistantControlAction>()
    todayEvents.firstOrNull { it.primary.isActionableCandidate && it.primary.linkedTaskId == null }?.let { evt ->
      actions.add(
        newControlAction(
          type = AssistantActionType.PROMOTE_EVENT_TO_TASK,
          label = "Promote to task: ${evt.primary.title.take(24)}",
          description = "Creates a linked task from this actionable calendar event.",
          payload = mapOf("eventId" to evt.primary.id, "title" to evt.primary.title)
        )
      )
    }
    actions.add(
      newControlAction(
        type = AssistantActionType.SYNC_CALENDARS,
        label = "Sync calendars",
        description = "Refresh Google & Outlook events and re-run deduplication."
      )
    )
    val scheduleItems = buildList {
      todayEvents.forEach { merged ->
        val ev = merged.primary
        val timeText = if (ev.isAllDay) {
          "All day"
        } else {
          "${formatLocalTime(ev.startMillis)}–${formatLocalTime(ev.endMillis)}"
        }
        val providers = merged.sources
          .map { shortProviderLabel(it.providerType) }
          .distinct()
          .joinToString("+")
        add(
          ev.startMillis to AssistantArtifactItem(
            label = ev.title.take(120),
            value = timeText,
            subtitle = listOf(ev.category.displayName, providers)
              .filter { it.isNotBlank() }
              .joinToString(" • ")
              .take(200),
            badge = "Event",
            tone = AssistantArtifactTone.ACCENT
          )
        )
      }
      todayTasks.forEach { task ->
        val sortKey = task.startMillis ?: task.dueMillis ?: todayEnd
        add(
          sortKey to AssistantArtifactItem(
            label = task.title.take(120),
            value = task.startMillis?.let(::formatLocalTime) ?: "Task",
            subtitle = task.priority.displayName,
            badge = "Task",
            tone = AssistantArtifactTone.INFO
          )
        )
      }
    }.sortedBy { it.first }
      .map { it.second }
      .take(NyxAiResponseParser.MAX_ARTIFACT_ITEMS)

    val artifacts = if (scheduleItems.isNotEmpty()) {
      listOf(
        AssistantArtifact(
          id = "calendar-today-timeline",
          type = AssistantArtifactType.TIMELINE,
          title = "Today's Agenda",
          subtitle = buildString {
            append("${todayEvents.size} event(s), ${todayTasks.size} task(s)")
            if (tomorrowEvents.isNotEmpty() || tomorrowTasks.isNotEmpty()) {
              append(" • Tomorrow: ${tomorrowEvents.size}e/${tomorrowTasks.size}t")
            }
            if (suppressed > 0) append(" • $suppressed dup merged")
          }.take(200),
          tone = AssistantArtifactTone.ACCENT,
          items = scheduleItems
        )
      )
    } else {
      listOf(
        AssistantArtifact(
          id = "calendar-today-open",
          type = AssistantArtifactType.CALLOUT,
          title = "Clear Schedule Today",
          tone = AssistantArtifactTone.POSITIVE,
          body = "No events or scheduled tasks today. Tomorrow has ${tomorrowEvents.size} event(s) and ${tomorrowTasks.size} task(s)."
        )
      )
    }

    return OfflineReply(
      text = text,
      actions = actions,
      toolsUsed = listOf("list_calendar_events", "list_active_tasks", "queue_control_action"),
      artifacts = artifacts
    )
  }

  private suspend fun buildFreeSlotsReply(): OfflineReply {
    val repo = calendarRepository ?: return OfflineReply(
      text = "Calendar access isn't available right now to calculate free windows."
    )
    val now = nowMillis()
    val dayStart = FilterEvaluator.startOfDay(now)
    val dayEnd = FilterEvaluator.endOfDay(dayStart)
    val events = repo.observeMergedEvents(dayStart, dayEnd).firstOrNull()?.mergedEvents
      ?.filter { it.primary.responseStatus != CalendarResponseStatus.DECLINED }
      .orEmpty()
    val tasks = taskRepository.observeSmartList(SmartListType.ALL, now)
      .firstOrNull().orEmpty().filter { it.status == TaskStatus.ACTIVE && !it.isNote }
    val freeSlots = FreeSlotCalculator.findFreeSlots(dayStart, events, tasks)
    val totalFreeMinutes = freeSlots.sumOf { it.durationMinutes }

    val text = if (freeSlots.isEmpty()) {
      "No open focus windows (30m+) remain between 08:00 and 20:00 today."
    } else {
      buildString {
        append("**Free Time Today** (${totalFreeMinutes}m total across ${freeSlots.size} window(s))")
        freeSlots.forEach { slot ->
          append("\n• ${formatLocalTime(slot.startMillis)}–${formatLocalTime(slot.endMillis)} (${slot.durationMinutes}m)")
        }
      }
    }

    val actions = mutableListOf<AssistantControlAction>()
    val topTask = pickTopPriorityTask(tasks)
    val bestSlot = freeSlots.maxByOrNull { it.durationMinutes }
    if (topTask != null && bestSlot != null) {
      val dur = minOf(60, bestSlot.durationMinutes).coerceAtLeast(30)
      actions.add(
        newControlAction(
          type = AssistantActionType.TIME_BLOCK_TASK,
          label = "Block ${dur}m for: ${topTask.title.take(22)}",
          description = "${formatLocalTime(bestSlot.startMillis)}–${formatLocalTime(bestSlot.startMillis + dur * 60_000L)}",
          payload = mapOf(
            "taskId" to topTask.id,
            "title" to topTask.title,
            "startMillis" to bestSlot.startMillis.toString(),
            "durationMinutes" to dur.toString()
          )
        )
      )
    }
    val artifacts = if (freeSlots.isEmpty()) {
      listOf(
        AssistantArtifact(
          id = "free-slots-none",
          type = AssistantArtifactType.CALLOUT,
          title = "No Open Windows Left",
          tone = AssistantArtifactTone.INFO,
          body = "No unscheduled blocks of 30m+ remain between 08:00 and 20:00 today."
        )
      )
    } else {
      listOf(
        AssistantArtifact(
          id = "free-slots-timeline",
          type = AssistantArtifactType.TIMELINE,
          title = "Open Focus Windows",
          subtitle = "${totalFreeMinutes}m total across ${freeSlots.size} window(s)",
          tone = AssistantArtifactTone.POSITIVE,
          items = freeSlots.take(NyxAiResponseParser.MAX_ARTIFACT_ITEMS).map { slot ->
            AssistantArtifactItem(
              label = if (slot == bestSlot) "Best focus block" else "Open window",
              value = "${formatLocalTime(slot.startMillis)}–${formatLocalTime(slot.endMillis)}",
              badge = "${slot.durationMinutes}m",
              tone = AssistantArtifactTone.POSITIVE,
              isHighlighted = slot == bestSlot
            )
          }
        )
      )
    }

    return OfflineReply(
      text = text,
      actions = actions,
      toolsUsed = listOf("list_calendar_events", "list_active_tasks", "find_free_slots", "queue_control_action"),
      artifacts = artifacts
    )
  }

  private suspend fun buildConflictsReply(): OfflineReply {
    val repo = calendarRepository ?: return OfflineReply(
      text = "Calendar access isn't available right now to inspect conflicts."
    )
    val now = nowMillis()
    val dayStart = FilterEvaluator.startOfDay(now)
    val dayEnd = FilterEvaluator.endOfDay(dayStart)
    val dedup = repo.observeMergedEvents(dayStart, dayEnd).firstOrNull()
    val events = dedup?.mergedEvents
      ?.filter { it.primary.responseStatus != CalendarResponseStatus.DECLINED }
      .orEmpty()
    val conflicts = FreeSlotCalculator.detectConflicts(events)
    val dupGroups = dedup?.duplicateGroups.orEmpty()

    val text = buildString {
      append("**Schedule Conflicts & Deduplication**")
      if (conflicts.isEmpty()) {
        append("\n\nNo overlapping busy conflicts today.")
      } else {
        append("\n\n**${conflicts.size} overlapping conflict(s) today:**")
        conflicts.forEach { c ->
          append(
            "\n• ${c.eventA.primary.title} ↔ ${c.eventB.primary.title} " +
              "(${formatLocalTime(c.overlapStartMillis)}–${formatLocalTime(c.overlapEndMillis)})"
          )
        }
      }
      if (dupGroups.isEmpty()) {
        append("\n\nNo duplicate events merged across calendars today.")
      } else {
        append("\n\n**${dedup?.suppressedCount ?: dupGroups.size} merged duplicate(s):**")
        dupGroups.forEach { g ->
          val reason = g.matchReason?.displayName ?: "Matched"
          append("\n• Kept \"${g.primary.title}\" (${g.duplicates.size} merged — $reason)")
        }
      }
    }

    val artifacts = buildList {
      val suppressedCount = dedup?.suppressedCount ?: dupGroups.size
      add(
        AssistantArtifact(
          id = "conflicts-summary",
          type = AssistantArtifactType.CALLOUT,
          title = if (conflicts.isEmpty()) "No Schedule Conflicts" else "${conflicts.size} Conflict(s) Found",
          tone = if (conflicts.isEmpty()) AssistantArtifactTone.POSITIVE else AssistantArtifactTone.WARNING,
          body = buildString {
            if (conflicts.isEmpty()) {
              append("Zero overlapping busy events today.")
            } else {
              append("Review overlapping blocks below to reschedule or decline duplicates.")
            }
            if (dupGroups.isNotEmpty()) {
              append(" $suppressedCount duplicate event(s) were automatically merged across calendars.")
            }
          }.take(1000)
        )
      )
      if (conflicts.isNotEmpty()) {
        add(
          AssistantArtifact(
            id = "conflicts-timeline",
            type = AssistantArtifactType.TIMELINE,
            title = "Overlapping Windows",
            tone = AssistantArtifactTone.WARNING,
            items = conflicts.take(NyxAiResponseParser.MAX_ARTIFACT_ITEMS).map { c ->
              AssistantArtifactItem(
                label = "${c.eventA.primary.title} ↔ ${c.eventB.primary.title}".take(120),
                value = "${formatLocalTime(c.overlapStartMillis)}–${formatLocalTime(c.overlapEndMillis)}",
                badge = "Overlap",
                tone = AssistantArtifactTone.WARNING,
                isHighlighted = true
              )
            }
          )
        )
      }
    }

    return OfflineReply(
      text = text,
      actions = listOf(
        newControlAction(
          type = AssistantActionType.NAVIGATE,
          label = "Review in Calendar",
          description = "Open Calendar to inspect conflicts or keep duplicates separate.",
          payload = mapOf("destination" to "calendar")
        )
      ),
      toolsUsed = listOf("list_calendar_events", "detect_conflicts"),
      artifacts = artifacts
    )
  }

  private suspend fun buildPromoteEventIntentReply(content: String): OfflineReply {
    val repo = calendarRepository ?: return OfflineReply(
      text = "Calendar access isn't available to promote events right now."
    )
    val now = nowMillis()
    val events = repo.observeExternalEvents(FilterEvaluator.startOfDay(now), FilterEvaluator.endOfDay(now) + 7 * DAY_MILLIS)
      .firstOrNull().orEmpty()
    val candidate = events.firstOrNull { evt ->
      content.contains(evt.title, ignoreCase = true)
    } ?: events.firstOrNull { it.isActionableCandidate && it.linkedTaskId == null }
      ?: events.firstOrNull { it.linkedTaskId == null }

    if (candidate == null) {
      return OfflineReply(
        text = "I couldn't find an unlinked upcoming calendar event to promote to a task.",
        toolsUsed = listOf("list_calendar_events")
      )
    }
    return OfflineReply(
      text = "Ready to promote \"${candidate.title}\" to an active Nyx task (linked back to the event).",
      actions = listOf(
        newControlAction(
          type = AssistantActionType.PROMOTE_EVENT_TO_TASK,
          label = "Promote: ${candidate.title.take(26)}",
          description = "Creates a linked task with event time, location, and link.",
          payload = mapOf("eventId" to candidate.id, "title" to candidate.title)
        )
      ),
      toolsUsed = listOf("list_calendar_events", "queue_control_action")
    )
  }

  private fun buildCreateEventIntentReply(content: String): OfflineReply {
    val cleanedTitle = content
      .replace(Regex("^(?:please\\s+)?(?:add|schedule|create)\\s+(?:a\\s+)?(?:calendar\\s+)?(?:event|meeting)\\s*(?:for|called|named|:)?\\s*", RegexOption.IGNORE_CASE), "")
      .trim()
      .ifBlank { "New event" }
    return OfflineReply(
      text = "Staged a calendar event \"$cleanedTitle\" (10:00, 60m). Tap below to add it to your calendar.",
      actions = listOf(
        newControlAction(
          type = AssistantActionType.CREATE_CALENDAR_EVENT,
          label = "Add event: ${cleanedTitle.take(26)}",
          description = "Adds a non-task event to your Nyx Events calendar.",
          payload = mapOf(
            "title" to cleanedTitle,
            "startHour" to "10",
            "durationMinutes" to "60"
          )
        )
      ),
      toolsUsed = listOf("queue_control_action")
    )
  }

  private fun formatEventLine(merged: MergedCalendarEvent): String {
    val ev = merged.primary
    val timeText = if (ev.isAllDay) "All day" else "${formatLocalTime(ev.startMillis)}–${formatLocalTime(ev.endMillis)}"
    val providers = merged.sources
      .map { shortProviderLabel(it.providerType) }
      .distinct()
      .joinToString("+")
    val sourceSuffix = if (providers.isNotBlank()) " [$providers]" else ""
    return "$timeText — ${ev.title} (${ev.category.displayName})$sourceSuffix"
  }

  private fun shortProviderLabel(provider: CalendarProviderType): String = when (provider) {
    CalendarProviderType.GOOGLE_CALENDAR -> "Google"
    CalendarProviderType.OUTLOOK -> "Outlook"
    CalendarProviderType.ICAL_SUBSCRIPTION -> "ICS"
    CalendarProviderType.CALDAV -> "CalDAV"
    CalendarProviderType.LOCAL_ANDROID_PROVIDER -> "Device"
  }

  private fun formatLocalTime(millis: Long): String =
    SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(millis))

  private fun navReply(destination: String, label: String): OfflineReply = OfflineReply(
    text = "Tap below to open $label.",
    actions = listOf(
      newControlAction(
        type = AssistantActionType.NAVIGATE,
        label = "Open $label",
        description = "Navigate directly to $label.",
        payload = mapOf("destination" to destination)
      )
    ),
    toolsUsed = listOf("queue_control_action")
  )

  private fun pickTopPriorityTask(tasks: List<TaskItem>): TaskItem? =
    tasks.sortedWith(
      compareByDescending<TaskItem> { it.priority.weight }
        .thenBy { it.dueMillis ?: Long.MAX_VALUE }
    ).firstOrNull()

  private fun newControlAction(
    type: AssistantActionType,
    label: String,
    description: String = "",
    payload: Map<String, String> = emptyMap(),
    requiresConfirmation: Boolean = false
  ): AssistantControlAction = AssistantControlAction(
    id = UUID.randomUUID().toString(),
    type = type,
    label = label,
    description = description,
    payload = payload,
    requiresConfirmation = requiresConfirmation || type in DESTRUCTIVE_ACTION_TYPES
  )

  data class CalendarWorkspaceContextBundle(
    val calendarEvents: List<JsonObject>,
    val calendarAccounts: List<JsonObject>,
    val calendarSummary: JsonObject
  )

  /**
   * Builds deduplicated calendar context (-2d to +14d, up to 50 events), connected accounts,
   * and today's conflict/free-slot summary ready to wire into [WorkspaceContextSnapshotDto].
   */
  suspend fun buildCalendarWorkspaceContext(now: Long = nowMillis()): CalendarWorkspaceContextBundle {
    val repo = calendarRepository ?: return CalendarWorkspaceContextBundle(
      calendarEvents = emptyList(),
      calendarAccounts = emptyList(),
      calendarSummary = buildJsonObject {
        put("totalRawEvents", 0)
        put("deduplicatedEvents", 0)
        put("duplicatesCancelled", 0)
        put("conflictsToday", 0)
        put("freeMinutesToday", 0)
      }
    )

    val windowStart = FilterEvaluator.startOfDay(now) - 2 * DAY_MILLIS
    val windowEnd = FilterEvaluator.endOfDay(now) + 14 * DAY_MILLIS
    val dedup = repo.observeMergedEvents(windowStart, windowEnd).firstOrNull()
    val mergedEvents = dedup?.mergedEvents
      ?.filter { it.primary.responseStatus != CalendarResponseStatus.DECLINED }
      .orEmpty()
    val limitedEvents = mergedEvents.take(MAX_CONTEXT_CALENDAR_EVENTS)

    val accounts = repo.observeExternalAccounts().firstOrNull().orEmpty()
    val eventObjects = limitedEvents.map { merged ->
      val ev = merged.primary
      buildJsonObject {
        put("id", ev.id)
        put("title", ev.title)
        put("startMillis", ev.startMillis)
        put("endMillis", ev.endMillis)
        put("startDateIso", formatUtcDate(ev.startMillis))
        put("isAllDay", ev.isAllDay)
        put("category", ev.category.name)
        put("availability", ev.availability.name)
        put("responseStatus", ev.responseStatus.name)
        if (merged.effectiveLocation.isNotBlank()) put("location", merged.effectiveLocation)
        merged.effectiveConferenceUrl?.let { put("conferenceUrl", it) }
        ev.linkedTaskId?.let { put("linkedTaskId", it) }
        if (merged.sources.isNotEmpty()) {
          put("sources", buildJsonArray { merged.sources.forEach { add(shortProviderLabel(it.providerType)) } })
        }
        if (merged.duplicates.isNotEmpty()) {
          put("mergedDuplicateCount", merged.duplicates.size)
        }
      }
    }

    val accountObjects = accounts.map { acc ->
      buildJsonObject {
        put("id", acc.id)
        put("providerType", acc.providerType.name)
        put("displayName", acc.displayName)
        acc.accountEmail?.let { put("accountEmail", it) }
        put("isEnabled", acc.isEnabled)
        acc.lastSyncedMillis?.let { put("lastSyncedMillis", it) }
      }
    }

    val todayStart = FilterEvaluator.startOfDay(now)
    val todayEnd = FilterEvaluator.endOfDay(todayStart)
    val todayEvents = mergedEvents.filter { it.primary.startMillis <= todayEnd && it.primary.endMillis >= todayStart }
    val activeTasks = taskRepository.observeSmartList(SmartListType.ALL, now)
      .firstOrNull().orEmpty().filter { it.status == TaskStatus.ACTIVE && !it.isNote }
    val conflictsToday = FreeSlotCalculator.detectConflicts(todayEvents).size
    val freeMinutesToday = FreeSlotCalculator.findFreeSlots(todayStart, todayEvents, activeTasks)
      .sumOf { it.durationMinutes }
    val totalSuppressed = dedup?.suppressedCount ?: 0

    val summary = buildJsonObject {
      put("totalRawEvents", mergedEvents.size + totalSuppressed)
      put("deduplicatedEvents", mergedEvents.size)
      put("duplicatesCancelled", totalSuppressed)
      put("conflictsToday", conflictsToday)
      put("freeMinutesToday", freeMinutesToday)
    }

    return CalendarWorkspaceContextBundle(
      calendarEvents = eventObjects,
      calendarAccounts = accountObjects,
      calendarSummary = summary
    )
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

    val countdowns = countdownRepository?.observeCountdowns()
      ?.firstOrNull()
      .orEmpty()
      .take(MAX_CONTEXT_COUNTDOWNS)
      .map { item ->
        buildJsonObject {
          put("id", item.id)
          put("title", item.title)
          put("targetDateIso", formatUtcDate(item.targetEpochMillis))
          put("daysRemaining", ((item.targetEpochMillis - now) / DAY_MILLIS).toInt())
          put("isPinned", item.isPinned)
          put("mode", item.mode.name)
        }
      }
    val liveFocus = focusTimerController?.state?.value?.let { st ->
      buildJsonObject {
        put("isRunning", st.isRunning)
        put("isPaused", st.isPaused)
        put("mode", st.mode.name)
        put("remainingSeconds", st.remainingSeconds)
        put("plannedSeconds", st.plannedSeconds)
        put("elapsedSeconds", st.elapsedSeconds)
        put("linkedTaskTitle", st.linkedTaskTitle)
        put("soundscape", st.soundscape.name)
      }
    }
    val preferences = preferencesRepository?.preferences?.firstOrNull()?.let { prefs ->
      buildJsonObject {
        put("themeMode", prefs.themeMode.name)
        put("accentPalette", prefs.accentPalette.name)
        put("useDynamicColor", prefs.useDynamicColor)
        put("translucentSurfaces", prefs.translucentSurfaces)
        put("biometricLockEnabled", prefs.biometricLockEnabled)
        prefs.morningBriefingMinutes?.let { put("morningBriefingMinutes", it) }
        prefs.eveningBriefingMinutes?.let { put("eveningBriefingMinutes", it) }
        put("quickAddNotificationEnabled", prefs.quickAddNotificationEnabled)
      }
    }

    val calendarCtx = buildCalendarWorkspaceContext(now)
    return WorkspaceContextSnapshotDto(
      activeTasks = activeTasks,
      lists = lists,
      habits = habits,
      recentFocusMinutes = focusMinutes,
      countdowns = countdowns,
      liveFocus = liveFocus,
      preferences = preferences,
      calendarEvents = calendarCtx.calendarEvents,
      calendarAccounts = calendarCtx.calendarAccounts,
      calendarSummary = calendarCtx.calendarSummary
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
    const val MAX_CONTEXT_COUNTDOWNS = 20
    const val MAX_CONTEXT_CALENDAR_EVENTS = 50
    const val DAY_MILLIS = 86_400_000L

    private val DESTRUCTIVE_ACTION_TYPES = setOf(
      AssistantActionType.DELETE_TASK,
      AssistantActionType.ARCHIVE_HABIT,
      AssistantActionType.DELETE_COUNTDOWN
    )

    fun orderParentsBeforeChildren(items: List<ProposedTaskDraft>): List<ProposedTaskDraft> {
      val byId = items.associateBy { it.tempId }
      val visited = HashSet<String>(items.size)
      val ordered = ArrayList<ProposedTaskDraft>(items.size)

      // Iterative post-order: parents must be inserted before their children, and a deep
      // parentTempId chain from the cloud API used to overflow the JVM stack.
      items.forEach { item ->
        if (item.tempId in visited) return@forEach
        val discovered = HashSet<String>()
        val stack = ArrayDeque<Pair<ProposedTaskDraft, Boolean>>()
        stack.addLast(item to false)
        while (stack.isNotEmpty()) {
          val (node, expanded) = stack.removeLast()
          if (node.tempId in visited) continue
          if (!expanded) {
            // The discovered set makes parent cycles terminate instead of looping forever.
            if (!discovered.add(node.tempId)) continue
            stack.addLast(node to true)
            val parentId = node.parentTempId
            if (parentId != null && parentId != node.tempId) {
              byId[parentId]?.let { parent ->
                if (parent.tempId !in visited && parent.tempId !in discovered) {
                  stack.addLast(parent to false)
                }
              }
            }
          } else if (visited.add(node.tempId)) {
            ordered.add(node)
          }
        }
      }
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
      AssistantMode.BACKLOG_AUDIT -> "backlog_audit"
      AssistantMode.HABIT_COACH -> "habit_coach"
      AssistantMode.FOCUS_SPRINT -> "focus_sprint"
      AssistantMode.WEEKLY_REVIEW -> "weekly_review"
    }

    private fun AssistantControlActionDto.toDomainOrNull(): AssistantControlAction? {
      val parsedType = AssistantActionType.entries.firstOrNull {
        it.name.equals(type.trim(), ignoreCase = true)
      } ?: return null
      return AssistantControlAction(
        id = id.ifBlank { UUID.randomUUID().toString() },
        type = parsedType,
        label = label.ifBlank { parsedType.name },
        description = description,
        payload = payload,
        requiresConfirmation = requiresConfirmation || parsedType in DESTRUCTIVE_ACTION_TYPES,
        status = ActionExecutionStatus.PENDING,
        resultMessage = null
      )
    }

    private fun AssistantMemoryDto.toDomain(): AssistantMemoryItem = AssistantMemoryItem(
      id = id,
      key = key,
      content = content,
      category = category.ifBlank { "context" },
      updatedAtMillis = parseIsoTimestampMillis(updatedAt)
        ?: parseIsoTimestampMillis(createdAt)
        ?: System.currentTimeMillis()
    )

    private fun ProposedTaskItemDto.toDomain(): ProposedTaskDraft = ProposedTaskDraft(
      tempId = tempId,
      parentTempId = parentTempId,
      title = title,
      notes = notes,
      priority = NyxAiResponseParser.normalizePriority(priority),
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
      items = NyxAiResponseParser.sanitizeParentLinks(items.map { it.toDomain() }),
      committedTaskIds = committedEntityIds,
      createdAtMillis = parseIsoTimestampMillis(createdAt) ?: System.currentTimeMillis()
    )

    private fun AssistantMessageDto.toDomain(): AssistantMessage = AssistantMessage(
      id = id,
      sessionId = sessionId,
      role = if (role.equals("user", ignoreCase = true)) AssistantRole.USER else AssistantRole.ASSISTANT,
      content = content,
      proposalId = proposalId,
      artifacts = NyxAiResponseParser.normalizeArtifacts(artifacts),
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
