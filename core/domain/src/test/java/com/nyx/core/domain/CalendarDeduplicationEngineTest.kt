package com.nyx.core.domain

import com.nyx.core.domain.engine.CalendarDeduplicationEngine
import com.nyx.core.domain.model.CalendarDedupOverride
import com.nyx.core.domain.model.CalendarProviderType
import com.nyx.core.domain.model.DedupMatchReason
import com.nyx.core.domain.model.ExternalCalendarAccount
import com.nyx.core.domain.model.ExternalCalendarEvent
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CalendarDeduplicationEngineTest {

  private val baseStart = 1_773_050_400_000L // arbitrary stable timestamp
  private val minMs = 60_000L
  private val hourMs = 3_600_000L
  private val dayMs = 86_400_000L

  private val googleAccount = ExternalCalendarAccount(
    id = "acc_google",
    providerType = CalendarProviderType.GOOGLE_CALENDAR,
    displayName = "Google Work",
    accountIdentifier = "work@gmail.com",
    colorHex = "#4285F4",
    accountEmail = "work@gmail.com",
    isPrimary = true
  )

  private val icsAccount = ExternalCalendarAccount(
    id = "acc_ics",
    providerType = CalendarProviderType.ICAL_SUBSCRIPTION,
    displayName = "Subscribed Calendar",
    accountIdentifier = "https://calendar.example.com/work.ics",
    colorHex = "#8B5CF6",
    accountEmail = "work@corp.com"
  )

  private val localAccount = ExternalCalendarAccount(
    id = "acc_local",
    providerType = CalendarProviderType.LOCAL_ANDROID_PROVIDER,
    displayName = "Phone Calendar",
    accountIdentifier = "local",
    colorHex = "#10B981"
  )

  private val accounts = mapOf(
    googleAccount.id to googleAccount,
    icsAccount.id to icsAccount,
    localAccount.id to localAccount
  )

  @Test
  fun `normalizeTitle strips prefixes brackets and punctuation`() {
    assertEquals(
      "q2 planning review",
      CalendarDeduplicationEngine.normalizeTitle("RE: [Work] FW: Copy of Q2 Planning - Review!")
    )
    assertEquals(
      "weekly standup",
      CalendarDeduplicationEngine.normalizeTitle("[Personal] Fwd: SYNC: Weekly  Standup")
    )
  }

  @Test
  fun `isBlockerTitle matches crisp blocker labels and ignores real titles`() {
    assertTrue(CalendarDeduplicationEngine.isBlockerTitle("Busy"))
    assertTrue(CalendarDeduplicationEngine.isBlockerTitle("[Work] Out of Office"))
    assertTrue(CalendarDeduplicationEngine.isBlockerTitle("OOO"))
    assertTrue(CalendarDeduplicationEngine.isBlockerTitle("Private Appointment"))
    assertTrue(CalendarDeduplicationEngine.isBlockerTitle("Focus hold"))
    assertTrue(CalendarDeduplicationEngine.isBlockerTitle("Blocked"))
    assertTrue(CalendarDeduplicationEngine.isBlockerTitle("Tentative"))
    assertTrue(CalendarDeduplicationEngine.isBlockerTitle("Unavailable"))
    assertTrue(CalendarDeduplicationEngine.isBlockerTitle("Hold"))

    assertFalse(CalendarDeduplicationEngine.isBlockerTitle("Busy week review"))
    assertFalse(CalendarDeduplicationEngine.isBlockerTitle("Product holdback sync"))
    assertFalse(CalendarDeduplicationEngine.isBlockerTitle("Design review"))
  }

  @Test
  fun `tier 1 merges exact iCalUid within 5 minutes and keeps survivor with richest metadata`() {
    val evLocal = ExternalCalendarEvent(
      id = "e_local",
      accountId = localAccount.id,
      externalEventId = "loc-1",
      title = "Architecture Sync",
      location = "Room 4B",
      startMillis = baseStart,
      endMillis = baseStart + hourMs,
      iCalUid = "UID-ARCH-123@corp.com"
    )
    val evGoogle = ExternalCalendarEvent(
      id = "e_google",
      accountId = googleAccount.id,
      externalEventId = "goog-1",
      title = "Architecture Sync",
      description = "Discuss migration phases",
      startMillis = baseStart + 2 * minMs,
      endMillis = baseStart + hourMs + 2 * minMs,
      iCalUid = "  uid-arch-123@corp.com ",
      conferenceUrl = "https://meet.google.com/abc-defg-hij",
      attendeeCount = 4,
      organizerEmail = "lead@corp.com"
    )

    val result = CalendarDeduplicationEngine.deduplicate(listOf(evLocal, evGoogle), accounts)

    assertEquals(1, result.mergedEvents.size)
    assertEquals(1, result.suppressedCount)
    assertEquals(1, result.duplicateGroups.size)

    val merged = result.mergedEvents.single()
    assertEquals("e_google", merged.primary.id)
    assertEquals(DedupMatchReason.EXACT_ICAL_UID, merged.matchReason)
    assertEquals(1.0f, merged.confidence, 0.0001f)
    assertNotNull(merged.primary.dedupGroupId)
    assertFalse(merged.primary.isDuplicateSuppressed)
    assertTrue(merged.duplicates.single().isDuplicateSuppressed)
    assertEquals(merged.primary.dedupGroupId, merged.duplicates.single().dedupGroupId)
    // Inherits missing location from duplicate
    assertEquals("Room 4B", merged.effectiveLocation)
    assertEquals("https://meet.google.com/abc-defg-hij", merged.effectiveConferenceUrl)
    assertEquals("Discuss migration phases", merged.effectiveDescription)
    // Primary source badge appears first
    assertEquals(listOf(googleAccount.id, localAccount.id), merged.sources.map { it.accountId })
  }

  @Test
  fun `recurring instances with same iCalUid on different days do not merge`() {
    val day1 = ExternalCalendarEvent(
      id = "r1",
      accountId = googleAccount.id,
      externalEventId = "goog-rec-1",
      title = "Daily Standup",
      startMillis = baseStart,
      endMillis = baseStart + 30 * minMs,
      iCalUid = "recurring-uid-1"
    )
    val day2 = ExternalCalendarEvent(
      id = "r2",
      accountId = icsAccount.id,
      externalEventId = "out-rec-2",
      title = "Daily Standup",
      startMillis = baseStart + dayMs,
      endMillis = baseStart + dayMs + 30 * minMs,
      iCalUid = "recurring-uid-1"
    )

    val result = CalendarDeduplicationEngine.deduplicate(listOf(day1, day2), accounts)

    assertEquals(2, result.mergedEvents.size)
    assertEquals(0, result.suppressedCount)
    assertTrue(result.duplicateGroups.isEmpty())
    assertNull(result.mergedEvents[0].primary.dedupGroupId)
  }

  @Test
  fun `tier 2 merges same time and normalized title`() {
    val ev1 = ExternalCalendarEvent(
      id = "t1",
      accountId = googleAccount.id,
      externalEventId = "g-2",
      title = "[Work] Weekly Sync!",
      startMillis = baseStart,
      endMillis = baseStart + hourMs
    )
    val ev2 = ExternalCalendarEvent(
      id = "t2",
      accountId = icsAccount.id,
      externalEventId = "o-2",
      title = "FW: weekly sync",
      startMillis = baseStart + 4 * minMs,
      endMillis = baseStart + hourMs + 8 * minMs
    )

    val result = CalendarDeduplicationEngine.deduplicate(
      listOf(ev1, ev2),
      accounts,
      preferredProvider = CalendarProviderType.ICAL_SUBSCRIPTION
    )

    assertEquals(1, result.mergedEvents.size)
    assertEquals(1, result.suppressedCount)
    assertEquals(DedupMatchReason.SAME_TIME_AND_TITLE, result.mergedEvents.single().matchReason)
    assertEquals(0.95f, result.mergedEvents.single().confidence, 0.0001f)
    // Preferred provider breaks tie
    assertEquals("t2", result.mergedEvents.single().primary.id)
  }

  @Test
  fun `tier 3 suppresses blocker mirror only when enabled`() {
    val realEvent = ExternalCalendarEvent(
      id = "real",
      accountId = googleAccount.id,
      externalEventId = "g-3",
      title = "Dentist Checkup",
      location = "Downtown Dental",
      startMillis = baseStart,
      endMillis = baseStart + hourMs
    )
    val blocker = ExternalCalendarEvent(
      id = "blk",
      accountId = icsAccount.id,
      externalEventId = "o-3",
      title = "Busy",
      startMillis = baseStart + 2 * minMs,
      endMillis = baseStart + hourMs + 2 * minMs
    )

    val suppressed = CalendarDeduplicationEngine.deduplicate(
      listOf(realEvent, blocker),
      accounts,
      suppressBlockerMirrors = true
    )
    assertEquals(1, suppressed.mergedEvents.size)
    assertEquals("real", suppressed.mergedEvents.single().primary.id)
    assertEquals(DedupMatchReason.BLOCKER_MIRROR, suppressed.mergedEvents.single().matchReason)
    assertEquals(0.90f, suppressed.mergedEvents.single().confidence, 0.0001f)

    val kept = CalendarDeduplicationEngine.deduplicate(
      listOf(realEvent, blocker),
      accounts,
      suppressBlockerMirrors = false
    )
    assertEquals(2, kept.mergedEvents.size)
    assertEquals(0, kept.suppressedCount)
  }

  @Test
  fun `tier 4 merges fuzzy cross-provider events by jaccard conference url or organizer`() {
    val jaccardA = ExternalCalendarEvent(
      id = "j1",
      accountId = googleAccount.id,
      externalEventId = "g-j1",
      title = "Product Roadmap Planning Session",
      startMillis = baseStart,
      endMillis = baseStart + hourMs
    )
    val jaccardB = ExternalCalendarEvent(
      id = "j2",
      accountId = icsAccount.id,
      externalEventId = "o-j2",
      title = "Product Roadmap Planning",
      startMillis = baseStart + 5 * minMs,
      endMillis = baseStart + hourMs
    )

    val byJaccard = CalendarDeduplicationEngine.deduplicate(listOf(jaccardA, jaccardB), accounts)
    assertEquals(1, byJaccard.mergedEvents.size)
    assertEquals(DedupMatchReason.FUZZY_CROSS_PROVIDER, byJaccard.mergedEvents.single().matchReason)
    assertEquals(0.85f, byJaccard.mergedEvents.single().confidence, 0.0001f)

    val confA = ExternalCalendarEvent(
      id = "c1",
      accountId = googleAccount.id,
      externalEventId = "g-c1",
      title = "Alpha Chat",
      conferenceUrl = "https://zoom.us/j/123456789",
      startMillis = baseStart,
      endMillis = baseStart + hourMs
    )
    val confB = ExternalCalendarEvent(
      id = "c2",
      accountId = icsAccount.id,
      externalEventId = "o-c2",
      title = "1:1 with Sam",
      conferenceUrl = "https://zoom.us/j/123456789/",
      startMillis = baseStart,
      endMillis = baseStart + hourMs
    )
    val byConf = CalendarDeduplicationEngine.deduplicate(listOf(confA, confB), accounts)
    assertEquals(1, byConf.mergedEvents.size)
    assertEquals(DedupMatchReason.FUZZY_CROSS_PROVIDER, byConf.mergedEvents.single().matchReason)

    val orgA = ExternalCalendarEvent(
      id = "org1",
      accountId = googleAccount.id,
      externalEventId = "g-org1",
      title = "Quarterly Budget Review",
      organizerEmail = "cfo@corp.com",
      startMillis = baseStart,
      endMillis = baseStart + hourMs
    )
    val orgB = ExternalCalendarEvent(
      id = "org2",
      accountId = icsAccount.id,
      externalEventId = "o-org2",
      title = "Budget Review Sync",
      organizerEmail = "CFO@CORP.COM",
      startMillis = baseStart,
      endMillis = baseStart + hourMs
    )
    // tokens: {quarterly, budget, review} & {budget, review, sync} -> 2 / 4 = 0.5
    val byOrg = CalendarDeduplicationEngine.deduplicate(listOf(orgA, orgB), accounts)
    assertEquals(1, byOrg.mergedEvents.size)
    assertEquals(DedupMatchReason.FUZZY_CROSS_PROVIDER, byOrg.mergedEvents.single().matchReason)
  }

  @Test
  fun `same account events do not merge unless exact externalEventId and startMillis match`() {
    val distinctA = ExternalCalendarEvent(
      id = "sa1",
      accountId = googleAccount.id,
      externalEventId = "ext-1",
      title = "Focus Block",
      startMillis = baseStart,
      endMillis = baseStart + hourMs,
      iCalUid = "shared-uid"
    )
    val distinctB = ExternalCalendarEvent(
      id = "sa2",
      accountId = googleAccount.id,
      externalEventId = "ext-2",
      title = "Focus Block",
      startMillis = baseStart,
      endMillis = baseStart + hourMs,
      iCalUid = "shared-uid"
    )
    val noMerge = CalendarDeduplicationEngine.deduplicate(listOf(distinctA, distinctB), accounts)
    assertEquals(2, noMerge.mergedEvents.size)

    val exactDup = distinctB.copy(id = "sa3", externalEventId = "ext-1")
    val merged = CalendarDeduplicationEngine.deduplicate(listOf(distinctA, exactDup), accounts)
    assertEquals(1, merged.mergedEvents.size)
    assertEquals(1, merged.suppressedCount)
  }

  @Test
  fun `overrides prevent merging by event id or normalized iCalUid in either order`() {
    val a = ExternalCalendarEvent(
      id = "ov_a",
      accountId = googleAccount.id,
      externalEventId = "g-ov",
      title = "Team Sync",
      iCalUid = "UID-OV-1",
      startMillis = baseStart,
      endMillis = baseStart + hourMs
    )
    val b = ExternalCalendarEvent(
      id = "ov_b",
      accountId = icsAccount.id,
      externalEventId = "o-ov",
      title = "Team Sync",
      iCalUid = "uid-ov-1",
      startMillis = baseStart,
      endMillis = baseStart + hourMs
    )

    val byIdReversed = CalendarDeduplicationEngine.deduplicate(
      listOf(a, b),
      accounts,
      overrides = setOf("ov_b" to "ov_a")
    )
    assertEquals(2, byIdReversed.mergedEvents.size)

    val byUid = CalendarDeduplicationEngine.deduplicate(
      listOf(a, b),
      accounts,
      overrides = setOf("uid-ov-1" to "ov_b")
    )
    assertEquals(2, byUid.mergedEvents.size)
  }

  @Test
  fun `identical all-day holiday events in same legacy account collapse into one`() {
    val dec25Start = 1798156800000L
    val dec25End = dec25Start + 86_400_000L
    val legacyAccount = ExternalCalendarAccount(
      id = "android_local_calendar",
      providerType = CalendarProviderType.LOCAL_ANDROID_PROVIDER,
      displayName = "Device Calendars",
      accountIdentifier = "android_provider"
    )
    val xmas1 = ExternalCalendarEvent(
      id = "ext_94",
      accountId = legacyAccount.id,
      externalEventId = "94",
      title = "Christmas",
      startMillis = dec25Start,
      endMillis = dec25End,
      isAllDay = true
    )
    val xmas2 = ExternalCalendarEvent(
      id = "ext_212",
      accountId = legacyAccount.id,
      externalEventId = "212",
      title = "Christmas",
      startMillis = dec25Start,
      endMillis = dec25End,
      isAllDay = true
    )

    val result = CalendarDeduplicationEngine.deduplicate(
      events = listOf(xmas1, xmas2),
      accountsById = mapOf(legacyAccount.id to legacyAccount)
    )

    assertEquals(1, result.mergedEvents.size)
    assertEquals(1, result.suppressedCount)
    assertEquals("Christmas", result.mergedEvents.single().primary.title)
  }

  @Test
  fun `calendar dedup models round trip with kotlinx serialization`() {
    val json = Json { encodeDefaults = true }
    val override = CalendarDedupOverride(id = "ovr_1", eventKeyA = "a", eventKeyB = "b", createdAtMillis = 123L)
    val encodedOverride = json.encodeToString(override)
    assertEquals(override, json.decodeFromString<CalendarDedupOverride>(encodedOverride))
  }

  @Test
  fun `deduplicates 2500 events across 4 calendar sources quickly and accurately`() {
    val ics1 = ExternalCalendarAccount(
      id = "acc_ics_1",
      providerType = CalendarProviderType.ICAL_SUBSCRIPTION,
      displayName = "ICS Exec",
      accountIdentifier = "https://calendar.example.com/exec.ics",
      colorHex = "#8B5CF6"
    )
    val caldav2 = ExternalCalendarAccount(
      id = "acc_caldav_2",
      providerType = CalendarProviderType.CALDAV,
      displayName = "CalDAV Team",
      accountIdentifier = "team@corp.com",
      colorHex = "#10B981"
    )
    val local3 = ExternalCalendarAccount(
      id = "acc_local_3",
      providerType = CalendarProviderType.LOCAL_ANDROID_PROVIDER,
      displayName = "Local Ops",
      accountIdentifier = "ops@corp.com",
      colorHex = "#6366F1"
    )
    val google1 = ExternalCalendarAccount(
      id = "acc_google_1",
      providerType = CalendarProviderType.GOOGLE_CALENDAR,
      displayName = "Google Personal",
      accountIdentifier = "me@gmail.com",
      colorHex = "#4285F4",
      isPrimary = true
    )
    val multiAccounts = listOf(ics1, caldav2, local3, google1).associateBy { it.id }
    val accountList = listOf(ics1, caldav2, local3, google1)

    val events = ArrayList<ExternalCalendarEvent>(2_500)
    // 500 cross-provider exact-UID duplicate pairs (1,000 events)
    for (i in 0 until 500) {
      val slotStart = baseStart + i * hourMs
      val uid = "shared-uid-$i@corp.com"
      events.add(
        ExternalCalendarEvent(
          id = "o1_uid_$i",
          accountId = ics1.id,
          externalEventId = "o1-ext-$i",
          title = "Leadership Sync $i",
          startMillis = slotStart,
          endMillis = slotStart + 30 * minMs,
          iCalUid = uid
        )
      )
      events.add(
        ExternalCalendarEvent(
          id = "g1_uid_$i",
          accountId = google1.id,
          externalEventId = "g1-ext-$i",
          title = "Leadership Sync $i",
          description = "Agenda for sync $i",
          conferenceUrl = "https://meet.google.com/sync-$i",
          startMillis = slotStart + minMs,
          endMillis = slotStart + 31 * minMs,
          iCalUid = uid.uppercase()
        )
      )
    }

    // 100 cross-account blocker mirror pairs (200 events)
    for (i in 0 until 100) {
      val slotStart = baseStart + (500 + i) * hourMs
      events.add(
        ExternalCalendarEvent(
          id = "o2_blk_$i",
          accountId = caldav2.id,
          externalEventId = "o2-blk-$i",
          title = "Busy",
          startMillis = slotStart,
          endMillis = slotStart + 30 * minMs
        )
      )
      events.add(
        ExternalCalendarEvent(
          id = "o3_real_$i",
          accountId = local3.id,
          externalEventId = "o3-real-$i",
          title = "Client Design Review $i",
          startMillis = slotStart,
          endMillis = slotStart + 30 * minMs
        )
      )
    }

    // 1,300 distinct non-overlapping events across all 4 accounts
    for (i in 0 until 1_300) {
      val slotStart = baseStart + (600 + i) * hourMs
      val acc = accountList[i % accountList.size]
      events.add(
        ExternalCalendarEvent(
          id = "dist_$i",
          accountId = acc.id,
          externalEventId = "dist-ext-$i",
          title = "Standalone Event $i",
          startMillis = slotStart,
          endMillis = slotStart + 30 * minMs
        )
      )
    }

    assertEquals(2_500, events.size)

    // Shuffle input to verify sorting + pruning works independent of input order.
    val shuffled = events.shuffled(java.util.Random(42L))
    val startNanos = System.nanoTime()
    val result = CalendarDeduplicationEngine.deduplicate(shuffled, multiAccounts)
    val elapsedMs = (System.nanoTime() - startNanos) / 1_000_000L

    assertEquals(1_900, result.mergedEvents.size)
    assertEquals(600, result.suppressedCount)
    assertEquals(600, result.duplicateGroups.size)

    val uidMerged = result.mergedEvents.first { it.primary.id == "g1_uid_0" }
    assertEquals(DedupMatchReason.EXACT_ICAL_UID, uidMerged.matchReason)
    assertEquals(2, uidMerged.sources.size)

    val blockerMerged = result.mergedEvents.first { it.primary.id == "o3_real_0" }
    assertEquals(DedupMatchReason.BLOCKER_MIRROR, blockerMerged.matchReason)
    assertEquals("Client Design Review 0", blockerMerged.primary.title)

    assertTrue("Expected dedup of 2,500 events to finish under 1000ms, took ${elapsedMs}ms", elapsedMs < 1_000L)
  }
}
