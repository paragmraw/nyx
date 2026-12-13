package com.nyx.core.domain

import com.nyx.core.domain.engine.FilterEvaluator
import com.nyx.core.domain.engine.NaturalLanguageTaskParser
import com.nyx.core.domain.engine.RecurrenceCalculator
import com.nyx.core.domain.model.AccentPalette
import com.nyx.core.domain.model.AppThemeMode
import com.nyx.core.domain.model.BooleanOperator
import com.nyx.core.domain.model.CountdownItem
import com.nyx.core.domain.model.FilterDateScope
import com.nyx.core.domain.model.FilterRuleSet
import com.nyx.core.domain.model.RecurrenceBasis
import com.nyx.core.domain.model.RecurrenceFrequency
import com.nyx.core.domain.model.RecurrenceRule
import com.nyx.core.domain.model.Tag
import com.nyx.core.domain.model.TaskItem
import com.nyx.core.domain.model.TaskPriority
import com.nyx.core.domain.model.TaskStatus
import com.nyx.core.domain.model.UserPreferences
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar
import java.util.TimeZone

class NyxEnginesTest {

  private val utc = TimeZone.getTimeZone("UTC")
  private val parser = NaturalLanguageTaskParser()
  private val recurrenceCalculator = RecurrenceCalculator()
  private val filterEvaluator = FilterEvaluator()

  private fun fixedAnchor(year: Int = 2026, month: Int = Calendar.MARCH, day: Int = 9, hour: Int = 10): Long {
    // 2026-03-09 is a Monday
    return Calendar.getInstance(utc).apply {
      set(year, month, day, hour, 0, 0)
      set(Calendar.MILLISECOND, 0)
    }.timeInMillis
  }

  @Test
  fun `nlp parser extracts date, time range, tags, list, and priority`() {
    val anchor = fixedAnchor()
    val parsed = parser.parse(
      input = "Design sprint review tomorrow 2pm-4pm #product #ux ~Work !high",
      nowMillis = anchor,
      timeZone = utc,
      enabled = true
    )

    assertEquals("Design sprint review", parsed.cleanTitle)
    assertEquals(TaskPriority.HIGH, parsed.priority)
    assertEquals("Work", parsed.listName)
    assertEquals(listOf("product", "ux"), parsed.tagNames)
    assertFalse(parsed.isAllDay)
    assertEquals(120, parsed.durationMinutes)
    assertNotNull(parsed.startMillis)
    assertNotNull(parsed.dueMillis)

    val startCal = Calendar.getInstance(utc).apply { timeInMillis = parsed.startMillis!! }
    assertEquals(10, startCal.get(Calendar.DAY_OF_MONTH))
    assertEquals(14, startCal.get(Calendar.HOUR_OF_DAY))
  }

  @Test
  fun `nlp parser parses complex recurrence every 2 weeks Mon-Thu and nth weekday`() {
    val anchor = fixedAnchor()

    val biWeekly = parser.parse(
      input = "Standup every 2 weeks Mon-Thu at 9am",
      nowMillis = anchor,
      timeZone = utc
    )
    assertEquals("Standup", biWeekly.cleanTitle)
    assertNotNull(biWeekly.recurrenceRule)
    assertEquals(RecurrenceFrequency.WEEKLY, biWeekly.recurrenceRule!!.frequency)
    assertEquals(2, biWeekly.recurrenceRule!!.interval)
    assertEquals(setOf(1, 2, 3, 4), biWeekly.recurrenceRule!!.daysOfWeek)

    val monthly = parser.parse(
      input = "Board deck first Monday of every 2 months after completion",
      nowMillis = anchor,
      timeZone = utc
    )
    assertNotNull(monthly.recurrenceRule)
    assertEquals(RecurrenceFrequency.MONTHLY, monthly.recurrenceRule!!.frequency)
    assertEquals(2, monthly.recurrenceRule!!.interval)
    assertEquals(1, monthly.recurrenceRule!!.weekOfMonth)
    assertEquals(setOf(1), monthly.recurrenceRule!!.daysOfWeek)
    assertEquals(RecurrenceBasis.COMPLETION_DATE, monthly.recurrenceRule!!.basis)
  }

  @Test
  fun `nlp parser respects enabled toggle off`() {
    val raw = "Pay rent tomorrow at 9am #finance !high"
    val parsed = parser.parse(raw, nowMillis = fixedAnchor(), timeZone = utc, enabled = false)
    assertEquals(raw, parsed.cleanTitle)
    assertNull(parsed.dueMillis)
    assertEquals(TaskPriority.NONE, parsed.priority)
    assertTrue(parsed.tagNames.isEmpty())
  }

