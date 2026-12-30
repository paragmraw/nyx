package com.nyx

import android.app.NotificationManager
import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.nyx.core.database.NyxDatabase
import com.nyx.core.database.repository.BackupRepositoryImpl
import com.nyx.core.database.repository.CountdownRepositoryImpl
import com.nyx.core.database.repository.FocusRepositoryImpl
import com.nyx.core.database.repository.HabitRepositoryImpl
import com.nyx.core.database.repository.TaskRepositoryImpl
import com.nyx.core.database.repository.WidgetConfigRepositoryImpl
import com.nyx.core.domain.engine.RecurrenceCalculator
import com.nyx.core.domain.model.TaskItem
import com.nyx.core.domain.model.TaskPriority
import com.nyx.core.domain.model.WidgetConfig
import com.nyx.core.domain.model.WidgetThemeMode
import com.nyx.core.domain.model.WidgetType
import com.nyx.core.domain.repository.WidgetRefreshNotifier
import com.nyx.core.domain.scheduling.AlarmScheduling
import com.nyx.system.NyxNotificationChannels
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
import org.xmlpull.v1.XmlPullParser

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class NyxRobolectricTest {

  private lateinit var db: NyxDatabase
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
    db = Room.inMemoryDatabaseBuilder(context, NyxDatabase::class.java)
      .allowMainThreadQueries()
      .build()
    refreshEvents.clear()
  }

  @After
  fun tearDown() {
    db.close()
  }

  @Test
  fun `app name string resource is Nyx`() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    assertEquals("Nyx", context.getString(R.string.app_name))
  }

  @Test
  fun `on-disk Room database uses the Nyx database filename`() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    context.deleteDatabase(NyxDatabase.DATABASE_NAME)
    var onDiskDatabase: NyxDatabase? = null
    try {
      onDiskDatabase = Room.databaseBuilder(context, NyxDatabase::class.java, NyxDatabase.DATABASE_NAME)
        .allowMainThreadQueries()
        .build()
      onDiskDatabase.openHelper.writableDatabase.query("SELECT 1").close()

      assertTrue(
        "Expected the real nyx_productivity.db file to be created",
        context.getDatabasePath("nyx_productivity.db").exists()
      )
    } finally {
      onDiskDatabase?.close()
      context.deleteDatabase(NyxDatabase.DATABASE_NAME)
    }
  }

  @Test
  fun `notification channels are visible to Android with Nyx identifiers`() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

    NyxNotificationChannels.ensureCreated(context)

    assertEquals(
      setOf(
        "nyx_reminders",
        "nyx_alarms",
        "nyx_focus",
        "nyx_briefings",
        // Owned by core:sync so the calendar sync worker can report its progress in the shade.
        "nyx_calendar_sync"
      ),
      manager.notificationChannels.map { it.id }.toSet()
    )
  }

  @Test
  fun `room repository persists tasks, triggers widget refresh, and supports FTS search`() = runBlocking {
    val taskRepo = TaskRepositoryImpl(db.taskDao(), db, RecurrenceCalculator(), fakeNotifier, fakeAlarmScheduling)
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
    val taskRepo = TaskRepositoryImpl(db.taskDao(), db, RecurrenceCalculator(), fakeNotifier, fakeAlarmScheduling)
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
    assertTrue(ical.contains("PRODID:-//Nyx//Personal Productivity Suite//EN"))
    assertTrue(ical.contains("UID:backup-task-1@nyx.app"))
    assertTrue(ical.contains("SUMMARY:Quarterly Roadmap"))

    // Delete and restore from JSON
    taskRepo.deleteTaskPermanently("backup-task-1")
    assertEquals(null, taskRepo.observeTaskById("backup-task-1").first())

    backupRepo.importJson(json).getOrThrow()
    val restored = taskRepo.observeTaskById("backup-task-1").first()
    assertEquals("Quarterly Roadmap", restored?.title)
  }

  @Test
  fun `backup and device-transfer rules exclude the exact Nyx secret files`() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val secretFiles = setOf("nyx_secure_session.xml", "nyx_lock.xml")

    fun exclusions(resourceId: Int): Map<String, Set<String>> {
      val parser = context.resources.getXml(resourceId)
      val sectionStack = ArrayDeque<String>()
      val result = linkedMapOf<String, MutableSet<String>>()
      var event = parser.eventType
      try {
        while (event != XmlPullParser.END_DOCUMENT) {
          when (event) {
            XmlPullParser.START_TAG -> {
              val parentSection = sectionStack.lastOrNull()
              sectionStack.addLast(parser.name)
              if (parser.name == "exclude") {
                assertEquals(
                  "Only SharedPreferences may be excluded from backup",
                  "sharedpref",
                  parser.getAttributeValue(null, "domain")
                )
                val path = parser.getAttributeValue(null, "path") ?: ""
                result.getOrPut(parentSection ?: "") { mutableSetOf() }.add(path)
              }
            }
            XmlPullParser.END_TAG -> sectionStack.removeLast()
          }
          event = parser.next()
        }
      } finally {
        parser.close()
      }
      return result
    }

    assertEquals(
      mapOf("full-backup-content" to secretFiles),
      exclusions(R.xml.backup_rules)
    )
    assertEquals(
      mapOf(
        "cloud-backup" to secretFiles,
        "device-transfer" to secretFiles
      ),
      exclusions(R.xml.data_extraction_rules)
    )
  }
}
