package com.nyx.core.domain

import com.nyx.core.domain.engine.CalendarEventClassifier
import com.nyx.core.domain.engine.FreeSlotCalculator
import com.nyx.core.domain.engine.IcsCalendarParser
import com.nyx.core.domain.model.AssistantActionType
import com.nyx.core.domain.model.CalendarAvailability
import com.nyx.core.domain.model.CalendarEventCategory
import com.nyx.core.domain.model.CalendarResponseStatus
import com.nyx.core.domain.model.ExternalCalendarEvent
import com.nyx.core.domain.model.MergedCalendarEvent
import com.nyx.core.domain.model.TaskItem
import com.nyx.core.domain.model.TaskStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar
import java.util.TimeZone

class CalendarEventClassifierAndSlotsTest {

  private val utc = TimeZone.getTimeZone("UTC")

  private fun atTime(year: Int, month: Int, day: Int, hour: Int, minute: Int = 0, tz: TimeZone = utc): Long =
    Calendar.getInstance(tz).apply {
      clear()
      set(year, month, day, hour, minute, 0)
      set(Calendar.MILLISECOND, 0)
    }.timeInMillis

  @Test
  fun `extractConferenceUrl detects zoom meet teams and webex urls`() {
    assertEquals(
      "https://us02web.zoom.us/j/9876543210?pwd=xyz",
      CalendarEventClassifier.extractConferenceUrl("Join here: https://us02web.zoom.us/j/9876543210?pwd=xyz).")
    )
    assertEquals(
      "https://meet.google.com/abc-defg-hij",
      CalendarEventClassifier.extractConferenceUrl(null, "Google Meet: https://meet.google.com/abc-defg-hij")
    )
    assertEquals(
      "https://teams.microsoft.com/l/meetup-join/19%3ameeting_abc/0?context=1",
      CalendarEventClassifier.extractConferenceUrl("https://teams.microsoft.com/l/meetup-join/19%3ameeting_abc/0?context=1")
    )
    assertEquals(
      "https://company.webex.com/meet/jdoe",
      CalendarEventClassifier.extractConferenceUrl("https://company.webex.com/meet/jdoe")
    )
    assertNull(CalendarEventClassifier.extractConferenceUrl("https://example.com/notes", "Room 101"))
  }

  @Test
  fun `classifier categorizes all event categories and actionable candidates`() {
    val allDayInfo = CalendarEventClassifier.classify(title = "Company Offsite", isAllDay = true)
    assertEquals(CalendarEventCategory.ALL_DAY_INFO, allDayInfo.category)
    assertFalse(allDayInfo.isActionableCandidate)

    val allDayDeadline = CalendarEventClassifier.classify(title = "Tax Filing Deadline", isAllDay = true)
    assertEquals(CalendarEventCategory.REMINDER_OR_DEADLINE, allDayDeadline.category)
    assertTrue(allDayDeadline.isActionableCandidate)

    val focus = CalendarEventClassifier.classify(title = "Deep Work Block")
    assertEquals(CalendarEventCategory.FOCUS_BLOCK, focus.category)
    assertFalse(focus.isActionableCandidate)

    val meetingByUrl = CalendarEventClassifier.classify(
      title = "Catch up",
      description = "Call via https://meet.google.com/xyz-abcd-efg"
    )
    assertEquals(CalendarEventCategory.MEETING, meetingByUrl.category)
    assertEquals("https://meet.google.com/xyz-abcd-efg", meetingByUrl.conferenceUrl)

    val meetingByKeyword = CalendarEventClassifier.classify(title = "Sprint Retro")
    assertEquals(CalendarEventCategory.MEETING, meetingByKeyword.category)

    val actionable = CalendarEventClassifier.classify(title = "Submit quarterly expense report")
    assertEquals(CalendarEventCategory.REMINDER_OR_DEADLINE, actionable.category)
    assertTrue(actionable.isActionableCandidate)

    val appointment = CalendarEventClassifier.classify(title = "Dentist appointment")
    assertEquals(CalendarEventCategory.APPOINTMENT, appointment.category)

    val personal = CalendarEventClassifier.classify(title = "Evening walk")
    assertEquals(CalendarEventCategory.PERSONAL_EVENT, personal.category)
  }

