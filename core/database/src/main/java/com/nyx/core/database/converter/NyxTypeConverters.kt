package com.nyx.core.database.converter

import androidx.room.TypeConverter
import com.nyx.core.domain.model.AmbientSoundscape
import com.nyx.core.domain.model.AttachmentType
import com.nyx.core.domain.model.CalendarAvailability
import com.nyx.core.domain.model.CalendarEventCategory
import com.nyx.core.domain.model.CalendarProviderType
import com.nyx.core.domain.model.CalendarResponseStatus
import com.nyx.core.domain.model.CountdownDisplayUnit
import com.nyx.core.domain.model.CountdownMode
import com.nyx.core.domain.model.FilterRuleSet
import com.nyx.core.domain.model.FocusMode
import com.nyx.core.domain.model.GeofenceTransition
import com.nyx.core.domain.model.HabitFrequencyType
import com.nyx.core.domain.model.HabitGoalType
import com.nyx.core.domain.model.HabitSection
import com.nyx.core.domain.model.ListKind
import com.nyx.core.domain.model.ListViewMode
import com.nyx.core.domain.model.MatrixQuadrantIndex
import com.nyx.core.domain.model.MoodRating
import com.nyx.core.domain.model.RecurrenceRule
import com.nyx.core.domain.model.ReminderType
import com.nyx.core.domain.model.SyncStatus
import com.nyx.core.domain.model.TaskPriority
import com.nyx.core.domain.model.TaskStatus
import com.nyx.core.domain.model.WidgetDataSourceKind
import com.nyx.core.domain.model.WidgetDensity
import com.nyx.core.domain.model.WidgetFontScale
import com.nyx.core.domain.model.WidgetSortBy
import com.nyx.core.domain.model.WidgetThemeMode
import com.nyx.core.domain.model.WidgetType
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

class NyxTypeConverters {
  private val json = Json {
    ignoreUnknownKeys = true
    encodeDefaults = true
  }

  @TypeConverter fun fromTaskPriority(value: TaskPriority): Int = value.weight
  @TypeConverter fun toTaskPriority(weight: Int): TaskPriority =
    TaskPriority.entries.firstOrNull { it.weight == weight } ?: TaskPriority.NONE

  @TypeConverter fun fromTaskStatus(value: TaskStatus): String = value.name
  @TypeConverter fun toTaskStatus(value: String): TaskStatus = TaskStatus.valueOf(value)

  @TypeConverter fun fromListKind(value: ListKind): String = value.name
  @TypeConverter fun toListKind(value: String): ListKind = ListKind.valueOf(value)

  @TypeConverter fun fromListViewMode(value: ListViewMode): String = value.name
  @TypeConverter fun toListViewMode(value: String): ListViewMode = ListViewMode.valueOf(value)

  @TypeConverter fun fromSyncStatus(value: SyncStatus): String = value.name
  @TypeConverter fun toSyncStatus(value: String): SyncStatus = SyncStatus.valueOf(value)

  @TypeConverter fun fromReminderType(value: ReminderType): String = value.name
  @TypeConverter fun toReminderType(value: String): ReminderType = ReminderType.valueOf(value)

  @TypeConverter fun fromGeofenceTransition(value: GeofenceTransition?): String? = value?.name
  @TypeConverter fun toGeofenceTransition(value: String?): GeofenceTransition? =
    value?.let { GeofenceTransition.valueOf(it) }

  @TypeConverter fun fromAttachmentType(value: AttachmentType): String = value.name
  @TypeConverter fun toAttachmentType(value: String): AttachmentType = AttachmentType.valueOf(value)

  @TypeConverter fun fromMatrixQuadrant(value: MatrixQuadrantIndex): Int = value.position
  @TypeConverter fun toMatrixQuadrant(pos: Int): MatrixQuadrantIndex =
    MatrixQuadrantIndex.entries.firstOrNull { it.position == pos } ?: MatrixQuadrantIndex.URGENT_IMPORTANT

  @TypeConverter fun fromHabitFrequency(value: HabitFrequencyType): String = value.name
  @TypeConverter fun toHabitFrequency(value: String): HabitFrequencyType = HabitFrequencyType.valueOf(value)

  @TypeConverter fun fromHabitGoalType(value: HabitGoalType): String = value.name
  @TypeConverter fun toHabitGoalType(value: String): HabitGoalType = HabitGoalType.valueOf(value)

  @TypeConverter fun fromHabitSection(value: HabitSection): String = value.name
  @TypeConverter fun toHabitSection(value: String): HabitSection = HabitSection.valueOf(value)

  @TypeConverter fun fromMoodRating(value: MoodRating?): String? = value?.name
  @TypeConverter fun toMoodRating(value: String?): MoodRating? = value?.let { MoodRating.valueOf(it) }

