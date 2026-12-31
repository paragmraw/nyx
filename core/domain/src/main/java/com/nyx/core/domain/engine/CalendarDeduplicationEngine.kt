package com.nyx.core.domain.engine

import com.nyx.core.domain.model.CalendarDeduplicationResult
import com.nyx.core.domain.model.CalendarEventSourceBadge
import com.nyx.core.domain.model.CalendarProviderType
import com.nyx.core.domain.model.DedupMatchReason
import com.nyx.core.domain.model.ExternalCalendarAccount
import com.nyx.core.domain.model.ExternalCalendarEvent
import com.nyx.core.domain.model.MergedCalendarEvent
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

object CalendarDeduplicationEngine {

  private const val FIVE_MINUTES_MS = 5 * 60_000L
  private const val TEN_MINUTES_MS = 10 * 60_000L

  private val leadingPrefixRegex = Regex(
    """^(?:\[\s*(?:work|personal)\s*\]\s*|fw:\s*|fwd:\s*|re:\s*|copy\s+of\s+|sync:\s*)+""",
    RegexOption.IGNORE_CASE
  )
  private val punctuationRegex = Regex("""[^\p{L}\p{N}\s]+""")
  private val whitespaceRegex = Regex("""\s+""")

  private val blockerTitles = setOf(
    "busy",
    "blocked",
    "out of office",
    "tentative",
    "private appointment",
    "hold",
    "ooo",
    "unavailable",
    "focus hold"
  )

  private data class MatchCandidate(
    val indexA: Int,
    val indexB: Int,
    val reason: DedupMatchReason,
    val confidence: Float
  )

  private data class EventMeta(
    val event: ExternalCalendarEvent,
    val normalizedTitle: String,
    val titleTokens: Set<String>,
    val isBlocker: Boolean,
    val normalizedUid: String?,
    val normalizedConferenceUrl: String?,
    val normalizedOrganizer: String?,
    val overrideKeys: Set<String>
  )

  fun normalizeTitle(title: String): String {
    var cleaned = title.trim()
    while (true) {
      val stripped = cleaned.replaceFirst(leadingPrefixRegex, "").trim()
      if (stripped == cleaned) break
      cleaned = stripped
    }
    return cleaned
      .lowercase()
      .replace(punctuationRegex, " ")
      .replace(whitespaceRegex, " ")
      .trim()
  }

  fun isBlockerTitle(title: String): Boolean {
    val normalized = normalizeTitle(title)
    return normalized in blockerTitles
  }

  fun deduplicate(
    events: List<ExternalCalendarEvent>,
    accountsById: Map<String, ExternalCalendarAccount>,
    overrides: Set<Pair<String, String>> = emptySet(),
    preferredProvider: CalendarProviderType? = null,
    suppressBlockerMirrors: Boolean = true
  ): CalendarDeduplicationResult {
    if (events.isEmpty()) {
      return CalendarDeduplicationResult(
        mergedEvents = emptyList(),
        suppressedCount = 0,
        duplicateGroups = emptyList()
      )
    }

    val metas = events.map { event ->
      val normTitle = normalizeTitle(event.title)
      val normUid = normalizeUid(event.iCalUid)
      val normConf = normalizeUrl(event.conferenceUrl)
      val normOrg = event.organizerEmail?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }
      val keys = buildSet {
        if (event.id.isNotBlank()) add(event.id)
        val trimmedUid = event.iCalUid?.trim()?.takeIf { it.isNotEmpty() }
        if (trimmedUid != null) add(trimmedUid)
        if (normUid != null) add(normUid)
      }
      EventMeta(
        event = event,
        normalizedTitle = normTitle,
        titleTokens = normTitle.split(' ').filter { it.isNotBlank() }.toSet(),
        isBlocker = normTitle in blockerTitles,
        normalizedUid = normUid,
        normalizedConferenceUrl = normConf,
        normalizedOrganizer = normOrg,
        overrideKeys = keys
      )
    }.sortedWith(
      compareBy<EventMeta> { it.event.startMillis }
        .thenBy { it.event.endMillis }
        .thenBy { it.event.id }
    )

