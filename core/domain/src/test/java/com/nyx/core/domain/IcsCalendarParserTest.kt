package com.nyx.core.domain

import com.nyx.core.domain.engine.IcsCalendarParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar
import java.util.TimeZone

class IcsCalendarParserTest {

  private fun utcMillis(year: Int, month1Based: Int, day: Int, hour: Int = 0, minute: Int = 0, second: Int = 0): Long {
    return Calendar.getInstance(TimeZone.getTimeZone("UTC")).apply {
      clear()
      set(year, month1Based - 1, day, hour, minute, second)
      set(Calendar.MILLISECOND, 0)
    }.timeInMillis
  }

  @Test
  fun `isValidIcsPayload accepts valid ICS and rejects HTML SSO pages`() {
    val validIcs = """
      BEGIN:VCALENDAR
      VERSION:2.0
      PRODID:-//Test//Calendar//EN
      BEGIN:VEVENT
      UID:123
      DTSTART:20260615T090000Z
      DTEND:20260615T100000Z
      SUMMARY:Standup
      END:VEVENT
      END:VCALENDAR
    """.trimIndent()
    assertTrue(IcsCalendarParser.isValidIcsPayload(validIcs))
    assertTrue(IcsCalendarParser.isValidIcsPayload("  \r\nbegin:vcalendar\r\nend:vcalendar"))

    val outlookSsoHtml = """
      <!DOCTYPE html>
      <html lang="en">
      <head><title>Sign in to Outlook</title></head>
      <body><form action="/login">Sign in</form></body>
      </html>
    """.trimIndent()
    assertFalse(IcsCalendarParser.isValidIcsPayload(outlookSsoHtml))

    val htmlMentioningVCalendar = """
      <html><body><div>BEGIN:VCALENDAR is not supported here</div></body></html>
    """.trimIndent()
    assertFalse(IcsCalendarParser.isValidIcsPayload(htmlMentioningVCalendar))
    assertFalse(IcsCalendarParser.isValidIcsPayload(""))
    assertFalse(IcsCalendarParser.isValidIcsPayload("   \n  "))
    assertFalse(IcsCalendarParser.isValidIcsPayload("Access denied"))
  }

  @Test
  fun `parses Windows and offset TZIDs accurately`() {
    val ics = """
      BEGIN:VCALENDAR
      VERSION:2.0
      BEGIN:VEVENT
      UID:ist-event
      DTSTART;TZID=India Standard Time:20260615T143000
      DTEND;TZID=India Standard Time:20260615T153000
      SUMMARY:Mumbai Sync
      END:VEVENT
      BEGIN:VEVENT
      UID:est-winter-event
      DTSTART;TZID="Eastern Standard Time":20260115T090000
      DTEND;TZID="Eastern Standard Time":20260115T100000
      SUMMARY:NYC Winter Sync
      END:VEVENT
      BEGIN:VEVENT
      UID:est-summer-event
      DTSTART;TZID=Eastern Standard Time:20260715T090000
      DTEND;TZID=Eastern Standard Time:20260715T100000
      SUMMARY:NYC Summer Sync
      END:VEVENT
      BEGIN:VEVENT
      UID:utc-offset-event
      DTSTART;TZID="UTC+05:30":20260615T143000
      DTEND;TZID="UTC+05:30":20260615T150000
      SUMMARY:UTC Offset Sync
      END:VEVENT
      BEGIN:VEVENT
      UID:gmt-offset-event
      DTSTART;TZID=GMT+05:30:20260615T143000
      DTEND;TZID=GMT+05:30:20260615T150000
      SUMMARY:GMT Offset Sync
      END:VEVENT
      END:VCALENDAR
    """.trimIndent()

    val events = IcsCalendarParser.parse(
      icsContent = ics,
      accountId = "outlook_1",
      windowStartMillis = utcMillis(2026, 1, 1),
      windowEndMillis = utcMillis(2026, 12, 31)
    ).associateBy { it.externalEventId }

    assertEquals(utcMillis(2026, 6, 15, 9, 0), events.getValue("ist-event").startMillis)
    assertEquals(utcMillis(2026, 1, 15, 14, 0), events.getValue("est-winter-event").startMillis)
    assertEquals(utcMillis(2026, 7, 15, 13, 0), events.getValue("est-summer-event").startMillis)
    assertEquals(utcMillis(2026, 6, 15, 9, 0), events.getValue("utc-offset-event").startMillis)
    assertEquals(utcMillis(2026, 6, 15, 9, 0), events.getValue("gmt-offset-event").startMillis)
  }

  @Test
  fun `expands YEARLY recurrence with Feb 29 clamping and leap year recovery`() {
    val ics = """
      BEGIN:VCALENDAR
      VERSION:2.0
      BEGIN:VEVENT
      UID:leap-birthday
      DTSTART:20240229T100000Z
      DTEND:20240229T110000Z
      RRULE:FREQ=YEARLY;INTERVAL=1
      SUMMARY:Leap Anniversary
      END:VEVENT
      END:VCALENDAR
    """.trimIndent()

    val events = IcsCalendarParser.parse(
      icsContent = ics,
      accountId = "acc_1",
      windowStartMillis = utcMillis(2024, 1, 1),
      windowEndMillis = utcMillis(2029, 1, 1)
    )

    assertEquals(
      listOf(
        utcMillis(2024, 2, 29, 10, 0),
        utcMillis(2025, 2, 28, 10, 0),
        utcMillis(2026, 2, 28, 10, 0),
        utcMillis(2027, 2, 28, 10, 0),
        utcMillis(2028, 2, 29, 10, 0)
      ),
      events.map { it.startMillis }
    )
  }

