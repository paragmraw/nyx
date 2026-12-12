package com.example.core.sync.store

import android.content.ContentValues
import android.database.Cursor
import android.database.sqlite.SQLiteException
import androidx.room.withTransaction
import androidx.sqlite.db.SupportSQLiteDatabase
import com.example.core.database.MeridianDatabase
import com.example.core.network.api.PushChange
import com.example.core.network.api.RemoteChange
import com.example.core.sync.ApplySummary
import com.example.core.sync.ConflictDecision
import com.example.core.sync.LocalChange
import com.example.core.sync.SyncConflict
import com.example.core.sync.SyncLocalStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import javax.inject.Inject
import javax.inject.Singleton

/** Raw table-envelope synchronization with account-scoped cursor, baselines, and conflict history. */
@Singleton
class RoomSyncStore @Inject constructor(
  private val database: MeridianDatabase
) : SyncLocalStore {
  private data class Book(
    val entityType: String,
    val entityId: String,
    val remoteVersion: Long,
    val baselineHash: String?,
    val lastPayload: JsonObject,
    val localUpdatedAtMillis: Long
  )

  private data class Row(val payload: JsonObject, val hash: String)

  private val sqlite: SupportSQLiteDatabase get() = database.openHelper.writableDatabase
  private val schemaMutex = Mutex()
  @Volatile private var schemaReady = false

  override suspend fun pendingChanges(accountId: String): List<LocalChange> = withContext(Dispatchers.IO) {
    ensureSchema()
    val books = readBooks(accountId).associateBy { it.entityType to it.entityId }
    val result = mutableListOf<LocalChange>()
    val now = System.currentTimeMillis()

    for (descriptor in SyncTables.ALL) {
      val seen = mutableSetOf<String>()
      queryRows(descriptor).use { cursor ->
        while (cursor.moveToNext()) {
          val payload = readPayload(cursor, descriptor)
          val entityId = descriptor.entityId(payload)
          seen += entityId
          val hash = ChangeHasher.hash(payload)
          val key = descriptor.entityType to entityId
          val book = books[key]
          val storedTimestamp = payload.timestamp(descriptor)
          val previousTimestamp = book?.lastPayload?.timestamp(descriptor)
          val timestamp = when {
            book == null -> storedTimestamp ?: now
            // Honour repositories that maintain timestamps, but do not let an unchanged/stale
            // timestamp make a freshly detected offline edit lose last-write-wins.
            storedTimestamp != null && storedTimestamp != previousTimestamp -> storedTimestamp
            else -> now
          }
          val deleted = payload.isSoftDeleted()
          if (book == null || book.baselineHash != hash) {
            val baseVersion = book?.remoteVersion ?: 0L
            result += LocalChange(
              PushChange(
                entityType = descriptor.entityType,
                entityId = entityId,
                baseVersion = baseVersion,
                updatedAtMillis = timestamp,
                deleted = deleted,
                payload = payload
              ),
              hash
            )
            upsertBook(
              accountId,
              Book(
                descriptor.entityType,
                entityId,
                baseVersion,
                book?.baselineHash,
                payload,
                timestamp
              )
            )
          }
        }
      }

      // A previously observed row that is now absent is a hard-delete tombstone. Brand-new local
      // rows deleted before their first upload need no server round trip.
      books.values.filter { it.entityType == descriptor.entityType && it.entityId !in seen }
        .forEach { book ->
          if (book.remoteVersion == 0L) {
            deleteBook(accountId, book.entityType, book.entityId)
          } else {
            val payload = book.lastPayload
            result += LocalChange(
              PushChange(
                entityType = book.entityType,
                entityId = book.entityId,
                baseVersion = book.remoteVersion,
                updatedAtMillis = now,
                deleted = true,
                payload = payload
              ),
              ChangeHasher.hash(payload)
            )
            upsertBook(accountId, book.copy(lastPayload = payload, localUpdatedAtMillis = now))
          }
        }
    }
    orderLocalChanges(result)
  }

  override suspend fun markApplied(accountId: String, change: LocalChange, serverVersion: Long) =
    withContext(Dispatchers.IO) {
      ensureSchema()
      database.withTransaction {
        val descriptor = SyncTables.BY_TYPE.getValue(change.change.entityType)
        val current = readRow(descriptor, change.change.payload)
        if (change.change.deleted && current == null) {
          deleteBook(accountId, descriptor.entityType, change.change.entityId)
        } else {
          upsertBook(
            accountId,
            Book(
              descriptor.entityType,
              change.change.entityId,
              serverVersion,
              change.contentHash,
              change.change.payload,
              change.change.updatedAtMillis
            )
          )
          // If the user edited the row while the request was in flight, retain the sent hash as
          // the baseline and leave syncStatus pending. The next scan will upload the newer edit.
          if (current != null && current.hash == change.contentHash) {
            updateSyncColumns(descriptor, current.payload, serverVersion)
          }
        }
      }
      database.invalidationTracker.refreshVersionsAsync()
    }

  override suspend fun resolveConflict(
    accountId: String,
    local: LocalChange,
    remote: RemoteChange
  ): ConflictDecision = withContext(Dispatchers.IO) {
    ensureSchema()
    val normalized = normalize(remote) ?: return@withContext ConflictDecision.RemoteApplied
    // A base-version-zero collision is normally a fresh install's seeded default list/matrix
    // meeting the real server row. Never let newly created local defaults overwrite cloud data.
    if (local.change.baseVersion > 0 && local.change.updatedAtMillis > normalized.updatedAtMillis) {
      database.withTransaction {
        val existing = readBook(accountId, local.change.entityType, local.change.entityId)
        upsertBook(
          accountId,
          Book(
            local.change.entityType,
            local.change.entityId,
            normalized.version,
            existing?.baselineHash,
            local.change.payload,
            local.change.updatedAtMillis
          )
        )
      }
      ConflictDecision.RetryLocal(
        local.copy(change = local.change.copy(baseVersion = normalized.version))
      )
    } else {
      database.withTransaction {
        applyRemoteForced(accountId, normalized, local.change.payload, recordConflict = true)
      }
      database.invalidationTracker.refreshVersionsAsync()
      ConflictDecision.RemoteApplied
    }
  }

  override suspend fun applyRemoteChanges(
    accountId: String,
    changes: List<RemoteChange>,
    nextCursor: Long
  ): ApplySummary = withContext(Dispatchers.IO) {
    ensureSchema()
    val normalized = changes.mapNotNull(::normalize)
    val ordered = orderRemoteChanges(normalized)
    val localWinners = mutableListOf<LocalChange>()
    var applied = 0
    database.withTransaction {
      for (remote in ordered) {
        val descriptor = SyncTables.BY_TYPE.getValue(remote.entityType)
        val current = readRow(descriptor, remote.payload)
        val book = readBook(accountId, remote.entityType, remote.entityId)
        val localDirty = if (current != null) {
          book == null || book.baselineHash != current.hash
        } else {
          book != null && !remote.deleted
        }

        if (localDirty) {
          val localPayload = current?.payload ?: book!!.lastPayload
          val localTimestamp = book?.localUpdatedAtMillis
            ?: current?.payload?.timestamp(descriptor)
            ?: remote.updatedAtMillis
          val local = LocalChange(
            PushChange(
              descriptor.entityType,
              remote.entityId,
              remote.version,
              localTimestamp,
              current?.payload?.isSoftDeleted() ?: true,
              localPayload
            ),
            current?.hash ?: ChangeHasher.hash(localPayload)
          )
          if (localTimestamp > remote.updatedAtMillis) {
            upsertBook(
              accountId,
              Book(
                remote.entityType,
                remote.entityId,
                remote.version,
                book?.baselineHash,
                localPayload,
                localTimestamp
              )
            )
            localWinners += local
            continue
          }
          applyRemoteForced(accountId, remote, localPayload, recordConflict = true)
          applied++
        } else {
          applyRemoteForced(accountId, remote, localPayload = null, recordConflict = false)
          applied++
        }
      }
      saveCursor(accountId, nextCursor)
    }
    if (applied > 0) database.invalidationTracker.refreshVersionsAsync()
    ApplySummary(applied, localWinners)
  }

  override suspend fun cursor(accountId: String): Long = withContext(Dispatchers.IO) {
    ensureSchema()
    sqlite.query(
      "SELECT value FROM $STATE_TABLE WHERE accountId = ? AND key = 'cursor'",
      arrayOf(accountId)
    ).use { cursor ->
      if (cursor.moveToFirst()) cursor.getString(0).toLongOrNull() ?: 0L else 0L
    }
  }

  override suspend fun conflicts(accountId: String): List<SyncConflict> = withContext(Dispatchers.IO) {
    ensureSchema()
    sqlite.query(
      "SELECT entityType, entityId, detectedAtMillis, localPayload, remotePayload " +
        "FROM $CONFLICT_TABLE WHERE accountId = ? ORDER BY detectedAtMillis DESC",
      arrayOf(accountId)
    ).use { cursor ->
      buildList {
        while (cursor.moveToNext()) {
          add(
            SyncConflict(
              accountId = accountId,
              entityType = cursor.getString(0),
              entityId = cursor.getString(1),
              detectedAtMillis = cursor.getLong(2),
              localPayload = Json.parseToJsonElement(cursor.getString(3)) as JsonObject,
              remotePayload = Json.parseToJsonElement(cursor.getString(4)) as JsonObject
            )
          )
        }
      }
    }
  }

  /** The remote winner is retained atomically; a losing task payload is kept for later review. */
  private fun applyRemoteForced(
    accountId: String,
    remote: RemoteChange,
    localPayload: JsonObject?,
    recordConflict: Boolean
  ) {
    val descriptor = SyncTables.BY_TYPE.getValue(remote.entityType)
    if (recordConflict && localPayload != null && remote.entityType == "tasks") {
      saveConflict(accountId, remote, localPayload)
    }
    if (remote.deleted && !descriptor.softDelete) {
      sqlite.delete(descriptor.entityType, whereClause(descriptor), whereArgs(descriptor, remote.payload))
      deleteBook(accountId, remote.entityType, remote.entityId)
      return
    }

    val values = contentValues(descriptor, remote.payload)
    if (descriptor.hasSyncColumns) {
      values.put("syncVersion", remote.version)
      values.put("syncStatus", "SYNCED")
      values.put("remoteId", remote.entityId)
      values.put("isDeleted", if (remote.deleted) 1 else 0)
      if (remote.deleted) {
        val deletedAt = remote.payload["deletedAtMillis"]?.jsonPrimitive?.longOrNull
          ?: remote.updatedAtMillis
        values.put("deletedAtMillis", deletedAt)
      } else {
        values.putNull("deletedAtMillis")
      }
    }
    updateThenInsert(descriptor, values, remote.payload)
    val appliedPayload = readRow(descriptor, remote.payload)?.payload ?: filteredPayload(descriptor, remote.payload)
    upsertBook(
      accountId,
      Book(
        remote.entityType,
        remote.entityId,
        remote.version,
        ChangeHasher.hash(appliedPayload),
        appliedPayload,
        remote.updatedAtMillis
      )
    )
  }

  private fun updateThenInsert(
    descriptor: SyncTableDescriptor,
    values: ContentValues,
    keyPayload: JsonObject
  ) {
    val updated = sqlite.update(
      descriptor.entityType,
      SQLiteDatabaseConflictAbort,
      values,
      whereClause(descriptor),
      whereArgs(descriptor, keyPayload)
    )
    if (updated == 0) {
      val inserted = sqlite.insert(descriptor.entityType, SQLiteDatabaseConflictAbort, values)
      if (inserted == -1L) throw SQLiteException("Could not apply remote ${descriptor.entityType} row.")
    }
  }

  private fun updateSyncColumns(descriptor: SyncTableDescriptor, payload: JsonObject, version: Long) {
    if (!descriptor.hasSyncColumns) return
    val values = ContentValues().apply {
      put("syncVersion", version)
      put("syncStatus", "SYNCED")
      put("remoteId", descriptor.entityId(payload))
    }
    sqlite.update(
      descriptor.entityType,
      SQLiteDatabaseConflictAbort,
      values,
      whereClause(descriptor),
      whereArgs(descriptor, payload)
    )
  }

  private fun normalize(change: RemoteChange): RemoteChange? {
    val descriptor = SyncTables.BY_TYPE[change.entityType] ?: return null
    val payload = filteredPayload(descriptor, change.payload)
    val entityId = descriptor.entityId(payload)
    return change.copy(entityId = entityId, payload = payload)
  }

  private fun filteredPayload(descriptor: SyncTableDescriptor, payload: JsonObject): JsonObject =
    JsonObject(descriptor.columns.mapNotNull { column -> payload[column]?.let { column to it } }.toMap())

  private fun queryRows(descriptor: SyncTableDescriptor): Cursor {
    val columns = descriptor.columns.joinToString(",") { "\"$it\"" }
    return sqlite.query("SELECT $columns FROM \"${descriptor.entityType}\"")
  }

  private fun readRow(descriptor: SyncTableDescriptor, keyPayload: JsonObject): Row? {
    val columns = descriptor.columns.joinToString(",") { "\"$it\"" }
    return sqlite.query(
      "SELECT $columns FROM \"${descriptor.entityType}\" WHERE ${whereClause(descriptor)} LIMIT 1",
      whereArgs(descriptor, keyPayload)
    ).use { cursor ->
      if (!cursor.moveToFirst()) return@use null
      val payload = readPayload(cursor, descriptor)
      Row(payload, ChangeHasher.hash(payload))
    }
  }

  private fun readPayload(cursor: Cursor, descriptor: SyncTableDescriptor): JsonObject {
    val values = mutableMapOf<String, kotlinx.serialization.json.JsonElement>()
    descriptor.columns.forEachIndexed { index, column ->
      values[column] = when (cursor.getType(index)) {
        Cursor.FIELD_TYPE_NULL -> JsonNull
        Cursor.FIELD_TYPE_INTEGER -> JsonPrimitive(cursor.getLong(index))
        Cursor.FIELD_TYPE_FLOAT -> JsonPrimitive(cursor.getDouble(index))
        Cursor.FIELD_TYPE_STRING -> JsonPrimitive(cursor.getString(index))
        Cursor.FIELD_TYPE_BLOB -> throw SQLiteException("BLOB columns are not supported in sync envelopes: $column")
        else -> JsonNull
      }
    }
    return JsonObject(values)
  }

  private fun contentValues(descriptor: SyncTableDescriptor, payload: JsonObject): ContentValues {
    val values = ContentValues()
    for (column in descriptor.columns) {
      val element = payload[column] ?: continue
      if (element is JsonNull) {
        values.putNull(column)
        continue
      }
      val primitive = element.jsonPrimitive
      when {
        primitive.isString -> values.put(column, primitive.content)
        primitive.booleanOrNull != null -> values.put(column, if (primitive.booleanOrNull == true) 1 else 0)
        primitive.longOrNull != null -> values.put(column, primitive.longOrNull!!)
        primitive.doubleOrNull != null -> values.put(column, primitive.doubleOrNull!!)
        else -> values.put(column, primitive.content)
      }
    }
    return values
  }

  private fun whereClause(descriptor: SyncTableDescriptor): String =
    descriptor.primaryKeyColumns.joinToString(" AND ") { "\"$it\" = ?" }

  private fun whereArgs(descriptor: SyncTableDescriptor, payload: JsonObject): Array<String> =
    descriptor.primaryKeyColumns.map { payload.getValue(it).jsonPrimitive.content }.toTypedArray()

  private fun JsonObject.timestamp(descriptor: SyncTableDescriptor): Long? =
    descriptor.timestampColumn?.let { this[it]?.jsonPrimitive?.longOrNull }

  private fun JsonObject.isSoftDeleted(): Boolean =
    this["isDeleted"]?.jsonPrimitive?.let { it.longOrNull == 1L || it.booleanOrNull == true } == true

  private fun readBooks(accountId: String): List<Book> = sqlite.query(
    "SELECT entityType, entityId, remoteVersion, baselineHash, lastPayload, localUpdatedAtMillis " +
      "FROM $BOOK_TABLE WHERE accountId = ?",
    arrayOf(accountId)
  ).use { cursor ->
    buildList {
      while (cursor.moveToNext()) {
        add(
          Book(
            cursor.getString(0),
            cursor.getString(1),
            cursor.getLong(2),
            if (cursor.isNull(3)) null else cursor.getString(3),
            Json.parseToJsonElement(cursor.getString(4)) as JsonObject,
            cursor.getLong(5)
          )
        )
      }
    }
  }

  private fun readBook(accountId: String, entityType: String, entityId: String): Book? = sqlite.query(
    "SELECT remoteVersion, baselineHash, lastPayload, localUpdatedAtMillis FROM $BOOK_TABLE " +
      "WHERE accountId = ? AND entityType = ? AND entityId = ?",
    arrayOf(accountId, entityType, entityId)
  ).use { cursor ->
    if (!cursor.moveToFirst()) return@use null
    Book(
      entityType,
      entityId,
      cursor.getLong(0),
      if (cursor.isNull(1)) null else cursor.getString(1),
      Json.parseToJsonElement(cursor.getString(2)) as JsonObject,
      cursor.getLong(3)
    )
  }

  private fun upsertBook(accountId: String, book: Book) {
    val values = ContentValues().apply {
      put("accountId", accountId)
      put("entityType", book.entityType)
      put("entityId", book.entityId)
      put("remoteVersion", book.remoteVersion)
      if (book.baselineHash == null) putNull("baselineHash") else put("baselineHash", book.baselineHash)
      put("lastPayload", book.lastPayload.toString())
      put("localUpdatedAtMillis", book.localUpdatedAtMillis)
    }
    sqlite.insert(BOOK_TABLE, SQLiteDatabaseConflictReplace, values)
  }

  private fun deleteBook(accountId: String, entityType: String, entityId: String) {
    sqlite.delete(
      BOOK_TABLE,
      "accountId = ? AND entityType = ? AND entityId = ?",
      arrayOf(accountId, entityType, entityId)
    )
  }

  private fun saveCursor(accountId: String, cursor: Long) {
    val values = ContentValues().apply {
      put("accountId", accountId)
      put("key", "cursor")
      put("value", cursor.coerceAtLeast(0L).toString())
    }
    sqlite.insert(STATE_TABLE, SQLiteDatabaseConflictReplace, values)
  }

  private fun saveConflict(accountId: String, remote: RemoteChange, localPayload: JsonObject) {
    val values = ContentValues().apply {
      put("accountId", accountId)
      put("entityType", remote.entityType)
      put("entityId", remote.entityId)
      put("detectedAtMillis", System.currentTimeMillis())
      put("localPayload", localPayload.toString())
      put("remotePayload", remote.payload.toString())
    }
    sqlite.insert(CONFLICT_TABLE, SQLiteDatabaseConflictReplace, values)
  }

  private suspend fun ensureSchema() {
    if (schemaReady) return
    schemaMutex.withLock {
      if (schemaReady) return
      sqlite.execSQL(
        "CREATE TABLE IF NOT EXISTS $STATE_TABLE (" +
          "accountId TEXT NOT NULL, key TEXT NOT NULL, value TEXT, " +
          "PRIMARY KEY(accountId, key))"
      )
      sqlite.execSQL(
        "CREATE TABLE IF NOT EXISTS $BOOK_TABLE (" +
          "accountId TEXT NOT NULL, entityType TEXT NOT NULL, entityId TEXT NOT NULL, " +
          "remoteVersion INTEGER NOT NULL DEFAULT 0, baselineHash TEXT, " +
          "lastPayload TEXT NOT NULL, localUpdatedAtMillis INTEGER NOT NULL, " +
          "PRIMARY KEY(accountId, entityType, entityId))"
      )
      sqlite.execSQL(
        "CREATE TABLE IF NOT EXISTS $CONFLICT_TABLE (" +
          "accountId TEXT NOT NULL, entityType TEXT NOT NULL, entityId TEXT NOT NULL, " +
          "detectedAtMillis INTEGER NOT NULL, localPayload TEXT NOT NULL, remotePayload TEXT NOT NULL, " +
          "PRIMARY KEY(accountId, entityType, entityId))"
      )
      schemaReady = true
    }
  }

  private fun orderLocalChanges(changes: List<LocalChange>): List<LocalChange> {
    val byId = changes.associateBy { it.change.entityType to it.change.entityId }
    val depths = mutableMapOf<Pair<String, String>, Int>()
    fun depth(change: LocalChange, visiting: Set<Pair<String, String>> = emptySet()): Int {
      val key = change.change.entityType to change.change.entityId
      depths[key]?.let { return it }
      if (key in visiting) return 0
      val parentColumn = SyncTables.BY_TYPE[change.change.entityType]?.selfParentColumn
      val parentId = parentColumn?.let { change.change.payload[it]?.jsonPrimitive?.content }
      val parent = parentId?.let { byId[change.change.entityType to it] }
      return if (parent == null) 0 else depth(parent, visiting + key) + 1
    }
    changes.forEach { depths[it.change.entityType to it.change.entityId] = depth(it) }
    return changes.sortedWith { left, right ->
      val leftChange = left.change
      val rightChange = right.change
      when {
        leftChange.deleted != rightChange.deleted -> if (leftChange.deleted) 1 else -1
        leftChange.deleted -> {
          val tableOrder = SyncTables.order(rightChange.entityType).compareTo(SyncTables.order(leftChange.entityType))
          if (tableOrder != 0) tableOrder else
            depths.getValue(rightChange.entityType to rightChange.entityId)
              .compareTo(depths.getValue(leftChange.entityType to leftChange.entityId))
        }
        else -> {
          val tableOrder = SyncTables.order(leftChange.entityType).compareTo(SyncTables.order(rightChange.entityType))
          if (tableOrder != 0) tableOrder else
            depths.getValue(leftChange.entityType to leftChange.entityId)
              .compareTo(depths.getValue(rightChange.entityType to rightChange.entityId))
        }
      }
    }
  }

  private fun orderRemoteChanges(changes: List<RemoteChange>): List<RemoteChange> {
    val byId = changes.associateBy { it.entityType to it.entityId }
    val depths = mutableMapOf<Pair<String, String>, Int>()
    fun depth(change: RemoteChange, visiting: Set<Pair<String, String>> = emptySet()): Int {
      val key = change.entityType to change.entityId
      depths[key]?.let { return it }
      if (key in visiting) return 0
      val parentColumn = SyncTables.BY_TYPE[change.entityType]?.selfParentColumn
      val parentId = parentColumn?.let { change.payload[it]?.jsonPrimitive?.content }
      val parent = parentId?.let { byId[change.entityType to it] }
      return if (parent == null) 0 else depth(parent, visiting + key) + 1
    }
    changes.forEach { depths[it.entityType to it.entityId] = depth(it) }
    return changes.sortedWith { left, right ->
      when {
        left.deleted != right.deleted -> if (left.deleted) 1 else -1
        left.deleted -> {
          val tableOrder = SyncTables.order(right.entityType).compareTo(SyncTables.order(left.entityType))
          if (tableOrder != 0) tableOrder else
            depths.getValue(right.entityType to right.entityId).compareTo(depths.getValue(left.entityType to left.entityId))
        }
        else -> {
          val tableOrder = SyncTables.order(left.entityType).compareTo(SyncTables.order(right.entityType))
          if (tableOrder != 0) tableOrder else
            depths.getValue(left.entityType to left.entityId).compareTo(depths.getValue(right.entityType to right.entityId))
        }
      }
    }
  }

  private companion object {
    const val STATE_TABLE = "_daycraft_sync_state"
    const val BOOK_TABLE = "_daycraft_sync_entities"
    const val CONFLICT_TABLE = "_daycraft_sync_conflicts"
    const val SQLiteDatabaseConflictAbort = 0
    const val SQLiteDatabaseConflictReplace = 5
  }
}
