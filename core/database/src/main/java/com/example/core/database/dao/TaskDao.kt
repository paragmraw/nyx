package com.example.core.database.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Upsert
import com.example.core.database.entity.ChecklistItemEntity
import com.example.core.database.entity.FolderEntity
import com.example.core.database.entity.TagEntity
import com.example.core.database.entity.TaskAttachmentEntity
import com.example.core.database.entity.TaskCommentEntity
import com.example.core.database.entity.TaskEntity
import com.example.core.database.entity.TaskListEntity
import com.example.core.database.entity.TaskReminderEntity
import com.example.core.database.entity.TaskSectionEntity
import com.example.core.database.entity.TaskTagCrossRef
import com.example.core.database.entity.TaskTemplateEntity
import com.example.core.database.entity.TaskWithRelations
import com.example.core.domain.model.TaskPriority
import com.example.core.domain.model.TaskStatus
import kotlinx.coroutines.flow.Flow

@Dao
interface TaskDao {
  // Folders
  @Query("SELECT * FROM folders WHERE isDeleted = 0 ORDER BY sortOrder ASC, name ASC")
  fun observeFolders(): Flow<List<FolderEntity>>

  @Upsert
  suspend fun upsertFolder(folder: FolderEntity)

  // Lists
  @Query("SELECT * FROM task_lists WHERE isDeleted = 0 ORDER BY isPinned DESC, sortOrder ASC, name ASC")
  fun observeLists(): Flow<List<TaskListEntity>>

  @Upsert
  suspend fun upsertList(list: TaskListEntity)

  @Upsert
  suspend fun upsertLists(lists: List<TaskListEntity>)

  // Sections
  @Query("SELECT * FROM task_sections WHERE listId = :listId AND isDeleted = 0 ORDER BY sortOrder ASC")
  fun observeSections(listId: String): Flow<List<TaskSectionEntity>>

  @Upsert
  suspend fun upsertSection(section: TaskSectionEntity)

  // Tags
  @Query("SELECT * FROM tags WHERE isDeleted = 0 ORDER BY sortOrder ASC, name ASC")
  fun observeTags(): Flow<List<TagEntity>>

  @Upsert
  suspend fun upsertTag(tag: TagEntity)

  // Tasks with Relations
  @Transaction
  @Query(
    """
    SELECT * FROM tasks
    WHERE isDeleted = 0 AND parentTaskId IS NULL AND status = 'ACTIVE'
    ORDER BY isPinned DESC, priority DESC, dueMillis IS NULL, dueMillis ASC, sortOrder ASC
    """
  )
  fun observeAllActiveTasks(): Flow<List<TaskWithRelations>>

  @Transaction
  @Query(
    """
    SELECT * FROM tasks
    WHERE isDeleted = 0 AND listId IS NULL AND parentTaskId IS NULL AND status = 'ACTIVE' AND isNote = 0
    ORDER BY isPinned DESC, sortOrder ASC, createdAtMillis DESC
    """
  )
  fun observeInboxTasks(): Flow<List<TaskWithRelations>>

  @Transaction
  @Query(
    """
    SELECT * FROM tasks
    WHERE isDeleted = 0 AND listId = :listId AND parentTaskId IS NULL AND status != 'TRASHED'
    ORDER BY status = 'ACTIVE' DESC, isPinned DESC, sortOrder ASC, dueMillis ASC
    """
  )
  fun observeTasksByList(listId: String): Flow<List<TaskWithRelations>>

  @Transaction
  @Query(
    """
    SELECT * FROM tasks
    WHERE isDeleted = 0 AND parentTaskId IS NULL AND status = 'ACTIVE' AND isNote = 0
      AND dueMillis IS NOT NULL AND dueMillis <= :endOfWindowMillis
    ORDER BY isPinned DESC, dueMillis ASC, priority DESC
    """
  )
  fun observeTasksDueThrough(endOfWindowMillis: Long): Flow<List<TaskWithRelations>>

  @Transaction
  @Query(
    """
    SELECT * FROM tasks
    WHERE isDeleted = 0 AND parentTaskId IS NULL AND status = 'ACTIVE' AND isNote = 0
      AND dueMillis IS NOT NULL AND dueMillis >= :startMillis AND dueMillis <= :endMillis
    ORDER BY dueMillis ASC, priority DESC
    """
  )
  fun observeTasksInRange(startMillis: Long, endMillis: Long): Flow<List<TaskWithRelations>>

  @Transaction
  @Query(
    """
    SELECT * FROM tasks
    WHERE isDeleted = 0 AND parentTaskId IS NULL AND status = :status
    ORDER BY completedAtMillis DESC, updatedAtMillis DESC
    """
  )
  fun observeTasksByStatus(status: TaskStatus): Flow<List<TaskWithRelations>>

  @Transaction
  @Query("SELECT * FROM tasks WHERE isDeleted = 0 AND parentTaskId = :parentTaskId ORDER BY sortOrder ASC")
  fun observeSubtasks(parentTaskId: String): Flow<List<TaskWithRelations>>

