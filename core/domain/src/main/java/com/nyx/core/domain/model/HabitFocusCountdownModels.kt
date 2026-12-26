package com.nyx.core.domain.model

import kotlinx.serialization.Serializable

@Serializable
enum class HabitFrequencyType {
  DAILY,
  SPECIFIC_DAYS,
  TIMES_PER_WEEK,
  TIMES_PER_MONTH
}

@Serializable
enum class HabitGoalType {
  BINARY,
  NUMERIC
}

@Serializable
enum class HabitSection(val displayName: String) {
  MORNING("Morning"),
  AFTERNOON("Afternoon"),
  EVENING("Evening"),
  OTHERS("Anytime")
}

@Serializable
enum class MoodRating(val displayName: String) {
  GREAT("Great"),
  GOOD("Good"),
  NEUTRAL("Neutral"),
  LOW("Low"),
  STRESSED("Stressed")
}

@Serializable
data class Habit(
  val id: String,
  val name: String,
  val iconName: String = "bolt",
  val colorHex: String = "#10B981",
  val motivationalQuote: String = "",
  val section: HabitSection = HabitSection.MORNING,
  val frequencyType: HabitFrequencyType = HabitFrequencyType.DAILY,
  /** Bitmask where bit 0 = Monday .. bit 6 = Sunday */
  val daysOfWeekMask: Int = 0b1111111,
  val targetTimesPerPeriod: Int = 7,
  val goalType: HabitGoalType = HabitGoalType.BINARY,
  val numericTarget: Float = 1f,
  val numericUnit: String = "",
  /** Minutes from midnight for daily reminders */
  val reminderMinutesOfDay: List<Int> = emptyList(),
  val showInToday: Boolean = true,
  val showInCalendar: Boolean = true,
  val currentStreak: Int = 0,
  val bestStreak: Int = 0,
  val isArchived: Boolean = false,
  val sortOrder: Int = 0,
  val createdAtMillis: Long = System.currentTimeMillis(),
  val sync: SyncMetadata = SyncMetadata()
)

@Serializable
data class HabitLog(
  val id: String,
  val habitId: String,
  val epochDay: Long,
  val value: Float = 1f,
  val targetValue: Float = 1f,
  val isCompleted: Boolean = true,
  val journalNote: String = "",
  val mood: MoodRating? = null,
  val loggedAtMillis: Long = System.currentTimeMillis()
)

@Serializable
enum class FocusMode {
  POMODORO,
  STOPWATCH
}

@Serializable
enum class AmbientSoundscape(val displayName: String) {
  NONE("Off"),
  RAIN("Rain"),
  CAFE("Cafe"),
  FOREST("Forest"),
  OCEAN("Ocean"),
  FIREPLACE("Fireplace"),
  TICKING_CLOCK("Ticking clock"),
  WHITE_NOISE("White noise"),
  BROWN_NOISE("Brown noise")
}

@Serializable
data class FocusSession(
  val id: String,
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
  val sync: SyncMetadata = SyncMetadata()
)

@Serializable
enum class CountdownMode {
  COUNTDOWN,
  COUNT_UP
}

@Serializable
enum class CountdownDisplayUnit(val displayName: String) {
  DAYS("Days"),
  WEEKS("Weeks"),
  MONTHS("Months"),
  YEARS("Years")
}

@Serializable
data class CountdownItem(
  val id: String,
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
  val sync: SyncMetadata = SyncMetadata()
)

@Serializable
enum class CalendarViewMode(val displayName: String) {
  MONTHLY("Month"),
  WEEKLY("Week"),
  MULTI_DAY("Multi-day"),
  DAILY("Day"),
  AGENDA("Agenda"),
  YEARLY("Year")
}

@Serializable
enum class CalendarProviderType {
  LOCAL_ANDROID_PROVIDER,
  GOOGLE_CALENDAR,
  OUTLOOK,
  CALDAV,
  ICAL_SUBSCRIPTION
}

@Serializable
enum class CalendarEventCategory(val displayName: String) {
  MEETING("Meeting"),
  FOCUS_BLOCK("Focus Block"),
  APPOINTMENT("Appointment"),
  ALL_DAY_INFO("All-day"),
  REMINDER_OR_DEADLINE("Actionable"),
  PERSONAL_EVENT("Event")
}

@Serializable
enum class CalendarResponseStatus {
  ACCEPTED,
  TENTATIVE,
  DECLINED,
  NEEDS_ACTION,
  NONE
}

@Serializable
enum class CalendarAvailability {
  BUSY,
  FREE,
  TENTATIVE,
  OUT_OF_OFFICE
}

@Serializable
enum class DedupMatchReason(val displayName: String) {
  EXACT_ICAL_UID("Exact iCal UID"),
  SAME_TIME_AND_TITLE("Same time & title"),
  FUZZY_CROSS_PROVIDER("Similar title & time"),
  BLOCKER_MIRROR("Busy blocker mirror")
}

@Serializable
data class ExternalCalendarAccount(
  val id: String,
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

@Serializable
data class ExternalCalendarEvent(
  val id: String,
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

@Serializable
data class CalendarEventSourceBadge(
  val accountId: String,
  val providerType: CalendarProviderType,
  val displayName: String,
  val colorHex: String,
  val eventId: String
)

@Serializable
data class MergedCalendarEvent(
  val primary: ExternalCalendarEvent,
  val duplicates: List<ExternalCalendarEvent> = emptyList(),
  val sources: List<CalendarEventSourceBadge> = emptyList(),
  val matchReason: DedupMatchReason? = null,
  val confidence: Float = 1f,
  val effectiveLocation: String = primary.location,
  val effectiveConferenceUrl: String? = primary.conferenceUrl,
  val effectiveDescription: String = primary.description
)

@Serializable
data class CalendarDedupOverride(
  val id: String,
  val eventKeyA: String,
  val eventKeyB: String,
  val createdAtMillis: Long = System.currentTimeMillis()
)

@Serializable
data class CalendarConflict(
  val eventA: MergedCalendarEvent,
  val eventB: MergedCalendarEvent,
  val overlapStartMillis: Long,
  val overlapEndMillis: Long
)

@Serializable
data class FreeTimeSlot(
  val startMillis: Long,
  val endMillis: Long
) {
  val durationMinutes: Int
    get() = ((endMillis - startMillis) / 60_000L).toInt()
}

@Serializable
data class CalendarDeduplicationResult(
  val mergedEvents: List<MergedCalendarEvent>,
  val suppressedCount: Int,
  val duplicateGroups: List<MergedCalendarEvent>
)
