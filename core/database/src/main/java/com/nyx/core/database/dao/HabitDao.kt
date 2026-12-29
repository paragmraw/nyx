package com.nyx.core.database.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Upsert
import com.nyx.core.database.entity.HabitEntity
import com.nyx.core.database.entity.HabitLogEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface HabitDao {
  @Query("SELECT * FROM habits WHERE isDeleted = 0 AND isArchived = 0 ORDER BY section ASC, sortOrder ASC, name ASC")
  fun observeActiveHabits(): Flow<List<HabitEntity>>

  @Query("SELECT * FROM habits WHERE isDeleted = 0 ORDER BY isArchived ASC, sortOrder ASC")
  fun observeAllHabits(): Flow<List<HabitEntity>>

  @Query("SELECT * FROM habits WHERE id = :habitId AND isDeleted = 0 LIMIT 1")
  fun observeHabitById(habitId: String): Flow<HabitEntity?>

  @Upsert
  suspend fun upsertHabit(habit: HabitEntity)

  @Query("UPDATE habits SET isArchived = 1, updatedAtMillis = :updatedAtMillis WHERE id = :habitId")
  suspend fun archiveHabit(habitId: String, updatedAtMillis: Long)

  @Query("SELECT * FROM habit_logs WHERE epochDay >= :startEpochDay AND epochDay <= :endEpochDay ORDER BY epochDay ASC")
  fun observeLogsInRange(startEpochDay: Long, endEpochDay: Long): Flow<List<HabitLogEntity>>

  @Query("SELECT * FROM habit_logs WHERE habitId = :habitId ORDER BY epochDay DESC")
  fun observeLogsForHabit(habitId: String): Flow<List<HabitLogEntity>>

  /**
   * Every completed check-in day across all habits. Streaks are computed when habits are read
   * (not only when a log is written) so a missed day makes the streak decay overnight instead of
   * freezing at its last value.
   */
  @Query("SELECT habitId, epochDay FROM habit_logs WHERE isCompleted = 1 ORDER BY epochDay DESC")
  fun observeCompletedLogDays(): Flow<List<HabitCompletedDay>>

  // REPLACE, not @Upsert: the table has a unique (habitId, epochDay) index while callers invent
  // different primary keys for the same day (a UUID per caller vs "habitId-epochDay"). @Upsert
  // only resolves on the primary key, so the second insert for a day threw a constraint violation.
  @Insert(onConflict = OnConflictStrategy.REPLACE)
  suspend fun upsertLog(log: HabitLogEntity)

  @Query("DELETE FROM habit_logs WHERE habitId = :habitId AND epochDay = :epochDay")
  suspend fun deleteLogForDay(habitId: String, epochDay: Long)
}

/** Projection row for [HabitDao.observeCompletedLogDays]. */
data class HabitCompletedDay(
  val habitId: String,
  val epochDay: Long
)
