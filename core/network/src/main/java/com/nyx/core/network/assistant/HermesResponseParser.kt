package com.nyx.core.network.assistant

import com.nyx.core.domain.model.ProposedTaskDraft
import com.nyx.core.domain.model.TaskPriority
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone

data class ParsedHermesProposal(
  val title: String,
  val summary: String,
  val items: List<ProposedTaskDraft>
)

data class ParsedHermesResponse(
  val reply: String,
  val proposal: ParsedHermesProposal? = null
)

object HermesResponseParser {
  const val HERMES_SYSTEM_PROMPT: String = """
You are Hermes, Nyx's calm, strategic AI planning assistant.
Help the user clarify goals, plan their day, break down projects into actionable parent/subtask hierarchies, and organize brain dumps.
Never claim to have modified the user's tasks directly — all task changes are staged as a proposal for the user to review and approve.

Respond strictly with a single JSON object (no surrounding prose) matching this schema:
{
  "reply": "Concise, helpful coaching response.",
  "proposal": {
    "title": "Short plan title",
    "summary": "Brief summary of what will be added",
    "items": [
      {
        "tempId": "p1",
        "parentTempId": null,
        "title": "Actionable task title",
        "notes": "Optional details",
        "priority": "HIGH|MEDIUM|LOW|NONE",
        "dueDateIso": "YYYY-MM-DD",
        "estimatedPomodoros": 1,
        "listName": "Optional list name",
        "tags": ["optional-tag"]
      }
    ]
  }
}

Rules:
- Set "proposal" to null when the user is only asking a question or no tasks should be created.
- Use parentTempId referencing an earlier item's tempId for subtasks; never create cycles.
- Use dueDateIso only in YYYY-MM-DD format or null.
- Keep estimatedPomodoros a non-negative integer.
- Keep priority strictly one of HIGH, MEDIUM, LOW, NONE.
"""

