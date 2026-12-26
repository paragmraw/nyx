package com.nyx.core.network.assistant

import com.nyx.core.domain.model.AssistantArtifact
import com.nyx.core.domain.model.AssistantArtifactItem
import com.nyx.core.domain.model.AssistantArtifactTone
import com.nyx.core.domain.model.AssistantArtifactType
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

data class ParsedNyxAiProposal(
  val title: String,
  val summary: String,
  val items: List<ProposedTaskDraft>
)

data class ParsedNyxAiResponse(
  val reply: String,
  val proposal: ParsedNyxAiProposal? = null,
  val artifacts: List<AssistantArtifact> = emptyList()
)

object NyxAiResponseParser {
  const val MAX_ARTIFACTS: Int = 4
  const val MAX_ARTIFACT_ITEMS: Int = 12
  const val MAX_ARTIFACT_HEADERS: Int = 6
  const val MAX_ARTIFACT_ROWS: Int = 10
  private const val MAX_ARTIFACT_ID_CHARS: Int = 64
  private const val MAX_ARTIFACT_TITLE_CHARS: Int = 120
  private const val MAX_ARTIFACT_SUBTITLE_CHARS: Int = 200
  private const val MAX_ARTIFACT_BODY_CHARS: Int = 1000
  private const val MAX_ITEM_LABEL_CHARS: Int = 120
  private const val MAX_ITEM_VALUE_CHARS: Int = 120
  private const val MAX_ITEM_SUBTITLE_CHARS: Int = 200
  private const val MAX_ITEM_BADGE_CHARS: Int = 40
  private const val MAX_TABLE_CELL_CHARS: Int = 120
  const val NYX_AI_SYSTEM_PROMPT: String = """
You are Nyx AI, Nyx's calm, strategic AI planning assistant.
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

  fun parse(rawContent: String, json: Json = defaultJson): ParsedNyxAiResponse {
    val stripped = stripThinkBlocks(rawContent)
    if (stripped.isEmpty()) {
      return ParsedNyxAiResponse(reply = "", proposal = null)
    }

    val candidates = extractJsonCandidates(stripped)
    for (candidate in candidates) {
      val parsed = runCatching { json.parseToJsonElement(candidate).jsonObject }.getOrNull()
        ?: continue
      if (!parsed.containsKey("reply") && !parsed.containsKey("proposal") && !parsed.containsKey("artifacts")) {
        continue
      }
      val proposal = parseProposal(parsed["proposal"])
      val artifacts = parseArtifacts(parsed["artifacts"])
      val replyText = parsed["reply"]?.stringOrNull()?.trim().orEmpty()
      val effectiveReply = replyText.ifEmpty {
        when {
          proposal != null -> proposal.summary.ifBlank { proposal.title }
          artifacts.isNotEmpty() -> artifacts.first().title
          else -> stripped
        }
      }
      return ParsedNyxAiResponse(reply = effectiveReply, proposal = proposal, artifacts = artifacts)
    }

    return ParsedNyxAiResponse(reply = stripped, proposal = null)
  }

  fun normalizePriority(raw: String?): TaskPriority = when (raw?.trim()?.uppercase(Locale.US)) {
    "HIGH" -> TaskPriority.HIGH
    "MEDIUM" -> TaskPriority.MEDIUM
    "LOW" -> TaskPriority.LOW
    "NONE", null, "" -> TaskPriority.NONE
    else -> TaskPriority.NONE
  }

  /** Parses a wire or enum artifact type name; returns null when unrecognized so callers can degrade safely. */
  fun normalizeArtifactType(raw: String?): AssistantArtifactType? =
    when (raw?.trim()?.lowercase(Locale.US)) {
      "metric_grid" -> AssistantArtifactType.METRIC_GRID
      "timeline" -> AssistantArtifactType.TIMELINE
      "checklist" -> AssistantArtifactType.CHECKLIST
      "callout" -> AssistantArtifactType.CALLOUT
      "key_value" -> AssistantArtifactType.KEY_VALUE
      "table" -> AssistantArtifactType.TABLE
      else -> null
    }

  /** Parses a wire or enum artifact tone name; unknown values degrade to [AssistantArtifactTone.NEUTRAL]. */
  fun normalizeArtifactTone(raw: String?): AssistantArtifactTone =
    when (raw?.trim()?.lowercase(Locale.US)) {
      "accent" -> AssistantArtifactTone.ACCENT
      "positive" -> AssistantArtifactTone.POSITIVE
      "warning" -> AssistantArtifactTone.WARNING
      "danger" -> AssistantArtifactTone.DANGER
      "info" -> AssistantArtifactTone.INFO
      "neutral", null, "" -> AssistantArtifactTone.NEUTRAL
      else -> AssistantArtifactTone.NEUTRAL
    }

  /** Validates, truncates, caps, and gracefully degrades DTO artifacts into domain models. */
  fun normalizeArtifacts(dtos: List<AssistantArtifactDto>): List<AssistantArtifact> {
    if (dtos.isEmpty()) return emptyList()
    val seenIds = HashSet<String>()
    val result = mutableListOf<AssistantArtifact>()
    for ((index, dto) in dtos.withIndex()) {
      if (result.size >= MAX_ARTIFACTS) break
      val artifact = sanitizeArtifact(
        rawId = dto.id,
        rawType = dto.type,
        rawTitle = dto.title,
        rawSubtitle = dto.subtitle,
        rawTone = dto.tone,
        rawBody = dto.body,
        rawItems = dto.items.mapNotNull { itemDto ->
          val cleanLabel = itemDto.label.trim().take(MAX_ITEM_LABEL_CHARS)
          if (cleanLabel.isEmpty()) return@mapNotNull null
          AssistantArtifactItem(
            label = cleanLabel,
            value = itemDto.value.trim().take(MAX_ITEM_VALUE_CHARS),
            subtitle = itemDto.subtitle.trim().take(MAX_ITEM_SUBTITLE_CHARS),
            badge = itemDto.badge.trim().take(MAX_ITEM_BADGE_CHARS),
            checked = itemDto.checked,
            tone = normalizeArtifactTone(itemDto.tone),
            isHighlighted = itemDto.isHighlighted
          )
        }.take(MAX_ARTIFACT_ITEMS),
        rawHeaders = dto.headers.map { it.trim().take(MAX_TABLE_CELL_CHARS) }
          .take(MAX_ARTIFACT_HEADERS),
        rawRows = dto.rows.take(MAX_ARTIFACT_ROWS).map { row ->
          row.take(MAX_ARTIFACT_HEADERS).map { it.trim().take(MAX_TABLE_CELL_CHARS) }
        },
        fallbackIndex = index,
        seenIds = seenIds
      ) ?: continue
      result.add(artifact)
    }
    return result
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

  private fun parseProposal(element: JsonElement?): ParsedNyxAiProposal? {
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
    return ParsedNyxAiProposal(
      title = proposalTitle,
      summary = proposalSummary,
      items = cleanedItems
    )
  }

  private fun parseArtifacts(element: JsonElement?): List<AssistantArtifact> {
    val rawArray = (element as? JsonArray) ?: return emptyList()
    val seenIds = HashSet<String>()
    val result = mutableListOf<AssistantArtifact>()

    for ((index, rawArtifact) in rawArray.withIndex()) {
      if (result.size >= MAX_ARTIFACTS) break
      val obj = runCatching { rawArtifact.jsonObject }.getOrNull() ?: continue
      val items = parseArtifactItems(obj["items"])
      val headers = (obj["headers"] as? JsonArray)
        ?.take(MAX_ARTIFACT_HEADERS)
        ?.mapNotNull { it.stringOrNull()?.trim()?.take(MAX_TABLE_CELL_CHARS) }
        .orEmpty()
      val rows = (obj["rows"] as? JsonArray)
        ?.take(MAX_ARTIFACT_ROWS)
        ?.mapNotNull { rowEl ->
          val rowArr = (rowEl as? JsonArray) ?: return@mapNotNull null
          rowArr.take(MAX_ARTIFACT_HEADERS).map { cell ->
            cell.stringOrNull()?.trim()?.take(MAX_TABLE_CELL_CHARS).orEmpty()
          }
        }
        .orEmpty()

      val artifact = sanitizeArtifact(
        rawId = obj["id"]?.stringOrNull(),
        rawType = obj["type"]?.stringOrNull(),
        rawTitle = obj["title"]?.stringOrNull(),
        rawSubtitle = obj["subtitle"]?.stringOrNull(),
        rawTone = obj["tone"]?.stringOrNull(),
        rawBody = obj["body"]?.stringOrNull(),
        rawItems = items,
        rawHeaders = headers,
        rawRows = rows,
        fallbackIndex = index,
        seenIds = seenIds
      ) ?: continue
      result.add(artifact)
    }

    return result
  }

  private fun parseArtifactItems(element: JsonElement?): List<AssistantArtifactItem> {
    val rawItems = (element as? JsonArray) ?: return emptyList()
    val items = mutableListOf<AssistantArtifactItem>()
    for (rawItem in rawItems) {
      if (items.size >= MAX_ARTIFACT_ITEMS) break
      val itemObj = runCatching { rawItem.jsonObject }.getOrNull() ?: continue
      val label = itemObj["label"]?.stringOrNull()?.trim()?.take(MAX_ITEM_LABEL_CHARS)
        ?.takeIf { it.isNotEmpty() } ?: continue
      val isHighlighted = itemObj["isHighlighted"]?.booleanOrNullSafe()
        ?: itemObj["is_highlighted"]?.booleanOrNullSafe()
        ?: false
      items.add(
        AssistantArtifactItem(
          label = label,
          value = itemObj["value"]?.stringOrNull()?.trim()?.take(MAX_ITEM_VALUE_CHARS).orEmpty(),
          subtitle = itemObj["subtitle"]?.stringOrNull()?.trim()?.take(MAX_ITEM_SUBTITLE_CHARS).orEmpty(),
          badge = itemObj["badge"]?.stringOrNull()?.trim()?.take(MAX_ITEM_BADGE_CHARS).orEmpty(),
          checked = itemObj["checked"]?.booleanOrNullSafe() ?: false,
          tone = normalizeArtifactTone(itemObj["tone"]?.stringOrNull()),
          isHighlighted = isHighlighted
        )
      )
    }
    return items
  }

  private fun sanitizeArtifact(
    rawId: String?,
    rawType: String?,
    rawTitle: String?,
    rawSubtitle: String?,
    rawTone: String?,
    rawBody: String?,
    rawItems: List<AssistantArtifactItem>,
    rawHeaders: List<String>,
    rawRows: List<List<String>>,
    fallbackIndex: Int,
    seenIds: MutableSet<String>
  ): AssistantArtifact? {
    val resolvedType = normalizeArtifactType(rawType)
      ?: if (rawItems.isNotEmpty()) AssistantArtifactType.KEY_VALUE else return null
    val title = rawTitle?.trim()?.take(MAX_ARTIFACT_TITLE_CHARS).orEmpty()
    val subtitle = rawSubtitle?.trim()?.take(MAX_ARTIFACT_SUBTITLE_CHARS).orEmpty()
    val body = rawBody?.trim()?.take(MAX_ARTIFACT_BODY_CHARS).orEmpty()
    val tone = normalizeArtifactTone(rawTone)

    val hasContent = when (resolvedType) {
      AssistantArtifactType.CALLOUT -> body.isNotEmpty() || rawItems.isNotEmpty() || title.isNotEmpty()
      AssistantArtifactType.TABLE -> rawHeaders.isNotEmpty() || rawRows.isNotEmpty()
      AssistantArtifactType.METRIC_GRID,
      AssistantArtifactType.TIMELINE,
      AssistantArtifactType.CHECKLIST,
      AssistantArtifactType.KEY_VALUE -> rawItems.isNotEmpty() || body.isNotEmpty()
    }
    if (!hasContent) return null

    val baseId = rawId?.trim()?.takeIf { it.isNotEmpty() }?.take(MAX_ARTIFACT_ID_CHARS)
      ?: "artifact-${fallbackIndex + 1}"
    var id = baseId
    var suffix = 2
    while (!seenIds.add(id)) {
      val tail = "_$suffix"
      id = baseId.take(MAX_ARTIFACT_ID_CHARS - tail.length) + tail
      suffix += 1
    }

    return AssistantArtifact(
      id = id,
      type = resolvedType,
      title = title.ifEmpty {
        when (resolvedType) {
          AssistantArtifactType.METRIC_GRID -> "Summary"
          AssistantArtifactType.TIMELINE -> "Timeline"
          AssistantArtifactType.CHECKLIST -> "Checklist"
          AssistantArtifactType.CALLOUT -> "Note"
          AssistantArtifactType.KEY_VALUE -> "Details"
          AssistantArtifactType.TABLE -> "Table"
        }
      },
      subtitle = subtitle,
      tone = tone,
      body = body,
      items = rawItems,
      headers = rawHeaders,
      rows = rawRows
    )
  }

  private fun JsonElement.stringOrNull(): String? =
    (this as? JsonPrimitive)?.contentOrNull

  private fun JsonElement.intOrNullSafe(): Int? =
    (this as? JsonPrimitive)?.intOrNull

  private fun JsonElement.booleanOrNullSafe(): Boolean? =
    (this as? JsonPrimitive)?.booleanOrNull
}
