package com.example.core.domain.engine

import com.example.core.domain.model.RecurrenceBasis
import com.example.core.domain.model.RecurrenceFrequency
import com.example.core.domain.model.RecurrenceRule
import com.example.core.domain.model.TaskPriority
import java.util.Calendar
import java.util.TimeZone
import javax.inject.Inject
import javax.inject.Singleton

data class ParsedTaskInput(
  val rawInput: String,
  val cleanTitle: String,
  val startMillis: Long? = null,
  val dueMillis: Long? = null,
  val durationMinutes: Int? = null,
  val isAllDay: Boolean = true,
  val priority: TaskPriority = TaskPriority.NONE,
  val recurrenceRule: RecurrenceRule? = null,
  val tagNames: List<String> = emptyList(),
  val listName: String? = null,
  val detectedBadges: List<String> = emptyList()
)

@Singleton
class NaturalLanguageTaskParser @Inject constructor() {

  private val dayMap = mapOf(
    "mon" to 1, "monday" to 1,
    "tue" to 2, "tues" to 2, "tuesday" to 2,
    "wed" to 3, "wednesday" to 3,
    "thu" to 4, "thur" to 4, "thurs" to 4, "thursday" to 4,
    "fri" to 5, "friday" to 5,
    "sat" to 6, "saturday" to 6,
    "sun" to 7, "sunday" to 7
  )

  private val ordinalMap = mapOf(
    "first" to 1, "1st" to 1,
    "second" to 2, "2nd" to 2,
    "third" to 3, "3rd" to 3,
    "fourth" to 4, "4th" to 4,
    "last" to -1
  )

