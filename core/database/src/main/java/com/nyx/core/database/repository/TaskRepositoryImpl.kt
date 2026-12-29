package com.nyx.core.database.repository

import androidx.room.withTransaction
import com.nyx.core.database.NyxDatabase
import com.nyx.core.database.dao.TaskDao
import com.nyx.core.database.entity.ChecklistItemEntity
import com.nyx.core.database.entity.SyncColumns
import com.nyx.core.database.entity.TagEntity
import com.nyx.core.database.entity.TaskReminderEntity
import com.nyx.core.database.entity.TaskSectionEntity
import com.nyx.core.database.entity.TaskTagCrossRef
import com.nyx.core.database.entity.TaskTemplateEntity
import com.nyx.core.database.mapper.toDomain
import com.nyx.core.database.mapper.toEntity
import com.nyx.core.domain.engine.DayMath
import com.nyx.core.domain.engine.FilterEvaluator
import com.nyx.core.domain.engine.RecurrenceCalculator
import com.nyx.core.domain.model.Folder
import com.nyx.core.domain.model.SmartListType
import com.nyx.core.domain.model.Tag
import com.nyx.core.domain.model.TaskItem
import com.nyx.core.domain.model.TaskList
import com.nyx.core.domain.model.TaskSection
import com.nyx.core.domain.model.TaskStatus
import com.nyx.core.domain.model.TaskTemplate
import com.nyx.core.domain.repository.TaskRepository
import com.nyx.core.domain.repository.WidgetRefreshNotifier
import com.nyx.core.domain.scheduling.AlarmScheduling
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class TaskRepositoryImpl @Inject constructor(
  private val taskDao: TaskDao,
  private val database: NyxDatabase,
  private val recurrenceCalculator: RecurrenceCalculator,
  private val widgetRefreshNotifier: WidgetRefreshNotifier,
  private val alarmScheduling: AlarmScheduling
) : TaskRepository {

  override fun observeFolders(): Flow<List<Folder>> =
    taskDao.observeFolders().map { list -> list.map { it.toDomain() } }

  override fun observeLists(): Flow<List<TaskList>> =
    taskDao.observeLists().map { list -> list.map { it.toDomain() } }

  override fun observeSections(listId: String): Flow<List<TaskSection>> =
    taskDao.observeSections(listId).map { list -> list.map { it.toDomain() } }

  override fun observeTags(): Flow<List<Tag>> =
    taskDao.observeTags().map { list -> list.map { it.toDomain() } }

  override fun observeTasksByList(listId: String): Flow<List<TaskItem>> =
    taskDao.observeTasksByList(listId).map { list -> list.map { it.toDomain() } }

  override fun observeSmartList(type: SmartListType, nowMillis: Long): Flow<List<TaskItem>> {
    val endOfToday = FilterEvaluator.endOfDay(nowMillis)
    // Day windows come from local calendar days, not `endOfToday + 24h`: a literal 24 hours is an
    // hour off across every DST transition.
    val todayEpochDay = DayMath.epochDay(nowMillis)
    val tomorrowStart = DayMath.startOfEpochDay(todayEpochDay + 1)
    val tomorrowEnd = DayMath.endOfEpochDay(todayEpochDay + 1)
    val nextWeekEnd = DayMath.endOfEpochDay(todayEpochDay + 7)
    return when (type) {
      SmartListType.INBOX -> taskDao.observeInboxTasks()
      SmartListType.TODAY -> taskDao.observeTasksDueThrough(endOfToday)
      SmartListType.TOMORROW -> taskDao.observeTasksInRange(tomorrowStart, tomorrowEnd)
      SmartListType.NEXT_7_DAYS -> taskDao.observeTasksDueThrough(nextWeekEnd)
      SmartListType.ALL -> taskDao.observeAllActiveTasks()
      SmartListType.ASSIGNED_TO_ME -> taskDao.observeAllActiveTasks().map { list ->
        list.filter { !it.task.assigneeId.isNullOrBlank() }
      }
      SmartListType.COMPLETED -> taskDao.observeTasksByStatus(TaskStatus.COMPLETED)
      SmartListType.TRASH -> taskDao.observeTasksByStatus(TaskStatus.TRASHED)
      SmartListType.SUMMARY -> taskDao.observeTasksByStatus(TaskStatus.COMPLETED)
    }.map { list -> list.map { it.toDomain() } }
  }

  override fun observeSubtasks(parentTaskId: String): Flow<List<TaskItem>> =
    taskDao.observeSubtasks(parentTaskId).map { list -> list.map { it.toDomain() } }

  override fun observeTaskById(taskId: String): Flow<TaskItem?> =
    taskDao.observeTaskById(taskId).map { it?.toDomain() }

  override fun searchTasks(query: String): Flow<List<TaskItem>> {
    // FTS4 MATCH syntax is brittle: a bare `"` or a trailing operator makes SQLite throw inside
    // the Flow, which then crashes the collector. Quote every token instead of interpolating raw
    // input.
    val tokens = query.trim()
      .split(WHITESPACE_REGEX)
      .map { token -> token.replace("\"", "").trim() }
      .filter { token -> token.isNotEmpty() }
    if (tokens.isEmpty()) return flowOf(emptyList())
    val matchExpression = tokens.joinToString(" ") { token -> "\"$token\"*" }
    return taskDao.searchTasksFts(matchExpression).map { list -> list.map { it.toDomain() } }
  }

  override fun observeTemplates(): Flow<List<TaskTemplate>> =
    taskDao.observeTemplates().map { list -> list.map { it.toDomain() } }

  override suspend fun upsertFolder(folder: Folder) {
    taskDao.upsertFolder(folder.toEntity())
    widgetRefreshNotifier.notifyDataChanged("TASKS")
  }

  override suspend fun upsertList(list: TaskList) {
    taskDao.upsertList(list.toEntity())
    widgetRefreshNotifier.notifyDataChanged("TASKS")
  }

  override suspend fun upsertSection(section: TaskSection) {
    taskDao.upsertSection(
      TaskSectionEntity(
        id = section.id,
        listId = section.listId,
        title = section.title,
        isCollapsed = section.isCollapsed,
        sortOrder = section.sortOrder,
        sync = SyncColumns.fromDomain(section.sync)
      )
    )
    widgetRefreshNotifier.notifyDataChanged("TASKS")
  }

  override suspend fun upsertTag(tag: Tag) {
    taskDao.upsertTag(
      TagEntity(
        id = tag.id,
        name = tag.name,
        parentTagId = tag.parentTagId,
        colorHex = tag.colorHex,
        sortOrder = tag.sortOrder,
        sync = SyncColumns.fromDomain(tag.sync)
      )
    )
    widgetRefreshNotifier.notifyDataChanged("TASKS")
  }

  override suspend fun upsertTasks(tasks: List<TaskItem>) {
    // Nested withTransaction joins the outer transaction, so this is atomic on its own and can
    // also participate in a wider transaction (e.g. committing an assistant proposal).
    database.withTransaction {
      tasks.forEach { upsertTask(it) }
    }
  }

  override suspend fun upsertTask(task: TaskItem) {
    val now = System.currentTimeMillis()
    val updated = task.copy(sync = task.sync.copy(updatedAtMillis = now))
    // One transaction for the whole graph: the clear+reinsert of tags, checklists and reminders
    // used to be separate writes, so a crash or cancellation in between permanently deleted them.
    database.withTransaction {
      taskDao.upsertTask(updated.toEntity())

      // Sync tags
      taskDao.clearTagsForTask(task.id)
      if (task.tags.isNotEmpty()) {
        task.tags.forEach { tag ->
          taskDao.upsertTag(
            TagEntity(
              id = tag.id,
              name = tag.name,
              parentTagId = tag.parentTagId,
              colorHex = tag.colorHex,
              sortOrder = tag.sortOrder
            )
          )
        }
        taskDao.insertTaskTags(task.tags.map { TaskTagCrossRef(taskId = task.id, tagId = it.id) })
      }

      // Sync checklists
      taskDao.clearChecklistForTask(task.id)
      if (task.checklist.isNotEmpty()) {
        taskDao.upsertChecklistItems(
          task.checklist.mapIndexed { idx, item ->
            ChecklistItemEntity(
              id = item.id,
              taskId = task.id,
              title = item.title,
              isChecked = item.isChecked,
              sortOrder = idx
            )
          }
        )
      }

      // Sync reminders (capped at 5 per task)
      taskDao.clearRemindersForTask(task.id)
      if (task.reminders.isNotEmpty()) {
        taskDao.upsertReminders(
          task.reminders.take(5).map { r ->
            TaskReminderEntity(
              id = r.id,
              taskId = task.id,
              type = r.type,
              triggerAtMillis = r.triggerAtMillis,
              offsetMinutes = r.offsetMinutes,
              isConstantNagging = r.isConstantNagging,
              naggingIntervalMinutes = r.naggingIntervalMinutes,
              isFullScreenAlarm = r.isFullScreenAlarm,
              geofenceLatitude = r.geofenceLatitude,
              geofenceLongitude = r.geofenceLongitude,
              geofenceRadiusMeters = r.geofenceRadiusMeters,
              geofenceLocationName = r.geofenceLocationName,
              geofenceTransition = r.geofenceTransition,
              isEnabled = r.isEnabled
            )
          }
        )
      }
    }

    // Arm the OS alarms for the reminders that were just persisted.
    alarmScheduling.scheduleTaskReminders(updated)

    widgetRefreshNotifier.notifyDataChanged("TASKS")
  }

  override suspend fun updateTaskStatus(taskId: String, status: TaskStatus) {
    val now = System.currentTimeMillis()
    val existing = taskDao.observeTaskById(taskId).firstOrNull()?.toDomain()
    val completedAt = if (status == TaskStatus.COMPLETED) now else null
    taskDao.updateTasksStatus(listOf(taskId), status, completedAt, now)

    // A completed or trashed task must stop ringing.
    if (status == TaskStatus.COMPLETED || status == TaskStatus.TRASHED) {
      val reminderIds = existing?.reminders.orEmpty().map { it.id }
      if (reminderIds.isNotEmpty()) alarmScheduling.cancelReminders(reminderIds)
    }

    // Spawn next recurring occurrence automatically when completing a recurring task
    if (status == TaskStatus.COMPLETED && existing?.recurrenceRule != null) {
      val rule = existing.recurrenceRule!!
      val currentDue = existing.dueMillis ?: now
      val nextDue = recurrenceCalculator.nextOccurrenceMillis(
        rule = rule,
        currentDueMillis = currentDue,
        completedAtMillis = now
      )
      if (nextDue != null) {
        val durationOffset = if (existing.startMillis != null && existing.dueMillis != null) {
          existing.dueMillis!! - existing.startMillis!!
        } else 0L
        val nextStart = if (existing.startMillis != null) nextDue - durationOffset else null
        val nextTask = existing.copy(
          id = UUID.randomUUID().toString(),
          status = TaskStatus.ACTIVE,
          completedAtMillis = null,
          startMillis = nextStart,
          dueMillis = nextDue,
          recurrenceRule = rule.copy(completedOccurrences = rule.completedOccurrences + 1),
          checklist = existing.checklist.map {
            it.copy(id = UUID.randomUUID().toString(), isChecked = false)
          },
          reminders = existing.reminders.map { r ->
            val delta = nextDue - currentDue
            r.copy(
              id = UUID.randomUUID().toString(),
              triggerAtMillis = r.triggerAtMillis?.let { it + delta }
            )
          },
          createdAtMillis = now
        )
        upsertTask(nextTask)
      }
    }

    widgetRefreshNotifier.notifyDataChanged("TASKS")
  }

  override suspend fun deleteTaskPermanently(taskId: String) {
    val reminderIds = taskDao.observeTaskById(taskId).firstOrNull()?.toDomain()?.reminders.orEmpty().map { it.id }
    if (reminderIds.isNotEmpty()) alarmScheduling.cancelReminders(reminderIds)
    taskDao.deleteTaskPermanently(taskId)
    widgetRefreshNotifier.notifyDataChanged("TASKS")
  }

  override suspend fun saveTemplate(template: TaskTemplate) {
    taskDao.upsertTemplate(
      TaskTemplateEntity(
        id = template.id,
        name = template.name,
        description = template.description,
        isNoteTemplate = template.isNoteTemplate,
        payloadJson = template.payloadJson,
        createdAtMillis = template.createdAtMillis
      )
    )
  }

  private companion object {
    val WHITESPACE_REGEX = Regex("\\s+")
  }
}
