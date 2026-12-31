package com.nyx.core.domain.engine

import com.nyx.core.domain.model.CalendarAvailability
import com.nyx.core.domain.model.CalendarResponseStatus
import com.nyx.core.domain.model.ExternalCalendarEvent
import java.security.MessageDigest
import java.util.Calendar
import java.util.TimeZone

object IcsCalendarParser {

  private const val DAY_MS = 86_400_000L
  private const val HOUR_MS = 3_600_000L
  private const val MAX_RECURRENCE_ITERATIONS = 5_000
  private const val MAX_EVENT_ID_LENGTH = 128

  private val WINDOWS_TIMEZONE_MAP = mapOf(
    "Eastern Standard Time" to "America/New_York",
    "Central Standard Time" to "America/Chicago",
    "Mountain Standard Time" to "America/Denver",
    "Pacific Standard Time" to "America/Los_Angeles",
    "India Standard Time" to "Asia/Kolkata",
    "GMT Standard Time" to "Europe/London",
    "W. Europe Standard Time" to "Europe/Berlin",
    "Romance Standard Time" to "Europe/Paris",
    "Central European Standard Time" to "Europe/Warsaw",
    "Singapore Standard Time" to "Asia/Singapore",
    "China Standard Time" to "Asia/Shanghai",
    "Tokyo Standard Time" to "Asia/Tokyo",
    "AUS Eastern Standard Time" to "Australia/Sydney",
    "UTC" to "UTC",
    "Coordinated Universal Time" to "UTC"
  )

  private val unfoldRegex = Regex("""\r?\n[ \t]""")
  private val durationRegex = Regex("""^([+-])?P(?:(\d+)W)?(?:(\d+)D)?(?:T(?:(\d+)H)?(?:(\d+)M)?(?:(\d+)S)?)?$""", RegexOption.IGNORE_CASE)
  private val dateOnlyRegex = Regex("""^(\d{4})(\d{2})(\d{2})$""")
  private val dateTimeRegex = Regex("""^(\d{4})(\d{2})(\d{2})T(\d{2})(\d{2})(\d{2})(Z)?$""", RegexOption.IGNORE_CASE)
  private val byDayRegex = Regex("""^(?:([+-]?\d+))?(MO|TU|WE|TH|FR|SA|SU)$""", RegexOption.IGNORE_CASE)
  private val offsetTzRegex = Regex("""^(?:GMT|UTC)([+-])(\d{1,2})(?::?(\d{2}))?$""", RegexOption.IGNORE_CASE)
  private val tzidUnquotedOffsetPrefixRegex = Regex("""(?:;|^)TZID=(?:GMT|UTC)[+-]\d{1,2}$""", RegexOption.IGNORE_CASE)
  private val tzidUnquotedOffsetSuffixRegex = Regex("""^\d{2}[:;]""")

  fun isValidIcsPayload(content: String): Boolean {
    val trimmed = content.trim()
    if (trimmed.isEmpty()) return false
    val head = trimmed.take(512).lowercase()
    if (head.contains("<!doctype html") || head.contains("<html")) return false
    return trimmed.contains("BEGIN:VCALENDAR", ignoreCase = true)
  }

  fun buildEventId(accountId: String, stableUid: String, occStart: Long? = null): String {
    val raw = if (occStart != null) {
      "${accountId}_${stableUid}_$occStart"
    } else {
      "${accountId}_$stableUid"
    }
    return if (raw.length > MAX_EVENT_ID_LENGTH) {
      "${accountId.take(40)}_${sha256Hex(raw).take(32)}"
    } else {
      raw
    }
  }

  private data class ParsedProperty(
    val name: String,
    val params: Map<String, String>,
    val value: String
  )

  private data class ParsedDate(
    val millis: Long,
    val isAllDay: Boolean,
    val timeZone: TimeZone
  )

  private data class RRuleSpec(
    val freq: String,
    val interval: Int = 1,
    val count: Int? = null,
    val untilMillis: Long? = null,
    val byDay: List<Int> = emptyList()
  )