  fun parse(
    input: String,
    nowMillis: Long = System.currentTimeMillis(),
    timeZone: TimeZone = TimeZone.getDefault(),
    enabled: Boolean = true
  ): ParsedTaskInput {
    val trimmed = input.trim()
    if (!enabled || trimmed.isEmpty()) {
      return ParsedTaskInput(rawInput = input, cleanTitle = trimmed)
    }

    var working = trimmed
    val badges = mutableListOf<String>()

    // 1. Parse tags (#tag or #parent/child)
    val tagRegex = Regex("""(?<!\S)#([A-Za-z0-9_\-/]+)""")
    val tags = tagRegex.findAll(working).map { it.groupValues[1] }.distinct().toList()
    if (tags.isNotEmpty()) {
      working = working.replace(tagRegex, " ")
      tags.forEach { badges.add("#$it") }
    }

    // 2. Parse list token (~list or ~"List Name")
    val quotedListRegex = Regex("""(?<!\S)~"([^"]+)" """)
    val listRegex = Regex("""(?<!\S)~(?:"([^"]+)"|([A-Za-z0-9_\-]+))""")
    var listName: String? = null
    listRegex.find(working)?.let { match ->
      listName = match.groupValues[1].ifBlank { match.groupValues[2] }
      working = working.removeRange(match.range)
      badges.add("~$listName")
    }

    // 3. Parse priority (!high, !1, !med, !2, !low, !3, !!!, !!)
    var priority = TaskPriority.NONE
    val priorityRegex = Regex("""(?i)(?<!\S)(!high|!h|!1|!!!|!medium|!med|!m|!2|!!|!low|!l|!3)(?!\S)""")
    priorityRegex.find(working)?.let { match ->
      val token = match.groupValues[1].lowercase()
      priority = when (token) {
        "!high", "!h", "!1", "!!!" -> TaskPriority.HIGH
        "!medium", "!med", "!m", "!2", "!!" -> TaskPriority.MEDIUM
        "!low", "!l", "!3" -> TaskPriority.LOW
        else -> TaskPriority.NONE
      }
      working = working.removeRange(match.range)
      badges.add("Priority: ${priority.name.lowercase().replaceFirstChar { it.uppercase() }}")
    }

    // 4. Parse recurrence basis ("after completion" / "on completion")
    var recurrenceBasis = RecurrenceBasis.DUE_DATE
    val completionBasisRegex = Regex("""(?i)\b(after completion|on completion|from completion)\b""")
    if (completionBasisRegex.containsMatchIn(working)) {
      recurrenceBasis = RecurrenceBasis.COMPLETION_DATE
      working = working.replace(completionBasisRegex, " ")
    }

    // 5. Parse complex recurrence rules
    var recurrence: RecurrenceRule? = null

    // 5a. "first Monday of every 2 months" / "last Friday of every month"
    val nthWeekdayMonthRegex = Regex(
      """(?i)\b(first|1st|second|2nd|third|3rd|fourth|4th|last)\s+(mon(?:day)?|tue(?:s|sday)?|wed(?:nesday)?|thu(?:r|rs|rsday)?|fri(?:day)?|sat(?:urday)?|sun(?:day)?)\s+of\s+every\s+(?:(\d+)\s+)?months?\b"""
    )
    nthWeekdayMonthRegex.find(working)?.let { m ->
      val nth = ordinalMap[m.groupValues[1].lowercase()] ?: 1
      val dow = dayMap[m.groupValues[2].lowercase()] ?: 1
      val interval = m.groupValues[3].toIntOrNull()?.coerceAtLeast(1) ?: 1
      recurrence = RecurrenceRule(
        frequency = RecurrenceFrequency.MONTHLY,
        interval = interval,
        daysOfWeek = setOf(dow),
        weekOfMonth = nth,
        basis = recurrenceBasis,
        rruleRaw = m.value
      )
      working = working.removeRange(m.range)
      badges.add(m.value.trim())
    }

    // 5b. "every 2 weeks Mon-Thu" or "every week Mon, Wed, Fri"
    if (recurrence == null) {
      val everyWeeksDaysRangeRegex = Regex(
        """(?i)\bevery\s+(?:(\d+)\s+)?weeks?\s+(mon(?:day)?|tue(?:s|sday)?|wed(?:nesday)?|thu(?:r|rs|rsday)?|fri(?:day)?|sat(?:urday)?|sun(?:day)?)\s*[-–to]+\s*(mon(?:day)?|tue(?:s|sday)?|wed(?:nesday)?|thu(?:r|rs|rsday)?|fri(?:day)?|sat(?:urday)?|sun(?:day)?)\b"""
      )
      everyWeeksDaysRangeRegex.find(working)?.let { m ->
        val interval = m.groupValues[1].toIntOrNull()?.coerceAtLeast(1) ?: 1
        val startDow = dayMap[m.groupValues[2].lowercase()] ?: 1
        val endDow = dayMap[m.groupValues[3].lowercase()] ?: 5
        val days = buildDayRange(startDow, endDow)
        recurrence = RecurrenceRule(
          frequency = RecurrenceFrequency.WEEKLY,
          interval = interval,
          daysOfWeek = days,
          basis = recurrenceBasis,
          rruleRaw = m.value
        )
        working = working.removeRange(m.range)
        badges.add(m.value.trim())
      }
    }

    // 5c. "every weekday" / "every weekend" / "daily" / "every N days/weeks/months/years"
    if (recurrence == null) {
      val weekdayRegex = Regex("""(?i)\b(every\s+weekday|weekdays)\b""")
      val weekendRegex = Regex("""(?i)\b(every\s+weekend|weekends)\b""")
      val simpleEveryRegex = Regex("""(?i)\bevery\s+(?:(\d+)\s+)?(day|days|week|weeks|month|months|year|years)\b""")
      val singleWordFreqRegex = Regex("""(?i)\b(daily|weekly|monthly|yearly)\b""")

      when {
        weekdayRegex.containsMatchIn(working) -> {
          val m = weekdayRegex.find(working)!!
          recurrence = RecurrenceRule(
            frequency = RecurrenceFrequency.WEEKLY,
            interval = 1,
            daysOfWeek = setOf(1, 2, 3, 4, 5),
            basis = recurrenceBasis,
            rruleRaw = m.value
          )
          working = working.removeRange(m.range)
          badges.add("Every weekday")
        }
        weekendRegex.containsMatchIn(working) -> {
          val m = weekendRegex.find(working)!!
          recurrence = RecurrenceRule(
            frequency = RecurrenceFrequency.WEEKLY,
            interval = 1,
            daysOfWeek = setOf(6, 7),
            basis = recurrenceBasis,
            rruleRaw = m.value
          )
          working = working.removeRange(m.range)
          badges.add("Every weekend")
        }
        simpleEveryRegex.containsMatchIn(working) -> {
          val m = simpleEveryRegex.find(working)!!
          val interval = m.groupValues[1].toIntOrNull()?.coerceAtLeast(1) ?: 1
          val unit = m.groupValues[2].lowercase()
          val freq = when {
            unit.startsWith("day") -> RecurrenceFrequency.DAILY
            unit.startsWith("week") -> RecurrenceFrequency.WEEKLY
            unit.startsWith("month") -> RecurrenceFrequency.MONTHLY
            else -> RecurrenceFrequency.YEARLY
          }
          recurrence = RecurrenceRule(
            frequency = freq,
            interval = interval,
            basis = recurrenceBasis,
            rruleRaw = m.value
          )
          working = working.removeRange(m.range)
          badges.add(m.value.trim())
        }
        singleWordFreqRegex.containsMatchIn(working) -> {
          val m = singleWordFreqRegex.find(working)!!
          val freq = when (m.groupValues[1].lowercase()) {
            "daily" -> RecurrenceFrequency.DAILY
            "weekly" -> RecurrenceFrequency.WEEKLY
            "monthly" -> RecurrenceFrequency.MONTHLY
            else -> RecurrenceFrequency.YEARLY
          }
          recurrence = RecurrenceRule(
            frequency = freq,
            interval = 1,
            basis = recurrenceBasis,
            rruleRaw = m.value
          )
          working = working.removeRange(m.range)
          badges.add(m.value.trim())
        }
      }
    }

    // 6. Parse date expressions
    val baseCal = Calendar.getInstance(timeZone).apply {
      timeInMillis = nowMillis
      set(Calendar.SECOND, 0)
      set(Calendar.MILLISECOND, 0)
    }
    var dateCal: Calendar? = null

    val inDaysRegex = Regex("""(?i)\bin\s+(\d+)\s+(day|days|week|weeks)\b""")
    val nextDowRegex = Regex("""(?i)\b(next|this)\s+(mon(?:day)?|tue(?:s|sday)?|wed(?:nesday)?|thu(?:r|rs|rsday)?|fri(?:day)?|sat(?:urday)?|sun(?:day)?)\b""")
    val isoDateRegex = Regex("""\b(\d{4})-(\d{1,2})-(\d{1,2})\b""")
    val relativeWordRegex = Regex("""(?i)\b(today|tomorrow|tmr|tonight)\b""")

    when {
      inDaysRegex.containsMatchIn(working) -> {
        val m = inDaysRegex.find(working)!!
        val amount = m.groupValues[1].toIntOrNull() ?: 1
        val isWeeks = m.groupValues[2].lowercase().startsWith("week")
        dateCal = (baseCal.clone() as Calendar).apply {
          add(Calendar.DAY_OF_YEAR, if (isWeeks) amount * 7 else amount)
        }
        working = working.removeRange(m.range)
        badges.add(m.value.trim())
      }
      nextDowRegex.containsMatchIn(working) -> {
        val m = nextDowRegex.find(working)!!
        val isNext = m.groupValues[1].equals("next", ignoreCase = true)
        val targetIsoDow = dayMap[m.groupValues[2].lowercase()] ?: 1
        dateCal = nextDayOfWeek(baseCal, targetIsoDow, forceNextWeek = isNext)
        working = working.removeRange(m.range)
        badges.add(m.value.trim())
      }
      isoDateRegex.containsMatchIn(working) -> {
        val m = isoDateRegex.find(working)!!
        val year = m.groupValues[1].toInt()
        val month = (m.groupValues[2].toInt() - 1).coerceIn(0, 11)
        val day = m.groupValues[3].toInt().coerceIn(1, 31)
        dateCal = (baseCal.clone() as Calendar).apply {
          set(Calendar.YEAR, year)
          set(Calendar.MONTH, month)
          set(Calendar.DAY_OF_MONTH, day)
        }
        working = working.removeRange(m.range)
        badges.add(m.value)
      }
      relativeWordRegex.containsMatchIn(working) -> {
        val m = relativeWordRegex.find(working)!!
        val word = m.groupValues[1].lowercase()
        dateCal = (baseCal.clone() as Calendar).apply {
          if (word == "tomorrow" || word == "tmr") {
            add(Calendar.DAY_OF_YEAR, 1)
          }
        }
        working = working.removeRange(m.range)
        badges.add(word.replaceFirstChar { it.uppercase() })
      }
    }

    // 7. Parse time range ("2pm-4pm" or "9:30am - 11:00am") or single time ("at 9am", "at 14:30")
    var startMillis: Long? = null
    var dueMillis: Long? = null
    var durationMinutes: Int? = null
    var isAllDay = true

    val timeRangeRegex = Regex(
      """(?i)(?:\bfrom\s+|\bat\s+)?(\d{1,2})(?::(\d{2}))?\s*(am|pm)?\s*[-–to]+\s*(\d{1,2})(?::(\d{2}))?\s*(am|pm)\b"""
    )
    val singleTimeRegex = Regex(
      """(?i)(?:\bat\s+)?(\d{1,2})(?::(\d{2}))?\s*(am|pm)\b|\bat\s+(\d{1,2}):(\d{2})\b"""
    )

    val rangeMatch = timeRangeRegex.find(working)
    if (rangeMatch != null) {
      val endAmPm = rangeMatch.groupValues[6].lowercase()
      val startAmPm = rangeMatch.groupValues[3].lowercase().ifBlank { endAmPm }
      val startHour = to24Hour(rangeMatch.groupValues[1].toInt(), startAmPm)
      val startMin = rangeMatch.groupValues[2].toIntOrNull() ?: 0
      val endHour = to24Hour(rangeMatch.groupValues[4].toInt(), endAmPm)
      val endMin = rangeMatch.groupValues[5].toIntOrNull() ?: 0

      val effectiveDate = dateCal ?: (baseCal.clone() as Calendar)
      val startCal = (effectiveDate.clone() as Calendar).apply {
        set(Calendar.HOUR_OF_DAY, startHour)
        set(Calendar.MINUTE, startMin)
      }
      val endCal = (effectiveDate.clone() as Calendar).apply {
        set(Calendar.HOUR_OF_DAY, endHour)
        set(Calendar.MINUTE, endMin)
        if (timeInMillis <= startCal.timeInMillis) add(Calendar.DAY_OF_YEAR, 1)
      }
      startMillis = startCal.timeInMillis
      dueMillis = endCal.timeInMillis
      durationMinutes = ((dueMillis - startMillis) / 60_000L).toInt().coerceAtLeast(15)
      isAllDay = false
      working = working.removeRange(rangeMatch.range)
      badges.add(rangeMatch.value.trim())
    } else {
      val timeMatch = singleTimeRegex.find(working)
      if (timeMatch != null) {
        val hour: Int
        val minute: Int
        if (timeMatch.groupValues[1].isNotBlank()) {
          hour = to24Hour(timeMatch.groupValues[1].toInt(), timeMatch.groupValues[3].lowercase())
          minute = timeMatch.groupValues[2].toIntOrNull() ?: 0
        } else {
          hour = timeMatch.groupValues[4].toInt().coerceIn(0, 23)
          minute = timeMatch.groupValues[5].toInt().coerceIn(0, 59)
        }
        val effectiveDate = dateCal ?: (baseCal.clone() as Calendar)
        effectiveDate.set(Calendar.HOUR_OF_DAY, hour)
        effectiveDate.set(Calendar.MINUTE, minute)
        startMillis = effectiveDate.timeInMillis
        dueMillis = effectiveDate.timeInMillis
        durationMinutes = 30
        isAllDay = false
        working = working.removeRange(timeMatch.range)
        badges.add(timeMatch.value.trim())
      } else if (dateCal != null) {
        dateCal.set(Calendar.HOUR_OF_DAY, 23)
        dateCal.set(Calendar.MINUTE, 59)
        dueMillis = dateCal.timeInMillis
        isAllDay = true
      } else if (recurrence != null) {
        // Default recurring tasks with no explicit date to today
        val todayEnd = (baseCal.clone() as Calendar).apply {
          set(Calendar.HOUR_OF_DAY, 23)
          set(Calendar.MINUTE, 59)
        }
        dueMillis = todayEnd.timeInMillis
        isAllDay = true
      }
    }

    val cleanTitle = working
      .replace(Regex("""\s{2,}"""), " ")
      .trim()
      .ifEmpty { trimmed }

    return ParsedTaskInput(
      rawInput = input,
      cleanTitle = cleanTitle,
      startMillis = startMillis,
      dueMillis = dueMillis,
      durationMinutes = durationMinutes,
      isAllDay = isAllDay,
      priority = priority,
      recurrenceRule = recurrence,
      tagNames = tags,
      listName = listName,
      detectedBadges = badges
    )
  }

