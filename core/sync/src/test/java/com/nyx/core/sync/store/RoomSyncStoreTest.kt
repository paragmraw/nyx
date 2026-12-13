package com.nyx.core.sync.store

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.nyx.core.database.NyxDatabase
import com.nyx.core.database.entity.SyncColumns
import com.nyx.core.database.entity.TaskEntity
import com.nyx.core.database.entity.TaskListEntity
import com.nyx.core.network.api.RemoteChange
import com.nyx.core.sync.ConflictDecision
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class RoomSyncStoreTest {
  private lateinit var database: NyxDatabase
  private lateinit var store: RoomSyncStore

  @Before
  fun setUp() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    database = Room.inMemoryDatabaseBuilder(context, NyxDatabase::class.java)
      .allowMainThreadQueries()
      .build()
    store = RoomSyncStore(database)
  }

  @After
  fun tearDown() {
    database.close()
  }

  @Test
  fun `sync store creates Nyx tables in the real SQLite schema`() = runBlocking {
    store.pendingChanges("account")

    val tableNames = mutableSetOf<String>()
    database.openHelper.writableDatabase.query(
      "SELECT name FROM sqlite_master WHERE type = 'table'"
    ).use { cursor ->
      while (cursor.moveToNext()) tableNames += cursor.getString(0)
    }

    val expected = setOf("_nyx_sync_state", "_nyx_sync_entities", "_nyx_sync_conflicts")
    assertEquals(expected, tableNames.intersect(expected))
  }

  @Test
  fun `content hash detects edits and hard delete tombstones without syncStatus changes`() = runBlocking {
    database.taskDao().upsertTask(task(updatedAt = 100))
    val initial = store.pendingChanges("account").single { it.change.entityId == "task-1" }
    store.markApplied("account", initial, serverVersion = 1)
    assertTrue(store.pendingChanges("account").none { it.change.entityId == "task-1" })

    val saved = database.taskDao().observeTaskById("task-1").first()!!.task
    // Keep sync metadata unchanged to prove detection does not rely on syncStatus.
    database.taskDao().upsertTask(saved.copy(title = "Edited offline"))
    val edited = store.pendingChanges("account").single { it.change.entityId == "task-1" }
    assertEquals(1L, edited.change.baseVersion)
    assertEquals("Edited offline", edited.change.payload.getValue("title").jsonPrimitive.content)
    assertTrue("A fresh edit must not inherit the stale stored timestamp", edited.change.updatedAtMillis > 100)

    database.taskDao().deleteTaskPermanently("task-1")
    val tombstone = store.pendingChanges("account").single { it.change.entityId == "task-1" }
    assertTrue(tombstone.change.deleted)
    assertEquals(1L, tombstone.change.baseVersion)
    store.markApplied("account", tombstone, serverVersion = 2)
    assertTrue(store.pendingChanges("account").none { it.change.entityId == "task-1" })
  }

  @Test
  fun `cursor hashes and baselines are scoped per account`() = runBlocking {
    database.taskDao().upsertTask(task(updatedAt = 100))
    val accountAChange = store.pendingChanges("account-a").single()
    store.markApplied("account-a", accountAChange, 1)
    store.applyRemoteChanges("account-a", emptyList(), nextCursor = 44)

    val accountBChange = store.pendingChanges("account-b").single()

    assertEquals(44L, store.cursor("account-a"))
    assertEquals(0L, store.cursor("account-b"))
    assertEquals(0L, accountBChange.change.baseVersion)
  }

  @Test
  fun `remote conflict winner retains losing local task for review`() = runBlocking {
    database.taskDao().upsertTask(task(updatedAt = 100))
    val initial = store.pendingChanges("account").single()
    store.markApplied("account", initial, 1)
    val saved = database.taskDao().observeTaskById("task-1").first()!!.task
    database.taskDao().upsertTask(saved.copy(title = "Losing local", sync = saved.sync.copy(updatedAtMillis = 100)))
    val local = store.pendingChanges("account").single().let { detected ->
      // Force an older local write for this server-wins conflict-path test. Normal stale-metadata
      // edits receive a fresh detection timestamp and are covered by the hash-detection test above.
      detected.copy(change = detected.change.copy(updatedAtMillis = 100))
    }
    val remotePayload = JsonObject(
      local.change.payload.toMutableMap().apply {
        this["title"] = JsonPrimitive("Remote winner")
        this["updatedAtMillis"] = JsonPrimitive(200)
      }
    )

    val decision = store.resolveConflict(
      "account",
      local,
      RemoteChange("tasks", "task-1", 2, 200, false, remotePayload)
    )

    assertEquals(ConflictDecision.RemoteApplied, decision)
    val conflict = store.conflicts("account").single()
    assertEquals("Losing local", conflict.localPayload.getValue("title").jsonPrimitive.content)
    assertEquals("Remote winner", database.taskDao().observeTaskById("task-1").first()?.task?.title)
  }

  @Test
  fun `never synced seed collision keeps the existing server row`() = runBlocking {
    database.taskDao().upsertTask(task(updatedAt = 10_000))
    val local = store.pendingChanges("account").single()
    assertEquals(0L, local.change.baseVersion)
    val remotePayload = JsonObject(
      local.change.payload.toMutableMap().apply {
        this["title"] = JsonPrimitive("Existing cloud value")
        this["updatedAtMillis"] = JsonPrimitive(1)
      }
    )

    val decision = store.resolveConflict(
      "account",
      local,
      RemoteChange("tasks", "task-1", 9, 1, false, remotePayload)
    )

    assertEquals(ConflictDecision.RemoteApplied, decision)
    assertEquals(
      "Existing cloud value",
      database.taskDao().observeTaskById("task-1").first()?.task?.title
    )
  }

  @Test
  fun `remote application orders parents before children across input order`() = runBlocking {
    database.taskDao().upsertList(TaskListEntity(id = "list-1", name = "List"))
    database.taskDao().upsertTask(task(updatedAt = 100).copy(listId = "list-1"))
    val pending = store.pendingChanges("old-account")
    val listChange = pending.single { it.change.entityType == "task_lists" }
    val taskChange = pending.single { it.change.entityType == "tasks" }
    val remote = listOf(taskChange, listChange).map {
      RemoteChange(
        it.change.entityType,
        it.change.entityId,
        1,
        it.change.updatedAtMillis,
        false,
        it.change.payload
      )
    }
    database.taskDao().deleteTaskPermanently("task-1")
    database.openHelper.writableDatabase.delete("task_lists", "id = ?", arrayOf("list-1"))

    val summary = store.applyRemoteChanges("new-account", remote, nextCursor = 8)

    assertEquals(2, summary.appliedRemoteChanges)
    assertEquals("list-1", database.taskDao().observeLists().first().single().id)
    assertEquals("list-1", database.taskDao().observeTaskById("task-1").first()?.task?.listId)
    assertEquals(8L, store.cursor("new-account"))
  }

  private fun task(updatedAt: Long) = TaskEntity(
    id = "task-1",
    title = "Local",
    sync = SyncColumns(updatedAtMillis = updatedAt)
  )
}
