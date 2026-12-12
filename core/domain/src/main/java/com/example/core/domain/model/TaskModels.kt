package com.example.core.domain.model

import kotlinx.serialization.Serializable

@Serializable
enum class TaskPriority(val weight: Int, val displayName: String) {
  NONE(0, "No priority"),
  LOW(1, "Low"),
  MEDIUM(2, "Medium"),
  HIGH(3, "High")
}

@Serializable
enum class TaskStatus {
  ACTIVE,
  COMPLETED,
  WONT_DO,
  TRASHED
}

@Serializable
enum class ListKind {
  TASK_LIST,
  NOTE_LIST
}

@Serializable
enum class ListViewMode {
  LIST,
  KANBAN,
  TIMELINE
}

@Serializable
enum class SmartListType(val displayName: String) {
  INBOX("Inbox"),
  TODAY("Today"),
  TOMORROW("Tomorrow"),
  NEXT_7_DAYS("Next 7 days"),
  ALL("All tasks"),
  ASSIGNED_TO_ME("Assigned to me"),
  COMPLETED("Completed"),
  TRASH("Trash"),
  SUMMARY("Summary")
}

@Serializable
enum class RecurrenceBasis {
  DUE_DATE,
  COMPLETION_DATE
}

@Serializable
enum class RecurrenceFrequency {
  DAILY,
  WEEKLY,
  MONTHLY,
  YEARLY,
  CUSTOM_DAYS
}

@Serializable
data class RecurrenceRule(
  val frequency: RecurrenceFrequency = RecurrenceFrequency.DAILY,
  val interval: Int = 1,
  /** ISO-8601 day-of-week values: 1 = Monday .. 7 = Sunday */
  val daysOfWeek: Set<Int> = emptySet(),
  /** 1..5 or -1 for last week of month (e.g., first Monday of every 2 months) */
  val weekOfMonth: Int? = null,
  val dayOfMonth: Int? = null,
  val monthOfYear: Int? = null,
  val basis: RecurrenceBasis = RecurrenceBasis.DUE_DATE,
  val endDateMillis: Long? = null,
  val maxOccurrences: Int? = null,
  val completedOccurrences: Int = 0,
  val rruleRaw: String? = null
)

@Serializable
enum class ReminderType {
  EXACT,
  RELATIVE_OFFSET,
  ALL_DAY_OFFSET,
  LOCATION_GEOFENCE
}

@Serializable
enum class GeofenceTransition {
  ARRIVE,
  LEAVE,
  BOTH
}

@Serializable
enum class AttachmentType {
  IMAGE,
  FILE,
  AUDIO
}

@Serializable
data class Folder(
  val id: String,
  val name: String,
  val colorHex: String = "#F59E0B",
  val iconName: String = "folder",
  val isCollapsed: Boolean = false,
  val sortOrder: Int = 0,
  val sync: SyncMetadata = SyncMetadata()
)

@Serializable
data class TaskList(
  val id: String,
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
  val sync: SyncMetadata = SyncMetadata()
)

@Serializable
data class TaskSection(
  val id: String,
  val listId: String,
  val title: String,
  val isCollapsed: Boolean = false,
  val sortOrder: Int = 0,
  val sync: SyncMetadata = SyncMetadata()
)

@Serializable
data class Tag(
  val id: String,
  val name: String,
  val parentTagId: String? = null,
  val colorHex: String = "#06B6D4",
  val sortOrder: Int = 0,
  val sync: SyncMetadata = SyncMetadata()
)

@Serializable
data class ChecklistItem(
  val id: String,
  val taskId: String,
  val title: String,
  val isChecked: Boolean = false,
  val sortOrder: Int = 0
)

@Serializable
data class TaskReminder(
  val id: String,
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

@Serializable
data class TaskAttachment(
  val id: String,
  val taskId: String,
  val type: AttachmentType,
  val displayName: String,
  val localUri: String,
  val mimeType: String,
  val sizeBytes: Long = 0L,
  val durationMillis: Long? = null,
  val createdAtMillis: Long = System.currentTimeMillis()
)

@Serializable
data class TaskComment(
  val id: String,
  val taskId: String,
  val authorId: String,
  val authorName: String,
  val body: String,
  val isSystemActivity: Boolean = false,
  val createdAtMillis: Long = System.currentTimeMillis()
)

@Serializable
data class TaskItem(
  val id: String,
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
  val tags: List<Tag> = emptyList(),
  val checklist: List<ChecklistItem> = emptyList(),
  val reminders: List<TaskReminder> = emptyList(),
  val attachments: List<TaskAttachment> = emptyList(),
  val subtaskCount: Int = 0,
  val completedSubtaskCount: Int = 0,
  val sync: SyncMetadata = SyncMetadata()
)

@Serializable
data class TaskTemplate(
  val id: String,
  val name: String,
  val description: String = "",
  val isNoteTemplate: Boolean = false,
  val payloadJson: String,
  val createdAtMillis: Long = System.currentTimeMillis()
)
