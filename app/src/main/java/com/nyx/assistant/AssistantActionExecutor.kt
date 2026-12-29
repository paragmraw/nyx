package com.nyx.assistant

import android.content.Context
import com.nyx.core.domain.engine.CalendarEventClassifier
import com.nyx.core.domain.engine.DayMath
import com.nyx.core.domain.engine.FilterEvaluator
import com.nyx.core.domain.model.AccentPalette
import com.nyx.core.domain.model.AmbientSoundscape
import com.nyx.core.domain.model.AppThemeMode
import com.nyx.core.domain.model.AssistantActionType
import com.nyx.core.domain.model.AssistantControlAction
import com.nyx.core.domain.model.CalendarAvailability
import com.nyx.core.domain.model.CalendarEventCategory
import com.nyx.core.domain.model.CalendarProviderType
import com.nyx.core.domain.model.CalendarResponseStatus
import com.nyx.core.domain.model.CalendarViewMode
import com.nyx.core.domain.model.CountdownDisplayUnit
import com.nyx.core.domain.model.CountdownItem
import com.nyx.core.domain.model.CountdownMode
import com.nyx.core.domain.model.ExternalCalendarAccount
import com.nyx.core.domain.model.ExternalCalendarEvent
import com.nyx.core.domain.model.FocusMode
import com.nyx.core.domain.model.Habit
import com.nyx.core.domain.model.HabitLog
import com.nyx.core.domain.model.HabitSection
import com.nyx.core.domain.model.ListKind
import com.nyx.core.domain.model.ListViewMode
import com.nyx.core.domain.model.SmartListType
import com.nyx.core.domain.model.TaskItem
import com.nyx.core.domain.model.TaskList
import com.nyx.core.domain.model.TaskPriority
import com.nyx.core.domain.model.TaskStatus
import com.nyx.core.domain.model.UserPreferences
import com.nyx.core.domain.repository.CalendarRepository
import com.nyx.core.domain.repository.CountdownRepository
import com.nyx.core.domain.repository.HabitRepository
import com.nyx.core.domain.repository.PreferencesRepository
import com.nyx.core.domain.repository.TaskRepository
import com.nyx.core.network.assistant.NyxAiResponseParser
import com.nyx.core.sync.calendar.DeviceCalendarSyncService
import com.nyx.feature.focus.FocusTimerController
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.firstOrNull
import java.util.Calendar
import java.util.Locale
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

sealed class AssistantNavigationTarget {
  data object Tasks : AssistantNavigationTarget()
  data object Calendar : AssistantNavigationTarget()
  data object Matrix : AssistantNavigationTarget()
  data class Focus(val autoStart: Boolean = false) : AssistantNavigationTarget()
  data object Habits : AssistantNavigationTarget()
  data object Countdown : AssistantNavigationTarget()
  data object Analytics : AssistantNavigationTarget()
  data class Search(val query: String? = null) : AssistantNavigationTarget()
  data object Widgets : AssistantNavigationTarget()
  data object Settings : AssistantNavigationTarget()
}

sealed class ActionExecutionOutcome {
  data class Success(
    val message: String,
    val navigationTarget: AssistantNavigationTarget? = null
  ) : ActionExecutionOutcome()

  data class Failure(val error: String) : ActionExecutionOutcome()
}

