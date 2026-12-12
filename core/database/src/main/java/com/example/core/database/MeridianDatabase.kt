package com.example.core.database

import androidx.room.Database
import androidx.room.RoomDatabase
import androidx.room.TypeConverters
import com.example.core.database.converter.MeridianTypeConverters
import com.example.core.database.dao.CalendarDao
import com.example.core.database.dao.CountdownDao
import com.example.core.database.dao.FilterMatrixDao
import com.example.core.database.dao.FocusDao
import com.example.core.database.dao.HabitDao
import com.example.core.database.dao.TaskDao
import com.example.core.database.dao.WidgetConfigDao
import com.example.core.database.entity.ChecklistItemEntity
import com.example.core.database.entity.CountdownEntity
import com.example.core.database.entity.CustomFilterEntity
import com.example.core.database.entity.EisenhowerMatrixViewEntity
import com.example.core.database.entity.ExternalCalendarAccountEntity
import com.example.core.database.entity.ExternalCalendarEventEntity
import com.example.core.database.entity.FocusSessionEntity
import com.example.core.database.entity.FolderEntity
import com.example.core.database.entity.HabitEntity
import com.example.core.database.entity.HabitLogEntity
import com.example.core.database.entity.MatrixQuadrantConfigEntity
import com.example.core.database.entity.TagEntity
import com.example.core.database.entity.TaskAttachmentEntity
import com.example.core.database.entity.TaskCommentEntity
import com.example.core.database.entity.TaskEntity
import com.example.core.database.entity.TaskFtsEntity
import com.example.core.database.entity.TaskListEntity
import com.example.core.database.entity.TaskReminderEntity
import com.example.core.database.entity.TaskSectionEntity
import com.example.core.database.entity.TaskTagCrossRef
import com.example.core.database.entity.TaskTemplateEntity
import com.example.core.database.entity.WidgetConfigEntity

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
    WidgetConfigEntity::class
  ],
  version = 1,
  exportSchema = false
)
@TypeConverters(MeridianTypeConverters::class)
abstract class MeridianDatabase : RoomDatabase() {
  abstract fun taskDao(): TaskDao
  abstract fun filterMatrixDao(): FilterMatrixDao
  abstract fun habitDao(): HabitDao
  abstract fun focusDao(): FocusDao
  abstract fun countdownDao(): CountdownDao
  abstract fun calendarDao(): CalendarDao
  abstract fun widgetConfigDao(): WidgetConfigDao

  companion object {
    const val DATABASE_NAME = "meridian_productivity.db"
  }
}
