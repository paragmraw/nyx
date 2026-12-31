package com.nyx.core.database.dao

import androidx.room.Dao
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Upsert
import com.nyx.core.database.entity.CalendarDedupOverrideEntity
import com.nyx.core.database.entity.ExternalCalendarAccountEntity
import com.nyx.core.database.entity.ExternalCalendarEventEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface CalendarDao {
  @Query("SELECT * FROM external_calendar_accounts ORDER BY displayName ASC")
  fun observeAccounts(): Flow<List<ExternalCalendarAccountEntity>>

  @Query("SELECT * FROM external_calendar_accounts ORDER BY displayName ASC")
  suspend fun getAccountsSnapshot(): List<ExternalCalendarAccountEntity>

  @Upsert
  suspend fun upsertAccount(account: ExternalCalendarAccountEntity)

  @Query("DELETE FROM external_calendar_accounts WHERE id = :accountId")
  suspend fun deleteAccount(accountId: String)

  @Query("UPDATE external_calendar_accounts SET isEnabled = :enabled WHERE id = :accountId")
  suspend fun setAccountEnabled(accountId: String, enabled: Boolean)

  @Query(
    """
    SELECT e.* FROM external_calendar_events e
    INNER JOIN external_calendar_accounts a ON e.accountId = a.id
    WHERE a.isEnabled = 1 AND e.endMillis >= :startMillis AND e.startMillis <= :endMillis
    ORDER BY e.startMillis ASC
    """
  )
  fun observeEventsInRange(startMillis: Long, endMillis: Long): Flow<List<ExternalCalendarEventEntity>>

  @Query(
    """
    SELECT e.* FROM external_calendar_events e
    INNER JOIN external_calendar_accounts a ON e.accountId = a.id
    WHERE a.isEnabled = 1
    ORDER BY e.startMillis ASC
    """
  )
  fun observeAllEnabledEvents(): Flow<List<ExternalCalendarEventEntity>>

  @Query(
    """
    SELECT e.* FROM external_calendar_events e
    INNER JOIN external_calendar_accounts a ON e.accountId = a.id
    WHERE a.isEnabled = 1 AND e.endMillis >= :startMillis AND e.startMillis <= :endMillis
    ORDER BY e.startMillis ASC
    """
  )
  suspend fun getEnabledEventsInRangeSnapshot(startMillis: Long, endMillis: Long): List<ExternalCalendarEventEntity>

  @Query("SELECT * FROM external_calendar_events WHERE accountId = :accountId AND linkedTaskId IS NOT NULL AND linkedTaskId != ''")
  suspend fun getLinkedEventsForAccount(accountId: String): List<ExternalCalendarEventEntity>

  @Upsert
  suspend fun upsertEvents(events: List<ExternalCalendarEventEntity>)

  @Query("DELETE FROM external_calendar_events WHERE accountId = :accountId")
  suspend fun clearEventsForAccount(accountId: String)

  @Transaction
  suspend fun replaceEventsForAccount(accountId: String, events: List<ExternalCalendarEventEntity>) {
    clearEventsForAccount(accountId)
    if (events.isNotEmpty()) {
      upsertEvents(events)
    }
  }

  @Query("DELETE FROM external_calendar_events WHERE id = :eventId")
  suspend fun deleteEvent(eventId: String)

  @Query("UPDATE external_calendar_events SET linkedTaskId = :taskId WHERE id = :eventId")
  suspend fun linkEventToTask(eventId: String, taskId: String)

  @Query("SELECT * FROM calendar_dedup_overrides ORDER BY createdAtMillis DESC")
  fun observeDedupOverrides(): Flow<List<CalendarDedupOverrideEntity>>

  @Query("SELECT * FROM calendar_dedup_overrides ORDER BY createdAtMillis DESC")
  suspend fun getDedupOverridesSnapshot(): List<CalendarDedupOverrideEntity>

  @Upsert
  suspend fun upsertDedupOverride(override: CalendarDedupOverrideEntity)

  @Query("DELETE FROM calendar_dedup_overrides WHERE id = :overrideId")
  suspend fun deleteDedupOverride(overrideId: String)
}
