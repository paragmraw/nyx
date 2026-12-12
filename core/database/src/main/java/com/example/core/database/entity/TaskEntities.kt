package com.example.core.database.entity

import androidx.room.Embedded
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Fts4
import androidx.room.Index
import androidx.room.Junction
import androidx.room.PrimaryKey
import androidx.room.Relation
import com.example.core.domain.model.AttachmentType
import com.example.core.domain.model.GeofenceTransition
import com.example.core.domain.model.ListKind
import com.example.core.domain.model.ListViewMode
import com.example.core.domain.model.RecurrenceRule
import com.example.core.domain.model.ReminderType
import com.example.core.domain.model.TaskPriority
import com.example.core.domain.model.TaskStatus

@Entity(tableName = "folders")
data class FolderEntity(
  @PrimaryKey val id: String,
  val name: String,
  val colorHex: String = "#F59E0B",
  val iconName: String = "folder",
  val isCollapsed: Boolean = false,
  val sortOrder: Int = 0,
  @Embedded val sync: SyncColumns = SyncColumns()
)

@Entity(
  tableName = "task_lists",
  foreignKeys = [
    ForeignKey(
      entity = FolderEntity::class,
      parentColumns = ["id"],
      childColumns = ["folderId"],
      onDelete = ForeignKey.SET_NULL
    )
  ],
  indices = [Index("folderId")]
)
data class TaskListEntity(
  @PrimaryKey val id: String,
  val folderId: String? = null,
  val name: String,
  val kind: ListKind = ListKind.TASK_LIST,
  val viewMode: ListViewMode = ListViewMode.LIST,
  val colorHex: String = "#3B82F6",
  val iconName: String = "list",
  val isPinned: Boolean = false,
  val isShared: Boolean = false,
  val shareInviteCode: String? = null,
  val sortOrder: Int = 0,
  @Embedded val sync: SyncColumns = SyncColumns()
)

@Entity(
  tableName = "task_sections",
  foreignKeys = [
    ForeignKey(
      entity = TaskListEntity::class,
      parentColumns = ["id"],
      childColumns = ["listId"],
      onDelete = ForeignKey.CASCADE
    )
  ],
  indices = [Index("listId")]
)
data class TaskSectionEntity(
  @PrimaryKey val id: String,
  val listId: String,
  val title: String,
  val isCollapsed: Boolean = false,
  val sortOrder: Int = 0,
  @Embedded val sync: SyncColumns = SyncColumns()
)

@Entity(
  tableName = "tags",
  foreignKeys = [
    ForeignKey(
      entity = TagEntity::class,
      parentColumns = ["id"],
      childColumns = ["parentTagId"],
      onDelete = ForeignKey.SET_NULL
    )
  ],
  indices = [Index("parentTagId"), Index(value = ["name"], unique = true)]
)
data class TagEntity(
  @PrimaryKey val id: String,
  val name: String,
  val parentTagId: String? = null,
  val colorHex: String = "#06B6D4",
  val sortOrder: Int = 0,
  @Embedded val sync: SyncColumns = SyncColumns()
)

@Entity(
  tableName = "tasks",
  foreignKeys = [
    ForeignKey(
      entity = TaskListEntity::class,
      parentColumns = ["id"],
      childColumns = ["listId"],
      onDelete = ForeignKey.SET_NULL
    ),
    ForeignKey(
      entity = TaskSectionEntity::class,
      parentColumns = ["id"],
      childColumns = ["sectionId"],
      onDelete = ForeignKey.SET_NULL
    ),
    ForeignKey(
      entity = TaskEntity::class,
      parentColumns = ["id"],
      childColumns = ["parentTaskId"],
      onDelete = ForeignKey.CASCADE
    )
  ],
  indices = [
    Index("listId"),
    Index("sectionId"),
    Index("parentTaskId"),
    Index("dueMillis"),
    Index("status"),
    Index("priority"),
    Index("isNote")
  ]
)
data class TaskEntity(
  @PrimaryKey val id: String,
  val listId: String? = null,
  val sectionId: String? = null,
  val parentTaskId: String? = null,
  val title: String,
  val markdownBody: String = "",
  val isNote: Boolean = false,
  val priority: TaskPriority = TaskPriority.NONE,
  val status: TaskStatus = TaskStatus.ACTIVE,
  val isPinned: Boolean = false,
  val startMillis: Long? = null,
  val dueMillis: Long? = null,
  val durationMinutes: Int? = null,
  val isAllDay: Boolean = true,
  val completedAtMillis: Long? = null,
  val recurrenceRule: RecurrenceRule? = null,
  val estimatedPomodoros: Int = 0,
  val actualPomodoros: Int = 0,
  val assigneeId: String? = null,
  val assigneeName: String? = null,
  val sortOrder: Int = 0,
  val createdAtMillis: Long = System.currentTimeMillis(),
  @Embedded val sync: SyncColumns = SyncColumns()
)