  fun parse(
    icsContent: String,
    accountId: String,
    windowStartMillis: Long,
    windowEndMillis: Long,
    defaultColorHex: String = "#6366F1"
  ): List<ExternalCalendarEvent> {
    if (icsContent.isBlank()) return emptyList()

    val unfolded = icsContent
      .replace(unfoldRegex, "")
      .replace("\r\n", "\n")
      .replace("\r", "\n")

    val lines = unfolded.split('\n')
    val events = mutableListOf<ExternalCalendarEvent>()

    var inEvent = false
    var eventLines = mutableListOf<String>()

    for (rawLine in lines) {
      val line = rawLine.trim()
      if (line.equals("BEGIN:VEVENT", ignoreCase = true)) {
        inEvent = true
        eventLines = mutableListOf()
      } else if (line.equals("END:VEVENT", ignoreCase = true)) {
        if (inEvent) {
          parseVEvent(
            lines = eventLines,
            accountId = accountId,
            windowStartMillis = windowStartMillis,
            windowEndMillis = windowEndMillis,
            defaultColorHex = defaultColorHex,
            outEvents = events
          )
        }
        inEvent = false
      } else if (inEvent && line.isNotEmpty()) {
        eventLines.add(line)
      }
    }

    return events.sortedWith(compareBy<ExternalCalendarEvent> { it.startMillis }.thenBy { it.id })
  }

  private fun parseVEvent(
    lines: List<String>,
    accountId: String,
    windowStartMillis: Long,
    windowEndMillis: Long,
    defaultColorHex: String,
    outEvents: MutableList<ExternalCalendarEvent>
  ) {
    var uid: String? = null
    var summary = ""
    var description = ""
    var location = ""
    var url: String? = null
    var dtStart: ParsedDate? = null
    var dtEnd: ParsedDate? = null
    var durationMs: Long? = null
    var organizerEmail: String? = null
    var attendeeCount = 0
    var status: String? = null
    var transp: String? = null
    var partStat: String? = null
    var rruleRaw: String? = null
    val exDates = mutableSetOf<Long>()

    for (line in lines) {
      val prop = parseProperty(line) ?: continue
      when (prop.name) {
        "UID" -> uid = unescapeText(prop.value).trim()
        "SUMMARY" -> summary = unescapeText(prop.value).trim()
        "DESCRIPTION" -> description = unescapeText(prop.value).trim()
        "LOCATION" -> location = unescapeText(prop.value).trim()
        "URL" -> url = unescapeText(prop.value).trim()
        "DTSTART" -> dtStart = parseDate(prop.value, prop.params)
        "DTEND" -> dtEnd = parseDate(prop.value, prop.params)
        "DURATION" -> durationMs = parseDurationMillis(prop.value)
        "ORGANIZER" -> organizerEmail = stripMailto(unescapeText(prop.value))
        "ATTENDEE" -> {
          attendeeCount++
          val ps = prop.params["PARTSTAT"]
          if (partStat == null && !ps.isNullOrBlank()) {
            partStat = ps
          }
        }
        "STATUS" -> status = prop.value.trim().uppercase()
        "TRANSP" -> transp = prop.value.trim().uppercase()
        "PARTSTAT" -> partStat = prop.value.trim().uppercase()
        "RRULE" -> rruleRaw = prop.value.trim()
        "EXDATE" -> {
          prop.value.split(',').forEach { part ->
            parseDate(part.trim(), prop.params)?.let { exDates.add(it.millis) }
          }
        }
      }
    }

    if (status == "CANCELLED") return
    val start = dtStart ?: return

    val eventDurationMs = when {
      dtEnd != null && dtEnd.millis > start.millis -> dtEnd.millis - start.millis
      durationMs != null && durationMs > 0L -> durationMs
      start.isAllDay -> DAY_MS
      else -> HOUR_MS
    }

    val availability = when (transp) {
      "TRANSPARENT" -> CalendarAvailability.FREE
      else -> CalendarAvailability.BUSY
    }

    val responseStatus = parseResponseStatus(partStat)

    val classification = CalendarEventClassifier.classify(
      title = summary,
      description = description,
      location = location,
      isAllDay = start.isAllDay,
      organizerEmail = organizerEmail,
      attendeeCount = attendeeCount,
      existingConferenceUrl = CalendarEventClassifier.extractConferenceUrl(url, location, description, summary)
    )

    val stableUid = uid?.takeIf { it.isNotBlank() } ?: "${summary.hashCode()}_${start.millis}"
    val occurrences = if (rruleRaw != null) {
      expandRRule(
        start = start,
        eventDurationMs = eventDurationMs,
        rruleRaw = rruleRaw,
        windowStartMillis = windowStartMillis,
        windowEndMillis = windowEndMillis,
        exDates = exDates
      )
    } else {
      val endMillis = start.millis + eventDurationMs
      if (overlapsWindow(start.millis, endMillis, windowStartMillis, windowEndMillis)) {
        listOf(start.millis)
      } else {
        emptyList()
      }
    }

    for (occStart in occurrences) {
      val occEnd = occStart + eventDurationMs
      val eventId = buildEventId(
        accountId = accountId,
        stableUid = stableUid,
        occStart = if (rruleRaw != null) occStart else null
      )
      outEvents.add(
        ExternalCalendarEvent(
          id = eventId,
          accountId = accountId,
          externalEventId = stableUid,
          title = summary.ifBlank { "(No title)" },
          description = description,
          location = location,
          startMillis = occStart,
          endMillis = occEnd,
          isAllDay = start.isAllDay,
          colorHex = defaultColorHex,
          isReadOnly = true,
          iCalUid = uid?.takeIf { it.isNotBlank() },
          organizerEmail = organizerEmail,
          attendeeCount = attendeeCount,
          conferenceUrl = classification.conferenceUrl,
          category = classification.category,
          responseStatus = responseStatus,
          availability = availability,
          isActionableCandidate = classification.isActionableCandidate
        )
      )
    }
  }