  @Test
  fun `detectConflicts ignores all-day free and declined by default`() {
    val e1 = MergedCalendarEvent(
      ExternalCalendarEvent(
        id = "1", accountId = "a", externalEventId = "1", title = "Meeting A",
        startMillis = atTime(2026, Calendar.MARCH, 9, 10, 0),
        endMillis = atTime(2026, Calendar.MARCH, 9, 11, 0)
      )
    )
    val e2 = MergedCalendarEvent(
      ExternalCalendarEvent(
        id = "2", accountId = "a", externalEventId = "2", title = "Meeting B",
        startMillis = atTime(2026, Calendar.MARCH, 9, 10, 30),
        endMillis = atTime(2026, Calendar.MARCH, 9, 11, 30)
      )
    )
    val declined = MergedCalendarEvent(
      ExternalCalendarEvent(
        id = "3", accountId = "a", externalEventId = "3", title = "Declined",
        startMillis = atTime(2026, Calendar.MARCH, 9, 10, 15),
        endMillis = atTime(2026, Calendar.MARCH, 9, 10, 45),
        responseStatus = CalendarResponseStatus.DECLINED
      )
    )
    val free = MergedCalendarEvent(
      ExternalCalendarEvent(
        id = "4", accountId = "a", externalEventId = "4", title = "FYI Note",
        startMillis = atTime(2026, Calendar.MARCH, 9, 10, 0),
        endMillis = atTime(2026, Calendar.MARCH, 9, 12, 0),
        availability = CalendarAvailability.FREE
      )
    )
    val allDay = MergedCalendarEvent(
      ExternalCalendarEvent(
        id = "5", accountId = "a", externalEventId = "5", title = "Holiday",
        startMillis = atTime(2026, Calendar.MARCH, 9, 0, 0),
        endMillis = atTime(2026, Calendar.MARCH, 10, 0, 0),
        isAllDay = true
      )
    )

    val defaultConflicts = FreeSlotCalculator.detectConflicts(listOf(e1, e2, declined, free, allDay))
    assertEquals(1, defaultConflicts.size)
    assertEquals(atTime(2026, Calendar.MARCH, 9, 10, 30), defaultConflicts[0].overlapStartMillis)
    assertEquals(atTime(2026, Calendar.MARCH, 9, 11, 0), defaultConflicts[0].overlapEndMillis)

    val withDeclined = FreeSlotCalculator.detectConflicts(
      listOf(e1, e2, declined, free, allDay),
      includeDeclined = true
    )
    assertEquals(3, withDeclined.size)
  }

  @Test
  fun `findFreeSlots accounts for events and active timed tasks`() {
    val dayStart = atTime(2026, Calendar.MARCH, 9, 0, 0, utc)
    val morningMeeting = MergedCalendarEvent(
      ExternalCalendarEvent(
        id = "m1", accountId = "a", externalEventId = "m1", title = "Standup",
        startMillis = atTime(2026, Calendar.MARCH, 9, 9, 0, utc),
        endMillis = atTime(2026, Calendar.MARCH, 9, 10, 0, utc)
      )
    )
    val allDayEvent = MergedCalendarEvent(
      ExternalCalendarEvent(
        id = "ad", accountId = "a", externalEventId = "ad", title = "Conference",
        startMillis = atTime(2026, Calendar.MARCH, 9, 0, 0, utc),
        endMillis = atTime(2026, Calendar.MARCH, 10, 0, 0, utc),
        isAllDay = true
      )
    )
    val timedTask = TaskItem(
      id = "task1",
      title = "Write spec",
      isAllDay = false,
      startMillis = atTime(2026, Calendar.MARCH, 9, 10, 15, utc),
      dueMillis = atTime(2026, Calendar.MARCH, 9, 11, 30, utc)
    )
    val completedTask = TaskItem(
      id = "task2",
      title = "Old task",
      isAllDay = false,
      status = TaskStatus.COMPLETED,
      startMillis = atTime(2026, Calendar.MARCH, 9, 14, 0, utc),
      dueMillis = atTime(2026, Calendar.MARCH, 9, 16, 0, utc)
    )
    val noteTask = TaskItem(
      id = "task3",
      title = "Meeting notes",
      isAllDay = false,
      isNote = true,
      startMillis = atTime(2026, Calendar.MARCH, 9, 15, 0, utc),
      dueMillis = atTime(2026, Calendar.MARCH, 9, 17, 0, utc)
    )

    val slots = FreeSlotCalculator.findFreeSlots(
      dayStartMillis = dayStart,
      events = listOf(morningMeeting, allDayEvent),
      tasks = listOf(timedTask, completedTask, noteTask),
      workStartHour = 8,
      workEndHour = 18,
      minDurationMinutes = 30,
      timeZone = utc
    )

    // Expected free slots: 08:00-09:00 (60m) and 11:30-18:00 (390m)
    // Gap 10:00-10:15 (15m) is below minDurationMinutes=30
    assertEquals(2, slots.size)
    assertEquals(60, slots[0].durationMinutes)
    assertEquals(atTime(2026, Calendar.MARCH, 9, 8, 0, utc), slots[0].startMillis)
    assertEquals(390, slots[1].durationMinutes)
    assertEquals(atTime(2026, Calendar.MARCH, 9, 11, 30, utc), slots[1].startMillis)
  }