@Fts4(contentEntity = TaskEntity::class)
@Entity(tableName = "tasks_fts")
data class TaskFtsEntity(
  val title: String,
  val markdownBody: String
)

@Entity(
  tableName = "task_tag_cross_ref",
  primaryKeys = ["taskId", "tagId"],
  foreignKeys = [
    ForeignKey(
      entity = TaskEntity::class,
      parentColumns = ["id"],
      childColumns = ["taskId"],
      onDelete = ForeignKey.CASCADE
    ),
    ForeignKey(
      entity = TagEntity::class,
      parentColumns = ["id"],
      childColumns = ["tagId"],
      onDelete = ForeignKey.CASCADE
    )
  ],
  indices = [Index("tagId")]
)
data class TaskTagCrossRef(
  val taskId: String,
  val tagId: String
)

@Entity(
  tableName = "checklist_items",
  foreignKeys = [
    ForeignKey(
      entity = TaskEntity::class,
      parentColumns = ["id"],
      childColumns = ["taskId"],
      onDelete = ForeignKey.CASCADE
    )
  ],
  indices = [Index("taskId")]
)
data class ChecklistItemEntity(
  @PrimaryKey val id: String,
  val taskId: String,
  val title: String,
  val isChecked: Boolean = false,
  val sortOrder: Int = 0
)

@Entity(
  tableName = "task_reminders",
  foreignKeys = [
    ForeignKey(
      entity = TaskEntity::class,
      parentColumns = ["id"],
      childColumns = ["taskId"],
      onDelete = ForeignKey.CASCADE
    )
  ],
  indices = [Index("taskId"), Index("triggerAtMillis")]
)
data class TaskReminderEntity(
  @PrimaryKey val id: String,
  val taskId: String,
  val type: ReminderType = ReminderType.EXACT,
  val triggerAtMillis: Long? = null,
  val offsetMinutes: Int? = null,
  val isConstantNagging: Boolean = false,
  val naggingIntervalMinutes: Int = 5,
  val isFullScreenAlarm: Boolean = false,
  val geofenceLatitude: Double? = null,
  val geofenceLongitude: Double? = null,
  val geofenceRadiusMeters: Float? = null,
  val geofenceLocationName: String? = null,
  val geofenceTransition: GeofenceTransition? = null,
  val isEnabled: Boolean = true
)

@Entity(
  tableName = "task_attachments",
  foreignKeys = [
    ForeignKey(
      entity = TaskEntity::class,
      parentColumns = ["id"],
      childColumns = ["taskId"],
      onDelete = ForeignKey.CASCADE
    )
  ],
  indices = [Index("taskId")]
)
data class TaskAttachmentEntity(
  @PrimaryKey val id: String,
  val taskId: String,
  val type: AttachmentType,
  val displayName: String,
  val localUri: String,
  val mimeType: String,
  val sizeBytes: Long = 0L,
  val durationMillis: Long? = null,
  val createdAtMillis: Long = System.currentTimeMillis()
)

@Entity(
  tableName = "task_comments",
  foreignKeys = [
    ForeignKey(
      entity = TaskEntity::class,
      parentColumns = ["id"],
      childColumns = ["taskId"],
      onDelete = ForeignKey.CASCADE
    )
  ],
  indices = [Index("taskId"), Index("createdAtMillis")]
)
data class TaskCommentEntity(
  @PrimaryKey val id: String,
  val taskId: String,
  val authorId: String,
  val authorName: String,
  val body: String,
  val isSystemActivity: Boolean = false,
  val createdAtMillis: Long = System.currentTimeMillis()
)

@Entity(tableName = "task_templates")
data class TaskTemplateEntity(
  @PrimaryKey val id: String,
  val name: String,
  val description: String = "",
  val isNoteTemplate: Boolean = false,
  val payloadJson: String,
  val createdAtMillis: Long = System.currentTimeMillis()
)

data class TaskWithRelations(
  @Embedded val task: TaskEntity,
  @Relation(
    parentColumn = "id",
    entityColumn = "id",
    associateBy = Junction(
      value = TaskTagCrossRef::class,
      parentColumn = "taskId",
      entityColumn = "tagId"
    )
  )
  val tags: List<TagEntity>,
  @Relation(parentColumn = "id", entityColumn = "taskId")
  val checklist: List<ChecklistItemEntity>,
  @Relation(parentColumn = "id", entityColumn = "taskId")
  val reminders: List<TaskReminderEntity>,
  @Relation(parentColumn = "id", entityColumn = "taskId")
  val attachments: List<TaskAttachmentEntity>
)
