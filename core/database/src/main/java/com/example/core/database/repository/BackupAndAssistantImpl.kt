package com.example.core.database.repository

import com.example.core.database.dao.CountdownDao
import com.example.core.database.dao.FilterMatrixDao
import com.example.core.database.dao.FocusDao
import com.example.core.database.dao.HabitDao
import com.example.core.database.dao.TaskDao
import com.example.core.database.mapper.toDomain
import com.example.core.domain.engine.NaturalLanguageTaskParser
import com.example.core.domain.model.CountdownItem
import com.example.core.domain.model.FocusSession
import com.example.core.domain.model.Folder
import com.example.core.domain.model.Habit
import com.example.core.domain.model.TaskItem
import com.example.core.domain.model.TaskList
import com.example.core.domain.model.TaskPriority
import com.example.core.domain.model.TaskStatus
import com.example.core.domain.repository.AiProductivityAssistant
import com.example.core.domain.repository.BackupRepository
import com.example.core.domain.repository.CountdownRepository
import com.example.core.domain.repository.FocusRepository
import com.example.core.domain.repository.HabitRepository
import com.example.core.domain.repository.TaskRepository
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

@Serializable
data class DaycraftBackupSnapshot(
  val schemaVersion: Int = 1,
  val exportedAtMillis: Long = System.currentTimeMillis(),
  val folders: List<Folder> = emptyList(),
  val lists: List<TaskList> = emptyList(),
  val tasks: List<TaskItem> = emptyList(),
  val habits: List<Habit> = emptyList(),
  val focusSessions: List<FocusSession> = emptyList(),
  val countdowns: List<CountdownItem> = emptyList()
)

@Singleton
class BackupRepositoryImpl @Inject constructor(
  private val taskDao: TaskDao,
  private val habitDao: HabitDao,
  private val focusDao: FocusDao,
  private val countdownDao: CountdownDao,
  private val filterMatrixDao: FilterMatrixDao,
  private val taskRepository: TaskRepository,
  private val habitRepository: HabitRepository,
  private val focusRepository: FocusRepository,
  private val countdownRepository: CountdownRepository
) : BackupRepository {

  private val json = Json {
    prettyPrint = true
    ignoreUnknownKeys = true
    encodeDefaults = true
  }

  override suspend fun exportJson(): Result<String> = runCatching {
    val active = taskDao.observeAllActiveTasks().firstOrNull().orEmpty().map { it.toDomain() }
    val completed = taskDao.observeTasksByStatus(TaskStatus.COMPLETED).firstOrNull().orEmpty().map { it.toDomain() }
    val snapshot = DaycraftBackupSnapshot(
      folders = taskDao.observeFolders().firstOrNull().orEmpty().map { it.toDomain() },
      lists = taskDao.observeLists().firstOrNull().orEmpty().map { it.toDomain() },
      tasks = (active + completed).distinctBy { it.id },
      habits = habitDao.observeAllHabits().firstOrNull().orEmpty().map { it.toDomain() },
      focusSessions = focusDao.observeSessionsInRange(0L, Long.MAX_VALUE).firstOrNull().orEmpty().map { it.toDomain() },
      countdowns = countdownDao.observeCountdowns().firstOrNull().orEmpty().map { it.toDomain() }
    )
    json.encodeToString(snapshot)
  }

  override suspend fun exportCsv(): Result<String> = runCatching {
    val active = taskDao.observeAllActiveTasks().firstOrNull().orEmpty().map { it.toDomain() }
    val completed = taskDao.observeTasksByStatus(TaskStatus.COMPLETED).firstOrNull().orEmpty().map { it.toDomain() }
    val allTasks = (active + completed).distinctBy { it.id }
    val fmt = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US)
    buildString {
      appendLine("id,title,status,priority,due_date,is_note,tags,estimated_pomodoros")
      allTasks.forEach { t ->
        val safeTitle = "\"" + t.title.replace("\"", "\"\"") + "\""
        val due = t.dueMillis?.let { fmt.format(Date(it)) } ?: ""
        val tags = "\"" + t.tags.joinToString(";") { it.name } + "\""
        appendLine("${t.id},$safeTitle,${t.status.name},${t.priority.name},$due,${t.isNote},$tags,${t.estimatedPomodoros}")
      }
    }
  }

  override suspend fun exportICal(): Result<String> = runCatching {
    val active = taskDao.observeAllActiveTasks().firstOrNull().orEmpty().map { it.toDomain() }
    val countdowns = countdownDao.observeCountdowns().firstOrNull().orEmpty().map { it.toDomain() }
    val utcFmt = SimpleDateFormat("yyyyMMdd'T'HHmmss'Z'", Locale.US).apply {
      timeZone = TimeZone.getTimeZone("UTC")
    }
    buildString {
      appendLine("BEGIN:VCALENDAR")
      appendLine("VERSION:2.0")
      appendLine("PRODID:-//Daycraft//Personal Productivity Suite//EN")
      active.filter { it.dueMillis != null }.forEach { task ->
        val start = task.startMillis ?: task.dueMillis!!
        val end = task.dueMillis!! + ((task.durationMinutes ?: 30) * 60_000L)
        appendLine("BEGIN:VEVENT")
        appendLine("UID:${task.id}@daycraft.app")
        appendLine("DTSTAMP:${utcFmt.format(Date())}")
        appendLine("DTSTART:${utcFmt.format(Date(start))}")
        appendLine("DTEND:${utcFmt.format(Date(end))}")
        appendLine("SUMMARY:${task.title.replace("\n", " ")}")
        if (task.markdownBody.isNotBlank()) {
          appendLine("DESCRIPTION:${task.markdownBody.replace("\n", "\\n")}")
        }
        appendLine("END:VEVENT")
      }
      countdowns.forEach { cd ->
        appendLine("BEGIN:VEVENT")
        appendLine("UID:${cd.id}@daycraft.app")
        appendLine("DTSTAMP:${utcFmt.format(Date())}")
        appendLine("DTSTART:${utcFmt.format(Date(cd.targetEpochMillis))}")
        appendLine("SUMMARY:Countdown: ${cd.title}")
        appendLine("END:VEVENT")
      }
      appendLine("END:VCALENDAR")
    }
  }

  override suspend fun importJson(jsonPayload: String): Result<Unit> = runCatching {
    val snapshot = json.decodeFromString<DaycraftBackupSnapshot>(jsonPayload)
    snapshot.folders.forEach { taskRepository.upsertFolder(it) }
    snapshot.lists.forEach { taskRepository.upsertList(it) }
    snapshot.tasks.forEach { taskRepository.upsertTask(it) }
    snapshot.habits.forEach { habitRepository.upsertHabit(it) }
    snapshot.focusSessions.forEach { focusRepository.upsertSession(it) }
    snapshot.countdowns.forEach { countdownRepository.upsertCountdown(it) }
  }
}