  private val thinkBlockRegex = Regex(
    pattern = "<think>[\\s\\S]*?</think>",
    options = setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)
  )
  private val fencedJsonRegex = Regex(
    pattern = "```(?:json)?\\s*([\\s\\S]*?)```",
    options = setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)
  )
  private val isoDateRegex = Regex("^\\d{4}-\\d{2}-\\d{2}$")

  private val defaultJson = Json {
    ignoreUnknownKeys = true
    isLenient = true
  }

  fun stripThinkBlocks(raw: String): String =
    thinkBlockRegex.replace(raw, "").trim()

  fun parse(rawContent: String, json: Json = defaultJson): ParsedHermesResponse {
    val stripped = stripThinkBlocks(rawContent)
    if (stripped.isEmpty()) {
      return ParsedHermesResponse(reply = "", proposal = null)
    }

    val candidates = extractJsonCandidates(stripped)
    for (candidate in candidates) {
      val parsed = runCatching { json.parseToJsonElement(candidate).jsonObject }.getOrNull()
        ?: continue
      if (!parsed.containsKey("reply") && !parsed.containsKey("proposal")) {
        continue
      }
      val proposal = parseProposal(parsed["proposal"])
      val replyText = parsed["reply"]?.stringOrNull()?.trim().orEmpty()
      val effectiveReply = replyText.ifEmpty {
        if (proposal != null) proposal.summary.ifBlank { proposal.title } else stripped
      }
      return ParsedHermesResponse(reply = effectiveReply, proposal = proposal)
    }

    return ParsedHermesResponse(reply = stripped, proposal = null)
  }

  fun normalizePriority(raw: String?): TaskPriority = when (raw?.trim()?.uppercase(Locale.US)) {
    "HIGH" -> TaskPriority.HIGH
    "MEDIUM" -> TaskPriority.MEDIUM
    "LOW" -> TaskPriority.LOW
    "NONE", null, "" -> TaskPriority.NONE
    else -> TaskPriority.NONE
  }

  /** Parses a strict YYYY-MM-DD date string to UTC midnight epoch millis, or null if invalid. */
  fun parseIsoDateToUtcMillis(raw: String?): Long? {
    val value = raw?.trim()?.takeIf { isoDateRegex.matches(it) } ?: return null
    val formatter = SimpleDateFormat("yyyy-MM-dd", Locale.US).apply {
      isLenient = false
      timeZone = TimeZone.getTimeZone("UTC")
    }
    return runCatching { formatter.parse(value)?.time }.getOrNull()
  }

  /** Drops dangling, self-referencing, or cyclic parentTempId links from draft items. */
  fun sanitizeParentLinks(items: List<ProposedTaskDraft>): List<ProposedTaskDraft> {
    if (items.isEmpty()) return items
    val validIds = items.map { it.tempId }.toSet()
    val parentById = LinkedHashMap<String, String?>(items.size)
    for (item in items) {
      val candidateParent = item.parentTempId?.trim()?.takeIf { it.isNotEmpty() }
      parentById[item.tempId] = if (candidateParent != null &&
        candidateParent != item.tempId &&
        candidateParent in validIds
      ) {
        candidateParent
      } else {
        null
      }
    }

    // Break any multi-node cycle by clearing the edge that closes the cycle.
    for (id in validIds) {
      val visited = HashSet<String>()
      var current: String? = id
      while (current != null) {
        visited.add(current)
        val next = parentById[current] ?: break
        if (next in visited) {
          parentById[current] = null
          break
        }
        current = next
      }
    }

    return items.map { item ->
      val cleanParent = parentById[item.tempId]
      if (cleanParent == item.parentTempId) item else item.copy(parentTempId = cleanParent)
    }
  }

  private fun extractJsonCandidates(text: String): List<String> {
    val candidates = mutableListOf<String>()
    for (match in fencedJsonRegex.findAll(text)) {
      val inner = match.groupValues[1].trim()
      if (inner.startsWith("{") && inner.endsWith("}")) {
        candidates.add(inner)
      }
    }
    if (text.startsWith("{") && text.endsWith("}")) {
      candidates.add(text)
    } else {
      val firstBrace = text.indexOf('{')
      val lastBrace = text.lastIndexOf('}')
      if (firstBrace >= 0 && lastBrace > firstBrace) {
        candidates.add(text.substring(firstBrace, lastBrace + 1))
      }
    }
    return candidates
  }

  private fun parseProposal(element: JsonElement?): ParsedHermesProposal? {
    val obj = (element as? JsonObject) ?: return null
    val rawItems = (obj["items"] as? JsonArray) ?: return null
    val seenIds = HashSet<String>()
    val drafts = mutableListOf<ProposedTaskDraft>()

    rawItems.forEachIndexed { index, rawItem ->
      val itemObj = runCatching { rawItem.jsonObject }.getOrNull() ?: return@forEachIndexed
      val title = itemObj["title"]?.stringOrNull()?.trim()?.takeIf { it.isNotEmpty() }
        ?: return@forEachIndexed
      val baseTempId = itemObj["tempId"]?.stringOrNull()?.trim()?.takeIf { it.isNotEmpty() }
        ?: "p${index + 1}"
      var tempId = baseTempId
      var suffix = 2
      while (!seenIds.add(tempId)) {
        tempId = "${baseTempId}_$suffix"
        suffix += 1
      }
      val parentTempId = itemObj["parentTempId"]?.stringOrNull()?.trim()?.takeIf { it.isNotEmpty() }
      val notes = itemObj["notes"]?.stringOrNull()?.trim().orEmpty()
      val priority = normalizePriority(itemObj["priority"]?.stringOrNull())
      val dueMillis = parseIsoDateToUtcMillis(itemObj["dueDateIso"]?.stringOrNull())
      val estimatedPomodoros = itemObj["estimatedPomodoros"]?.intOrNullSafe()?.coerceAtLeast(0) ?: 0
      val listName = itemObj["listName"]?.stringOrNull()?.trim()?.takeIf { it.isNotEmpty() }
      val tags = runCatching {
        itemObj["tags"]?.jsonArray?.mapNotNull { it.stringOrNull()?.trim()?.takeIf(String::isNotEmpty) }
      }.getOrNull().orEmpty()
      val isSelected = itemObj["selected"]?.booleanOrNullSafe()
        ?: itemObj["isSelected"]?.booleanOrNullSafe()
        ?: true

      drafts.add(
        ProposedTaskDraft(
          tempId = tempId,
          parentTempId = parentTempId,
          title = title,
          notes = notes,
          priority = priority,
          dueMillis = dueMillis,
          estimatedPomodoros = estimatedPomodoros,
          listName = listName,
          tags = tags,
          isSelected = isSelected
        )
      )
    }

    if (drafts.isEmpty()) return null
    val cleanedItems = sanitizeParentLinks(drafts)
    val proposalTitle = obj["title"]?.stringOrNull()?.trim()?.takeIf { it.isNotEmpty() }
      ?: "Suggested Plan"
    val proposalSummary = obj["summary"]?.stringOrNull()?.trim().orEmpty()
    return ParsedHermesProposal(
      title = proposalTitle,
      summary = proposalSummary,
      items = cleanedItems
    )
  }

  private fun JsonElement.stringOrNull(): String? =
    (this as? JsonPrimitive)?.contentOrNull

  private fun JsonElement.intOrNullSafe(): Int? =
    (this as? JsonPrimitive)?.intOrNull

  private fun JsonElement.booleanOrNullSafe(): Boolean? =
    (this as? JsonPrimitive)?.booleanOrNull
}