    val candidates = mutableListOf<MatchCandidate>()
    for (i in 0 until metas.size) {
      val a = metas[i]
      for (j in i + 1 until metas.size) {
        val b = metas[j]
        if (b.event.startMillis - a.event.startMillis > TEN_MINUTES_MS) break
        if (!canConsiderPair(a, b, overrides)) continue
        val match = matchPair(a, b, suppressBlockerMirrors) ?: continue
        candidates.add(MatchCandidate(i, j, match.first, match.second))
      }
    }

    // Apply highest-confidence matches first so stronger reasons govern groups.
    candidates.sortWith(
      compareByDescending<MatchCandidate> { it.confidence }
        .thenBy { tierOrder(it.reason) }
        .thenBy { metas[it.indexA].event.startMillis }
        .thenBy { metas[it.indexB].event.startMillis }
    )

    val parent = IntArray(metas.size) { it }
    val members = Array(metas.size) { mutableListOf(it) }
    val groupBestMatch = arrayOfNulls<Pair<DedupMatchReason, Float>>(metas.size)

    fun find(x: Int): Int {
      var r = x
      while (parent[r] != r) r = parent[r]
      var curr = x
      while (curr != r) {
        val next = parent[curr]
        parent[curr] = r
        curr = next
      }
      return r
    }

    for (candidate in candidates) {
      val rootA = find(candidate.indexA)
      val rootB = find(candidate.indexB)
      if (rootA == rootB) continue

      val membersA = members[rootA]
      val membersB = members[rootB]
      var compatible = true
      outer@ for (idxA in membersA) {
        for (idxB in membersB) {
          if (!canConsiderPair(metas[idxA], metas[idxB], overrides)) {
            compatible = false
            break@outer
          }
        }
      }
      if (!compatible) continue

      // Merge rootB into rootA
      parent[rootB] = rootA
      membersA.addAll(membersB)
      membersB.clear()

      val candidatePair = candidate.reason to candidate.confidence
      val existingA = groupBestMatch[rootA]
      val existingB = groupBestMatch[rootB]
      groupBestMatch[rootA] = listOfNotNull(existingA, existingB, candidatePair)
        .maxWithOrNull(compareBy<Pair<DedupMatchReason, Float>> { it.second }.thenBy { -tierOrder(it.first) })
    }

    val mergedEvents = mutableListOf<MergedCalendarEvent>()
    var suppressedCount = 0

