package com.nyx.core.database.di

import android.content.Context
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import com.nyx.core.database.NyxDatabase
import com.nyx.core.database.dao.AssistantDao
import com.nyx.core.database.dao.CalendarDao
import com.nyx.core.database.dao.CountdownDao
import com.nyx.core.database.dao.FilterMatrixDao
import com.nyx.core.database.dao.FocusDao
import com.nyx.core.database.dao.HabitDao
import com.nyx.core.database.dao.TaskDao
import com.nyx.core.database.dao.WidgetConfigDao
import com.nyx.core.database.entity.EisenhowerMatrixViewEntity
import com.nyx.core.database.entity.MatrixQuadrantConfigEntity
import com.nyx.core.database.entity.TaskListEntity
import com.nyx.core.database.preferences.UserPreferencesDataStore
import com.nyx.core.domain.model.FilterDateScope
import com.nyx.core.domain.model.FilterRuleSet
import com.nyx.core.domain.model.ListKind
import com.nyx.core.domain.model.MatrixQuadrantIndex
import com.nyx.core.domain.model.TaskPriority
import com.nyx.core.domain.repository.PreferencesRepository
import dagger.Binds
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import javax.inject.Provider
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
object DatabaseModule {

  val MIGRATION_1_2: Migration = object : Migration(1, 2) {
    override fun migrate(db: SupportSQLiteDatabase) {
      db.execSQL("ALTER TABLE `external_calendar_accounts` ADD COLUMN `externalCalendarId` TEXT")
      db.execSQL("ALTER TABLE `external_calendar_accounts` ADD COLUMN `accountEmail` TEXT")
      db.execSQL("ALTER TABLE `external_calendar_accounts` ADD COLUMN `isPrimary` INTEGER NOT NULL DEFAULT 0")
      db.execSQL("ALTER TABLE `external_calendar_accounts` ADD COLUMN `syncStatusMessage` TEXT")

      db.execSQL("ALTER TABLE `external_calendar_events` ADD COLUMN `iCalUid` TEXT")
      db.execSQL("ALTER TABLE `external_calendar_events` ADD COLUMN `organizerEmail` TEXT")
      db.execSQL("ALTER TABLE `external_calendar_events` ADD COLUMN `attendeeCount` INTEGER NOT NULL DEFAULT 0")
      db.execSQL("ALTER TABLE `external_calendar_events` ADD COLUMN `conferenceUrl` TEXT")
      db.execSQL("ALTER TABLE `external_calendar_events` ADD COLUMN `category` TEXT NOT NULL DEFAULT 'PERSONAL_EVENT'")
      db.execSQL("ALTER TABLE `external_calendar_events` ADD COLUMN `responseStatus` TEXT NOT NULL DEFAULT 'NONE'")
      db.execSQL("ALTER TABLE `external_calendar_events` ADD COLUMN `availability` TEXT NOT NULL DEFAULT 'BUSY'")
      db.execSQL("ALTER TABLE `external_calendar_events` ADD COLUMN `isActionableCandidate` INTEGER NOT NULL DEFAULT 0")
      db.execSQL("ALTER TABLE `external_calendar_events` ADD COLUMN `linkedTaskId` TEXT")
      db.execSQL("ALTER TABLE `external_calendar_events` ADD COLUMN `dedupGroupId` TEXT")
      db.execSQL("ALTER TABLE `external_calendar_events` ADD COLUMN `isDuplicateSuppressed` INTEGER NOT NULL DEFAULT 0")
      db.execSQL("ALTER TABLE `external_calendar_events` ADD COLUMN `updatedAtMillis` INTEGER NOT NULL DEFAULT 0")

      db.execSQL(
        """
        CREATE TABLE IF NOT EXISTS `calendar_dedup_overrides` (
          `id` TEXT NOT NULL,
          `eventKeyA` TEXT NOT NULL,
          `eventKeyB` TEXT NOT NULL,
          `createdAtMillis` INTEGER NOT NULL,
          PRIMARY KEY(`id`)
        )
        """.trimIndent()
      )
      db.execSQL(
        """
        CREATE UNIQUE INDEX IF NOT EXISTS `index_calendar_dedup_overrides_eventKeyA_eventKeyB`
        ON `calendar_dedup_overrides` (`eventKeyA`, `eventKeyB`)
        """.trimIndent()
      )
    }
  }

  val MIGRATION_2_3: Migration = object : Migration(2, 3) {
    override fun migrate(db: SupportSQLiteDatabase) {
      db.execSQL(
        """
        CREATE TABLE IF NOT EXISTS `assistant_sessions` (
          `id` TEXT NOT NULL,
          `payloadJson` TEXT NOT NULL,
          `updatedAtMillis` INTEGER NOT NULL,
          PRIMARY KEY(`id`)
        )
        """.trimIndent()
      )
      db.execSQL(
        """
        CREATE INDEX IF NOT EXISTS `index_assistant_sessions_updatedAtMillis`
        ON `assistant_sessions` (`updatedAtMillis`)
        """.trimIndent()
      )
      db.execSQL(
        """
        CREATE TABLE IF NOT EXISTS `assistant_memories` (
          `id` TEXT NOT NULL,
          `payloadJson` TEXT NOT NULL,
          `updatedAtMillis` INTEGER NOT NULL,
          PRIMARY KEY(`id`)
        )
        """.trimIndent()
      )
      db.execSQL(
        """
        CREATE INDEX IF NOT EXISTS `index_assistant_memories_updatedAtMillis`
        ON `assistant_memories` (`updatedAtMillis`)
        """.trimIndent()
      )
    }
  }