  @Test
  fun `ics parser unfolds unescapes skips cancelled parses metadata and expands rrule`() {
    val ics = buildString {
      append("BEGIN:VCALENDAR\r\n")
      append("VERSION:2.0\r\n")
      append("BEGIN:VEVENT\r\n")
      append("UID:standup-1@nyx\r\n")
      append("SUMMARY:Daily Standup\\, Team\r\n")
      append("DESCRIPTION:Join Zoom at https://zoom.us/j/111222333\\nBring\r\n")
      append(" updates\r\n")
      append("LOCATION:Room A\\; Floor 2\r\n")
      append("ORGANIZER:mailto:lead@nyx.app\r\n")
      append("ATTENDEE;PARTSTAT=ACCEPTED:mailto:dev1@nyx.app\r\n")
      append("ATTENDEE:mailto:dev2@nyx.app\r\n")
      append("DTSTART:20260309T090000Z\r\n")
      append("DTEND:20260309T093000Z\r\n")
      append("RRULE:FREQ=WEEKLY;INTERVAL=1;BYDAY=MO,WE,FR;COUNT=4\r\n")
      append("END:VEVENT\r\n")
      append("BEGIN:VEVENT\r\n")
      append("UID:cancelled-1@nyx\r\n")
      append("STATUS:CANCELLED\r\n")
      append("SUMMARY:Cancelled Meeting\r\n")
      append("DTSTART:20260310T100000Z\r\n")
      append("DTEND:20260310T110000Z\r\n")
      append("END:VEVENT\r\n")
      append("BEGIN:VEVENT\r\n")
      append("UID:allday-fyi@nyx\r\n")
      append("SUMMARY:Company Holiday\r\n")
      append("TRANSP:TRANSPARENT\r\n")
      append("DTSTART;VALUE=DATE:20260312\r\n")
      append("END:VEVENT\r\n")
      append("END:VCALENDAR\r\n")
    }

    val events = IcsCalendarParser.parse(
      icsContent = ics,
      accountId = "ical_1",
      windowStartMillis = atTime(2026, Calendar.MARCH, 9, 0, 0, utc),
      windowEndMillis = atTime(2026, Calendar.MARCH, 20, 0, 0, utc)
    )

    // 4 recurring standup occurrences (Mon Mar 9, Wed Mar 11, Fri Mar 13, Mon Mar 16) + 1 all-day holiday
    assertEquals(5, events.size)
    assertTrue(events.none { it.title == "Cancelled Meeting" })

    val standups = events.filter { it.iCalUid == "standup-1@nyx" }
    assertEquals(4, standups.size)
    val first = standups[0]
    assertEquals("Daily Standup, Team", first.title)
    assertEquals("Join Zoom at https://zoom.us/j/111222333\nBringupdates", first.description)
    assertEquals("Room A; Floor 2", first.location)
    assertEquals("lead@nyx.app", first.organizerEmail)
    assertEquals(2, first.attendeeCount)
    assertEquals("https://zoom.us/j/111222333", first.conferenceUrl)
    assertEquals(CalendarEventCategory.MEETING, first.category)
    assertEquals(CalendarResponseStatus.ACCEPTED, first.responseStatus)
    assertEquals(CalendarAvailability.BUSY, first.availability)

    val holiday = events.single { it.iCalUid == "allday-fyi@nyx" }
    assertTrue(holiday.isAllDay)
    assertEquals(CalendarAvailability.FREE, holiday.availability)
    assertEquals(CalendarEventCategory.ALL_DAY_INFO, holiday.category)
    assertNotNull(holiday.endMillis)
  }

  @Test
  fun `assistant action types include calendar actions`() {
    val names = AssistantActionType.entries.map { it.name }.toSet()
    assertTrue("SYNC_CALENDARS" in names)
    assertTrue("PROMOTE_EVENT_TO_TASK" in names)
    assertTrue("CREATE_CALENDAR_EVENT" in names)
    assertTrue("TIME_BLOCK_TASK" in names)
    assertTrue("TOGGLE_CALENDAR_ACCOUNT" in names)
  }
}
