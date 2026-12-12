package com.example

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.core.database.MeridianDatabase
import com.example.core.database.repository.BackupRepositoryImpl
import com.example.core.database.repository.CountdownRepositoryImpl
import com.example.core.database.repository.FocusRepositoryImpl
import com.example.core.database.repository.HabitRepositoryImpl
import com.example.core.database.repository.TaskRepositoryImpl
import com.example.core.database.repository.WidgetConfigRepositoryImpl
import com.example.core.domain.engine.RecurrenceCalculator
import com.example.core.domain.model.TaskItem
import com.example.core.domain.model.TaskPriority
import com.example.core.domain.model.WidgetConfig
import com.example.core.domain.model.WidgetThemeMode
import com.example.core.domain.model.WidgetType
import com.example.core.domain.repository.WidgetRefreshNotifier
import com.example.core.domain.scheduling.AlarmScheduling
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ExampleRobolectricTest {

  private lateinit var db: MeridianDatabase
  private val refreshEvents = mutableListOf<String>()
  private val fakeNotifier = object : WidgetRefreshNotifier {
    override fun notifyDataChanged(scope: String) {
      refreshEvents.add(scope)
    }
  }

  private val fakeAlarmScheduling = object : AlarmScheduling {
    override suspend fun scheduleTaskReminders(task: TaskItem) = Unit
    override suspend fun cancelReminders(reminderIds: Collection<String>) = Unit
    override suspend fun reconcileAll() = Unit
  }

  @Before
  fun setup() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    db = Room.inMemoryDatabaseBuilder(context, MeridianDatabase::class.java)
      .allowMainThreadQueries()
      .build()
    refreshEvents.clear()
  }

  @After
  fun tearDown() {
    db.close()
  }

  @Test
  fun `app name string resource is Daycraft`() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val appName = context.getString(R.string.app_name)
    assertEquals("Daycraft", appName)
  }

  @Test
  fun `room repository persists tasks, triggers widget refresh, and supports FTS search`() = runBlocking {
    val taskRepo = TaskRepositoryImpl(db.taskDao(), RecurrenceCalculator(), fakeNotifier, fakeAlarmScheduling)
    val task = TaskItem(
      id = "task-1",
      title = "Architect offline sync engine",
      markdownBody = "Use Room Flow + FTS4",
      priority = TaskPriority.HIGH,
      dueMillis = System.currentTimeMillis() + 3_600_000L
    )

    taskRepo.upsertTask(task)

    val loaded = taskRepo.observeTaskById("task-1").first()
    assertEquals("Architect offline sync engine", loaded?.title)
    assertTrue("Expected widget refresh trigger on task upsert", refreshEvents.contains("TASKS"))

    val ftsMatches = taskRepo.searchTasks("offline").first()
    assertEquals(1, ftsMatches.size)
    assertEquals("task-1", ftsMatches.first().id)
  }

  @Test
  fun `widget config repository persists opacity and theme preferences and notifies widgets`() = runBlocking {
    val widgetRepo = WidgetConfigRepositoryImpl(db.widgetConfigDao(), fakeNotifier)
    val config = WidgetConfig(
      appWidgetId = 42,
      widgetType = WidgetType.EISENHOWER_MATRIX,
      themeMode = WidgetThemeMode.DARK,
      backgroundOpacity = 0.65f,
      cornerRadiusDp = 24
    )

    widgetRepo.upsertWidgetConfig(config)

    val stored = widgetRepo.observeWidgetConfig(42).first()
    assertEquals(0.65f, stored?.backgroundOpacity)
    assertEquals(WidgetThemeMode.DARK, stored?.themeMode)
    assertTrue(refreshEvents.any { it.contains("WIDGET_42") })
  }

  @Test
  fun `backup repository exports JSON, CSV, iCal and restores JSON round-trip`() = runBlocking {
    val taskRepo = TaskRepositoryImpl(db.taskDao(), RecurrenceCalculator(), fakeNotifier, fakeAlarmScheduling)
    val habitRepo = HabitRepositoryImpl(db.habitDao(), fakeNotifier)
    val focusRepo = FocusRepositoryImpl(db.focusDao(), fakeNotifier)
    val countdownRepo = CountdownRepositoryImpl(db.countdownDao(), fakeNotifier)

    val backupRepo = BackupRepositoryImpl(
      taskDao = db.taskDao(),
      habitDao = db.habitDao(),
      focusDao = db.focusDao(),
      countdownDao = db.countdownDao(),
      filterMatrixDao = db.filterMatrixDao(),
      taskRepository = taskRepo,
      habitRepository = habitRepo,
      focusRepository = focusRepo,
      countdownRepository = countdownRepo
    )

    taskRepo.upsertTask(
      TaskItem(
        id = "backup-task-1",
        title = "Quarterly Roadmap",
        priority = TaskPriority.MEDIUM,
        dueMillis = System.currentTimeMillis() + 86_400_000L
      )
    )

    val json = backupRepo.exportJson().getOrThrow()
    val csv = backupRepo.exportCsv().getOrThrow()
    val ical = backupRepo.exportICal().getOrThrow()

    assertTrue(json.contains("Quarterly Roadmap"))
    assertTrue(csv.contains("Quarterly Roadmap"))
    assertTrue(ical.contains("BEGIN:VCALENDAR"))
    assertTrue(ical.contains("SUMMARY:Quarterly Roadmap"))

    // Delete and restore from JSON
    taskRepo.deleteTaskPermanently("backup-task-1")
    assertEquals(null, taskRepo.observeTaskById("backup-task-1").first())

    backupRepo.importJson(json).getOrThrow()
    val restored = taskRepo.observeTaskById("backup-task-1").first()
    assertEquals("Quarterly Roadmap", restored?.title)
  }
}