  private fun expandRRule(
    start: ParsedDate,
    eventDurationMs: Long,
    rruleRaw: String,
    windowStartMillis: Long,
    windowEndMillis: Long,
    exDates: Set<Long>
  ): List<Long> {
    val spec = parseRRule(rruleRaw, start.timeZone) ?: run {
      val endMillis = start.millis + eventDurationMs
      return if (overlapsWindow(start.millis, endMillis, windowStartMillis, windowEndMillis)) {
        listOf(start.millis)
      } else {
        emptyList()
      }
    }

    val results = mutableListOf<Long>()
    val cal = Calendar.getInstance(start.timeZone).apply { timeInMillis = start.millis }
    val interval = spec.interval.coerceAtLeast(1)
    var generatedCount = 0
    var iterations = 0

    when (spec.freq) {
      "DAILY" -> {
        if (spec.count == null && start.millis + eventDurationMs < windowStartMillis) {
          val targetStart = windowStartMillis - eventDurationMs
          val deltaMs = targetStart - start.millis
          val stepMs = interval.toLong() * DAY_MS
          val maxSteps = (Int.MAX_VALUE / interval).toLong()
          val skipSteps = ((deltaMs / stepMs) - 2L).coerceIn(0L, maxSteps)
          if (skipSteps > 0L) {
            cal.add(Calendar.DAY_OF_YEAR, (skipSteps * interval).toInt())
          }
        }
        while (iterations++ < MAX_RECURRENCE_ITERATIONS) {
          val occStart = cal.timeInMillis
          if (spec.untilMillis != null && occStart > spec.untilMillis) break
          if (spec.count != null && generatedCount >= spec.count) break
          if (occStart > windowEndMillis) break

          generatedCount++
          if (occStart !in exDates && overlapsWindow(occStart, occStart + eventDurationMs, windowStartMillis, windowEndMillis)) {
            results.add(occStart)
          }
          cal.add(Calendar.DAY_OF_YEAR, interval)
        }
      }
      "WEEKLY" -> {
        val targetDays = if (spec.byDay.isNotEmpty()) spec.byDay.distinct() else listOf(cal.get(Calendar.DAY_OF_WEEK))
        // Track week start (Sunday/Monday independent anchor using start's calendar day)
        val startHour = cal.get(Calendar.HOUR_OF_DAY)
        val startMinute = cal.get(Calendar.MINUTE)
        val startSecond = cal.get(Calendar.SECOND)
        val startMillisOfSec = cal.get(Calendar.MILLISECOND)

        val weekAnchor = Calendar.getInstance(start.timeZone).apply {
          timeInMillis = start.millis
          // Align to Monday of start week so multi-day BYDAY sets emit in Mon..Sun order.
          val dow = get(Calendar.DAY_OF_WEEK)
          val daysFromMonday = if (dow == Calendar.SUNDAY) 6 else dow - Calendar.MONDAY
          add(Calendar.DAY_OF_YEAR, -daysFromMonday)
        }
        if (spec.count == null && start.millis + eventDurationMs < windowStartMillis) {
          val targetStart = windowStartMillis - eventDurationMs
          val deltaMs = targetStart - weekAnchor.timeInMillis
          if (deltaMs > 0L) {
            val stepMs = interval.toLong() * 7L * DAY_MS
            val maxSteps = (Int.MAX_VALUE / interval).toLong()
            val skipWeeks = ((deltaMs / stepMs) - 2L).coerceIn(0L, maxSteps)
            if (skipWeeks > 0L) {
              weekAnchor.add(Calendar.WEEK_OF_YEAR, (skipWeeks * interval).toInt())
            }
          }
        }
        val mondayOrder = listOf(
          Calendar.MONDAY,
          Calendar.TUESDAY,
          Calendar.WEDNESDAY,
          Calendar.THURSDAY,
          Calendar.FRIDAY,
          Calendar.SATURDAY,
          Calendar.SUNDAY
        )
        val orderedDays = mondayOrder.filter { it in targetDays }

        outer@ while (iterations++ < MAX_RECURRENCE_ITERATIONS) {
          if (weekAnchor.timeInMillis > windowEndMillis && (spec.untilMillis == null || weekAnchor.timeInMillis > spec.untilMillis)) {
            break
          }
          for (targetDow in orderedDays) {
            val occCal = (weekAnchor.clone() as Calendar).apply {
              val offset = mondayOrder.indexOf(targetDow)
              add(Calendar.DAY_OF_YEAR, offset)
              set(Calendar.HOUR_OF_DAY, startHour)
              set(Calendar.MINUTE, startMinute)
              set(Calendar.SECOND, startSecond)
              set(Calendar.MILLISECOND, startMillisOfSec)
            }
            val occStart = occCal.timeInMillis
            if (occStart < start.millis) continue
            if (spec.untilMillis != null && occStart > spec.untilMillis) break@outer
            if (spec.count != null && generatedCount >= spec.count) break@outer
            if (occStart > windowEndMillis) break@outer

            generatedCount++
            if (occStart !in exDates && overlapsWindow(occStart, occStart + eventDurationMs, windowStartMillis, windowEndMillis)) {
              results.add(occStart)
            }
          }
          weekAnchor.add(Calendar.WEEK_OF_YEAR, interval)
        }
      }
      "MONTHLY" -> {
        val originalDay = cal.get(Calendar.DAY_OF_MONTH)
        val startHour = cal.get(Calendar.HOUR_OF_DAY)
        val startMinute = cal.get(Calendar.MINUTE)
        val startSecond = cal.get(Calendar.SECOND)
        val startMillisOfSec = cal.get(Calendar.MILLISECOND)
        var monthIndex = 0
        val baseYear = cal.get(Calendar.YEAR)
        val baseMonth = cal.get(Calendar.MONTH)

        if (spec.count == null && start.millis + eventDurationMs < windowStartMillis) {
          val targetCal = Calendar.getInstance(start.timeZone).apply {
            timeInMillis = windowStartMillis - eventDurationMs
          }
          val monthsDiff = (targetCal.get(Calendar.YEAR) - baseYear) * 12 +
            (targetCal.get(Calendar.MONTH) - baseMonth)
          monthIndex = ((monthsDiff / interval) - 2).coerceAtLeast(0)
        }

        while (iterations++ < MAX_RECURRENCE_ITERATIONS) {
          val occCal = Calendar.getInstance(start.timeZone).apply {
            clear()
            set(Calendar.YEAR, baseYear)
            set(Calendar.MONTH, baseMonth)
            set(Calendar.DAY_OF_MONTH, 1)
            add(Calendar.MONTH, monthIndex * interval)
            val maxDay = getActualMaximum(Calendar.DAY_OF_MONTH)
            set(Calendar.DAY_OF_MONTH, originalDay.coerceAtMost(maxDay))
            set(Calendar.HOUR_OF_DAY, startHour)
            set(Calendar.MINUTE, startMinute)
            set(Calendar.SECOND, startSecond)
            set(Calendar.MILLISECOND, startMillisOfSec)
          }
          monthIndex++
          val occStart = occCal.timeInMillis
          if (spec.untilMillis != null && occStart > spec.untilMillis) break
          if (spec.count != null && generatedCount >= spec.count) break
          if (occStart > windowEndMillis) break

          generatedCount++
          if (occStart !in exDates && overlapsWindow(occStart, occStart + eventDurationMs, windowStartMillis, windowEndMillis)) {
            results.add(occStart)
          }
        }
      }
      "YEARLY" -> {
        val originalDay = cal.get(Calendar.DAY_OF_MONTH)
        val startHour = cal.get(Calendar.HOUR_OF_DAY)
        val startMinute = cal.get(Calendar.MINUTE)
        val startSecond = cal.get(Calendar.SECOND)
        val startMillisOfSec = cal.get(Calendar.MILLISECOND)
        var yearIndex = 0
        val baseYear = cal.get(Calendar.YEAR)
        val baseMonth = cal.get(Calendar.MONTH)

        if (spec.count == null && start.millis + eventDurationMs < windowStartMillis) {
          val targetCal = Calendar.getInstance(start.timeZone).apply {
            timeInMillis = windowStartMillis - eventDurationMs
          }
          val yearsDiff = targetCal.get(Calendar.YEAR) - baseYear
          yearIndex = ((yearsDiff / interval) - 2).coerceAtLeast(0)
        }

        while (iterations++ < MAX_RECURRENCE_ITERATIONS) {
          val occCal = Calendar.getInstance(start.timeZone).apply {
            clear()
            set(Calendar.YEAR, baseYear + yearIndex * interval)
            set(Calendar.MONTH, baseMonth)
            set(Calendar.DAY_OF_MONTH, 1)
            val maxDay = getActualMaximum(Calendar.DAY_OF_MONTH)
            set(Calendar.DAY_OF_MONTH, originalDay.coerceAtMost(maxDay))
            set(Calendar.HOUR_OF_DAY, startHour)
            set(Calendar.MINUTE, startMinute)
            set(Calendar.SECOND, startSecond)
            set(Calendar.MILLISECOND, startMillisOfSec)
          }
          yearIndex++
          val occStart = occCal.timeInMillis
          if (spec.untilMillis != null && occStart > spec.untilMillis) break
          if (spec.count != null && generatedCount >= spec.count) break
          if (occStart > windowEndMillis) break

          generatedCount++
          if (occStart !in exDates && overlapsWindow(occStart, occStart + eventDurationMs, windowStartMillis, windowEndMillis)) {
            results.add(occStart)
          }
        }
      }
      else -> {
        val endMillis = start.millis + eventDurationMs
        if (overlapsWindow(start.millis, endMillis, windowStartMillis, windowEndMillis)) {
          results.add(start.millis)
        }
      }
    }

    return results
  }

