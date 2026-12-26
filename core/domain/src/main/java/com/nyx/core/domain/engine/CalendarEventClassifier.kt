package com.nyx.core.domain.engine

import com.nyx.core.domain.model.CalendarEventCategory

object CalendarEventClassifier {

  data class ClassificationResult(
    val category: CalendarEventCategory,
    val isActionableCandidate: Boolean,
    val conferenceUrl: String?
  )

  private val conferenceUrlRegexes = listOf(
    Regex("""https://(?:[a-zA-Z0-9-]+\.)?zoom\.(?:us|gov)/(?:j|my|w|s)/[^\s<>)"'\\,;]+""", RegexOption.IGNORE_CASE),
    Regex("""https://meet\.google\.com/(?:[a-z]{3}-[a-z]{4}-[a-z]{3}|lookup/[^\s<>)"'\\,;]+|[a-zA-Z0-9_-]+)""", RegexOption.IGNORE_CASE),
    Regex("""https://teams\.(?:microsoft|live)\.com/(?:l/meetup-join|meet)/[^\s<>)"'\\,;]+""", RegexOption.IGNORE_CASE),
    Regex("""https://(?:[a-zA-Z0-9-]+\.)?webex\.com/(?:meet|join|wbxmjs|[^/\s]+/j\.php)[^\s<>)"'\\,;]*""", RegexOption.IGNORE_CASE)
  )

  private val allDayActionableKeywords = listOf(
    Regex("""\bdeadline\b""", RegexOption.IGNORE_CASE),
    Regex("""\bdue\b""", RegexOption.IGNORE_CASE),
    Regex("""\bpay\b""", RegexOption.IGNORE_CASE),
    Regex("""\bsubmit\b""", RegexOption.IGNORE_CASE),
    Regex("""\brenew\b""", RegexOption.IGNORE_CASE)
  )

  private val focusKeywords = listOf(
    Regex("""\bfocus\b""", RegexOption.IGNORE_CASE),
    Regex("""\bdeep work\b""", RegexOption.IGNORE_CASE),
    Regex("""\bheads down\b""", RegexOption.IGNORE_CASE),
    Regex("""\bno meetings\b""", RegexOption.IGNORE_CASE),
    Regex("""\bcoding block\b""", RegexOption.IGNORE_CASE),
    Regex("""\bstudy block\b""", RegexOption.IGNORE_CASE)
  )

  private val meetingKeywords = listOf(
    Regex("""\bstandup\b""", RegexOption.IGNORE_CASE),
    Regex("""\bsync\b""", RegexOption.IGNORE_CASE),
    Regex("""(?<!\w)1:1(?!\w)""", RegexOption.IGNORE_CASE),
    Regex("""\bmeeting\b""", RegexOption.IGNORE_CASE),
    Regex("""\bcall\b""", RegexOption.IGNORE_CASE),
    Regex("""\breview\b""", RegexOption.IGNORE_CASE),
    Regex("""\bretro\b""", RegexOption.IGNORE_CASE),
    Regex("""\bsprint\b""", RegexOption.IGNORE_CASE),
    Regex("""\binterview\b""", RegexOption.IGNORE_CASE),
    Regex("""\bdemo\b""", RegexOption.IGNORE_CASE)
  )

  private val actionableKeywords = listOf(
    Regex("""\bsubmit\b""", RegexOption.IGNORE_CASE),
    Regex("""\bpay\b""", RegexOption.IGNORE_CASE),
    Regex("""\brenew\b""", RegexOption.IGNORE_CASE),
    Regex("""\bdeadline\b""", RegexOption.IGNORE_CASE),
    Regex("""\bdue\b""", RegexOption.IGNORE_CASE),
    Regex("""\bfile\s+""", RegexOption.IGNORE_CASE),
    Regex("""\bsend\s+""", RegexOption.IGNORE_CASE),
    Regex("""\bprepare\b""", RegexOption.IGNORE_CASE),
    Regex("""\bfinish\b""", RegexOption.IGNORE_CASE),
    Regex("""\bcomplete\b""", RegexOption.IGNORE_CASE),
    Regex("""\btodo\b""", RegexOption.IGNORE_CASE),
    Regex("""\btask:""", RegexOption.IGNORE_CASE)
  )

  private val appointmentKeywords = listOf(
    Regex("""\bdoctor\b""", RegexOption.IGNORE_CASE),
    Regex("""\bdentist\b""", RegexOption.IGNORE_CASE),
    Regex("""\bflight\b""", RegexOption.IGNORE_CASE),
    Regex("""\btrain\b""", RegexOption.IGNORE_CASE),
    Regex("""\bdinner\b""", RegexOption.IGNORE_CASE),
    Regex("""\blunch\b""", RegexOption.IGNORE_CASE),
    Regex("""\bappointment\b""", RegexOption.IGNORE_CASE),
    Regex("""\bclinic\b""", RegexOption.IGNORE_CASE),
    Regex("""\bhaircut\b""", RegexOption.IGNORE_CASE),
    Regex("""\bpickup\b""", RegexOption.IGNORE_CASE)
  )

  fun extractConferenceUrl(vararg texts: String?): String? {
    for (text in texts) {
      if (text.isNullOrBlank()) continue
      for (regex in conferenceUrlRegexes) {
        val match = regex.find(text)?.value
        if (!match.isNullOrBlank()) {
          return match.trimEnd('.', ',', ';', ')', ']', '>', '"', '\'')
        }
      }
    }
    return null
  }

  fun classify(
    title: String,
    description: String = "",
    location: String = "",
    isAllDay: Boolean = false,
    organizerEmail: String? = null,
    attendeeCount: Int = 0,
    existingConferenceUrl: String? = null
  ): ClassificationResult {
    val conferenceUrl = existingConferenceUrl?.trim()?.takeIf { it.isNotEmpty() }
      ?: extractConferenceUrl(location, description, title)

    val category = when {
      isAllDay -> {
        if (allDayActionableKeywords.any { it.containsMatchIn(title) }) {
          CalendarEventCategory.REMINDER_OR_DEADLINE
        } else {
          CalendarEventCategory.ALL_DAY_INFO
        }
      }
      focusKeywords.any { it.containsMatchIn(title) } -> {
        CalendarEventCategory.FOCUS_BLOCK
      }
      conferenceUrl != null ||
        attendeeCount > 0 ||
        !organizerEmail.isNullOrBlank() ||
        meetingKeywords.any { it.containsMatchIn(title) } -> {
        CalendarEventCategory.MEETING
      }
      actionableKeywords.any { it.containsMatchIn(title) } -> {
        CalendarEventCategory.REMINDER_OR_DEADLINE
      }
      appointmentKeywords.any { it.containsMatchIn(title) } -> {
        CalendarEventCategory.APPOINTMENT
      }
      else -> CalendarEventCategory.PERSONAL_EVENT
    }

    return ClassificationResult(
      category = category,
      isActionableCandidate = category == CalendarEventCategory.REMINDER_OR_DEADLINE,
      conferenceUrl = conferenceUrl
    )
  }
}
