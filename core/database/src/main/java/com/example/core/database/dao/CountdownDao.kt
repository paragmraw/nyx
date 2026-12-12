package com.example.core.database.dao

import androidx.room.Dao
import androidx.room.Query
import androidx.room.Upsert
import com.example.core.database.entity.CountdownEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface CountdownDao {
  @Query("SELECT * FROM countdowns WHERE isDeleted = 0 ORDER BY isPinned DESC, targetEpochMillis ASC")
  fun observeCountdowns(): Flow<List<CountdownEntity>>

  @Query("SELECT * FROM countdowns WHERE isDeleted = 0 AND isPinned = 1 ORDER BY targetEpochMillis ASC")
  fun observePinnedCountdowns(): Flow<List<CountdownEntity>>

  @Upsert
  suspend fun upsertCountdown(item: CountdownEntity)

  @Query("DELETE FROM countdowns WHERE id = :id")
  suspend fun deleteCountdown(id: String)
}