  private fun parseRRule(raw: String, defaultTz: TimeZone): RRuleSpec? {
    val parts = raw.split(';')
    var freq: String? = null
    var interval = 1
    var count: Int? = null
    var untilMillis: Long? = null
    val byDay = mutableListOf<Int>()

    for (part in parts) {
      val kv = part.split('=', limit = 2)
      if (kv.size != 2) continue
      val key = kv[0].trim().uppercase()
      val value = kv[1].trim()
      when (key) {
        "FREQ" -> freq = value.uppercase()
        "INTERVAL" -> interval = value.toIntOrNull()?.coerceAtLeast(1) ?: 1
        "COUNT" -> count = value.toIntOrNull()
        "UNTIL" -> {
          val parsed = parseDate(value, emptyMap(), defaultTz)
          if (parsed != null) {
            untilMillis = if (parsed.isAllDay) {
              // Date-only UNTIL is inclusive through the end of that day.
              parsed.millis + DAY_MS - 1L
            } else {
              parsed.millis
            }
          }
        }
        "BYDAY" -> {
          value.split(',').forEach { token ->
            val match = byDayRegex.matchEntire(token.trim()) ?: return@forEach
            val dow = when (match.groupValues[2].uppercase()) {
              "MO" -> Calendar.MONDAY
              "TU" -> Calendar.TUESDAY
              "WE" -> Calendar.WEDNESDAY
              "TH" -> Calendar.THURSDAY
              "FR" -> Calendar.FRIDAY
              "SA" -> Calendar.SATURDAY
              "SU" -> Calendar.SUNDAY
              else -> null
            }
            if (dow != null) byDay.add(dow)
          }
        }
      }
    }

    return freq?.let { RRuleSpec(it, interval, count, untilMillis, byDay) }
  }

