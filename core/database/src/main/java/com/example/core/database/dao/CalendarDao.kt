package com.example.core.database.dao

import androidx.room.Dao
import androidx.room.Query
import androidx.room.Upsert
import com.example.core.database.entity.ExternalCalendarAccountEntity
import com.example.core.database.entity.ExternalCalendarEventEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface CalendarDao {
  @Query("SELECT * FROM external_calendar_accounts ORDER BY displayName ASC")
  fun observeAccounts(): Flow<List<ExternalCalendarAccountEntity>>

  @Upsert
  suspend fun upsertAccount(account: ExternalCalendarAccountEntity)

  @Query("DELETE FROM external_calendar_accounts WHERE id = :accountId")
  suspend fun deleteAccount(accountId: String)

  @Query(
    """
    SELECT e.* FROM external_calendar_events e
    INNER JOIN external_calendar_accounts a ON e.accountId = a.id
    WHERE a.isEnabled = 1 AND e.endMillis >= :startMillis AND e.startMillis <= :endMillis
    ORDER BY e.startMillis ASC
    """
  )
  fun observeEventsInRange(startMillis: Long, endMillis: Long): Flow<List<ExternalCalendarEventEntity>>

  @Upsert
  suspend fun upsertEvents(events: List<ExternalCalendarEventEntity>)

  @Query("DELETE FROM external_calendar_events WHERE accountId = :accountId")
  suspend fun clearEventsForAccount(accountId: String)
}