  @Test
  fun `fast-forwards 15-year-old DAILY and WEEKLY series into current window`() {
    val dayMs = 86_400_000L
    val seriesStartDaily = utcMillis(2011, 6, 1, 9, 0)
    val ics = """
      BEGIN:VCALENDAR
      VERSION:2.0
      BEGIN:VEVENT
      UID:old-daily-1
      DTSTART:20110601T090000Z
      DTEND:20110601T093000Z
      RRULE:FREQ=DAILY;INTERVAL=1
      SUMMARY:Legacy Daily Standup
      END:VEVENT
      BEGIN:VEVENT
      UID:old-daily-3
      DTSTART:20110601T090000Z
      DTEND:20110601T093000Z
      RRULE:FREQ=DAILY;INTERVAL=3
      SUMMARY:Every 3 Days Checkin
      END:VEVENT
      BEGIN:VEVENT
      UID:old-weekly-2
      DTSTART:20110601T140000Z
      DTEND:20110601T150000Z
      RRULE:FREQ=WEEKLY;INTERVAL=2;BYDAY=MO,WE,FR
      SUMMARY:Biweekly Sync
      END:VEVENT
      END:VCALENDAR
    """.trimIndent()

    val windowStart = utcMillis(2026, 6, 1, 0, 0)
    val windowEnd = utcMillis(2026, 6, 15, 0, 0)

    val events = IcsCalendarParser.parse(
      icsContent = ics,
      accountId = "acc_old",
      windowStartMillis = windowStart,
      windowEndMillis = windowEnd
    )

    val daily1 = events.filter { it.externalEventId == "old-daily-1" }
    assertEquals(14, daily1.size)
    assertEquals(utcMillis(2026, 6, 1, 9, 0), daily1.first().startMillis)
    assertEquals(utcMillis(2026, 6, 14, 9, 0), daily1.last().startMillis)

    // 2011-06-01 to 2026-06-01 is 5,479 days (4 leap days: 2012, 2016, 2020, 2024).
    // 5,479 % 3 == 1, so the next aligned occurrence is 2026-06-03 (5,481 days).
    val daily3 = events.filter { it.externalEventId == "old-daily-3" }
    assertEquals(
      listOf(
        utcMillis(2026, 6, 3, 9, 0),
        utcMillis(2026, 6, 6, 9, 0),
        utcMillis(2026, 6, 9, 9, 0),
        utcMillis(2026, 6, 12, 9, 0)
      ),
      daily3.map { it.startMillis }
    )
    assertTrue(daily3.all { (it.startMillis - seriesStartDaily) % (3L * dayMs) == 0L })

    // Verify biweekly phase preservation from Monday of 2011-06-01's week (2011-05-30).
    val baseMonday = utcMillis(2011, 5, 30, 0, 0)
    val weekly2 = events.filter { it.externalEventId == "old-weekly-2" }
    assertEquals(3, weekly2.size)
    for (ev in weekly2) {
      val cal = Calendar.getInstance(TimeZone.getTimeZone("UTC")).apply { timeInMillis = ev.startMillis }
      assertEquals(14, cal.get(Calendar.HOUR_OF_DAY))
      assertTrue(cal.get(Calendar.DAY_OF_WEEK) in setOf(Calendar.MONDAY, Calendar.WEDNESDAY, Calendar.FRIDAY))
      val daysFromBaseMonday = (ev.startMillis - baseMonday) / dayMs
      val weekIndex = daysFromBaseMonday / 7L
      assertEquals(0L, weekIndex % 2L)
    }
  }

  @Test
  fun `long Outlook UIDs produce bounded deterministic event IDs`() {
    val longAccountId = "outlook_enterprise_account_with_a_very_long_identifier_string"
    val longUid = "040000008200E00074C5B7101A82E00800000000" + "A1B2C3D4".repeat(25)
    val ics = """
      BEGIN:VCALENDAR
      VERSION:2.0
      BEGIN:VEVENT
      UID:$longUid
      DTSTART:20260615T090000Z
      DTEND:20260615T100000Z
      RRULE:FREQ=DAILY;COUNT=2
      SUMMARY:Enterprise Review
      END:VEVENT
      END:VCALENDAR
    """.trimIndent()

    val firstParse = IcsCalendarParser.parse(
      icsContent = ics,
      accountId = longAccountId,
      windowStartMillis = utcMillis(2026, 6, 1),
      windowEndMillis = utcMillis(2026, 6, 30)
    )
    val secondParse = IcsCalendarParser.parse(
      icsContent = ics,
      accountId = longAccountId,
      windowStartMillis = utcMillis(2026, 6, 1),
      windowEndMillis = utcMillis(2026, 6, 30)
    )

    assertEquals(2, firstParse.size)
    assertEquals(firstParse.map { it.id }, secondParse.map { it.id })
    assertNotEquals(firstParse[0].id, firstParse[1].id)
    for (event in firstParse) {
      assertTrue("Expected ID length <= 128, got ${event.id.length}", event.id.length <= 128)
      assertEquals(longUid, event.externalEventId)
      assertEquals(longUid, event.iCalUid)
    }

    assertEquals("acc_short_uid", IcsCalendarParser.buildEventId("acc", "short_uid"))
    assertEquals("acc_short_uid_12345", IcsCalendarParser.buildEventId("acc", "short_uid", 12345L))
    val bounded = IcsCalendarParser.buildEventId(longAccountId, longUid)
    assertTrue(bounded.length <= 128)
    assertEquals(bounded, IcsCalendarParser.buildEventId(longAccountId, longUid))
  }
}