    for (i in metas.indices) {
      if (find(i) != i) continue
      val groupIndices = members[i]
      val scored = groupIndices.sortedWith(
        compareByDescending<Int> { scoreEvent(metas[it], accountsById[metas[it].event.accountId], preferredProvider) }
          .thenByDescending { metas[it].event.updatedAtMillis }
          .thenBy { metas[it].event.id }
      )
      val primaryMeta = metas[scored.first()]
      val duplicateMetas = scored.drop(1).map { metas[it] }
      val hasDuplicates = duplicateMetas.isNotEmpty()
      val groupId = if (hasDuplicates) "dedup_${primaryMeta.event.id}" else null

      val primaryEvent = primaryMeta.event.copy(
        dedupGroupId = groupId,
        isDuplicateSuppressed = false
      )
      val duplicateEvents = duplicateMetas.map { meta ->
        meta.event.copy(
          dedupGroupId = groupId,
          isDuplicateSuppressed = true
        )
      }
      suppressedCount += duplicateEvents.size

      val effectiveLocation = primaryEvent.location.takeIf { it.isNotBlank() }
        ?: duplicateEvents.firstNotNullOfOrNull { it.location.takeIf { l -> l.isNotBlank() } }
        ?: ""
      val effectiveConferenceUrl = primaryEvent.conferenceUrl?.takeIf { it.isNotBlank() }
        ?: duplicateEvents.firstNotNullOfOrNull { it.conferenceUrl?.takeIf { u -> u.isNotBlank() } }
      val effectiveDescription = primaryEvent.description.takeIf { it.isNotBlank() }
        ?: duplicateEvents.firstNotNullOfOrNull { it.description.takeIf { d -> d.isNotBlank() } }
        ?: ""

      val orderedEvents = listOf(primaryEvent) + duplicateEvents
      val seenAccountIds = HashSet<String>()
      val sources = mutableListOf<CalendarEventSourceBadge>()
      for (ev in orderedEvents) {
        if (!seenAccountIds.add(ev.accountId)) continue
        val account = accountsById[ev.accountId]
        sources.add(
          CalendarEventSourceBadge(
            accountId = ev.accountId,
            providerType = account?.providerType ?: CalendarProviderType.LOCAL_ANDROID_PROVIDER,
            displayName = account?.displayName ?: ev.accountId,
            colorHex = account?.colorHex ?: ev.colorHex,
            eventId = ev.id
          )
        )
      }

      val matchInfo = if (hasDuplicates) groupBestMatch[i] else null
      mergedEvents.add(
        MergedCalendarEvent(
          primary = primaryEvent,
          duplicates = duplicateEvents,
          sources = sources,
          matchReason = matchInfo?.first,
          confidence = matchInfo?.second ?: 1f,
          effectiveLocation = effectiveLocation,
          effectiveConferenceUrl = effectiveConferenceUrl,
          effectiveDescription = effectiveDescription
        )
      )
    }

    mergedEvents.sortWith(
      compareBy<MergedCalendarEvent> { it.primary.startMillis }
        .thenBy { it.primary.endMillis }
        .thenBy { it.primary.id }
    )