  @Provides
  @Singleton
  fun provideNyxDatabase(
    @ApplicationContext context: Context,
    databaseProvider: Provider<NyxDatabase>
  ): NyxDatabase {
    return Room.databaseBuilder(
      context,
      NyxDatabase::class.java,
      NyxDatabase.DATABASE_NAME
    )
      .addMigrations(MIGRATION_1_2, MIGRATION_2_3)
      .addCallback(object : RoomDatabase.Callback() {
        override fun onCreate(db: SupportSQLiteDatabase) {
          super.onCreate(db)
          // Seed clean structural defaults (default lists + standard 4-quadrant Eisenhower Matrix)
          CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            val database = databaseProvider.get()
            seedStructuralDefaults(database)
          }
        }
      })
      .build()
  }

  private suspend fun seedStructuralDefaults(db: NyxDatabase) {
    db.taskDao().upsertLists(
      listOf(
        TaskListEntity(
          id = "list_personal",
          name = "Personal",
          kind = ListKind.TASK_LIST,
          colorHex = "#3B82F6",
          iconName = "person",
          sortOrder = 0
        ),
        TaskListEntity(
          id = "list_work",
          name = "Work",
          kind = ListKind.TASK_LIST,
          colorHex = "#F59E0B",
          iconName = "work",
          sortOrder = 1
        ),
        TaskListEntity(
          id = "list_notes",
          name = "Quick Notes",
          kind = ListKind.NOTE_LIST,
          colorHex = "#10B981",
          iconName = "description",
          sortOrder = 2
        )
      )
    )

    val defaultMatrixId = "matrix_default"
    db.filterMatrixDao().upsertMatrixView(
      EisenhowerMatrixViewEntity(
        id = defaultMatrixId,
        name = "Classic Eisenhower",
        isDefault = true,
        sortOrder = 0
      )
    )

    db.filterMatrixDao().upsertQuadrantConfigs(
      listOf(
        MatrixQuadrantConfigEntity(
          id = "quad_1",
          matrixViewId = defaultMatrixId,
          quadrant = MatrixQuadrantIndex.URGENT_IMPORTANT,
          title = "Urgent & Important",
          subtitle = "Do First",
          accentColorHex = "#EF4444",
          ruleSet = FilterRuleSet(
            priorities = setOf(TaskPriority.HIGH),
            dateScope = FilterDateScope.TODAY
          ),
          autoAssignPriority = TaskPriority.HIGH,
          autoAssignDueOffsetDays = 0
        ),
        MatrixQuadrantConfigEntity(
          id = "quad_2",
          matrixViewId = defaultMatrixId,
          quadrant = MatrixQuadrantIndex.NOT_URGENT_IMPORTANT,
          title = "Not Urgent & Important",
          subtitle = "Schedule",
          accentColorHex = "#F59E0B",
          ruleSet = FilterRuleSet(
            priorities = setOf(TaskPriority.HIGH, TaskPriority.MEDIUM),
            dateScope = FilterDateScope.NEXT_7_DAYS
          ),
          autoAssignPriority = TaskPriority.MEDIUM,
          autoAssignDueOffsetDays = 2
        ),
        MatrixQuadrantConfigEntity(
          id = "quad_3",
          matrixViewId = defaultMatrixId,
          quadrant = MatrixQuadrantIndex.URGENT_UNIMPORTANT,
          title = "Urgent & Unimportant",
          subtitle = "Delegate",
          accentColorHex = "#3B82F6",
          ruleSet = FilterRuleSet(
            priorities = setOf(TaskPriority.LOW),
            dateScope = FilterDateScope.TODAY
          ),
          autoAssignPriority = TaskPriority.LOW,
          autoAssignDueOffsetDays = 0
        ),
        MatrixQuadrantConfigEntity(
          id = "quad_4",
          matrixViewId = defaultMatrixId,
          quadrant = MatrixQuadrantIndex.NOT_URGENT_UNIMPORTANT,
          title = "Not Urgent & Unimportant",
          subtitle = "Eliminate / Later",
          accentColorHex = "#10B981",
          ruleSet = FilterRuleSet(
            priorities = setOf(TaskPriority.NONE),
            dateScope = FilterDateScope.NO_DATE
          ),
          autoAssignPriority = TaskPriority.NONE,
          autoAssignDueOffsetDays = null
        )
      )
    )
  }

  @Provides fun provideTaskDao(db: NyxDatabase): TaskDao = db.taskDao()
  @Provides fun provideFilterMatrixDao(db: NyxDatabase): FilterMatrixDao = db.filterMatrixDao()
  @Provides fun provideHabitDao(db: NyxDatabase): HabitDao = db.habitDao()
  @Provides fun provideFocusDao(db: NyxDatabase): FocusDao = db.focusDao()
  @Provides fun provideCountdownDao(db: NyxDatabase): CountdownDao = db.countdownDao()
  @Provides fun provideCalendarDao(db: NyxDatabase): CalendarDao = db.calendarDao()
  @Provides fun provideWidgetConfigDao(db: NyxDatabase): WidgetConfigDao = db.widgetConfigDao()
  @Provides fun provideAssistantDao(db: NyxDatabase): AssistantDao = db.assistantDao()
}

@Module
@InstallIn(SingletonComponent::class)
abstract class PreferencesBindingsModule {
  @Binds
  @Singleton
  abstract fun bindPreferencesRepository(
    impl: UserPreferencesDataStore
  ): PreferencesRepository
}