  private fun parseProperty(line: String): ParsedProperty? {
    var inQuotes = false
    var colonIndex = -1
    for (i in line.indices) {
      val c = line[i]
      if (c == '"') inQuotes = !inQuotes
      else if (c == ':' && !inQuotes) {
        if (isUnquotedOffsetColon(line, i)) continue
        colonIndex = i
        break
      }
    }
    if (colonIndex <= 0) return null

    val header = line.substring(0, colonIndex)
    val value = line.substring(colonIndex + 1)

    val segments = mutableListOf<String>()
    val current = StringBuilder()
    inQuotes = false
    for (c in header) {
      when {
        c == '"' -> {
          inQuotes = !inQuotes
          current.append(c)
        }
        c == ';' && !inQuotes -> {
          segments.add(current.toString())
          current.clear()
        }
        else -> current.append(c)
      }
    }
    segments.add(current.toString())

    val name = segments.first().trim().uppercase()
    val params = LinkedHashMap<String, String>()
    for (i in 1 until segments.size) {
      val eq = segments[i].indexOf('=')
      if (eq > 0) {
        val k = segments[i].substring(0, eq).trim().uppercase()
        val v = segments[i].substring(eq + 1).trim().removeSurrounding("\"")
        params[k] = v
      }
    }
    return ParsedProperty(name, params, value)
  }