@Singleton
class AssistantActionExecutor(
  private val taskRepository: TaskRepository,
  private val habitRepository: HabitRepository,
  private val focusTimerController: FocusTimerController?,
  private val countdownRepository: CountdownRepository,
  private val preferencesRepository: PreferencesRepository,
  private val context: Context? = null,
  private val focusStartRunner: ((Int, String?, String?, FocusMode?, AmbientSoundscape?, Boolean?) -> Unit)? = null,
  private val focusPauseRunner: (() -> Unit)? = null,
  private val focusResumeRunner: (() -> Unit)? = null,
  private val focusStopRunner: ((Boolean) -> Unit)? = null,
  private val nowMillis: () -> Long = System::currentTimeMillis,
  private val calendarRepository: CalendarRepository? = null,
  private val calendarSyncRunner: (suspend () -> Int)? = null
) {

  @Inject
  constructor(
    taskRepository: TaskRepository,
    habitRepository: HabitRepository,
    focusTimerController: FocusTimerController,
    countdownRepository: CountdownRepository,
    preferencesRepository: PreferencesRepository,
    calendarRepository: CalendarRepository,
    deviceCalendarSyncService: DeviceCalendarSyncService,
    @ApplicationContext context: Context
  ) : this(
    taskRepository = taskRepository,
    habitRepository = habitRepository,
    focusTimerController = focusTimerController,
    countdownRepository = countdownRepository,
    preferencesRepository = preferencesRepository,
    context = context,
    focusStartRunner = null,
    focusPauseRunner = null,
    focusResumeRunner = null,
    focusStopRunner = null,
    nowMillis = System::currentTimeMillis,
    calendarRepository = calendarRepository,
    calendarSyncRunner = {
      deviceCalendarSyncService.syncAll(pushToCloud = true).eventsImported
    }
  )

  suspend fun execute(action: AssistantControlAction): ActionExecutionOutcome = try {
    val payload = action.payload
    when (action.type) {
      AssistantActionType.COMPLETE_TASK -> handleCompleteTask(payload)
      AssistantActionType.UPDATE_TASK -> handleUpdateTask(payload)
      AssistantActionType.DELETE_TASK -> handleDeleteTask(payload)
      AssistantActionType.CREATE_LIST -> handleCreateList(payload)
      AssistantActionType.START_FOCUS -> handleStartFocus(payload)
      AssistantActionType.PAUSE_FOCUS -> handlePauseFocus()
      AssistantActionType.RESUME_FOCUS -> handleResumeFocus()
      AssistantActionType.STOP_FOCUS -> handleStopFocus(payload)
      AssistantActionType.CREATE_HABIT -> handleCreateHabit(payload)
      AssistantActionType.CHECK_IN_HABIT -> handleCheckInHabit(payload)
      AssistantActionType.ARCHIVE_HABIT -> handleArchiveHabit(payload)
      AssistantActionType.CREATE_COUNTDOWN -> handleCreateCountdown(payload)
      AssistantActionType.DELETE_COUNTDOWN -> handleDeleteCountdown(payload)
      AssistantActionType.UPDATE_PREFERENCE -> handleUpdatePreference(payload)
      AssistantActionType.NAVIGATE -> handleNavigate(payload)
      AssistantActionType.SYNC_CALENDARS -> handleSyncCalendars()
      AssistantActionType.PROMOTE_EVENT_TO_TASK -> handlePromoteEventToTask(payload)
      AssistantActionType.CREATE_CALENDAR_EVENT -> handleCreateCalendarEvent(payload)
      AssistantActionType.TIME_BLOCK_TASK -> handleTimeBlockTask(payload)
      AssistantActionType.TOGGLE_CALENDAR_ACCOUNT -> handleToggleCalendarAccount(payload)
    }
  } catch (cancelled: CancellationException) {
    throw cancelled
  } catch (error: Throwable) {
    ActionExecutionOutcome.Failure(error.message ?: "Action failed.")
  }

  private suspend fun handleCompleteTask(payload: Map<String, String>): ActionExecutionOutcome {
    val task = resolveTask(
      taskId = payload.firstNonBlank("taskId", "id"),
      title = payload.firstNonBlank("title", "taskTitle")
    ) ?: return ActionExecutionOutcome.Failure("Could not find a matching task to complete.")
    taskRepository.updateTaskStatus(task.id, TaskStatus.COMPLETED)
    return ActionExecutionOutcome.Success("Completed \"${task.title}\"")
  }

  private suspend fun handleUpdateTask(payload: Map<String, String>): ActionExecutionOutcome {
    val task = resolveTask(
      taskId = payload.firstNonBlank("taskId", "id"),
      title = payload.firstNonBlank("currentTitle", "title", "taskTitle")
    ) ?: return ActionExecutionOutcome.Failure("Could not find a matching task to update.")

    val newTitle = payload.firstNonBlank("newTitle")
      ?: payload.firstNonBlank("title")?.takeIf {
        payload.firstNonBlank("taskId", "id") != null && it != task.title
      }
      ?: task.title
    val newNotes = payload.firstNonBlank("notes", "markdownBody") ?: task.markdownBody
    val newPriority = payload.firstNonBlank("priority")
      ?.let { NyxAiResponseParser.normalizePriority(it) }
      ?: task.priority
    val newStatus = payload.firstNonBlank("status")
      ?.let { parseEnum<TaskStatus>(it) }
      ?: task.status
    val newDueMillis = when {
      payload.containsKey("dueMillis") -> payload["dueMillis"]?.trim()?.let { raw ->
        if (raw.equals("null", ignoreCase = true) || raw.equals("none", ignoreCase = true) || raw.isEmpty()) {
          null
        } else {
          raw.toLongOrNull() ?: task.dueMillis
        }
      }
      payload.containsKey("dueDateIso") -> payload["dueDateIso"]?.trim()?.let { raw ->
        if (raw.equals("null", ignoreCase = true) || raw.equals("none", ignoreCase = true) || raw.isEmpty()) {
          null
        } else {
          NyxAiResponseParser.parseIsoDateToUtcMillis(raw) ?: task.dueMillis
        }
      }
      else -> task.dueMillis
    }
    val newEstimatedPomodoros = payload.firstNonBlank("estimatedPomodoros")
      ?.toIntOrNull()
      ?.coerceAtLeast(0)
      ?: task.estimatedPomodoros
    val newPinned = payload.firstNonBlank("isPinned")
      ?.toBooleanStrictOrNull()
      ?: task.isPinned
    val newListId = when {
      payload.firstNonBlank("listId") != null -> payload.firstNonBlank("listId")
      payload.firstNonBlank("listName") != null -> {
        val targetName = payload.firstNonBlank("listName")!!.lowercase(Locale.US)
        taskRepository.observeLists().firstOrNull().orEmpty()
          .firstOrNull { it.name.trim().lowercase(Locale.US) == targetName }
          ?.id
          ?: task.listId
      }
      else -> task.listId
    }

    val updated = task.copy(
      title = newTitle.trim().ifBlank { task.title },
      markdownBody = newNotes,
      priority = newPriority,
      status = newStatus,
      dueMillis = newDueMillis,
      estimatedPomodoros = newEstimatedPomodoros,
      isPinned = newPinned,
      listId = newListId
    )
    taskRepository.upsertTask(updated)
    if (updated.dueMillis != task.dueMillis || updated.title != task.title) {
      val s = updated.startMillis ?: updated.dueMillis
      val e = updated.dueMillis ?: s
      if (s != null && e != null) {
        mirrorTaskScheduleToLinkedEvents(
          taskId = updated.id,
          startMillis = s,
          endMillis = if (e > s) e else s + 3_600_000L,
          isAllDay = updated.isAllDay,
          title = updated.title
        )
      }
    }
    return ActionExecutionOutcome.Success("Updated \"${updated.title}\"")
  }

  private suspend fun handleDeleteTask(payload: Map<String, String>): ActionExecutionOutcome {
    val task = resolveTask(
      taskId = payload.firstNonBlank("taskId", "id"),
      title = payload.firstNonBlank("title", "taskTitle")
    ) ?: return ActionExecutionOutcome.Failure("Could not find a matching task to delete.")

    val permanent = payload["permanent"]?.trim()?.equals("true", ignoreCase = true) == true
    return if (permanent) {
      taskRepository.deleteTaskPermanently(task.id)
      ActionExecutionOutcome.Success("Deleted \"${task.title}\" permanently")
    } else {
      taskRepository.updateTaskStatus(task.id, TaskStatus.TRASHED)
      ActionExecutionOutcome.Success("Moved \"${task.title}\" to Trash")
    }
  }

  private suspend fun handleCreateList(payload: Map<String, String>): ActionExecutionOutcome {
    val name = payload.firstNonBlank("name", "title", "listName")?.trim()
      ?: return ActionExecutionOutcome.Failure("List name is required.")
    val existing = taskRepository.observeLists().firstOrNull().orEmpty()
      .firstOrNull { it.name.trim().equals(name, ignoreCase = true) }
    if (existing != null) {
      return ActionExecutionOutcome.Success("List \"${existing.name}\" already exists")
    }
    val kind = payload.firstNonBlank("kind")?.let { parseEnum<ListKind>(it) } ?: ListKind.TASK_LIST
    val viewMode = payload.firstNonBlank("viewMode")?.let { parseEnum<ListViewMode>(it) } ?: ListViewMode.LIST
    val colorHex = payload.firstNonBlank("colorHex")?.takeIf { it.startsWith("#") } ?: "#3B82F6"
    val iconName = payload.firstNonBlank("iconName") ?: "list"

    val list = TaskList(
      id = UUID.randomUUID().toString(),
      name = name,
      kind = kind,
      viewMode = viewMode,
      colorHex = colorHex,
      iconName = iconName
    )
    taskRepository.upsertList(list)
    return ActionExecutionOutcome.Success("Created list \"${list.name}\"")
  }

  private suspend fun handleStartFocus(payload: Map<String, String>): ActionExecutionOutcome {
    val minutes = (payload.firstNonBlank("durationMinutes", "minutes", "plannedMinutes")
      ?.toIntOrNull() ?: 25).coerceIn(1, 180)
    var taskId = payload.firstNonBlank("taskId")
    var taskTitle = payload.firstNonBlank("taskTitle", "title")
    if (taskId != null && taskTitle == null) {
      taskTitle = resolveTask(taskId = taskId, title = null)?.title
    } else if (taskId == null && taskTitle != null) {
      taskId = resolveTask(taskId = null, title = taskTitle)?.id
    }
    val mode = payload.firstNonBlank("mode")?.let { parseEnum<FocusMode>(it) }
    val soundscape = payload.firstNonBlank("soundscape")?.let { parseSoundscape(it) }
    val strictMode = payload.firstNonBlank("strictMode")?.toBooleanStrictOrNull()

    val runner = focusStartRunner
    if (runner != null) {
      runner(minutes, taskId, taskTitle, mode, soundscape, strictMode)
    } else {
      val controller = focusTimerController
        ?: return ActionExecutionOutcome.Failure("Focus timer is unavailable.")
      controller.configure(
        mode = mode ?: FocusMode.POMODORO,
        plannedMinutes = minutes,
        taskId = taskId,
        taskTitle = taskTitle,
        strictMode = strictMode
      )
      if (soundscape != null) {
        controller.setSoundscape(soundscape)
      }
      val ctx = context
      if (ctx != null) {
        startOrResumeSafely(controller, ctx)
      }
    }

    val suffix = if (!taskTitle.isNullOrBlank()) " on \"$taskTitle\"" else ""
    return ActionExecutionOutcome.Success(
      message = "Started ${minutes}m focus session$suffix",
      navigationTarget = AssistantNavigationTarget.Focus(autoStart = false)
    )
  }

  private fun handlePauseFocus(): ActionExecutionOutcome {
    val runner = focusPauseRunner
    if (runner != null) {
      runner()
    } else {
      val controller = focusTimerController
        ?: return ActionExecutionOutcome.Failure("Focus timer is unavailable.")
      controller.pause()
    }
    return ActionExecutionOutcome.Success("Paused focus timer")
  }

  private fun handleResumeFocus(): ActionExecutionOutcome {
    val runner = focusResumeRunner
    if (runner != null) {
      runner()
    } else {
      val controller = focusTimerController
        ?: return ActionExecutionOutcome.Failure("Focus timer is unavailable.")
      val ctx = context
        ?: return ActionExecutionOutcome.Failure("App context is unavailable to resume focus.")
      startOrResumeSafely(controller, ctx)
    }
    return ActionExecutionOutcome.Success(
      message = "Resumed focus timer",
      navigationTarget = AssistantNavigationTarget.Focus(autoStart = false)
    )
  }

  private fun handleStopFocus(payload: Map<String, String>): ActionExecutionOutcome {
    val wasCompleted = payload.firstNonBlank("wasCompleted")?.toBooleanStrictOrNull() ?: true
    val runner = focusStopRunner
    if (runner != null) {
      runner(wasCompleted)
    } else {
      val controller = focusTimerController
        ?: return ActionExecutionOutcome.Failure("Focus timer is unavailable.")
      val ctx = context
        ?: return ActionExecutionOutcome.Failure("App context is unavailable to stop focus.")
      try {
        controller.stopAndSave(ctx, wasCompleted = wasCompleted)
      } catch (_: SecurityException) {
        // Ignore foreground service stop failures in headless environments.
      } catch (_: IllegalStateException) {
        // Ignore foreground service stop failures in headless environments.
      }
    }
    return ActionExecutionOutcome.Success("Stopped focus session")
  }

  private suspend fun handleCreateHabit(payload: Map<String, String>): ActionExecutionOutcome {
    val name = payload.firstNonBlank("name", "title")?.trim()
      ?: return ActionExecutionOutcome.Failure("Habit name is required.")
    val section = payload.firstNonBlank("section")?.let { parseHabitSection(it) } ?: HabitSection.MORNING
    val colorHex = payload.firstNonBlank("colorHex")?.takeIf { it.startsWith("#") } ?: "#10B981"
    val iconName = payload.firstNonBlank("iconName") ?: "bolt"
    val quote = payload.firstNonBlank("motivationalQuote", "quote").orEmpty()
    val numericTarget = payload.firstNonBlank("numericTarget")?.toFloatOrNull()?.coerceAtLeast(1f) ?: 1f
    val numericUnit = payload.firstNonBlank("numericUnit").orEmpty()

    val habit = Habit(
      id = UUID.randomUUID().toString(),
      name = name,
      iconName = iconName,
      colorHex = colorHex,
      motivationalQuote = quote,
      section = section,
      numericTarget = numericTarget,
      numericUnit = numericUnit,
      createdAtMillis = nowMillis()
    )
    habitRepository.upsertHabit(habit)
    return ActionExecutionOutcome.Success("Created habit \"${habit.name}\"")
  }

  private suspend fun handleCheckInHabit(payload: Map<String, String>): ActionExecutionOutcome {
    val habit = resolveHabit(
      habitId = payload.firstNonBlank("habitId", "id"),
      name = payload.firstNonBlank("name", "habitName", "title")
    ) ?: return ActionExecutionOutcome.Failure("Could not find a matching habit to check in.")

    val now = nowMillis()
    val epochDay = payload.firstNonBlank("epochDay")?.toLongOrNull() ?: DayMath.todayEpochDay(nowMillis = now)
    val value = payload.firstNonBlank("value")?.toFloatOrNull()?.coerceAtLeast(0f) ?: habit.numericTarget
    val note = payload.firstNonBlank("note", "journalNote").orEmpty()

    habitRepository.recordCheckIn(
      HabitLog(
        id = "${habit.id}-$epochDay",
        habitId = habit.id,
        epochDay = epochDay,
        value = value,
        targetValue = habit.numericTarget,
        // A numeric habit is only complete once the target is reached; `|| value > 0f` marked an
        // "8 glasses of water" habit complete after one, inflating streaks.
        isCompleted = value >= habit.numericTarget.coerceAtLeast(1f),
        journalNote = note,
        loggedAtMillis = now
      )
    )
    return ActionExecutionOutcome.Success("Checked in \"${habit.name}\"")
  }

  private suspend fun handleArchiveHabit(payload: Map<String, String>): ActionExecutionOutcome {
    val habit = resolveHabit(
      habitId = payload.firstNonBlank("habitId", "id"),
      name = payload.firstNonBlank("name", "habitName", "title")
    ) ?: return ActionExecutionOutcome.Failure("Could not find a matching habit to archive.")

    habitRepository.archiveHabit(habit.id)
    return ActionExecutionOutcome.Success("Archived habit \"${habit.name}\"")
  }

  private suspend fun handleCreateCountdown(payload: Map<String, String>): ActionExecutionOutcome {
    val title = payload.firstNonBlank("title", "name")?.trim()
      ?: return ActionExecutionOutcome.Failure("Countdown title is required.")
    val targetMillis = payload.firstNonBlank("targetEpochMillis")?.toLongOrNull()
      ?: payload.firstNonBlank("targetDateIso", "dateIso", "date")
        ?.let { NyxAiResponseParser.parseIsoDateToUtcMillis(it) }
      ?: payload.firstNonBlank("daysFromNow")?.toIntOrNull()
        ?.let { nowMillis() + it * DAY_MILLIS }
      ?: return ActionExecutionOutcome.Failure("A valid target date is required for the countdown.")

    val mode = payload.firstNonBlank("mode")?.let { parseEnum<CountdownMode>(it) } ?: CountdownMode.COUNTDOWN
    val displayUnit = payload.firstNonBlank("displayUnit")
      ?.let { parseEnum<CountdownDisplayUnit>(it) }
      ?: CountdownDisplayUnit.DAYS
    val isPinned = payload.firstNonBlank("isPinned")?.toBooleanStrictOrNull() ?: false
    val isAnnualRecurring = payload.firstNonBlank("isAnnualRecurring")?.toBooleanStrictOrNull() ?: false
    val accentColorHex = payload.firstNonBlank("accentColorHex", "colorHex")?.takeIf { it.startsWith("#") } ?: "#F59E0B"
    val notes = payload.firstNonBlank("notes").orEmpty()

    val item = CountdownItem(
      id = UUID.randomUUID().toString(),
      title = title,
      targetEpochMillis = targetMillis,
      mode = mode,
      displayUnit = displayUnit,
      accentColorHex = accentColorHex,
      isAnnualRecurring = isAnnualRecurring,
      isPinned = isPinned,
      notes = notes
    )
    countdownRepository.upsertCountdown(item)
    return ActionExecutionOutcome.Success("Created countdown \"${item.title}\"")
  }

  private suspend fun handleDeleteCountdown(payload: Map<String, String>): ActionExecutionOutcome {
    val countdown = resolveCountdown(
      countdownId = payload.firstNonBlank("countdownId", "id"),
      title = payload.firstNonBlank("title", "name")
    ) ?: return ActionExecutionOutcome.Failure("Could not find a matching countdown to delete.")

    countdownRepository.deleteCountdown(countdown.id)
    return ActionExecutionOutcome.Success("Deleted countdown \"${countdown.title}\"")
  }

  private suspend fun handleUpdatePreference(payload: Map<String, String>): ActionExecutionOutcome {
    val updates = LinkedHashMap<String, String>()
    val singleKey = payload.firstNonBlank("key")
    val singleValue = payload["value"]?.trim()
    if (singleKey != null && singleValue != null) {
      updates[singleKey] = singleValue
    }
    payload.forEach { (key, value) ->
      if (key != "key" && key != "value") {
        updates[key] = value.trim()
      }
    }

    // Diff against the current snapshot first, then write. Mutating a shared list inside the
    // DataStore transform duplicated entries whenever DataStore retried the transform.
    val appliedChanges = mutableListOf<String>()
    val currentPrefs = preferencesRepository.preferences.firstOrNull() ?: UserPreferences()
    applyPreferenceUpdates(currentPrefs, updates, appliedChanges)
    if (appliedChanges.isEmpty()) {
      return ActionExecutionOutcome.Failure("No valid preference setting was provided.")
    }
    preferencesRepository.updatePreferences { current ->
      applyPreferenceUpdates(current, updates, mutableListOf())
    }
    return ActionExecutionOutcome.Success("Updated preferences: ${appliedChanges.joinToString(", ")}")
  }

  private fun applyPreferenceUpdates(
    current: UserPreferences,
    updates: Map<String, String>,
    appliedChanges: MutableList<String>
  ): UserPreferences {
    var next = current
    updates.forEach { (rawKey, rawVal) ->
      when (rawKey.lowercase(Locale.US)) {
        "thememode", "theme" -> parseEnum<AppThemeMode>(rawVal)?.let {
          next = next.copy(themeMode = it)
          appliedChanges.add("theme = ${it.displayName}")
        }
        "accentpalette", "accent" -> parseEnum<AccentPalette>(rawVal)?.let {
          next = next.copy(accentPalette = it)
          appliedChanges.add("accent = ${it.displayName}")
        }
        "usedynamiccolor", "dynamiccolor" -> rawVal.toBooleanStrictOrNull()?.let {
          next = next.copy(useDynamicColor = it)
          appliedChanges.add("dynamic color = $it")
        }
        "translucentsurfaces", "glassmorphism" -> rawVal.toBooleanStrictOrNull()?.let {
          next = next.copy(translucentSurfaces = it)
          appliedChanges.add("translucent surfaces = $it")
        }
        "biometriclockenabled", "biometriclock" -> rawVal.toBooleanStrictOrNull()?.let {
          next = next.copy(biometricLockEnabled = it)
          appliedChanges.add("biometric lock = $it")
        }
        "quickaddnotificationenabled", "quickaddnotification" -> rawVal.toBooleanStrictOrNull()?.let {
          next = next.copy(quickAddNotificationEnabled = it)
          appliedChanges.add("quick-add notification = $it")
        }
        "morningbriefingminutes" -> {
          val mins = if (rawVal.equals("off", true) || rawVal.equals("null", true) || rawVal.isEmpty()) {
            null
          } else {
            rawVal.toIntOrNull()?.coerceIn(0, 1439)
          }
          if (mins != null || rawVal.equals("off", true) || rawVal.equals("null", true) || rawVal.isEmpty()) {
            next = next.copy(morningBriefingMinutes = mins)
            appliedChanges.add("morning briefing = ${mins?.toString() ?: "off"}")
          }
        }
        "eveningbriefingminutes" -> {
          val mins = if (rawVal.equals("off", true) || rawVal.equals("null", true) || rawVal.isEmpty()) {
            null
          } else {
            rawVal.toIntOrNull()?.coerceIn(0, 1439)
          }
          if (mins != null || rawVal.equals("off", true) || rawVal.equals("null", true) || rawVal.isEmpty()) {
            next = next.copy(eveningBriefingMinutes = mins)
            appliedChanges.add("evening briefing = ${mins?.toString() ?: "off"}")
          }
        }
      }
    }
    return next
  }

  private fun handleNavigate(payload: Map<String, String>): ActionExecutionOutcome {
    val destination = payload.firstNonBlank("destination", "target", "screen", "route")
      ?.lowercase(Locale.US)
      ?: return ActionExecutionOutcome.Failure("Navigation destination is required.")

    val target: AssistantNavigationTarget = when (destination) {
      "tasks", "inbox", "today", "list", "lists" -> AssistantNavigationTarget.Tasks
      "calendar", "schedule" -> AssistantNavigationTarget.Calendar
      "matrix", "eisenhower" -> AssistantNavigationTarget.Matrix
      "focus", "timer", "pomodoro" ->
        AssistantNavigationTarget.Focus(autoStart = payload["autoStart"]?.toBooleanStrictOrNull() ?: false)
      "habits", "habit" -> AssistantNavigationTarget.Habits
      "countdown", "countdowns" -> AssistantNavigationTarget.Countdown
      "analytics", "stats", "insights" -> AssistantNavigationTarget.Analytics
      "search" -> AssistantNavigationTarget.Search(query = payload.firstNonBlank("query"))
      "widgets", "widget" -> AssistantNavigationTarget.Widgets
      "settings", "preferences" -> AssistantNavigationTarget.Settings
      else -> return ActionExecutionOutcome.Failure("Unknown destination \"$destination\".")
    }
    val label = destination.replaceFirstChar { it.uppercase(Locale.US) }
    return ActionExecutionOutcome.Success(
      message = "Opening $label",
      navigationTarget = target
    )
  }

  private suspend fun handleSyncCalendars(): ActionExecutionOutcome {
    val runner = calendarSyncRunner
    if (runner != null) {
      val count = runner()
      return ActionExecutionOutcome.Success("Synced $count calendar event(s)")
    }
    val repo = calendarRepository
      ?: return ActionExecutionOutcome.Failure("Calendar sync is unavailable.")
    repo.syncExternalCalendars(CalendarViewMode.MONTHLY)
    val result = repo.observeMergedEvents(0L, Long.MAX_VALUE).firstOrNull()
    val mergedCount = result?.mergedEvents?.size ?: 0
    val suppressedCount = result?.suppressedCount ?: 0
    val msg = if (suppressedCount > 0) {
      "Calendars synced: $mergedCount events ($suppressedCount duplicates merged)"
    } else {
      "Calendars synced: $mergedCount events"
    }
    return ActionExecutionOutcome.Success(msg)
  }

  private suspend fun handlePromoteEventToTask(payload: Map<String, String>): ActionExecutionOutcome {
    val repo = calendarRepository
      ?: return ActionExecutionOutcome.Failure("Calendar repository is unavailable.")
    val event = resolveCalendarEvent(
      eventId = payload.firstNonBlank("eventId", "id"),
      title = payload.firstNonBlank("title", "eventTitle")
    ) ?: return ActionExecutionOutcome.Failure("Could not find a matching calendar event to promote.")

    if (event.linkedTaskId != null) {
      return ActionExecutionOutcome.Success("\"${event.title}\" is already linked to a task")
    }

    val taskId = UUID.randomUUID().toString()
    val notesParts = buildList {
      if (event.location.isNotBlank()) add("Location: ${event.location}")
      event.conferenceUrl?.takeIf { it.isNotBlank() }?.let { add("Meeting link: $it") }
      if (event.description.isNotBlank()) add(event.description.trim())
    }
    val duration = if (event.isAllDay) null else {
      ((event.endMillis - event.startMillis) / 60_000L).toInt().coerceAtLeast(15)
    }
    val task = TaskItem(
      id = taskId,
      title = event.title,
      markdownBody = notesParts.joinToString("\n\n"),
      status = TaskStatus.ACTIVE,
      startMillis = event.startMillis,
      dueMillis = event.endMillis,
      durationMinutes = duration,
      isAllDay = event.isAllDay,
      createdAtMillis = nowMillis()
    )
    taskRepository.upsertTask(task)
    repo.linkEventToTask(event.id, taskId)
    return ActionExecutionOutcome.Success("Promoted \"${event.title}\" to a task")
  }

  private suspend fun handleCreateCalendarEvent(payload: Map<String, String>): ActionExecutionOutcome {
    val repo = calendarRepository
      ?: return ActionExecutionOutcome.Failure("Calendar repository is unavailable.")
    val title = payload.firstNonBlank("title", "name")?.trim()
      ?: return ActionExecutionOutcome.Failure("Event title is required.")

    val accountId = LOCAL_EVENTS_ACCOUNT_ID
    val existingAccounts = repo.observeExternalAccounts().firstOrNull().orEmpty()
    if (existingAccounts.none { it.id == accountId }) {
      repo.upsertAccount(
        ExternalCalendarAccount(
          id = accountId,
          providerType = CalendarProviderType.LOCAL_ANDROID_PROVIDER,
          displayName = "Nyx Events",
          accountIdentifier = accountId,
          colorHex = "#F59E0B",
          isTwoWaySync = false,
          isEnabled = true,
          lastSyncedMillis = nowMillis()
        )
      )
    }

    val isAllDay = payload.firstNonBlank("isAllDay")?.toBooleanStrictOrNull() ?: false
    val durationMinutes = (payload.firstNonBlank("durationMinutes", "minutes")?.toIntOrNull() ?: 60)
      .coerceIn(15, 720)
    val explicitStart = payload.firstNonBlank("startMillis")?.toLongOrNull()
    val explicitEnd = payload.firstNonBlank("endMillis")?.toLongOrNull()
    val baseDayMillis = payload.firstNonBlank("dateIso", "date")
      ?.let { NyxAiResponseParser.parseIsoDateToUtcMillis(it) }
      ?: FilterEvaluator.startOfDay(nowMillis())
    val startHour = (payload.firstNonBlank("startHour", "hour")?.toIntOrNull() ?: 10).coerceIn(0, 23)

    val startMillis: Long
    val endMillis: Long
    when {
      explicitStart != null -> {
        startMillis = explicitStart
        endMillis = explicitEnd?.takeIf { it > explicitStart }
          ?: if (isAllDay) FilterEvaluator.endOfDay(explicitStart) else explicitStart + durationMinutes * 60_000L
      }
      isAllDay -> {
        startMillis = FilterEvaluator.startOfDay(baseDayMillis)
        endMillis = FilterEvaluator.endOfDay(baseDayMillis)
      }
      else -> {
        val cal = Calendar.getInstance().apply {
          timeInMillis = FilterEvaluator.startOfDay(baseDayMillis)
          set(Calendar.HOUR_OF_DAY, startHour)
          set(Calendar.MINUTE, 0)
          set(Calendar.SECOND, 0)
          set(Calendar.MILLISECOND, 0)
        }
        startMillis = cal.timeInMillis
        endMillis = explicitEnd?.takeIf { it > startMillis } ?: (startMillis + durationMinutes * 60_000L)
      }
    }

    val location = payload.firstNonBlank("location").orEmpty()
    val description = payload.firstNonBlank("description", "notes").orEmpty()
    val classified = CalendarEventClassifier.classify(
      title = title,
      description = description,
      location = location,
      isAllDay = isAllDay
    )
    val category = payload.firstNonBlank("category")?.let { parseEnum<CalendarEventCategory>(it) }
      ?: classified.category
    val eventId = "local_evt_${UUID.randomUUID()}"
    repo.upsertEvents(
      listOf(
        ExternalCalendarEvent(
          id = eventId,
          accountId = accountId,
          externalEventId = eventId,
          title = title,
          description = description,
          location = location,
          startMillis = startMillis,
          endMillis = endMillis,
          isAllDay = isAllDay,
          colorHex = "#F59E0B",
          isReadOnly = false,
          conferenceUrl = classified.conferenceUrl,
          category = category,
          responseStatus = CalendarResponseStatus.ACCEPTED,
          availability = CalendarAvailability.BUSY,
          isActionableCandidate = category == CalendarEventCategory.REMINDER_OR_DEADLINE ||
            classified.isActionableCandidate,
          updatedAtMillis = nowMillis()
        )
      )
    )
    return ActionExecutionOutcome.Success("Added event \"$title\"")
  }

  private suspend fun handleTimeBlockTask(payload: Map<String, String>): ActionExecutionOutcome {
    val task = resolveTask(
      taskId = payload.firstNonBlank("taskId", "id"),
      title = payload.firstNonBlank("title", "taskTitle")
    ) ?: return ActionExecutionOutcome.Failure("Could not find a matching task to time-block.")

    val durationMinutes = (payload.firstNonBlank("durationMinutes", "minutes")?.toIntOrNull()
      ?: task.durationMinutes
      ?: 60).coerceIn(15, 480)
    val explicitStart = payload.firstNonBlank("startMillis")?.toLongOrNull()
    val explicitEnd = payload.firstNonBlank("endMillis")?.toLongOrNull()
    val startMillis = if (explicitStart != null) {
      explicitStart
    } else {
      val baseDay = payload.firstNonBlank("dateIso", "date")
        ?.let { NyxAiResponseParser.parseIsoDateToUtcMillis(it) }
        ?: FilterEvaluator.startOfDay(nowMillis())
      val startHour = (payload.firstNonBlank("startHour", "hour")?.toIntOrNull() ?: 9).coerceIn(0, 23)
      Calendar.getInstance().apply {
        timeInMillis = FilterEvaluator.startOfDay(baseDay)
        set(Calendar.HOUR_OF_DAY, startHour)
        set(Calendar.MINUTE, 0)
        set(Calendar.SECOND, 0)
        set(Calendar.MILLISECOND, 0)
      }.timeInMillis
    }
    val endMillis = explicitEnd?.takeIf { it > startMillis } ?: (startMillis + durationMinutes * 60_000L)

    taskRepository.upsertTask(
      task.copy(
        startMillis = startMillis,
        dueMillis = endMillis,
        durationMinutes = durationMinutes,
        isAllDay = false
      )
    )
    mirrorTaskScheduleToLinkedEvents(
      taskId = task.id,
      startMillis = startMillis,
      endMillis = endMillis,
      isAllDay = false,
      title = task.title
    )
    return ActionExecutionOutcome.Success("Time-blocked \"${task.title}\" (${durationMinutes}m)")
  }

  private suspend fun mirrorTaskScheduleToLinkedEvents(
    taskId: String,
    startMillis: Long,
    endMillis: Long,
    isAllDay: Boolean,
    title: String
  ) {
    val repo = calendarRepository ?: return
    val linked = repo.observeExternalEvents(0L, Long.MAX_VALUE)
      .firstOrNull()
      .orEmpty()
      .filter { it.linkedTaskId == taskId }
    if (linked.isNotEmpty()) {
      val now = nowMillis()
      repo.upsertEvents(
        linked.map { ev ->
          ev.copy(
            title = title,
            startMillis = startMillis,
            endMillis = endMillis,
            isAllDay = isAllDay,
            updatedAtMillis = now
          )
        }
      )
    }
  }

  private suspend fun handleToggleCalendarAccount(payload: Map<String, String>): ActionExecutionOutcome {
    val repo = calendarRepository
      ?: return ActionExecutionOutcome.Failure("Calendar repository is unavailable.")
    val accounts = repo.observeExternalAccounts().firstOrNull().orEmpty()
    val accountId = payload.firstNonBlank("accountId", "id")
    val displayName = payload.firstNonBlank("displayName", "name")
    val email = payload.firstNonBlank("accountEmail", "email")

    val account = when {
      accountId != null -> accounts.firstOrNull { it.id == accountId }
      email != null -> accounts.firstOrNull {
        it.accountEmail?.equals(email, ignoreCase = true) == true ||
          it.accountIdentifier.equals(email, ignoreCase = true)
      }
      displayName != null -> {
        val needle = displayName.lowercase(Locale.US)
        accounts.firstOrNull { it.displayName.trim().lowercase(Locale.US) == needle }
          ?: accounts.firstOrNull { it.displayName.trim().lowercase(Locale.US).contains(needle) }
      }
      else -> null
    } ?: return ActionExecutionOutcome.Failure("Could not find a matching calendar account.")

    val enabled = payload.firstNonBlank("enabled")?.toBooleanStrictOrNull() ?: !account.isEnabled
    repo.setAccountEnabled(account.id, enabled)
    val stateLabel = if (enabled) "Enabled" else "Disabled"
    return ActionExecutionOutcome.Success("$stateLabel calendar \"${account.displayName}\"")
  }

  private suspend fun resolveCalendarEvent(eventId: String?, title: String?): ExternalCalendarEvent? {
    val repo = calendarRepository ?: return null
    val events = repo.observeExternalEvents(0L, Long.MAX_VALUE).firstOrNull().orEmpty()
    if (!eventId.isNullOrBlank()) {
      events.firstOrNull { it.id == eventId }?.let { return it }
    }
    if (!title.isNullOrBlank()) {
      val needle = title.trim().lowercase(Locale.US)
      events.firstOrNull { it.title.trim().lowercase(Locale.US) == needle }?.let { return it }
      events.firstOrNull { it.title.trim().lowercase(Locale.US).contains(needle) }?.let { return it }
    }
    return null
  }

  private suspend fun resolveTask(taskId: String?, title: String?): TaskItem? {
    val allTasks = taskRepository.observeSmartList(SmartListType.ALL, nowMillis()).firstOrNull().orEmpty()
    if (!taskId.isNullOrBlank()) {
      allTasks.firstOrNull { it.id == taskId }?.let { return it }
      taskRepository.observeTaskById(taskId).firstOrNull()?.let { return it }
    }
    if (!title.isNullOrBlank()) {
      val needle = title.trim().lowercase(Locale.US)
      allTasks.firstOrNull { it.title.trim().lowercase(Locale.US) == needle }?.let { return it }
      allTasks.firstOrNull { it.title.trim().lowercase(Locale.US).contains(needle) }?.let { return it }
    }
    return null
  }

  private suspend fun resolveHabit(habitId: String?, name: String?): Habit? {
    val habits = habitRepository.observeActiveHabits().firstOrNull().orEmpty()
    if (!habitId.isNullOrBlank()) {
      habits.firstOrNull { it.id == habitId }?.let { return it }
    }
    if (!name.isNullOrBlank()) {
      val needle = name.trim().lowercase(Locale.US)
      habits.firstOrNull { it.name.trim().lowercase(Locale.US) == needle }?.let { return it }
      habits.firstOrNull { it.name.trim().lowercase(Locale.US).contains(needle) }?.let { return it }
    }
    return null
  }

  private suspend fun resolveCountdown(countdownId: String?, title: String?): CountdownItem? {
    val countdowns = countdownRepository.observeCountdowns().firstOrNull().orEmpty()
    if (!countdownId.isNullOrBlank()) {
      countdowns.firstOrNull { it.id == countdownId }?.let { return it }
    }
    if (!title.isNullOrBlank()) {
      val needle = title.trim().lowercase(Locale.US)
      countdowns.firstOrNull { it.title.trim().lowercase(Locale.US) == needle }?.let { return it }
      countdowns.firstOrNull { it.title.trim().lowercase(Locale.US).contains(needle) }?.let { return it }
    }
    return null
  }

  private fun startOrResumeSafely(controller: FocusTimerController, ctx: Context) {
    try {
      controller.startOrResume(ctx)
    } catch (_: SecurityException) {
      // Ignore foreground service start restrictions in headless/Robolectric environments.
    } catch (_: IllegalStateException) {
      // Ignore foreground service start restrictions in headless/Robolectric environments.
    }
  }

  private fun Map<String, String>.firstNonBlank(vararg keys: String): String? {
    for (key in keys) {
      val value = this[key]?.trim()
      if (!value.isNullOrEmpty()) return value
    }
    return null
  }

  private fun parseHabitSection(raw: String): HabitSection {
    val normalized = raw.trim().uppercase(Locale.US)
    if (normalized == "ANYTIME" || normalized == "OTHER") return HabitSection.OTHERS
    return parseEnum<HabitSection>(normalized) ?: HabitSection.MORNING
  }

  private fun parseSoundscape(raw: String): AmbientSoundscape? {
    val normalized = raw.trim().uppercase(Locale.US).replace('-', '_').replace(' ', '_')
    if (normalized == "OFF") return AmbientSoundscape.NONE
    return parseEnum<AmbientSoundscape>(normalized)
  }

  private inline fun <reified E : Enum<E>> parseEnum(raw: String): E? {
    val normalized = raw.trim().uppercase(Locale.US).replace('-', '_').replace(' ', '_')
    return enumValues<E>().firstOrNull { it.name == normalized }
  }

  companion object {
    private const val DAY_MILLIS = 86_400_000L
    const val LOCAL_EVENTS_ACCOUNT_ID = "nyx_local_events"
  }
}
