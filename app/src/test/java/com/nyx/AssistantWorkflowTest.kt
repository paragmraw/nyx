package com.nyx

import com.nyx.assistant.HermesAssistantRepositoryImpl
import com.nyx.core.domain.model.AssistantConnectionMode
import com.nyx.core.domain.model.AssistantMessage
import com.nyx.core.domain.model.AssistantMode
import com.nyx.core.domain.model.AssistantProposal
import com.nyx.core.domain.model.FocusSession
import com.nyx.core.domain.model.Folder
import com.nyx.core.domain.model.Habit
import com.nyx.core.domain.model.HabitLog
import com.nyx.core.domain.model.OllamaSettingsSummary
import com.nyx.core.domain.model.ProposalStatus
import com.nyx.core.domain.model.ProposedTaskDraft
import com.nyx.core.domain.model.SmartListType
import com.nyx.core.domain.model.Tag
import com.nyx.core.domain.model.TaskItem
import com.nyx.core.domain.model.TaskList
import com.nyx.core.domain.model.TaskPriority
import com.nyx.core.domain.model.TaskSection
import com.nyx.core.domain.model.TaskStatus
import com.nyx.core.domain.model.TaskTemplate
import com.nyx.core.domain.repository.AiProductivityAssistant
import com.nyx.core.domain.repository.FocusRepository
import com.nyx.core.domain.repository.HabitRepository
import com.nyx.core.domain.repository.TaskRepository
import com.nyx.core.network.CloudConfig
import com.nyx.core.network.api.AuthResponse
import com.nyx.core.network.api.CloudUser
import com.nyx.core.network.assistant.ApproveProposalResponseDto
import com.nyx.core.network.assistant.AssistantApi
import com.nyx.core.network.assistant.AssistantMessageDto
import com.nyx.core.network.assistant.AssistantProposalDto
import com.nyx.core.network.assistant.AssistantSessionDetailDto
import com.nyx.core.network.assistant.AssistantSessionSummaryDto
import com.nyx.core.network.assistant.AssistantStatusDto
import com.nyx.core.network.assistant.OllamaCredentialsStore
import com.nyx.core.network.assistant.ParsedHermesProposal
import com.nyx.core.network.assistant.ParsedHermesResponse
import com.nyx.core.network.assistant.ProposedTaskItemDto
import com.nyx.core.network.assistant.SendMessageRequestDto
import com.nyx.core.network.assistant.SendMessageResponseDto
import com.nyx.core.network.assistant.UpdateProposalRequestDto
import com.nyx.core.network.assistant.WorkspaceContextSnapshotDto
import com.nyx.core.network.assistant.maskApiKey
import com.nyx.core.network.auth.CloudSession
import com.nyx.core.network.auth.SessionStore
import com.nyx.core.network.auth.StoredTokens
import com.nyx.ui.AssistantViewModel
import com.nyx.ui.buildDisplayTreeOrder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class AssistantWorkflowTest {

  private val testDispatcher = StandardTestDispatcher()

  private lateinit var fakeApi: FakeAssistantApi
  private lateinit var fakeCredentials: FakeOllamaCredentialsStore
  private lateinit var fakeSessionStore: FakeSessionStore
  private lateinit var fakeTaskRepo: FakeTaskRepository
  private lateinit var fakeHabitRepo: FakeHabitRepository
  private lateinit var fakeFocusRepo: FakeFocusRepository
  private lateinit var fakeLocalAssistant: FakeLocalAssistant
  private var syncRequests = 0
  private var directOllamaCalls = 0
  private var lastDirectOllamaContext: WorkspaceContextSnapshotDto? = null
  private var lastDirectOllamaHistory: List<AssistantMessage> = emptyList()
  private var directOllamaHandler: (String, AssistantMode) -> ParsedHermesResponse = { _, _ ->
    ParsedHermesResponse(reply = "Direct reply")
  }

  @Before
  fun setUp() {
    Dispatchers.setMain(testDispatcher)
    fakeApi = FakeAssistantApi()
    fakeCredentials = FakeOllamaCredentialsStore()
    fakeSessionStore = FakeSessionStore()
    fakeTaskRepo = FakeTaskRepository()
    fakeHabitRepo = FakeHabitRepository()
    fakeFocusRepo = FakeFocusRepository()
    fakeLocalAssistant = FakeLocalAssistant()
    syncRequests = 0
    directOllamaCalls = 0
    lastDirectOllamaContext = null
    lastDirectOllamaHistory = emptyList()
    directOllamaHandler = { _, _ -> ParsedHermesResponse(reply = "Direct reply") }
  }

  @After
  fun tearDown() {
    Dispatchers.resetMain()
  }

  private fun createRepo(apiBaseUrl: String = "https://api.nyx.example"): HermesAssistantRepositoryImpl =
    HermesAssistantRepositoryImpl(
      assistantApi = fakeApi,
      directOllamaChat = { message, mode, history, context ->
        directOllamaCalls += 1
        lastDirectOllamaHistory = history
        lastDirectOllamaContext = context
        directOllamaHandler(message, mode)
      },
      ollamaCredentialsStore = fakeCredentials,
      sessionStore = fakeSessionStore,
      cloudConfig = CloudConfig(apiBaseUrl = apiBaseUrl),
      taskRepository = fakeTaskRepo,
      habitRepository = fakeHabitRepo,
      focusRepository = fakeFocusRepo,
      requestImmediateSync = { syncRequests += 1 },
      localAssistant = fakeLocalAssistant,
      nowMillis = { 1_760_000_000_000L }
    )

  @Test
  fun `offline breakdown stages proposal without touching TaskRepository until approved`() = runTest {
    val repo = createRepo()
    assertEquals(AssistantConnectionMode.OFFLINE_FALLBACK, repo.connectionMode.first())

    val session = repo.createSession().getOrThrow()
    val updated = repo.sendMessage(
      sessionId = session.id,
      content = "Launch v2",
      mode = AssistantMode.BREAK_DOWN_PROJECT
    ).getOrThrow()

    assertTrue("TaskRepository must stay empty before approval", fakeTaskRepo.upserted.isEmpty())
    assertEquals(1, updated.proposals.size)
    val proposal = updated.proposals.first()
    assertEquals(ProposalStatus.PENDING_REVIEW, proposal.status)
    assertEquals(3, proposal.items.size) // 1 parent + 2 fake steps
    assertEquals(1, updated.pendingProposalCount)
  }

  @Test
  fun `editing title priority and deselecting subtask commits only selected edited tasks with resolved parentTaskId`() = runTest {
    fakeCredentials.save(apiKey = "ollama-secret-1234", baseUrl = "https://ollama.com/api", model = "deepseek-v4.1-flash")
    directOllamaHandler = { _, _ ->
      ParsedHermesResponse(
        reply = "Here is your launch plan.",
        proposal = ParsedHermesProposal(
          title = "Release Plan",
          summary = "Parent and two subtasks",
          items = listOf(
            // Deliberately put a child BEFORE its parent to verify topological ordering.
            ProposedTaskDraft(tempId = "c1", parentTempId = "p1", title = "Draft release notes", priority = TaskPriority.LOW),
            ProposedTaskDraft(tempId = "c2", parentTempId = "p1", title = "Skip this subtask", priority = TaskPriority.NONE),
            ProposedTaskDraft(tempId = "p1", parentTempId = null, title = "Ship Release", priority = TaskPriority.MEDIUM, listName = "Work")
          )
        )
      )
    }
    fakeTaskRepo.lists.add(TaskList(id = "list-work", name = "Work"))

    val repo = createRepo()
    val viewModel = AssistantViewModel(repo, fakeCredentials)
    advanceUntilIdle()

    viewModel.updateComposerText("Help me ship v2")
    viewModel.sendMessage(modeOverride = AssistantMode.BREAK_DOWN_PROJECT)
    advanceUntilIdle()

    val proposal = viewModel.state.value.activeSession!!.proposals.single()
    assertTrue(fakeTaskRepo.upserted.isEmpty())

    // Open review, edit child title/priority, deselect second child, approve.
    viewModel.openReview(proposal)
    viewModel.updateProposalItem(tempId = "c1", title = "Publish release notes", priority = TaskPriority.HIGH, estimatedPomodoros = 3)
    viewModel.toggleProposalItem(tempId = "c2")
    viewModel.approveProposal(proposal.id)
    advanceUntilIdle()

    assertNull(viewModel.state.value.reviewingProposal)
    assertEquals(2, fakeTaskRepo.upserted.size)

    val committedParent = fakeTaskRepo.upserted[0]
    val committedChild = fakeTaskRepo.upserted[1]
    assertEquals("Ship Release", committedParent.title)
    assertNull(committedParent.parentTaskId)
    assertEquals("list-work", committedParent.listId)

    assertEquals("Publish release notes", committedChild.title)
    assertEquals(TaskPriority.HIGH, committedChild.priority)
    assertEquals(3, committedChild.estimatedPomodoros)
    assertEquals(committedParent.id, committedChild.parentTaskId)
    assertFalse(fakeTaskRepo.upserted.any { it.title == "Skip this subtask" })

    val finalProposal = viewModel.state.value.activeSession!!.proposals.single()
    assertEquals(ProposalStatus.COMMITTED, finalProposal.status)
    assertEquals(2, finalProposal.committedTaskIds.size)
    assertEquals(0, viewModel.state.value.activeSession!!.pendingProposalCount)
  }

  @Test
  fun `rejecting proposal leaves TaskRepository empty and marks status REJECTED`() = runTest {
    val repo = createRepo()
    val session = repo.createSession().getOrThrow()
    val updated = repo.sendMessage(
      sessionId = session.id,
      content = "Call dentist, buy milk",
      mode = AssistantMode.BRAIN_DUMP
    ).getOrThrow()

    val proposal = updated.proposals.single()
    val rejected = repo.rejectProposal(proposal.id).getOrThrow()
    assertEquals(ProposalStatus.REJECTED, rejected.status)
    assertTrue(fakeTaskRepo.upserted.isEmpty())

    val approveAfterReject = repo.approveProposal(proposal.id)
    assertTrue(approveAfterReject.isFailure)
    assertTrue(approveAfterReject.exceptionOrNull() is IllegalStateException)
  }

  @Test
  fun `requesting revision closes review sheet and sends follow-up message with feedback`() = runTest {
    fakeCredentials.save(apiKey = "test-key-9999", baseUrl = "https://ollama.com/api", model = "deepseek-v4.1-flash")
    val receivedPrompts = mutableListOf<String>()
    directOllamaHandler = { prompt, _ ->
      receivedPrompts.add(prompt)
      if (receivedPrompts.size == 1) {
        ParsedHermesResponse(
          reply = "Initial draft.",
          proposal = ParsedHermesProposal(
            title = "Weekend Sprint",
            summary = "Draft tasks",
            items = listOf(ProposedTaskDraft(tempId = "p1", title = "Clean garage"))
          )
        )
      } else {
        ParsedHermesResponse(reply = "Revised draft ready.")
      }
    }

    val repo = createRepo()
    val viewModel = AssistantViewModel(repo, fakeCredentials)
    advanceUntilIdle()

    viewModel.sendMessage(contentOverride = "Plan my weekend")
    advanceUntilIdle()

    val proposal = viewModel.state.value.activeSession!!.proposals.single()
    viewModel.openReview(proposal)
    assertNotNull(viewModel.state.value.reviewingProposal)

    viewModel.requestRevision(proposal, "Move garage cleanup to Sunday afternoon")
    advanceUntilIdle()

    assertNull(viewModel.state.value.reviewingProposal)
    assertEquals(2, receivedPrompts.size)
    assertTrue(receivedPrompts[1].contains("Weekend Sprint"))
    assertTrue(receivedPrompts[1].contains("Move garage cleanup to Sunday afternoon"))
    assertEquals(2, lastDirectOllamaHistory.size) // first user + assistant turn forwarded
  }

  @Test
  fun `cloud mode approval triggers syncScheduler requestImmediate`() = runTest {
    fakeSessionStore.setSignedIn(CloudUser(id = "u1", username = "parag", displayName = "Parag"))
    val repo = createRepo(apiBaseUrl = "https://api.nyx.example")
    assertEquals(AssistantConnectionMode.CLOUD_BACKEND, repo.connectionMode.first())

    val session = repo.createSession("Cloud plan").getOrThrow()
    val afterMsg = repo.sendMessage(session.id, "Plan my launch", AssistantMode.PLAN_DAY).getOrThrow()
    val proposal = afterMsg.proposals.single()
    assertEquals(ProposalStatus.PENDING_REVIEW, proposal.status)
    assertEquals(0, syncRequests)
    assertEquals(0, directOllamaCalls)

    val committedCount = repo.approveProposal(proposal.id).getOrThrow()
    assertEquals(2, committedCount)
    assertEquals(1, syncRequests)
    assertEquals(1, fakeApi.approvedProposalIds.size)
    assertEquals(proposal.id, fakeApi.approvedProposalIds.single())

    val cachedProposal = repo.sessions.first().first { it.id == session.id }.proposals.single()
    assertEquals(ProposalStatus.COMMITTED, cachedProposal.status)
    assertEquals(2, cachedProposal.committedTaskIds.size)
    // Cloud approval relies on sync instead of writing directly to Room here.
    assertTrue(fakeTaskRepo.upserted.isEmpty())
  }

  @Test
  fun `direct Ollama mode routes when signed out with API key and includes workspace context`() = runTest {
    fakeCredentials.save(apiKey = "sk-ollama-4242", baseUrl = "https://ollama.com/api", model = "deepseek-v4.1-flash")
    fakeTaskRepo.existingTasks.add(
      TaskItem(id = "t1", title = "Finish architecture doc", priority = TaskPriority.HIGH)
    )
    fakeTaskRepo.lists.add(TaskList(id = "l1", name = "Engineering"))
    fakeHabitRepo.habits.add(Habit(id = "h1", name = "Read 20 pages", currentStreak = 5))
    fakeFocusRepo.sessions.add(
      FocusSession(
        id = "f1",
        startMillis = 1_759_990_000_000L,
        endMillis = 1_759_991_500_000L,
        plannedDurationSeconds = 1500,
        actualDurationSeconds = 1800
      )
    )

    val repo = createRepo()
    assertEquals(AssistantConnectionMode.DIRECT_OLLAMA, repo.connectionMode.first())

    val session = repo.createSession().getOrThrow()
    repo.sendMessage(session.id, "What should I focus on?", AssistantMode.CHAT).getOrThrow()

    assertEquals(1, directOllamaCalls)
    assertEquals(0, fakeApi.sendMessageCalls)
    assertNotNull(lastDirectOllamaContext)
    assertEquals(1, lastDirectOllamaContext!!.activeTasks.size)
    assertEquals(1, lastDirectOllamaContext!!.lists.size)
    assertEquals(1, lastDirectOllamaContext!!.habits.size)
    assertEquals(30, lastDirectOllamaContext!!.recentFocusMinutes)
  }

  @Test
  fun `buildDisplayTreeOrder places parents before indented children`() {
    val ordered = buildDisplayTreeOrder(
      listOf(
        ProposedTaskDraft(tempId = "c1", parentTempId = "p1", title = "Child 1"),
        ProposedTaskDraft(tempId = "p1", parentTempId = null, title = "Parent"),
        ProposedTaskDraft(tempId = "gc1", parentTempId = "c1", title = "Grandchild")
      )
    )
    assertEquals(listOf("p1", "c1", "gc1"), ordered.map { it.item.tempId })
    assertEquals(listOf(0, 1, 2), ordered.map { it.depth })
  }

  // --- Lightweight Fakes ---

  private class FakeOllamaCredentialsStore : OllamaCredentialsStore {
    private var apiKey: String? = null
    private val _settings = MutableStateFlow(OllamaSettingsSummary())
    override val settings: StateFlow<OllamaSettingsSummary> = _settings.asStateFlow()

    override suspend fun readApiKey(): String? = apiKey

    override suspend fun save(apiKey: String?, baseUrl: String, model: String) {
      val trimmed = apiKey?.trim()?.takeIf { it.isNotEmpty() }
      if (trimmed != null) this.apiKey = trimmed
      val normalizedBase = baseUrl.trim().ifBlank { OllamaSettingsSummary.DEFAULT_OLLAMA_BASE_URL }
      val normalizedModel = model.trim().ifBlank { OllamaSettingsSummary.DEFAULT_OLLAMA_MODEL }
      _settings.value = OllamaSettingsSummary(
        baseUrl = normalizedBase,
        model = normalizedModel,
        hasApiKey = this.apiKey != null,
        maskedKey = this.apiKey?.let(::maskApiKey).orEmpty()
      )
    }

    override suspend fun clearApiKey() {
      apiKey = null
      _settings.value = _settings.value.copy(hasApiKey = false, maskedKey = "")
    }
  }

  private class FakeSessionStore : SessionStore {
    private val _session = MutableStateFlow<CloudSession?>(null)
    override val session: StateFlow<CloudSession?> = _session.asStateFlow()

    fun setSignedIn(user: CloudUser) {
      _session.value = CloudSession(user = user, expiresAtMillis = System.currentTimeMillis() + 3_600_000L)
    }

    override suspend fun readTokens(): StoredTokens? = null
    override suspend fun save(response: AuthResponse) {
      _session.value = CloudSession(response.user, System.currentTimeMillis() + response.expiresIn * 1000)
    }
    override suspend fun clear() {
      _session.value = null
    }
  }

  private class FakeAssistantApi : AssistantApi {
    var sendMessageCalls = 0
    val approvedProposalIds = mutableListOf<String>()
    private val sessions = linkedMapOf<String, AssistantSessionDetailDto>()

    override suspend fun status(): AssistantStatusDto = AssistantStatusDto(configured = true)

    override suspend fun listSessions(): List<AssistantSessionSummaryDto> =
      sessions.values.map {
        AssistantSessionSummaryDto(
          id = it.id,
          title = it.title,
          createdAt = it.createdAt,
          updatedAt = it.updatedAt,
          pendingProposalCount = it.proposals.count { p -> p.status == "pending_review" }
        )
      }

    override suspend fun createSession(title: String?): AssistantSessionDetailDto {
      val id = "cloud-s-${sessions.size + 1}"
      val detail = AssistantSessionDetailDto(
        id = id,
        title = title ?: "New session",
        createdAt = "2026-01-01T10:00:00Z",
        updatedAt = "2026-01-01T10:00:00Z"
      )
      sessions[id] = detail
      return detail
    }

    override suspend fun getSession(sessionId: String): AssistantSessionDetailDto =
      sessions[sessionId] ?: error("Missing session $sessionId")

    override suspend fun deleteSession(sessionId: String) {
      sessions.remove(sessionId)
    }

    override suspend fun sendMessage(
      sessionId: String,
      request: SendMessageRequestDto
    ): SendMessageResponseDto {
      sendMessageCalls += 1
      val proposal = AssistantProposalDto(
        id = "cloud-p-1",
        sessionId = sessionId,
        title = "Cloud Proposal",
        summary = "Two suggested tasks",
        status = "pending_review",
        items = listOf(
          ProposedTaskItemDto(tempId = "p1", title = "Review launch checklist", priority = "HIGH"),
          ProposedTaskItemDto(tempId = "p2", parentTempId = "p1", title = "Verify backups", priority = "MEDIUM")
        ),
        createdAt = "2026-01-01T10:01:00Z"
      )
      val userMsg = AssistantMessageDto(
        id = "u-msg-1",
        sessionId = sessionId,
        role = "user",
        content = request.content,
        createdAt = "2026-01-01T10:01:00Z"
      )
      val assistantMsg = AssistantMessageDto(
        id = "a-msg-1",
        sessionId = sessionId,
        role = "assistant",
        content = "I staged a proposal for review.",
        proposalId = proposal.id,
        createdAt = "2026-01-01T10:01:01Z"
      )
      val existing = sessions[sessionId] ?: error("Missing session")
      sessions[sessionId] = existing.copy(
        messages = existing.messages + userMsg + assistantMsg,
        proposals = existing.proposals + proposal
      )
      return SendMessageResponseDto(userMsg, assistantMsg, proposal)
    }

    override suspend fun updateProposal(
      proposalId: String,
      request: UpdateProposalRequestDto
    ): AssistantProposalDto {
      val s = sessions.values.first { it.proposals.any { p -> p.id == proposalId } }
      val old = s.proposals.first { it.id == proposalId }
      val updated = old.copy(title = request.title ?: old.title, summary = request.summary ?: old.summary, items = request.items)
      sessions[s.id] = s.copy(proposals = s.proposals.map { if (it.id == proposalId) updated else it })
      return updated
    }

    override suspend fun approveProposal(proposalId: String): ApproveProposalResponseDto {
      approvedProposalIds.add(proposalId)
      val s = sessions.values.first { it.proposals.any { p -> p.id == proposalId } }
      val old = s.proposals.first { it.id == proposalId }
      val committedIds = listOf("task-cloud-1", "task-cloud-2")
      val committed = old.copy(status = "committed", committedEntityIds = committedIds)
      sessions[s.id] = s.copy(proposals = s.proposals.map { if (it.id == proposalId) committed else it })
      return ApproveProposalResponseDto(proposal = committed, committedTaskIds = committedIds, nextCursor = 42L)
    }

    override suspend fun rejectProposal(proposalId: String): AssistantProposalDto {
      val s = sessions.values.first { it.proposals.any { p -> p.id == proposalId } }
      val old = s.proposals.first { it.id == proposalId }
      val rejected = old.copy(status = "rejected")
      sessions[s.id] = s.copy(proposals = s.proposals.map { if (it.id == proposalId) rejected else it })
      return rejected
    }
  }

  private class FakeTaskRepository : TaskRepository {
    val existingTasks = mutableListOf<TaskItem>()
    val upserted = mutableListOf<TaskItem>()
    val lists = mutableListOf<TaskList>()

    override fun observeFolders(): Flow<List<Folder>> = flowOf(emptyList())
    override fun observeLists(): Flow<List<TaskList>> = flowOf(lists.toList())
    override fun observeSections(listId: String): Flow<List<TaskSection>> = flowOf(emptyList())
    override fun observeTags(): Flow<List<Tag>> = flowOf(emptyList())
    override fun observeTasksByList(listId: String): Flow<List<TaskItem>> = flowOf(emptyList())
    override fun observeSmartList(type: SmartListType, nowMillis: Long): Flow<List<TaskItem>> =
      flowOf((existingTasks + upserted).toList())
    override fun observeSubtasks(parentTaskId: String): Flow<List<TaskItem>> = flowOf(emptyList())
    override fun observeTaskById(taskId: String): Flow<TaskItem?> = flowOf(null)
    override fun searchTasks(query: String): Flow<List<TaskItem>> = flowOf(emptyList())
    override fun observeTemplates(): Flow<List<TaskTemplate>> = flowOf(emptyList())
    override suspend fun upsertFolder(folder: Folder) = Unit
    override suspend fun upsertList(list: TaskList) { lists.add(list) }
    override suspend fun upsertSection(section: TaskSection) = Unit
    override suspend fun upsertTag(tag: Tag) = Unit
    override suspend fun upsertTask(task: TaskItem) { upserted.add(task) }
    override suspend fun updateTaskStatus(taskId: String, status: TaskStatus) = Unit
    override suspend fun deleteTaskPermanently(taskId: String) = Unit
    override suspend fun saveTemplate(template: TaskTemplate) = Unit
  }

  private class FakeHabitRepository : HabitRepository {
    val habits = mutableListOf<Habit>()
    override fun observeActiveHabits(): Flow<List<Habit>> = flowOf(habits.toList())
    override fun observeLogsForDateRange(startEpochDay: Long, endEpochDay: Long): Flow<List<HabitLog>> = flowOf(emptyList())
    override fun observeLogsForHabit(habitId: String): Flow<List<HabitLog>> = flowOf(emptyList())
    override suspend fun upsertHabit(habit: Habit) { habits.add(habit) }
    override suspend fun archiveHabit(habitId: String) = Unit
    override suspend fun recordCheckIn(log: HabitLog) = Unit
  }

  private class FakeFocusRepository : FocusRepository {
    val sessions = mutableListOf<FocusSession>()
    override fun observeFocusSessions(startMillis: Long, endMillis: Long): Flow<List<FocusSession>> =
      flowOf(sessions.toList())
    override fun observeSessionsForTask(taskId: String): Flow<List<FocusSession>> = flowOf(emptyList())
    override suspend fun upsertSession(session: FocusSession) { sessions.add(session) }
    override suspend fun deleteSessions(sessionIds: List<String>) = Unit
  }

  private class FakeLocalAssistant : AiProductivityAssistant {
    override suspend fun breakDownProject(goalPrompt: String): Result<List<String>> =
      Result.success(listOf("Define scope for $goalPrompt", "Execute milestone 1"))

    override suspend fun recommendDailySchedule(
      tasks: List<TaskItem>,
      habits: List<Habit>,
      recentFocusMinutes: Int
    ): Result<String> = Result.success("Today's plan (${recentFocusMinutes}m recent focus)")

    override suspend fun extractTasksFromTranscript(transcript: String): Result<List<TaskItem>> =
      Result.success(
        transcript.split(",").map { it.trim() }.filter { it.isNotEmpty() }.mapIndexed { i, title ->
          TaskItem(id = "ext-$i", title = title, priority = TaskPriority.MEDIUM)
        }
      )
  }
}