    return CalendarDeduplicationResult(
      mergedEvents = mergedEvents,
      suppressedCount = suppressedCount,
      duplicateGroups = mergedEvents.filter { it.duplicates.isNotEmpty() }
    )
  }

  private fun canConsiderPair(
    a: EventMeta,
    b: EventMeta,
    overrides: Set<Pair<String, String>>
  ): Boolean {
    if (overrides.isNotEmpty() && isOverridden(a, b, overrides)) return false

    if (a.event.accountId == b.event.accountId) {
      val extA = a.event.externalEventId
      val extB = b.event.externalEventId
      val sameExternalAndStart = extA.isNotBlank() && extA == extB && a.event.startMillis == b.event.startMillis
      val sameAllDayHoliday = a.event.isAllDay && b.event.isAllDay &&
        a.normalizedTitle.isNotEmpty() &&
        a.normalizedTitle == b.normalizedTitle &&
        abs(a.event.startMillis - b.event.startMillis) <= FIVE_MINUTES_MS
      if (!sameExternalAndStart && !sameAllDayHoliday) return false
    }
    return true
  }

  private fun isOverridden(
    a: EventMeta,
    b: EventMeta,
    overrides: Set<Pair<String, String>>
  ): Boolean {
    for (keyA in a.overrideKeys) {
      for (keyB in b.overrideKeys) {
        if ((keyA to keyB) in overrides || (keyB to keyA) in overrides) {
          return true
        }
      }
    }
    return false
  }

  private fun matchPair(
    a: EventMeta,
    b: EventMeta,
    suppressBlockerMirrors: Boolean
  ): Pair<DedupMatchReason, Float>? {
    val startDiff = abs(a.event.startMillis - b.event.startMillis)
    val endDiff = abs(a.event.endMillis - b.event.endMillis)

    // Tier 1: EXACT_ICAL_UID
    if (a.normalizedUid != null && a.normalizedUid == b.normalizedUid && startDiff <= FIVE_MINUTES_MS) {
      return DedupMatchReason.EXACT_ICAL_UID to 1.0f
    }

    // Tier 2: SAME_TIME_AND_TITLE
    if (
      a.event.isAllDay == b.event.isAllDay &&
      startDiff <= FIVE_MINUTES_MS &&
      endDiff <= TEN_MINUTES_MS &&
      a.normalizedTitle.isNotEmpty() &&
      a.normalizedTitle == b.normalizedTitle
    ) {
      return DedupMatchReason.SAME_TIME_AND_TITLE to 0.95f
    }

    val differentAccounts = a.event.accountId != b.event.accountId
    val bothTimed = !a.event.isAllDay && !b.event.isAllDay

    // Tier 3: BLOCKER_MIRROR
    if (
      suppressBlockerMirrors &&
      differentAccounts &&
      bothTimed &&
      startDiff <= FIVE_MINUTES_MS &&
      endDiff <= FIVE_MINUTES_MS &&
      (a.isBlocker xor b.isBlocker)
    ) {
      val nonBlocker = if (a.isBlocker) b else a
      if (nonBlocker.normalizedTitle.isNotEmpty()) {
        return DedupMatchReason.BLOCKER_MIRROR to 0.90f
      }
    }

    // Tier 4: FUZZY_CROSS_PROVIDER
    if (differentAccounts && bothTimed && startDiff <= TEN_MINUTES_MS) {
      val durA = max(0L, a.event.endMillis - a.event.startMillis)
      val durB = max(0L, b.event.endMillis - b.event.startMillis)
      val maxDur = max(durA, durB)
      if (maxDur > 0L) {
        val overlap = max(0L, min(a.event.endMillis, b.event.endMillis) - max(a.event.startMillis, b.event.startMillis))
        val overlapRatio = overlap.toDouble() / maxDur.toDouble()
        if (overlapRatio >= 0.85) {
          val jaccard = tokenJaccard(a.titleTokens, b.titleTokens)
          val sameConf = a.normalizedConferenceUrl != null && a.normalizedConferenceUrl == b.normalizedConferenceUrl
          val sameOrg = a.normalizedOrganizer != null && a.normalizedOrganizer == b.normalizedOrganizer
          if (jaccard >= 0.75 || sameConf || (sameOrg && jaccard >= 0.5)) {
            return DedupMatchReason.FUZZY_CROSS_PROVIDER to 0.85f
          }
        }
      }
    }

    return null
  }

  private fun scoreEvent(
    meta: EventMeta,
    account: ExternalCalendarAccount?,
    preferredProvider: CalendarProviderType?
  ): Int {
    val ev = meta.event
    var score = 0
    if (!meta.isBlocker && meta.normalizedTitle.isNotEmpty()) score += 50
    if (!ev.conferenceUrl.isNullOrBlank()) score += 20
    if (ev.location.isNotBlank()) score += 10
    if (ev.description.isNotBlank()) score += 10
    if (ev.attendeeCount > 0) score += 10
    if (!ev.organizerEmail.isNullOrBlank()) score += 5
    val provider = account?.providerType
    if (preferredProvider != null && provider == preferredProvider) score += 5
    if (provider == CalendarProviderType.GOOGLE_CALENDAR || provider == CalendarProviderType.OUTLOOK) score += 3
    return score
  }

  private fun tierOrder(reason: DedupMatchReason): Int = when (reason) {
    DedupMatchReason.EXACT_ICAL_UID -> 1
    DedupMatchReason.SAME_TIME_AND_TITLE -> 2
    DedupMatchReason.BLOCKER_MIRROR -> 3
    DedupMatchReason.FUZZY_CROSS_PROVIDER -> 4
  }

  private fun tokenJaccard(a: Set<String>, b: Set<String>): Double {
    if (a.isEmpty() || b.isEmpty()) return 0.0
    val intersectionSize = a.count { it in b }
    val unionSize = a.size + b.size - intersectionSize
    return if (unionSize == 0) 0.0 else intersectionSize.toDouble() / unionSize.toDouble()
  }

  private fun normalizeUid(uid: String?): String? =
    uid?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }

  private fun normalizeUrl(url: String?): String? =
    url?.trim()?.lowercase()?.trimEnd('/')?.takeIf { it.isNotEmpty() }
}