  @TypeConverter fun fromFocusMode(value: FocusMode): String = value.name
  @TypeConverter fun toFocusMode(value: String): FocusMode = FocusMode.valueOf(value)

  @TypeConverter fun fromSoundscape(value: AmbientSoundscape): String = value.name
  @TypeConverter fun toSoundscape(value: String): AmbientSoundscape = AmbientSoundscape.valueOf(value)

  @TypeConverter fun fromCountdownMode(value: CountdownMode): String = value.name
  @TypeConverter fun toCountdownMode(value: String): CountdownMode = CountdownMode.valueOf(value)

  @TypeConverter fun fromCountdownUnit(value: CountdownDisplayUnit): String = value.name
  @TypeConverter fun toCountdownUnit(value: String): CountdownDisplayUnit = CountdownDisplayUnit.valueOf(value)

  @TypeConverter fun fromCalendarProvider(value: CalendarProviderType): String = value.name
  @TypeConverter fun toCalendarProvider(value: String): CalendarProviderType =
    runCatching { CalendarProviderType.valueOf(value) }.getOrDefault(CalendarProviderType.LOCAL_ANDROID_PROVIDER)

  @TypeConverter fun fromCalendarEventCategory(value: CalendarEventCategory): String = value.name
  @TypeConverter fun toCalendarEventCategory(value: String): CalendarEventCategory =
    runCatching { CalendarEventCategory.valueOf(value) }.getOrDefault(CalendarEventCategory.PERSONAL_EVENT)

  @TypeConverter fun fromCalendarResponseStatus(value: CalendarResponseStatus): String = value.name
  @TypeConverter fun toCalendarResponseStatus(value: String): CalendarResponseStatus =
    runCatching { CalendarResponseStatus.valueOf(value) }.getOrDefault(CalendarResponseStatus.NONE)

  @TypeConverter fun fromCalendarAvailability(value: CalendarAvailability): String = value.name
  @TypeConverter fun toCalendarAvailability(value: String): CalendarAvailability =
    runCatching { CalendarAvailability.valueOf(value) }.getOrDefault(CalendarAvailability.BUSY)

  @TypeConverter fun fromWidgetType(value: WidgetType): String = value.name
  @TypeConverter fun toWidgetType(value: String): WidgetType = WidgetType.valueOf(value)

  @TypeConverter fun fromWidgetThemeMode(value: WidgetThemeMode): String = value.name
  @TypeConverter fun toWidgetThemeMode(value: String): WidgetThemeMode = WidgetThemeMode.valueOf(value)

  @TypeConverter fun fromWidgetFontScale(value: WidgetFontScale): String = value.name
  @TypeConverter fun toWidgetFontScale(value: String): WidgetFontScale = WidgetFontScale.valueOf(value)

  @TypeConverter fun fromWidgetDensity(value: WidgetDensity): String = value.name
  @TypeConverter fun toWidgetDensity(value: String): WidgetDensity = WidgetDensity.valueOf(value)

  @TypeConverter fun fromWidgetSourceKind(value: WidgetDataSourceKind): String = value.name
  @TypeConverter fun toWidgetSourceKind(value: String): WidgetDataSourceKind = WidgetDataSourceKind.valueOf(value)

  @TypeConverter fun fromWidgetSortBy(value: WidgetSortBy): String = value.name
  @TypeConverter fun toWidgetSortBy(value: String): WidgetSortBy = WidgetSortBy.valueOf(value)

  @TypeConverter fun fromRecurrenceRule(rule: RecurrenceRule?): String? =
    rule?.let { json.encodeToString(it) }

  @TypeConverter fun toRecurrenceRule(raw: String?): RecurrenceRule? =
    raw?.let { runCatching { json.decodeFromString<RecurrenceRule>(it) }.getOrNull() }

  @TypeConverter fun fromFilterRuleSet(ruleSet: FilterRuleSet): String =
    json.encodeToString(ruleSet)

  @TypeConverter fun toFilterRuleSet(raw: String): FilterRuleSet =
    runCatching { json.decodeFromString<FilterRuleSet>(raw) }.getOrDefault(FilterRuleSet())

  @TypeConverter fun fromIntList(list: List<Int>): String = json.encodeToString(list)
  @TypeConverter fun toIntList(raw: String): List<Int> =
    runCatching { json.decodeFromString<List<Int>>(raw) }.getOrDefault(emptyList())

  @TypeConverter fun fromStringList(list: List<String>): String = json.encodeToString(list)
  @TypeConverter fun toStringList(raw: String): List<String> =
    runCatching { json.decodeFromString<List<String>>(raw) }.getOrDefault(emptyList())

  @TypeConverter fun fromStringSet(set: Set<String>): String = json.encodeToString(set)
  @TypeConverter fun toStringSet(raw: String): Set<String> =
    runCatching { json.decodeFromString<Set<String>>(raw) }.getOrDefault(emptySet())
}