  @Transaction
  @Query("SELECT * FROM tasks WHERE id = :taskId AND isDeleted = 0 LIMIT 1")
  fun observeTaskById(taskId: String): Flow<TaskWithRelations?>

  @Transaction
  @Query(
    """
    SELECT tasks.* FROM tasks
    JOIN tasks_fts ON tasks.rowid = tasks_fts.rowid
    WHERE tasks_fts MATCH :ftsQuery AND tasks.isDeleted = 0
    ORDER BY tasks.isPinned DESC, tasks.dueMillis IS NULL, tasks.dueMillis ASC
    """
  )
  fun searchTasksFts(ftsQuery: String): Flow<List<TaskWithRelations>>

  @Query("SELECT COUNT(*) FROM tasks WHERE isDeleted = 0 AND status = 'ACTIVE' AND isNote = 0")
  fun observeActiveTaskCount(): Flow<Int>

  @Query(
    """
    SELECT COUNT(*) FROM tasks
    WHERE isDeleted = 0 AND status = 'COMPLETED'
      AND completedAtMillis >= :startMillis AND completedAtMillis <= :endMillis
    """
  )
  fun observeCompletedCountInRange(startMillis: Long, endMillis: Long): Flow<Int>

  @Upsert
  suspend fun upsertTask(task: TaskEntity)

  @Query(
    """
    UPDATE tasks
    SET status = :status, completedAtMillis = :completedAtMillis, updatedAtMillis = :updatedAtMillis
    WHERE id IN (:taskIds)
    """
  )
  suspend fun updateTasksStatus(
    taskIds: List<String>,
    status: TaskStatus,
    completedAtMillis: Long?,
    updatedAtMillis: Long
  )

  @Query("UPDATE tasks SET priority = :priority, updatedAtMillis = :updatedAtMillis WHERE id IN (:taskIds)")
  suspend fun updateTasksPriority(taskIds: List<String>, priority: TaskPriority, updatedAtMillis: Long)

  @Query("UPDATE tasks SET listId = :listId, sectionId = :sectionId, updatedAtMillis = :updatedAtMillis WHERE id IN (:taskIds)")
  suspend fun moveTasksToList(taskIds: List<String>, listId: String?, sectionId: String?, updatedAtMillis: Long)

  @Query("DELETE FROM tasks WHERE id = :taskId")
  suspend fun deleteTaskPermanently(taskId: String)

  // Tags cross-ref
  @Insert(onConflict = OnConflictStrategy.REPLACE)
  suspend fun insertTaskTags(crossRefs: List<TaskTagCrossRef>)

  @Query("DELETE FROM task_tag_cross_ref WHERE taskId = :taskId")
  suspend fun clearTagsForTask(taskId: String)

  // Checklists
  @Upsert
  suspend fun upsertChecklistItems(items: List<ChecklistItemEntity>)

  @Query("UPDATE checklist_items SET isChecked = :isChecked WHERE id = :itemId")
  suspend fun toggleChecklistItem(itemId: String, isChecked: Boolean)

  @Query("DELETE FROM checklist_items WHERE taskId = :taskId")
  suspend fun clearChecklistForTask(taskId: String)

  // Reminders
  @Query("SELECT * FROM task_reminders WHERE isEnabled = 1 AND triggerAtMillis IS NOT NULL")
  fun observeActiveTimedReminders(): Flow<List<TaskReminderEntity>>

  @Query("SELECT * FROM task_reminders WHERE isEnabled = 1 AND geofenceLatitude IS NOT NULL")
  fun observeActiveGeofenceReminders(): Flow<List<TaskReminderEntity>>

  @Upsert
  suspend fun upsertReminders(reminders: List<TaskReminderEntity>)

  @Query("DELETE FROM task_reminders WHERE taskId = :taskId")
  suspend fun clearRemindersForTask(taskId: String)

  // Attachments & Comments
  @Upsert
  suspend fun upsertAttachment(attachment: TaskAttachmentEntity)

  @Query("DELETE FROM task_attachments WHERE id = :attachmentId")
  suspend fun deleteAttachment(attachmentId: String)

  @Query("SELECT * FROM task_comments WHERE taskId = :taskId ORDER BY createdAtMillis ASC")
  fun observeCommentsForTask(taskId: String): Flow<List<TaskCommentEntity>>

  @Upsert
  suspend fun upsertComment(comment: TaskCommentEntity)

  // Templates
  @Query("SELECT * FROM task_templates ORDER BY createdAtMillis DESC")
  fun observeTemplates(): Flow<List<TaskTemplateEntity>>

  @Upsert
  suspend fun upsertTemplate(template: TaskTemplateEntity)

  @Query("DELETE FROM task_templates WHERE id = :templateId")
  suspend fun deleteTemplate(templateId: String)
}
