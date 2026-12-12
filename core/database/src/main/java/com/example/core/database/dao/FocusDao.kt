package com.example.core.database.dao

import androidx.room.Dao
import androidx.room.Query
import androidx.room.Upsert
import com.example.core.database.entity.FocusSessionEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface FocusDao {
  @Query(
    """
    SELECT * FROM focus_sessions
    WHERE isDeleted = 0 AND startMillis >= :startMillis AND startMillis <= :endMillis
    ORDER BY startMillis DESC
    """
  )
  fun observeSessionsInRange(startMillis: Long, endMillis: Long): Flow<List<FocusSessionEntity>>

  @Query("SELECT * FROM focus_sessions WHERE isDeleted = 0 AND taskId = :taskId ORDER BY startMillis DESC")
  fun observeSessionsForTask(taskId: String): Flow<List<FocusSessionEntity>>

  @Query(
    """
    SELECT COALESCE(SUM(actualDurationSeconds + overtimeSeconds), 0)
    FROM focus_sessions
    WHERE isDeleted = 0 AND startMillis >= :startMillis AND startMillis <= :endMillis
    """
  )
  fun observeTotalFocusSecondsInRange(startMillis: Long, endMillis: Long): Flow<Int>

  @Upsert
  suspend fun upsertSession(session: FocusSessionEntity)

  @Query("DELETE FROM focus_sessions WHERE id IN (:sessionIds)")
  suspend fun deleteSessions(sessionIds: List<String>)
}