  private fun resolveTimeZone(tzid: String?): TimeZone? {
    val cleaned = tzid?.trim()?.removeSurrounding("\"")?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    val mapped = WINDOWS_TIMEZONE_MAP[cleaned]
      ?: WINDOWS_TIMEZONE_MAP.entries.firstOrNull { it.key.equals(cleaned, ignoreCase = true) }?.value
    if (mapped != null) return TimeZone.getTimeZone(mapped)
    val offsetMatch = offsetTzRegex.matchEntire(cleaned)
    if (offsetMatch != null) {
      val sign = offsetMatch.groupValues[1]
      val hours = offsetMatch.groupValues[2].padStart(2, '0')
      val minutes = offsetMatch.groupValues[3].ifEmpty { "00" }.padStart(2, '0')
      return TimeZone.getTimeZone("GMT$sign$hours:$minutes")
    }
    return TimeZone.getTimeZone(cleaned)
  }

  private fun parseDate(
    raw: String,
    params: Map<String, String>,
    defaultTz: TimeZone = TimeZone.getDefault()
  ): ParsedDate? {
    val value = raw.trim()
    val isExplicitDate = params["VALUE"]?.equals("DATE", ignoreCase = true) == true
    val tz = resolveTimeZone(params["TZID"]) ?: defaultTz

    val dateMatch = dateOnlyRegex.matchEntire(value)
    if (dateMatch != null || isExplicitDate) {
      val m = dateMatch ?: return null
      val cal = Calendar.getInstance(tz).apply {
        clear()
        set(
          m.groupValues[1].toInt(),
          m.groupValues[2].toInt() - 1,
          m.groupValues[3].toInt(),
          0,
          0,
          0
        )
        set(Calendar.MILLISECOND, 0)
      }
      return ParsedDate(cal.timeInMillis, isAllDay = true, timeZone = tz)
    }

    val dtMatch = dateTimeRegex.matchEntire(value) ?: return null
    val isUtc = dtMatch.groupValues[7].equals("Z", ignoreCase = true)
    val effectiveTz = if (isUtc) TimeZone.getTimeZone("UTC") else tz
    val cal = Calendar.getInstance(effectiveTz).apply {
      clear()
      set(
        dtMatch.groupValues[1].toInt(),
        dtMatch.groupValues[2].toInt() - 1,
        dtMatch.groupValues[3].toInt(),
        dtMatch.groupValues[4].toInt(),
        dtMatch.groupValues[5].toInt(),
        dtMatch.groupValues[6].toInt()
      )
      set(Calendar.MILLISECOND, 0)
    }
    return ParsedDate(cal.timeInMillis, isAllDay = false, timeZone = effectiveTz)
  }