/**
 * Offline-first deterministic implementation of [AiProductivityAssistant] so Daycraft
 * works 100% offline with zero external dependency while keeping a clean pluggable
 * interface ready to bind a cloud LLM provider (e.g. Firebase AI Logic).
 */
@Singleton
class LocalProductivityAssistant @Inject constructor(
  private val nlpParser: NaturalLanguageTaskParser
) : AiProductivityAssistant {

  override suspend fun breakDownProject(goalPrompt: String): Result<List<String>> = runCatching {
    val clean = goalPrompt.trim()
    require(clean.isNotEmpty()) { "Please describe a project or goal to break down." }
    listOf(
      "Define success criteria and deliverables for \"$clean\"",
      "Research constraints, tools, and dependencies for $clean",
      "Draft outline / first milestone plan for $clean",
      "Execute core build block (2 Pomodoros) on $clean",
      "Review progress, resolve blockers, and refine $clean",
      "Final QA check and ship/archive $clean"
    )
  }

  override suspend fun recommendDailySchedule(
    tasks: List<TaskItem>,
    habits: List<Habit>,
    recentFocusMinutes: Int
  ): Result<String> = runCatching {
    val active = tasks.filter { it.status == TaskStatus.ACTIVE && !it.isNote }
    val highPriority = active.filter { it.priority == TaskPriority.HIGH }.take(3)
    val mediumPriority = active.filter { it.priority == TaskPriority.MEDIUM }.take(3)
    val morningHabits = habits.filter { !it.isArchived }.take(3)

    buildString {
      appendLine("### Daycraft Daily Focus Plan")
      appendLine()
      appendLine("**Recent Focus Velocity:** ${recentFocusMinutes}m logged")
      appendLine()
      if (morningHabits.isNotEmpty()) {
        appendLine("**1. Morning Anchor Habits (08:00 – 08:45)**")
        morningHabits.forEach { appendLine("- ${it.name} (Streak: ${it.currentStreak}d)") }
        appendLine()
      }
      if (highPriority.isNotEmpty()) {
        appendLine("**2. Deep Work Block (09:00 – 11:30)**")
        highPriority.forEach { appendLine("- [HIGH] ${it.title} (suggested: 2 Pomodoros)") }
        appendLine()
      }
      if (mediumPriority.isNotEmpty()) {
        appendLine("**3. Afternoon Execution (13:30 – 16:00)**")
        mediumPriority.forEach { appendLine("- [MED] ${it.title}") }
        appendLine()
      }
      if (highPriority.isEmpty() && mediumPriority.isEmpty()) {
        appendLine("Your priority queue is light today — ideal window for strategic planning, habits, or clearing inbox items.")
      }
    }
  }

  override suspend fun extractTasksFromTranscript(transcript: String): Result<List<TaskItem>> = runCatching {
    val segments = transcript
      .split(Regex("""(?i)\b(?:and also|also|then|next)\b|[.;\n]+"""))
      .map { it.trim() }
      .filter { it.length >= 3 }

    val effectiveSegments = segments.ifEmpty { listOf(transcript.trim()).filter { it.isNotEmpty() } }
    effectiveSegments.map { segment ->
      val parsed = nlpParser.parse(segment)
      TaskItem(
        id = UUID.randomUUID().toString(),
        title = parsed.cleanTitle,
        startMillis = parsed.startMillis,
        dueMillis = parsed.dueMillis,
        durationMinutes = parsed.durationMinutes,
        isAllDay = parsed.isAllDay,
        priority = parsed.priority,
        recurrenceRule = parsed.recurrenceRule
      )
    }
  }
}
