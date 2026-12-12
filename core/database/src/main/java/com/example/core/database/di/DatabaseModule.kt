package com.example.core.database.di

import android.content.Context
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.sqlite.db.SupportSQLiteDatabase
import com.example.core.database.MeridianDatabase
import com.example.core.database.dao.CalendarDao
import com.example.core.database.dao.CountdownDao
import com.example.core.database.dao.FilterMatrixDao
import com.example.core.database.dao.FocusDao
import com.example.core.database.dao.HabitDao
import com.example.core.database.dao.TaskDao
import com.example.core.database.dao.WidgetConfigDao
import com.example.core.database.entity.EisenhowerMatrixViewEntity
import com.example.core.database.entity.MatrixQuadrantConfigEntity
import com.example.core.database.entity.TaskListEntity
import com.example.core.database.preferences.UserPreferencesDataStore
import com.example.core.domain.model.FilterDateScope
import com.example.core.domain.model.FilterRuleSet
import com.example.core.domain.model.ListKind
import com.example.core.domain.model.MatrixQuadrantIndex
import com.example.core.domain.model.TaskPriority
import com.example.core.domain.repository.PreferencesRepository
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

  @Provides
  @Singleton
  fun provideMeridianDatabase(
    @ApplicationContext context: Context,
    databaseProvider: Provider<MeridianDatabase>
  ): MeridianDatabase {
    return Room.databaseBuilder(
      context,
      MeridianDatabase::class.java,
      MeridianDatabase.DATABASE_NAME
    )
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
      .fallbackToDestructiveMigration(dropAllTables = false)
      .build()
  }

  private suspend fun seedStructuralDefaults(db: MeridianDatabase) {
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

  @Provides fun provideTaskDao(db: MeridianDatabase): TaskDao = db.taskDao()
  @Provides fun provideFilterMatrixDao(db: MeridianDatabase): FilterMatrixDao = db.filterMatrixDao()
  @Provides fun provideHabitDao(db: MeridianDatabase): HabitDao = db.habitDao()
  @Provides fun provideFocusDao(db: MeridianDatabase): FocusDao = db.focusDao()
  @Provides fun provideCountdownDao(db: MeridianDatabase): CountdownDao = db.countdownDao()
  @Provides fun provideCalendarDao(db: MeridianDatabase): CalendarDao = db.calendarDao()
  @Provides fun provideWidgetConfigDao(db: MeridianDatabase): WidgetConfigDao = db.widgetConfigDao()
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
