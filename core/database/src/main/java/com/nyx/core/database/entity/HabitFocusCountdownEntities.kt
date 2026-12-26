package com.nyx.core.database.entity

import androidx.room.Embedded
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey
import com.nyx.core.domain.model.AmbientSoundscape
import com.nyx.core.domain.model.CalendarAvailability
import com.nyx.core.domain.model.CalendarEventCategory
import com.nyx.core.domain.model.CalendarProviderType
import com.nyx.core.domain.model.CalendarResponseStatus
import com.nyx.core.domain.model.CountdownDisplayUnit
import com.nyx.core.domain.model.CountdownMode
import com.nyx.core.domain.model.FocusMode
import com.nyx.core.domain.model.HabitFrequencyType
import com.nyx.core.domain.model.HabitGoalType
import com.nyx.core.domain.model.HabitSection
import com.nyx.core.domain.model.MoodRating

@Entity(tableName = "habits", indices = [Index("section"), Index("isArchived")])
data class HabitEntity(
  @PrimaryKey val id: String,
  val name: String,
  val iconName: String = "bolt",
  val colorHex: String = "#10B981",
  val motivationalQuote: String = "",
  val section: HabitSection = HabitSection.MORNING,
  val frequencyType: HabitFrequencyType = HabitFrequencyType.DAILY,
  val daysOfWeekMask: Int = 0b1111111,
  val targetTimesPerPeriod: Int = 7,
  val goalType: HabitGoalType = HabitGoalType.BINARY,
  val numericTarget: Float = 1f,
  val numericUnit: String = "",
  val reminderMinutesOfDay: List<Int> = emptyList(),
  val showInToday: Boolean = true,
  val showInCalendar: Boolean = true,
  val currentStreak: Int = 0,
  val bestStreak: Int = 0,
  val isArchived: Boolean = false,
  val sortOrder: Int = 0,
  val createdAtMillis: Long = System.currentTimeMillis(),
  @Embedded val sync: SyncColumns = SyncColumns()
)

@Entity(
  tableName = "habit_logs",
  foreignKeys = [
    ForeignKey(
      entity = HabitEntity::class,
      parentColumns = ["id"],
      childColumns = ["habitId"],
      onDelete = ForeignKey.CASCADE
    )
  ],
  indices = [Index("habitId"), Index("epochDay"), Index(value = ["habitId", "epochDay"], unique = true)]
)
data class HabitLogEntity(
  @PrimaryKey val id: String,
  val habitId: String,
  val epochDay: Long,
  val value: Float = 1f,
  val targetValue: Float = 1f,
  val isCompleted: Boolean = true,
  val journalNote: String = "",
  val mood: MoodRating? = null,
  val loggedAtMillis: Long = System.currentTimeMillis()
)

@Entity(
  tableName = "focus_sessions",
  foreignKeys = [
    ForeignKey(
      entity = TaskEntity::class,
      parentColumns = ["id"],
      childColumns = ["taskId"],
      onDelete = ForeignKey.SET_NULL
    ),
    ForeignKey(
      entity = HabitEntity::class,
      parentColumns = ["id"],
      childColumns = ["habitId"],
      onDelete = ForeignKey.SET_NULL
    )
  ],
  indices = [Index("taskId"), Index("habitId"), Index("startMillis")]
)
data class FocusSessionEntity(
  @PrimaryKey val id: String,
  val mode: FocusMode = FocusMode.POMODORO,
  val taskId: String? = null,
  val habitId: String? = null,
  val titleSnapshot: String = "",
  val startMillis: Long,
  val endMillis: Long,
  val plannedDurationSeconds: Int,
  val actualDurationSeconds: Int,
  val overtimeSeconds: Int = 0,
  val soundscape: AmbientSoundscape = AmbientSoundscape.NONE,
  val strictModeEnabled: Boolean = false,
  val distractionCount: Int = 0,
  val wasCompleted: Boolean = true,
  val note: String = "",
  @Embedded val sync: SyncColumns = SyncColumns()
)

@Entity(tableName = "countdowns", indices = [Index("targetEpochMillis"), Index("isPinned")])
data class CountdownEntity(
  @PrimaryKey val id: String,
  val title: String,
  val targetEpochMillis: Long,
  val mode: CountdownMode = CountdownMode.COUNTDOWN,
  val displayUnit: CountdownDisplayUnit = CountdownDisplayUnit.DAYS,
  val themePreset: String = "nyx_dawn",
  val accentColorHex: String = "#F59E0B",
  val coverImageUri: String? = null,
  val isAnnualRecurring: Boolean = false,
  val isPinned: Boolean = false,
  val showInSmartLists: Boolean = true,
  val showInCalendar: Boolean = true,
  val reminderDaysBefore: List<Int> = listOf(1, 7),
  val notes: String = "",
  val sortOrder: Int = 0,
  @Embedded val sync: SyncColumns = SyncColumns()
)

@Entity(tableName = "external_calendar_accounts")
data class ExternalCalendarAccountEntity(
  @PrimaryKey val id: String,
  val providerType: CalendarProviderType,
  val displayName: String,
  val accountIdentifier: String,
  val subscriptionUrl: String? = null,
  val colorHex: String = "#6366F1",
  val isTwoWaySync: Boolean = true,
  val isEnabled: Boolean = true,
  val lastSyncedMillis: Long? = null,
  val externalCalendarId: String? = null,
  val accountEmail: String? = null,
  val isPrimary: Boolean = false,
  val syncStatusMessage: String? = null
)

@Entity(
  tableName = "external_calendar_events",
  foreignKeys = [
    ForeignKey(
      entity = ExternalCalendarAccountEntity::class,
      parentColumns = ["id"],
      childColumns = ["accountId"],
      onDelete = ForeignKey.CASCADE
    )
  ],
  indices = [Index("accountId"), Index("startMillis"), Index("endMillis")]
)
data class ExternalCalendarEventEntity(
  @PrimaryKey val id: String,
  val accountId: String,
  val externalEventId: String,
  val title: String,
  val description: String = "",
  val location: String = "",
  val startMillis: Long,
  val endMillis: Long,
  val isAllDay: Boolean = false,
  val colorHex: String = "#6366F1",
  val isReadOnly: Boolean = false,
  val iCalUid: String? = null,
  val organizerEmail: String? = null,
  val attendeeCount: Int = 0,
  val conferenceUrl: String? = null,
  val category: CalendarEventCategory = CalendarEventCategory.PERSONAL_EVENT,
  val responseStatus: CalendarResponseStatus = CalendarResponseStatus.NONE,
  val availability: CalendarAvailability = CalendarAvailability.BUSY,
  val isActionableCandidate: Boolean = false,
  val linkedTaskId: String? = null,
  val dedupGroupId: String? = null,
  val isDuplicateSuppressed: Boolean = false,
  val updatedAtMillis: Long = System.currentTimeMillis()
)

@Entity(
  tableName = "calendar_dedup_overrides",
  indices = [Index(value = ["eventKeyA", "eventKeyB"], unique = true)]
)
data class CalendarDedupOverrideEntity(
  @PrimaryKey val id: String,
  val eventKeyA: String,
  val eventKeyB: String,
  val createdAtMillis: Long = System.currentTimeMillis()
)
