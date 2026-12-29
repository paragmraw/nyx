package com.nyx

import com.nyx.assistant.ActionExecutionOutcome
import com.nyx.assistant.AssistantActionExecutor
import com.nyx.assistant.AssistantNavigationTarget
import com.nyx.assistant.NyxAiRepositoryImpl
import com.nyx.core.database.Transactor
import com.nyx.core.database.dao.AssistantDao
import com.nyx.core.database.entity.AssistantMemoryEntity
import com.nyx.core.database.entity.AssistantSessionEntity
import com.nyx.core.domain.model.AccentPalette
import com.nyx.core.domain.model.ActionExecutionStatus
import com.nyx.core.domain.model.AmbientSoundscape
import com.nyx.core.domain.model.AppThemeMode
import com.nyx.core.domain.model.AssistantActionType
import com.nyx.core.domain.model.AssistantConnectionMode
import com.nyx.core.domain.model.AssistantControlAction
import com.nyx.core.domain.model.AssistantMode
import com.nyx.core.domain.model.CountdownItem
import com.nyx.core.domain.model.FocusMode
import com.nyx.core.domain.model.FocusSession
import com.nyx.core.domain.model.Folder
import com.nyx.core.domain.model.Habit
import com.nyx.core.domain.model.HabitLog
import com.nyx.core.domain.model.HabitSection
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
import com.nyx.core.domain.model.UserPreferences
import com.nyx.core.domain.repository.AiProductivityAssistant
import com.nyx.core.domain.repository.CountdownRepository
import com.nyx.core.domain.repository.FocusRepository
import com.nyx.core.domain.repository.HabitRepository
import com.nyx.core.domain.repository.PreferencesRepository
import com.nyx.core.domain.repository.TaskRepository
import com.nyx.core.network.CloudConfig
import com.nyx.core.network.api.AuthResponse
import com.nyx.core.network.api.CloudUser
import com.nyx.core.network.assistant.ApproveProposalResponseDto
import com.nyx.core.network.assistant.AssistantApi
import com.nyx.core.network.assistant.AssistantControlActionDto
import com.nyx.core.network.assistant.AssistantMemoryDto
import com.nyx.core.network.assistant.AssistantMessageDto
import com.nyx.core.network.assistant.AssistantProposalDto
import com.nyx.core.network.assistant.AssistantSessionDetailDto
import com.nyx.core.network.assistant.AssistantSessionSummaryDto
import com.nyx.core.network.assistant.AssistantStatusDto
import com.nyx.core.network.assistant.ProposedTaskItemDto
import com.nyx.core.network.assistant.SendMessageRequestDto
import com.nyx.core.network.assistant.SendMessageResponseDto
import com.nyx.core.network.assistant.UpdateProposalRequestDto
import com.nyx.core.network.assistant.UpsertMemoryRequestDto
import com.nyx.core.network.assistant.WorkspaceContextSnapshotDto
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
  private lateinit var fakeSessionStore: FakeSessionStore
  private lateinit var fakeTaskRepo: FakeTaskRepository
  private lateinit var fakeHabitRepo: FakeHabitRepository
  private lateinit var fakeFocusRepo: FakeFocusRepository
  private lateinit var fakeCountdownRepo: FakeCountdownRepository
  private lateinit var fakePrefsRepo: FakePreferencesRepository
  private lateinit var fakeLocalAssistant: FakeLocalAssistant
  private var syncRequests = 0

  @Before
  fun setUp() {
    Dispatchers.setMain(testDispatcher)
    fakeApi = FakeAssistantApi()
    fakeSessionStore = FakeSessionStore()
    fakeTaskRepo = FakeTaskRepository()
    fakeHabitRepo = FakeHabitRepository()
    fakeFocusRepo = FakeFocusRepository()
    fakeCountdownRepo = FakeCountdownRepository()
    fakePrefsRepo = FakePreferencesRepository()
    fakeLocalAssistant = FakeLocalAssistant()
    syncRequests = 0
  }

  @After
  fun tearDown() {
    Dispatchers.resetMain()
  }

  private fun createRepo(
    apiBaseUrl: String = "https://api.nyx.example",
    assistantDao: AssistantDao? = null,
    transactor: Transactor? = null
  ): NyxAiRepositoryImpl =
    NyxAiRepositoryImpl(
      assistantApi = fakeApi,
      sessionStore = fakeSessionStore,
      cloudConfig = CloudConfig(apiBaseUrl = apiBaseUrl),
      taskRepository = fakeTaskRepo,
      habitRepository = fakeHabitRepo,
      focusRepository = fakeFocusRepo,
      requestImmediateSync = { syncRequests += 1 },
      localAssistant = fakeLocalAssistant,
      nowMillis = { 1_760_000_000_000L },
      countdownRepository = fakeCountdownRepo,
      preferencesRepository = fakePrefsRepo,
      assistantDao = assistantDao,
      transactor = transactor
    )

  @Test
  fun `offline sessions and memories survive a new repository instance`() = runTest {
    val dao = FakeAssistantDao()
    val first = createRepo(assistantDao = dao)
    val session = first.createSession("Trip planning").getOrThrow()
    val withProposal = first.sendMessage(
      sessionId = session.id,
      content = "Plan the Kyoto trip",
      mode = AssistantMode.BREAK_DOWN_PROJECT
    ).getOrThrow()
    first.saveMemory("diet", "Vegetarian", "preference").getOrThrow()

    assertTrue("Session row must be persisted", dao.sessions.containsKey(session.id))
    assertTrue(
      "Persisted payload must contain the transcript",
      dao.sessions.getValue(session.id).payloadJson.contains("Plan the Kyoto trip")
    )
    assertEquals(1, dao.memories.size)

    // A fresh repository over the same rows models a process restart: all maps start empty.
    val second = createRepo(assistantDao = dao)
    val restored = second.refreshSessions().getOrThrow()
    assertEquals(1, restored.size)
    assertEquals(session.id, restored.first().id)
    assertEquals(withProposal.messages.size, restored.first().messages.size)
    assertEquals(1, restored.first().proposals.size)
    assertEquals(1, restored.first().pendingProposalCount)

    val restoredMemories = second.refreshMemories().getOrThrow()
    assertEquals(listOf("diet"), restoredMemories.map { it.key })
  }

  @Test
  fun `approving a proposal commits tasks and proposal status in one transaction`() = runTest {
    val dao = FakeAssistantDao()
    val transactor = RecordingTransactor()
    val repo = createRepo(assistantDao = dao, transactor = transactor)
    val session = repo.createSession().getOrThrow()
    val withProposal = repo.sendMessage(
      sessionId = session.id,
      content = "Launch v2",
      mode = AssistantMode.BREAK_DOWN_PROJECT
    ).getOrThrow()
    val proposal = withProposal.proposals.single()

    val committed = repo.approveProposal(proposal.id).getOrThrow()
    assertEquals(proposal.items.count { it.isSelected }, committed)
    assertEquals("the whole commit must run in one transaction", 1, transactor.transactions)
    assertTrue(
      "the committed proposal must be persisted inside the same transaction",
      dao.sessions.getValue(session.id).payloadJson.contains("\"status\":\"COMMITTED\"")
    )
  }

  @Test
  fun `a failed proposal commit leaves the proposal pending so a retry cannot duplicate tasks`() = runTest {
    val dao = FakeAssistantDao()
    val transactor = RecordingTransactor()
    val repo = createRepo(assistantDao = dao, transactor = transactor)
    val session = repo.createSession().getOrThrow()
    val withProposal = repo.sendMessage(
      sessionId = session.id,
      content = "Launch v2",
      mode = AssistantMode.BREAK_DOWN_PROJECT
    ).getOrThrow()
    val proposal = withProposal.proposals.single()

    fakeTaskRepo.failAfterUpserts = 1
    val result = repo.approveProposal(proposal.id)
    assertTrue(result.isFailure)
    assertFalse(
      "a failed commit must not leave the proposal marked committed",
      dao.sessions.getValue(session.id).payloadJson.contains("\"status\":\"COMMITTED\"")
    )
    val reloaded = repo.loadSession(session.id).getOrThrow()
    assertEquals(ProposalStatus.PENDING_REVIEW, reloaded.proposals.single().status)
    assertEquals(0, reloaded.proposals.single().committedTaskIds.size)
  }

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
    val repo = createRepo()
    val viewModel = AssistantViewModel(repo)
    advanceUntilIdle()

    viewModel.updateComposerText("Help me ship v2")
    viewModel.sendMessage(modeOverride = AssistantMode.BREAK_DOWN_PROJECT)
    advanceUntilIdle()

    val proposal = viewModel.state.value.activeSession!!.proposals.single()
    assertTrue(fakeTaskRepo.upserted.isEmpty())

    val parentDraft = proposal.items.first { it.parentTempId == null }
    val firstChild = proposal.items.first { it.parentTempId == parentDraft.tempId }
    val secondChild = proposal.items.last { it.parentTempId == parentDraft.tempId }

    // Open review, edit child title/priority, deselect second child, approve.
    viewModel.openReview(proposal)
    viewModel.updateProposalItem(
      tempId = firstChild.tempId,
      title = "Publish release notes",
      priority = TaskPriority.HIGH,
      estimatedPomodoros = 3
    )
    viewModel.toggleProposalItem(secondChild.tempId)
    viewModel.approveProposal(proposal.id)
    advanceUntilIdle()

    assertNull(viewModel.state.value.reviewingProposal)
    assertEquals(2, fakeTaskRepo.upserted.size)

    val committedParent = fakeTaskRepo.upserted[0]
    val committedChild = fakeTaskRepo.upserted[1]
    assertEquals(parentDraft.title, committedParent.title)
    assertNull(committedParent.parentTaskId)

    assertEquals("Publish release notes", committedChild.title)
    assertEquals(TaskPriority.HIGH, committedChild.priority)
    assertEquals(3, committedChild.estimatedPomodoros)
    assertEquals(committedParent.id, committedChild.parentTaskId)
    assertFalse(fakeTaskRepo.upserted.any { it.title == secondChild.title })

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
    val repo = createRepo()
    val viewModel = AssistantViewModel(repo)
    advanceUntilIdle()

    viewModel.sendMessage(contentOverride = "Plan my weekend", modeOverride = AssistantMode.BREAK_DOWN_PROJECT)
    advanceUntilIdle()

    val proposal = viewModel.state.value.activeSession!!.proposals.single()
    viewModel.openReview(proposal)
    assertNotNull(viewModel.state.value.reviewingProposal)

    viewModel.requestRevision(proposal, "Move garage cleanup to Sunday afternoon")
    advanceUntilIdle()

    assertNull(viewModel.state.value.reviewingProposal)
    val messages = viewModel.state.value.activeSession!!.messages
    assertEquals(4, messages.size)
    assertTrue(messages[2].content.contains(proposal.title))
    assertTrue(messages[2].content.contains("Move garage cleanup to Sunday afternoon"))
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
  fun `cloud mode sends workspace context to backend`() = runTest {
    fakeSessionStore.setSignedIn(CloudUser(id = "u1", username = "parag", displayName = "Parag"))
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
    assertEquals(AssistantConnectionMode.CLOUD_BACKEND, repo.connectionMode.first())

    val session = repo.createSession().getOrThrow()
    repo.sendMessage(session.id, "What should I focus on?", AssistantMode.CHAT).getOrThrow()

    assertEquals(1, fakeApi.sendMessageCalls)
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

  @Test
  fun `offline new modes inspect workspace and emit control actions and toolsUsed`() = runTest {
    val now = 1_760_000_000_000L
    val day = 86_400_000L
    fakeTaskRepo.existingTasks.addAll(
      listOf(
        TaskItem(id = "t-overdue", title = "Pay invoice", priority = TaskPriority.HIGH, dueMillis = now - 2 * day),
        TaskItem(id = "t-stale", title = "Organize photos", createdAtMillis = now - 10 * day)
      )
    )
    fakeHabitRepo.habits.add(Habit(id = "h1", name = "Meditate", currentStreak = 4))
    fakeFocusRepo.sessions.add(
      FocusSession(
        id = "f1",
        startMillis = now - 3_600_000L,
        endMillis = now - 1_800_000L,
        plannedDurationSeconds = 1800,
        actualDurationSeconds = 1800
      )
    )
    fakeCountdownRepo.items.add(
      CountdownItem(id = "c1", title = "Launch Day", targetEpochMillis = now + 10 * day, isPinned = true)
    )

    val repo = createRepo()
    val session = repo.createSession().getOrThrow()

    val afterAudit = repo.sendMessage(session.id, "Audit my backlog", AssistantMode.BACKLOG_AUDIT).getOrThrow()
    val auditMsg = afterAudit.messages.last()
    assertTrue(auditMsg.toolsUsed.contains("list_active_tasks"))
    assertTrue(auditMsg.actions.any { it.type == AssistantActionType.UPDATE_TASK })
    assertTrue(auditMsg.actions.any { it.type == AssistantActionType.DELETE_TASK && it.requiresConfirmation })

    val afterHabit = repo.sendMessage(session.id, "Check my habits", AssistantMode.HABIT_COACH).getOrThrow()
    val habitMsg = afterHabit.messages.last()
    assertTrue(habitMsg.toolsUsed.contains("list_habits"))
    assertTrue(habitMsg.actions.any { it.type == AssistantActionType.CHECK_IN_HABIT })

    val afterSprint = repo.sendMessage(session.id, "Give me a 45m sprint", AssistantMode.FOCUS_SPRINT).getOrThrow()
    val sprintMsg = afterSprint.messages.last()
    val focusAction = sprintMsg.actions.first { it.type == AssistantActionType.START_FOCUS }
    assertEquals("45", focusAction.payload["durationMinutes"])
    assertEquals("Pay invoice", focusAction.payload["taskTitle"])

    val afterReview = repo.sendMessage(session.id, "Weekly review", AssistantMode.WEEKLY_REVIEW).getOrThrow()
    val reviewMsg = afterReview.messages.last()
    assertTrue(reviewMsg.toolsUsed.contains("list_countdowns"))
    assertTrue(reviewMsg.actions.any { it.type == AssistantActionType.NAVIGATE })
    assertNotNull(afterReview.proposals.firstOrNull { it.title == "Next Week Focus Priorities" })
  }

  @Test
  fun `offline slash commands emit expected control actions`() = runTest {
    val now = 1_760_000_000_000L
    fakeTaskRepo.existingTasks.add(TaskItem(id = "t1", title = "Write spec", priority = TaskPriority.HIGH))
    fakeHabitRepo.habits.add(Habit(id = "h1", name = "Read 20 pages"))
    val repo = createRepo()
    val session = repo.createSession().getOrThrow()

    suspend fun runSlash(cmd: String): AssistantControlAction =
      repo.sendMessage(session.id, cmd, AssistantMode.CHAT).getOrThrow().messages.last().actions.first()

    val focus = runSlash("/focus 25")
    assertEquals(AssistantActionType.START_FOCUS, focus.type)
    assertEquals("25", focus.payload["durationMinutes"])

    val habit = runSlash("/habit Read")
    assertEquals(AssistantActionType.CREATE_HABIT, habit.type)
    assertEquals("Read", habit.payload["name"])

    val checkin = runSlash("/checkin Read")
    assertEquals(AssistantActionType.CHECK_IN_HABIT, checkin.type)
    assertEquals("h1", checkin.payload["habitId"])

    val countdown = runSlash("/countdown Launch 14d")
    assertEquals(AssistantActionType.CREATE_COUNTDOWN, countdown.type)
    assertEquals("Launch", countdown.payload["title"])
    assertEquals("14", countdown.payload["daysFromNow"])

    val complete = runSlash("/complete spec")
    assertEquals(AssistantActionType.COMPLETE_TASK, complete.type)
    assertEquals("t1", complete.payload["taskId"])

    val theme = runSlash("/theme dark")
    assertEquals(AssistantActionType.UPDATE_PREFERENCE, theme.type)
    assertEquals("DARK", theme.payload["themeMode"])

    val nav = runSlash("/open matrix")
    assertEquals(AssistantActionType.NAVIGATE, nav.type)
    assertEquals("matrix", nav.payload["destination"])

    val audit = runSlash("/audit")
    assertEquals(AssistantActionType.COMPLETE_TASK, audit.type)

    val review = runSlash("/review")
    assertEquals(AssistantActionType.NAVIGATE, review.type)
    assertEquals("analytics", review.payload["destination"])
  }

  @Test
  fun `cloud mode maps actions and toolsUsed and forces confirmation for destructive types`() = runTest {
    fakeSessionStore.setSignedIn(CloudUser(id = "u1", username = "parag", displayName = "Parag"))
    fakeTaskRepo.existingTasks.add(TaskItem(id = "t1", title = "Draft doc"))
    fakeCountdownRepo.items.add(CountdownItem(id = "c1", title = "Demo", targetEpochMillis = 1_761_000_000_000L))
    fakeApi.nextActions = listOf(
      AssistantControlActionDto(
        id = "a-del",
        type = "DELETE_TASK",
        label = "Delete Draft doc",
        payload = mapOf("taskId" to "t1"),
        requiresConfirmation = false
      ),
      AssistantControlActionDto(
        id = "a-arch",
        type = "ARCHIVE_HABIT",
        label = "Archive habit",
        payload = mapOf("habitId" to "h1"),
        requiresConfirmation = false
      ),
      AssistantControlActionDto(
        id = "a-cd",
        type = "DELETE_COUNTDOWN",
        label = "Delete countdown",
        payload = mapOf("countdownId" to "c1"),
        requiresConfirmation = false
      ),
      AssistantControlActionDto(
        id = "a-unknown",
        type = "UNKNOWN_FUTURE_ACTION",
        label = "Ignore me"
      )
    )
    fakeApi.nextToolsUsed = listOf("list_active_tasks", "list_countdowns", "queue_control_action")

    val repo = createRepo()
    val session = repo.createSession().getOrThrow()
    val updated = repo.sendMessage(session.id, "Clean up", AssistantMode.BACKLOG_AUDIT).getOrThrow()

    assertNotNull(fakeApi.lastRequest?.workspaceContext)
    assertEquals(1, fakeApi.lastRequest?.workspaceContext?.countdowns?.size)
    assertNotNull(fakeApi.lastRequest?.workspaceContext?.preferences)

    val assistantMsg = updated.messages.last()
    assertEquals(3, assistantMsg.actions.size)
    assertTrue(assistantMsg.actions.all { it.requiresConfirmation })
    assertEquals(
      listOf("list_active_tasks", "list_countdowns", "queue_control_action"),
      assistantMsg.toolsUsed
    )

    repo.updateActionStatus(
      sessionId = session.id,
      messageId = assistantMsg.id,
      actionId = "a-del",
      status = ActionExecutionStatus.EXECUTED,
      resultMessage = "Moved to trash"
    )
    val persisted = repo.sessions.first().first { it.id == session.id }.messages.last().actions.first { it.id == "a-del" }
    assertEquals(ActionExecutionStatus.EXECUTED, persisted.status)
    assertEquals("Moved to trash", persisted.resultMessage)
  }

  @Test
  fun `memory CRUD works in both offline and cloud modes`() = runTest {
    val repo = createRepo()
    val localMem = repo.saveMemory("focus_window", "09:00-11:30", "preference").getOrThrow()
    assertEquals(1, repo.refreshMemories().getOrThrow().size)
    val updatedLocal = repo.saveMemory("focus_window", "08:30-11:00", "preference").getOrThrow()
    assertEquals(localMem.id, updatedLocal.id)
    assertEquals("08:30-11:00", updatedLocal.content)
    repo.deleteMemory(localMem.id).getOrThrow()
    assertTrue(repo.memories.first().isEmpty())

    fakeSessionStore.setSignedIn(CloudUser(id = "u1", username = "parag", displayName = "Parag"))
    val cloudMem = repo.saveMemory("timezone", "Asia/Kolkata", "profile").getOrThrow()
    assertEquals(1, repo.refreshMemories().getOrThrow().size)
    assertEquals("timezone", repo.memories.first().single().key)
    repo.deleteMemory(cloudMem.id).getOrThrow()
    assertTrue(repo.memories.first().isEmpty())
  }

  @Test
  fun `AssistantActionExecutor executes all 15 action types`() = runTest {
    val now = 1_760_000_000_000L
    fakeTaskRepo.existingTasks.addAll(
      listOf(
        TaskItem(id = "t1", title = "Prepare slides", priority = TaskPriority.LOW),
        TaskItem(id = "t2", title = "Old draft", priority = TaskPriority.NONE)
      )
    )
    fakeHabitRepo.habits.add(Habit(id = "h1", name = "Stretch"))
    fakeCountdownRepo.items.add(CountdownItem(id = "c1", title = "Conference", targetEpochMillis = now + 5 * 86_400_000L))

    var startedArgs: String? = null
    var paused = false
    var resumed = false
    var stoppedCompleted: Boolean? = null

    val executor = AssistantActionExecutor(
      taskRepository = fakeTaskRepo,
      habitRepository = fakeHabitRepo,
      focusTimerController = null,
      countdownRepository = fakeCountdownRepo,
      preferencesRepository = fakePrefsRepo,
      context = null,
      focusStartRunner = { mins, taskId, title, mode, soundscape, strict ->
        startedArgs = "$mins|$taskId|$title|$mode|$soundscape|$strict"
      },
      focusPauseRunner = { paused = true },
      focusResumeRunner = { resumed = true },
      focusStopRunner = { wasCompleted -> stoppedCompleted = wasCompleted },
      nowMillis = { now }
    )

    fun act(type: AssistantActionType, payload: Map<String, String> = emptyMap()) =
      AssistantControlAction(id = "id-${type.name}", type = type, label = type.name, payload = payload)

    assertTrue(executor.execute(act(AssistantActionType.COMPLETE_TASK, mapOf("taskId" to "t1"))) is ActionExecutionOutcome.Success)
    assertEquals(TaskStatus.COMPLETED, fakeTaskRepo.statusUpdates["t1"])

    assertTrue(
      executor.execute(
        act(AssistantActionType.UPDATE_TASK, mapOf("taskId" to "t1", "priority" to "HIGH", "newTitle" to "Final slides"))
      ) is ActionExecutionOutcome.Success
    )
    assertTrue(fakeTaskRepo.upserted.any { it.id == "t1" && it.title == "Final slides" && it.priority == TaskPriority.HIGH })

    assertTrue(executor.execute(act(AssistantActionType.DELETE_TASK, mapOf("taskId" to "t2"))) is ActionExecutionOutcome.Success)
    assertEquals(TaskStatus.TRASHED, fakeTaskRepo.statusUpdates["t2"])

    assertTrue(
      executor.execute(act(AssistantActionType.CREATE_LIST, mapOf("name" to "Roadtrip"))) is ActionExecutionOutcome.Success
    )
    assertTrue(fakeTaskRepo.lists.any { it.name == "Roadtrip" })

    val startOut = executor.execute(
      act(
        AssistantActionType.START_FOCUS,
        mapOf("durationMinutes" to "40", "taskId" to "t1", "mode" to "POMODORO", "soundscape" to "RAIN", "strictMode" to "true")
      )
    )
    assertTrue(startOut is ActionExecutionOutcome.Success)
    assertEquals("40|t1|Prepare slides|POMODORO|RAIN|true", startedArgs)

    assertTrue(executor.execute(act(AssistantActionType.PAUSE_FOCUS)) is ActionExecutionOutcome.Success)
    assertTrue(paused)
    assertTrue(executor.execute(act(AssistantActionType.RESUME_FOCUS)) is ActionExecutionOutcome.Success)
    assertTrue(resumed)
    assertTrue(executor.execute(act(AssistantActionType.STOP_FOCUS, mapOf("wasCompleted" to "false"))) is ActionExecutionOutcome.Success)
    assertEquals(false, stoppedCompleted)

    assertTrue(
      executor.execute(act(AssistantActionType.CREATE_HABIT, mapOf("name" to "Hydrate", "section" to "AFTERNOON"))) is ActionExecutionOutcome.Success
    )
    assertTrue(fakeHabitRepo.habits.any { it.name == "Hydrate" && it.section == HabitSection.AFTERNOON })

    assertTrue(executor.execute(act(AssistantActionType.CHECK_IN_HABIT, mapOf("habitId" to "h1"))) is ActionExecutionOutcome.Success)
    assertEquals(1, fakeHabitRepo.checkIns.size)
    assertEquals("h1", fakeHabitRepo.checkIns.single().habitId)

    assertTrue(executor.execute(act(AssistantActionType.ARCHIVE_HABIT, mapOf("habitId" to "h1"))) is ActionExecutionOutcome.Success)
    assertTrue(fakeHabitRepo.archivedIds.contains("h1"))

    assertTrue(
      executor.execute(act(AssistantActionType.CREATE_COUNTDOWN, mapOf("title" to "Vacation", "daysFromNow" to "30"))) is ActionExecutionOutcome.Success
    )
    assertTrue(fakeCountdownRepo.items.any { it.title == "Vacation" })

    assertTrue(executor.execute(act(AssistantActionType.DELETE_COUNTDOWN, mapOf("countdownId" to "c1"))) is ActionExecutionOutcome.Success)
    assertFalse(fakeCountdownRepo.items.any { it.id == "c1" })

    assertTrue(
      executor.execute(act(AssistantActionType.UPDATE_PREFERENCE, mapOf("themeMode" to "DARK", "accentPalette" to "COBALT"))) is ActionExecutionOutcome.Success
    )
    assertEquals(AppThemeMode.DARK, fakePrefsRepo.current.themeMode)
    assertEquals(AccentPalette.COBALT, fakePrefsRepo.current.accentPalette)

    val navOut = executor.execute(act(AssistantActionType.NAVIGATE, mapOf("destination" to "search", "query" to "invoice")))
    assertTrue(navOut is ActionExecutionOutcome.Success)
    assertEquals(AssistantNavigationTarget.Search("invoice"), (navOut as ActionExecutionOutcome.Success).navigationTarget)
  }

  // --- Lightweight Fakes ---

  private class FakeAssistantDao : AssistantDao {
    val sessions = mutableMapOf<String, AssistantSessionEntity>()
    val memories = mutableMapOf<String, AssistantMemoryEntity>()

    override suspend fun getAllSessions(): List<AssistantSessionEntity> =
      sessions.values.sortedByDescending { it.updatedAtMillis }

    override suspend fun upsertSession(session: AssistantSessionEntity) {
      sessions[session.id] = session
    }

    override suspend fun deleteSession(sessionId: String) {
      sessions.remove(sessionId)
    }

    override suspend fun getAllMemories(): List<AssistantMemoryEntity> =
      memories.values.sortedByDescending { it.updatedAtMillis }

    override suspend fun upsertMemory(memory: AssistantMemoryEntity) {
      memories[memory.id] = memory
    }

    override suspend fun deleteMemory(memoryId: String) {
      memories.remove(memoryId)
    }
  }

  private class RecordingTransactor : Transactor {
    var transactions = 0
    override suspend fun <T> transaction(block: suspend () -> T): T {
      transactions += 1
      return block()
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
    var lastRequest: SendMessageRequestDto? = null
    var nextActions: List<AssistantControlActionDto> = emptyList()
    var nextToolsUsed: List<String> = emptyList()
    val approvedProposalIds = mutableListOf<String>()
    private val sessions = linkedMapOf<String, AssistantSessionDetailDto>()
    private val memories = linkedMapOf<String, AssistantMemoryDto>()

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
      lastRequest = request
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
      return SendMessageResponseDto(
        userMessage = userMsg,
        assistantMessage = assistantMsg,
        proposal = proposal,
        actions = nextActions,
        toolsUsed = nextToolsUsed
      )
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

    override suspend fun listMemories(): List<AssistantMemoryDto> = memories.values.toList()

    override suspend fun upsertMemory(request: UpsertMemoryRequestDto): AssistantMemoryDto {
      val existing = memories.values.firstOrNull { it.key.equals(request.key, ignoreCase = true) }
      val dto = AssistantMemoryDto(
        id = existing?.id ?: "cloud-mem-${memories.size + 1}",
        key = request.key,
        content = request.content,
        category = request.category,
        createdAt = "2026-01-01T10:00:00Z",
        updatedAt = "2026-01-01T10:01:00Z"
      )
      memories[dto.id] = dto
      return dto
    }

    override suspend fun deleteMemory(memoryId: String) {
      memories.remove(memoryId)
    }
  }

  private class FakeTaskRepository : TaskRepository {
    val existingTasks = mutableListOf<TaskItem>()
    val upserted = mutableListOf<TaskItem>()
    val lists = mutableListOf<TaskList>()
    val statusUpdates = mutableMapOf<String, TaskStatus>()
    val deletedIds = mutableListOf<String>()

    override fun observeFolders(): Flow<List<Folder>> = flowOf(emptyList())
    override fun observeLists(): Flow<List<TaskList>> = flowOf(lists.toList())
    override fun observeSections(listId: String): Flow<List<TaskSection>> = flowOf(emptyList())
    override fun observeTags(): Flow<List<Tag>> = flowOf(emptyList())
    override fun observeTasksByList(listId: String): Flow<List<TaskItem>> = flowOf(emptyList())
    override fun observeSmartList(type: SmartListType, nowMillis: Long): Flow<List<TaskItem>> =
      flowOf((existingTasks + upserted).toList())
    override fun observeSubtasks(parentTaskId: String): Flow<List<TaskItem>> = flowOf(emptyList())
    override fun observeTaskById(taskId: String): Flow<TaskItem?> =
      flowOf((existingTasks + upserted).firstOrNull { it.id == taskId })
    override fun searchTasks(query: String): Flow<List<TaskItem>> = flowOf(emptyList())
    override fun observeTemplates(): Flow<List<TaskTemplate>> = flowOf(emptyList())
    override suspend fun upsertFolder(folder: Folder) = Unit
    override suspend fun upsertList(list: TaskList) { lists.add(list) }
    override suspend fun upsertSection(section: TaskSection) = Unit
    override suspend fun upsertTag(tag: Tag) = Unit
    var failAfterUpserts: Int? = null
    override suspend fun upsertTask(task: TaskItem) {
      val limit = failAfterUpserts
      if (limit != null && upserted.size >= limit) {
        throw IllegalStateException("simulated write failure")
      }
      upserted.add(task)
    }
    override suspend fun updateTaskStatus(taskId: String, status: TaskStatus) { statusUpdates[taskId] = status }
    override suspend fun deleteTaskPermanently(taskId: String) { deletedIds.add(taskId) }
    override suspend fun saveTemplate(template: TaskTemplate) = Unit
  }

  private class FakeHabitRepository : HabitRepository {
    val habits = mutableListOf<Habit>()
    val checkIns = mutableListOf<HabitLog>()
    val archivedIds = mutableListOf<String>()
    override fun observeActiveHabits(): Flow<List<Habit>> = flowOf(habits.toList())
    override fun observeLogsForDateRange(startEpochDay: Long, endEpochDay: Long): Flow<List<HabitLog>> =
      flowOf(checkIns.filter { it.epochDay in startEpochDay..endEpochDay })
    override fun observeLogsForHabit(habitId: String): Flow<List<HabitLog>> =
      flowOf(checkIns.filter { it.habitId == habitId })
    override suspend fun upsertHabit(habit: Habit) { habits.add(habit) }
    override suspend fun archiveHabit(habitId: String) { archivedIds.add(habitId) }
    override suspend fun recordCheckIn(log: HabitLog) { checkIns.add(log) }
  }

  private class FakeCountdownRepository : CountdownRepository {
    val items = mutableListOf<CountdownItem>()
    override fun observeCountdowns(): Flow<List<CountdownItem>> = flowOf(items.toList())
    override fun observePinnedCountdowns(): Flow<List<CountdownItem>> = flowOf(items.filter { it.isPinned })
    override suspend fun upsertCountdown(item: CountdownItem) {
      items.removeAll { it.id == item.id }
      items.add(item)
    }
    override suspend fun deleteCountdown(id: String) {
      items.removeAll { it.id == id }
    }
  }

  private class FakePreferencesRepository : PreferencesRepository {
    private val state = MutableStateFlow(UserPreferences())
    val current: UserPreferences get() = state.value
    override val preferences: Flow<UserPreferences> = state.asStateFlow()
    override suspend fun updatePreferences(transform: (UserPreferences) -> UserPreferences) {
      state.value = transform(state.value)
    }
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
