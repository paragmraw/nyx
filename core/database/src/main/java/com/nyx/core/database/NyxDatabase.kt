package com.nyx.core.database

import androidx.room.Database
import androidx.room.RoomDatabase
import androidx.room.TypeConverters
import com.nyx.core.database.converter.NyxTypeConverters
import com.nyx.core.database.dao.AssistantDao
import com.nyx.core.database.dao.CalendarDao
import com.nyx.core.database.dao.CountdownDao
import com.nyx.core.database.dao.FilterMatrixDao
import com.nyx.core.database.dao.FocusDao
import com.nyx.core.database.dao.HabitDao
import com.nyx.core.database.dao.TaskDao
import com.nyx.core.database.dao.WidgetConfigDao
import com.nyx.core.database.entity.AssistantMemoryEntity
import com.nyx.core.database.entity.AssistantSessionEntity
import com.nyx.core.database.entity.CalendarDedupOverrideEntity
import com.nyx.core.database.entity.ChecklistItemEntity
import com.nyx.core.database.entity.CountdownEntity
import com.nyx.core.database.entity.CustomFilterEntity
import com.nyx.core.database.entity.EisenhowerMatrixViewEntity
import com.nyx.core.database.entity.ExternalCalendarAccountEntity
import com.nyx.core.database.entity.ExternalCalendarEventEntity
import com.nyx.core.database.entity.FocusSessionEntity
import com.nyx.core.database.entity.FolderEntity
import com.nyx.core.database.entity.HabitEntity
import com.nyx.core.database.entity.HabitLogEntity
import com.nyx.core.database.entity.MatrixQuadrantConfigEntity
import com.nyx.core.database.entity.TagEntity
import com.nyx.core.database.entity.TaskAttachmentEntity
import com.nyx.core.database.entity.TaskCommentEntity
import com.nyx.core.database.entity.TaskEntity
import com.nyx.core.database.entity.TaskFtsEntity
import com.nyx.core.database.entity.TaskListEntity
import com.nyx.core.database.entity.TaskReminderEntity
import com.nyx.core.database.entity.TaskSectionEntity
import com.nyx.core.database.entity.TaskTagCrossRef
import com.nyx.core.database.entity.TaskTemplateEntity
import com.nyx.core.database.entity.WidgetConfigEntity

@Database(
  entities = [
    FolderEntity::class,
    TaskListEntity::class,
    TaskSectionEntity::class,
    TagEntity::class,
    TaskEntity::class,
    TaskFtsEntity::class,
    TaskTagCrossRef::class,
    ChecklistItemEntity::class,
    TaskReminderEntity::class,
    TaskAttachmentEntity::class,
    TaskCommentEntity::class,
    TaskTemplateEntity::class,
    CustomFilterEntity::class,
    EisenhowerMatrixViewEntity::class,
    MatrixQuadrantConfigEntity::class,
    HabitEntity::class,
    HabitLogEntity::class,
    FocusSessionEntity::class,
    CountdownEntity::class,
    ExternalCalendarAccountEntity::class,
    ExternalCalendarEventEntity::class,
    CalendarDedupOverrideEntity::class,
    WidgetConfigEntity::class,
    AssistantSessionEntity::class,
    AssistantMemoryEntity::class
  ],
  version = 3,
  exportSchema = false
)
@TypeConverters(NyxTypeConverters::class)
abstract class NyxDatabase : RoomDatabase() {
  abstract fun taskDao(): TaskDao
  abstract fun filterMatrixDao(): FilterMatrixDao
  abstract fun habitDao(): HabitDao
  abstract fun focusDao(): FocusDao
  abstract fun countdownDao(): CountdownDao
  abstract fun calendarDao(): CalendarDao
  abstract fun widgetConfigDao(): WidgetConfigDao
  abstract fun assistantDao(): AssistantDao

  companion object {
    const val DATABASE_NAME = "nyx_productivity.db"
  }
}
