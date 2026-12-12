package com.example.core.sync.store

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonPrimitive

/**
 * Explicit SQLite envelope descriptors. Column names match Room's schema, not domain property
 * guesses. Server-managed syncVersion/syncStatus/remoteId never enter payloads or hashes.
 */
data class SyncTableDescriptor(
  val entityType: String,
  val primaryKeyColumns: List<String>,
  val columns: List<String>,
  val parents: List<String> = emptyList(),
  val selfParentColumn: String? = null,
  val softDelete: Boolean = false,
  val timestampColumn: String? = null
) {
  val hasSyncColumns: Boolean get() = softDelete

  fun entityId(payload: JsonObject): String {
    val keys = primaryKeyColumns.map { column ->
      payload.getValue(column).jsonPrimitive.content
    }
    return if (keys.size == 1) keys.single() else JsonArray(keys.map(::JsonPrimitive)).toString()
  }
}

object SyncTables {
  private val syncColumns = listOf("updatedAtMillis", "isDeleted", "deletedAtMillis")

  val ALL: List<SyncTableDescriptor> = listOf(
    SyncTableDescriptor(
      "folders", listOf("id"),
      listOf("id", "name", "colorHex", "iconName", "isCollapsed", "sortOrder") + syncColumns,
      softDelete = true, timestampColumn = "updatedAtMillis"
    ),
    SyncTableDescriptor(
      "task_lists", listOf("id"),
      listOf(
        "id", "folderId", "name", "kind", "viewMode", "colorHex", "iconName", "isPinned",
        "isShared", "shareInviteCode", "sortOrder"
      ) + syncColumns,
      parents = listOf("folders"), softDelete = true, timestampColumn = "updatedAtMillis"
    ),
    SyncTableDescriptor(
      "task_sections", listOf("id"),
      listOf("id", "listId", "title", "isCollapsed", "sortOrder") + syncColumns,
      parents = listOf("task_lists"), softDelete = true, timestampColumn = "updatedAtMillis"
    ),
    SyncTableDescriptor(
      "tags", listOf("id"),
      listOf("id", "name", "parentTagId", "colorHex", "sortOrder") + syncColumns,
      selfParentColumn = "parentTagId", softDelete = true, timestampColumn = "updatedAtMillis"
    ),
    SyncTableDescriptor(
      "tasks", listOf("id"),
      listOf(
        "id", "listId", "sectionId", "parentTaskId", "title", "markdownBody", "isNote",
        "priority", "status", "isPinned", "startMillis", "dueMillis", "durationMinutes",
        "isAllDay", "completedAtMillis", "recurrenceRule", "estimatedPomodoros",
        "actualPomodoros", "assigneeId", "assigneeName", "sortOrder", "createdAtMillis"
      ) + syncColumns,
      parents = listOf("task_lists", "task_sections", "tags"),
      selfParentColumn = "parentTaskId", softDelete = true, timestampColumn = "updatedAtMillis"
    ),
    SyncTableDescriptor(
      "task_tag_cross_ref", listOf("taskId", "tagId"), listOf("taskId", "tagId"),
      parents = listOf("tasks", "tags")
    ),
    SyncTableDescriptor(
      "checklist_items", listOf("id"),
      listOf("id", "taskId", "title", "isChecked", "sortOrder"), parents = listOf("tasks")
    ),
    SyncTableDescriptor(
      "task_reminders", listOf("id"),
      listOf(
        "id", "taskId", "type", "triggerAtMillis", "offsetMinutes", "isConstantNagging",
        "naggingIntervalMinutes", "isFullScreenAlarm", "geofenceLatitude", "geofenceLongitude",
        "geofenceRadiusMeters", "geofenceLocationName", "geofenceTransition", "isEnabled"
      ),
      parents = listOf("tasks")
    ),
    SyncTableDescriptor(
      "task_comments", listOf("id"),
      listOf("id", "taskId", "authorId", "authorName", "body", "isSystemActivity", "createdAtMillis"),
      parents = listOf("tasks"), timestampColumn = "createdAtMillis"
    ),
    SyncTableDescriptor(
      "task_templates", listOf("id"),
      listOf("id", "name", "description", "isNoteTemplate", "payloadJson", "createdAtMillis"),
      timestampColumn = "createdAtMillis"
    ),
    SyncTableDescriptor(
      "custom_filters", listOf("id"),
      listOf("id", "name", "iconName", "colorHex", "ruleSet", "sortOrder") + syncColumns,
      softDelete = true, timestampColumn = "updatedAtMillis"
    ),
    SyncTableDescriptor(
      "eisenhower_matrix_views", listOf("id"),
      listOf("id", "name", "isDefault", "sortOrder") + syncColumns,
      softDelete = true, timestampColumn = "updatedAtMillis"
    ),
    SyncTableDescriptor(
      "matrix_quadrant_configs", listOf("id"),
      listOf(
        "id", "matrixViewId", "quadrant", "title", "subtitle", "accentColorHex", "ruleSet",
        "autoAssignPriority", "autoAssignDueOffsetDays", "autoAssignListId", "autoAssignTagIds"
      ),
      parents = listOf("eisenhower_matrix_views")
    ),
    SyncTableDescriptor(
      "habits", listOf("id"),
      listOf(
        "id", "name", "iconName", "colorHex", "motivationalQuote", "section", "frequencyType",
        "daysOfWeekMask", "targetTimesPerPeriod", "goalType", "numericTarget", "numericUnit",
        "reminderMinutesOfDay", "showInToday", "showInCalendar", "currentStreak", "bestStreak",
        "isArchived", "sortOrder", "createdAtMillis"
      ) + syncColumns,
      softDelete = true, timestampColumn = "updatedAtMillis"
    ),
    SyncTableDescriptor(
      "habit_logs", listOf("id"),
      listOf("id", "habitId", "epochDay", "value", "targetValue", "isCompleted", "journalNote", "mood", "loggedAtMillis"),
      parents = listOf("habits"), timestampColumn = "loggedAtMillis"
    ),
    SyncTableDescriptor(
      "focus_sessions", listOf("id"),
      listOf(
        "id", "mode", "taskId", "habitId", "titleSnapshot", "startMillis", "endMillis",
        "plannedDurationSeconds", "actualDurationSeconds", "overtimeSeconds", "soundscape",
        "strictModeEnabled", "distractionCount", "wasCompleted", "note"
      ) + syncColumns,
      parents = listOf("tasks", "habits"), softDelete = true, timestampColumn = "updatedAtMillis"
    ),
    SyncTableDescriptor(
      "countdowns", listOf("id"),
      // coverImageUri is deliberately omitted: Android content URIs are device-local grants.
      listOf(
        "id", "title", "targetEpochMillis", "mode", "displayUnit", "themePreset", "accentColorHex",
        "isAnnualRecurring", "isPinned", "showInSmartLists", "showInCalendar", "reminderDaysBefore",
        "notes", "sortOrder"
      ) + syncColumns,
      softDelete = true, timestampColumn = "updatedAtMillis"
    )
  )

  val BY_TYPE = ALL.associateBy(SyncTableDescriptor::entityType)
  private val ORDER = ALL.withIndex().associate { (index, descriptor) -> descriptor.entityType to index }

  fun order(entityType: String): Int = ORDER[entityType] ?: Int.MAX_VALUE
}