  @Test
  fun `recurrence calculator handles multi-week day sets and completion vs due basis`() {
    val mondayAnchor = fixedAnchor(2026, Calendar.MARCH, 9, 9) // Mon Mar 9, 2026
    val rule = RecurrenceRule(
      frequency = RecurrenceFrequency.WEEKLY,
      interval = 2,
      daysOfWeek = setOf(1, 4), // Mon, Thu
      basis = RecurrenceBasis.DUE_DATE
    )

    // From Monday -> next in same week is Thursday Mar 12
    val nextThu = recurrenceCalculator.nextOccurrenceMillis(rule, mondayAnchor, mondayAnchor, utc)!!
    val thuCal = Calendar.getInstance(utc).apply { timeInMillis = nextThu }
    assertEquals(12, thuCal.get(Calendar.DAY_OF_MONTH))
    assertEquals(Calendar.THURSDAY, thuCal.get(Calendar.DAY_OF_WEEK))

    // From Thursday -> jumps +2 weeks to Monday Mar 23
    val nextMon = recurrenceCalculator.nextOccurrenceMillis(rule, nextThu, nextThu, utc)!!
    val monCal = Calendar.getInstance(utc).apply { timeInMillis = nextMon }
    assertEquals(23, monCal.get(Calendar.DAY_OF_MONTH))
    assertEquals(Calendar.MONDAY, monCal.get(Calendar.DAY_OF_WEEK))

    // Completion-based daily +3 days from completion date (Mar 15) -> Mar 18
    val completionMillis = fixedAnchor(2026, Calendar.MARCH, 15, 18)
    val completionRule = RecurrenceRule(
      frequency = RecurrenceFrequency.DAILY,
      interval = 3,
      basis = RecurrenceBasis.COMPLETION_DATE
    )
    val nextComp = recurrenceCalculator.nextOccurrenceMillis(completionRule, mondayAnchor, completionMillis, utc)!!
    val compCal = Calendar.getInstance(utc).apply { timeInMillis = nextComp }
    assertEquals(18, compCal.get(Calendar.DAY_OF_MONTH))
  }

  @Test
  fun `recurrence calculator computes first Monday of every 2 months`() {
    val mar2 = fixedAnchor(2026, Calendar.MARCH, 2, 9) // First Monday of March 2026
    val rule = RecurrenceRule(
      frequency = RecurrenceFrequency.MONTHLY,
      interval = 2,
      daysOfWeek = setOf(1),
      weekOfMonth = 1
    )
    val next = recurrenceCalculator.nextOccurrenceMillis(rule, mar2, mar2, utc)!!
    val cal = Calendar.getInstance(utc).apply { timeInMillis = next }
    assertEquals(Calendar.MAY, cal.get(Calendar.MONTH))
    assertEquals(4, cal.get(Calendar.DAY_OF_MONTH)) // First Monday of May 2026 is May 4
    assertEquals(Calendar.MONDAY, cal.get(Calendar.DAY_OF_WEEK))
  }

  @Test
  fun `filter evaluator evaluates AND and OR boolean combinations across priority, date, tag, and keyword`() {
    val anchor = fixedAnchor()
    val workTag = Tag(id = "t_work", name = "work")
    val homeTag = Tag(id = "t_home", name = "home")

    val tasks = listOf(
      TaskItem(id = "1", title = "Ship release", priority = TaskPriority.HIGH, dueMillis = anchor, tags = listOf(workTag)),
      TaskItem(id = "2", title = "Buy milk", priority = TaskPriority.LOW, dueMillis = anchor + 3 * 86_400_000L, tags = listOf(homeTag)),
      TaskItem(id = "3", title = "Done item", priority = TaskPriority.HIGH, status = TaskStatus.COMPLETED, dueMillis = anchor)
    )

    val urgentToday = FilterRuleSet(
      operator = BooleanOperator.AND,
      priorities = setOf(TaskPriority.HIGH),
      dateScope = FilterDateScope.TODAY,
      tagIds = setOf("t_work")
    )
    val andResult = filterEvaluator.evaluate(tasks, urgentToday, anchor, utc)
    assertEquals(listOf("1"), andResult.map { it.id })

    val orRule = FilterRuleSet(
      operator = BooleanOperator.OR,
      priorities = setOf(TaskPriority.HIGH),
      keyword = "milk"
    )
    val orResult = filterEvaluator.evaluate(tasks, orRule, anchor, utc)
    assertEquals(listOf("1", "2"), orResult.map { it.id })
  }

  @Test
  fun `default preferences serialize and round-trip with the Nyx accent palette`() {
    val json = Json { encodeDefaults = true }
    val encoded = json.encodeToString(UserPreferences())

    assertTrue(encoded.contains("\"accentPalette\":\"AMBER\""))
    assertEquals(UserPreferences(), json.decodeFromString<UserPreferences>(encoded))
  }

  @Test
  fun `default countdown serializes with the Nyx dawn theme preset`() {
    val json = Json { encodeDefaults = true }
    val countdown = CountdownItem(id = "countdown-1", title = "Launch", targetEpochMillis = 1_000L)

    val encoded = json.encodeToString(countdown)

    assertTrue(encoded.contains("\"themePreset\":\"nyx_dawn\""))
    assertEquals(countdown, json.decodeFromString<CountdownItem>(encoded))
  }

  @Test
  fun `the curated palette set is five named pigments`() {
    assertEquals(
      listOf("Amber", "Sage", "Crimson", "Garnet", "Cobalt"),
      AccentPalette.entries.map { it.displayName }
    )
  }

  @Test
  fun `a retired palette name falls back to the default instead of failing the payload`() {
    // Users who picked a palette that has since been removed must not lose every other
    // preference (theme mode, biometric lock, briefings) to a decode exception.
    val json = Json {
      ignoreUnknownKeys = true
      encodeDefaults = true
      coerceInputValues = true
    }
    val legacy = """{"themeMode":"DARK","accentPalette":"COBALT_FOCUS"}"""

    val decoded = json.decodeFromString<UserPreferences>(legacy)

    assertEquals(AppThemeMode.DARK, decoded.themeMode)
    assertEquals(AccentPalette.AMBER, decoded.accentPalette)
  }
}