  private fun to24Hour(hour: Int, amPm: String): Int {
    val h = hour.coerceIn(0, 23)
    return when (amPm) {
      "am" -> if (h == 12) 0 else h
      "pm" -> if (h < 12) h + 12 else h
      else -> h
    }
  }

  private fun buildDayRange(startIso: Int, endIso: Int): Set<Int> {
    val result = mutableSetOf<Int>()
    var cur = startIso
    repeat(7) {
      result.add(cur)
      if (cur == endIso) return result
      cur = if (cur == 7) 1 else cur + 1
    }
    return result
  }

  private fun nextDayOfWeek(base: Calendar, targetIsoDow: Int, forceNextWeek: Boolean): Calendar {
    val cal = base.clone() as Calendar
    val currentIsoDow = calendarDowToIso(cal.get(Calendar.DAY_OF_WEEK))
    var delta = (targetIsoDow - currentIsoDow + 7) % 7
    if (delta == 0) delta = 7
    if (forceNextWeek && delta < 7 && targetIsoDow > currentIsoDow) {
      delta += 7
    }
    cal.add(Calendar.DAY_OF_YEAR, delta)
    return cal
  }

  private fun calendarDowToIso(calendarDow: Int): Int = when (calendarDow) {
    Calendar.MONDAY -> 1
    Calendar.TUESDAY -> 2
    Calendar.WEDNESDAY -> 3
    Calendar.THURSDAY -> 4
    Calendar.FRIDAY -> 5
    Calendar.SATURDAY -> 6
    else -> 7
  }
}
