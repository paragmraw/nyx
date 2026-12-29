package com.nyx.core.database.dao

import androidx.room.Dao
import androidx.room.Query
import androidx.room.Upsert
import com.nyx.core.database.entity.AssistantMemoryEntity
import com.nyx.core.database.entity.AssistantSessionEntity

@Dao
interface AssistantDao {
  @Query("SELECT * FROM assistant_sessions ORDER BY updatedAtMillis DESC")
  suspend fun getAllSessions(): List<AssistantSessionEntity>

  @Upsert
  suspend fun upsertSession(session: AssistantSessionEntity)

  @Query("DELETE FROM assistant_sessions WHERE id = :sessionId")
  suspend fun deleteSession(sessionId: String)

  @Query("SELECT * FROM assistant_memories ORDER BY updatedAtMillis DESC")
  suspend fun getAllMemories(): List<AssistantMemoryEntity>

  @Upsert
  suspend fun upsertMemory(memory: AssistantMemoryEntity)

  @Query("DELETE FROM assistant_memories WHERE id = :memoryId")
  suspend fun deleteMemory(memoryId: String)
}