  private fun parseDurationMillis(raw: String): Long? {
    val match = durationRegex.matchEntire(raw.trim()) ?: return null
    if (match.groupValues[1] == "-") return null
    val weeks = match.groupValues[2].toLongOrNull() ?: 0L
    val days = match.groupValues[3].toLongOrNull() ?: 0L
    val hours = match.groupValues[4].toLongOrNull() ?: 0L
    val minutes = match.groupValues[5].toLongOrNull() ?: 0L
    val seconds = match.groupValues[6].toLongOrNull() ?: 0L
    val total = (weeks * 7L + days) * DAY_MS + hours * HOUR_MS + minutes * 60_000L + seconds * 1_000L
    return total.takeIf { it > 0L }
  }

  private fun parseResponseStatus(partStat: String?): CalendarResponseStatus = when (partStat?.uppercase()) {
    "ACCEPTED" -> CalendarResponseStatus.ACCEPTED
    "TENTATIVE" -> CalendarResponseStatus.TENTATIVE
    "DECLINED" -> CalendarResponseStatus.DECLINED
    "NEEDS-ACTION", "NEEDS_ACTION" -> CalendarResponseStatus.NEEDS_ACTION
    else -> CalendarResponseStatus.NONE
  }

  private fun stripMailto(raw: String): String? {
    val cleaned = raw.trim().replaceFirst(Regex("""^mailto:""", RegexOption.IGNORE_CASE), "").trim()
    return cleaned.takeIf { it.isNotEmpty() }
  }

  private fun unescapeText(raw: String): String {
    val out = StringBuilder(raw.length)
    var i = 0
    while (i < raw.length) {
      val c = raw[i]
      if (c == '\\' && i + 1 < raw.length) {
        when (val next = raw[i + 1]) {
          'n', 'N' -> out.append('\n')
          ',' -> out.append(',')
          ';' -> out.append(';')
          '\\' -> out.append('\\')
          else -> out.append(next)
        }
        i += 2
      } else {
        out.append(c)
        i++
      }
    }
    return out.toString()
  }

  private fun isUnquotedOffsetColon(line: String, colonIdx: Int): Boolean {
    val before = line.substring(0, colonIdx)
    val after = line.substring(colonIdx + 1)
    return tzidUnquotedOffsetPrefixRegex.containsMatchIn(before) &&
      tzidUnquotedOffsetSuffixRegex.containsMatchIn(after)
  }

  private fun overlapsWindow(start: Long, end: Long, windowStart: Long, windowEnd: Long): Boolean =
    end > windowStart && start < windowEnd

  private fun sha256Hex(input: String): String {
    val bytes = MessageDigest.getInstance("SHA-256").digest(input.toByteArray(Charsets.UTF_8))
    val chars = CharArray(bytes.size * 2)
    val hex = "0123456789abcdef"
    for (i in bytes.indices) {
      val v = bytes[i].toInt() and 0xFF
      chars[i * 2] = hex[v ushr 4]
      chars[i * 2 + 1] = hex[v and 0x0F]
    }
    return String(chars)
  }
}
