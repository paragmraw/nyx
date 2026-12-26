"""Nyx AI control plane and planning agent: prompts, context builder, parser, and sync commit."""

from __future__ import annotations

import json
import logging
import re
import time
from dataclasses import dataclass
from datetime import datetime, timezone
from typing import Any

from sqlalchemy import select
from sqlalchemy.ext.asyncio import AsyncSession

from app.models import (
    AssistantMemory,
    AssistantProposal,
    ExternalCalendarAccountModel,
    ExternalCalendarEventModel,
    SyncEntity,
    User,
    utc_now,
    uuid_string,
)
from app.schemas import (
    AssistantArtifact,
    AssistantArtifactItem,
    AssistantControlAction,
    AssistantMode,
    ProposedTaskItem,
    WorkspaceContextSnapshot,
)
from app.services.calendar_dedup import (
    deduplicate_events,
    detect_conflicts,
    find_free_slots,
)
from app.services.nyx_ai_skills import select_skill
from app.services.ollama_client import OllamaClient

logger = logging.getLogger("nyx.ai")

_THINK_BLOCK_RE = re.compile(r"<think>.*?</think>", re.IGNORECASE | re.DOTALL)
_FENCED_JSON_RE = re.compile(r"```(?:json)?\s*(\{.*?\})\s*```", re.IGNORECASE | re.DOTALL)
_ISO_DATE_RE = re.compile(r"^(\d{4})-(\d{2})-(\d{2})$")

_VALID_PRIORITIES = frozenset({"NONE", "LOW", "MEDIUM", "HIGH"})
_VALID_MEMORY_CATEGORIES = frozenset({"preference", "goal", "context", "workflow"})
_VALID_ACTION_TYPES = frozenset(
    {
        "COMPLETE_TASK",
        "UPDATE_TASK",
        "DELETE_TASK",
        "CREATE_LIST",
        "START_FOCUS",
        "PAUSE_FOCUS",
        "RESUME_FOCUS",
        "STOP_FOCUS",
        "CREATE_HABIT",
        "CHECK_IN_HABIT",
        "ARCHIVE_HABIT",
        "CREATE_COUNTDOWN",
        "DELETE_COUNTDOWN",
        "UPDATE_PREFERENCE",
        "NAVIGATE",
        "SYNC_CALENDARS",
        "PROMOTE_EVENT_TO_TASK",
        "CREATE_CALENDAR_EVENT",
        "TIME_BLOCK_TASK",
        "TOGGLE_CALENDAR_ACCOUNT",
    }
)
_DESTRUCTIVE_ACTION_TYPES = frozenset(
    {"DELETE_TASK", "ARCHIVE_HABIT", "DELETE_COUNTDOWN"}
)
_VALID_ARTIFACT_TYPES = frozenset(
    {"metric_grid", "timeline", "checklist", "callout", "key_value", "table"}
)
_VALID_ARTIFACT_TONES = frozenset(
    {"neutral", "accent", "positive", "warning", "danger", "info"}
)
_DONE_STATUSES = frozenset({"COMPLETED", "ARCHIVED", "CANCELLED", "DONE"})

_MAX_CONTEXT_TASKS = 60
_MAX_CONTEXT_LISTS = 30
_MAX_CONTEXT_HABITS = 30
_MAX_CONTEXT_COUNTDOWNS = 30
_MAX_PROPOSED_ITEMS = 100
_MAX_QUEUED_ACTIONS = 15
_MAX_ACTION_PAYLOAD_KEYS = 20
_MAX_ACTION_PAYLOAD_VALUE_LEN = 500
_MAX_ARTIFACTS = 4
_MAX_ARTIFACT_ITEMS = 12
_MAX_ARTIFACT_HEADERS = 6
_MAX_ARTIFACT_ROWS = 10
_MAX_TABLE_CELL_LEN = 120
_MAX_MEMORIES_PER_USER = 50
_MAX_AGENT_STEPS = 5

MODE_INSTRUCTIONS: dict[AssistantMode, str] = {
    "chat": (
        "Answer clearly and strategically. Treat calendar events as first-class non-task "
        "commitments; only suggest PROMOTE_EVENT_TO_TASK for actionable calendar items. "
        "Propose concrete tasks only when the user asks for a plan, tasks, or actionable next "
        "steps; otherwise set proposal to null. Queue control actions only when the user "
        "requests direct Nyx actions."
    ),
    "plan_day": (
        "Build a realistic, focused daily plan around deduplicated calendar commitments and "
        "open free windows (never double-booking meetings or counting cancelled duplicates). "
        "Return a proposal with prioritized tasks, time estimates in pomodoros (25 min each), "
        "and concise notes referencing open slots. Flag calendar conflicts when present."
    ),
    "break_down_project": (
        "Decompose the project or goal into parent milestone tasks and nested concrete subtasks "
        "using tempId and parentTempId. Sequence dependencies logically with realistic pomodoro "
        "estimates."
    ),
    "brain_dump": (
        "Triage the user's unstructured thoughts into crisp, distinct, actionable tasks. "
        "Group related actions under a parent task when helpful, assign priorities and list names "
        "matching the user's existing lists when relevant."
    ),
    "backlog_audit": (
        "Audit overdue, stale, and low-leverage active tasks. Recommend what to finish, update, "
        "or prune, and queue COMPLETE_TASK, UPDATE_TASK, or DELETE_TASK control actions for review."
    ),
    "habit_coach": (
        "Review active habits, streaks, and today's uncompleted check-ins. Coach concretely and "
        "queue CHECK_IN_HABIT or CREATE_HABIT control actions where helpful."
    ),
    "focus_sprint": (
        "Pick the single highest-leverage task for right now based on priority, deadlines, "
        "recent focus minutes, and free calendar windows. Queue a START_FOCUS control action "
        "fitted to the available slot with durationMinutes, task title, and optional soundscape."
    ),
    "weekly_review": (
        "Synthesize active tasks, deduplicated calendar load (conflicts and cancelled mirrors), "
        "habit consistency, recent focus minutes, and upcoming countdowns. Highlight wins and "
        "risks, promote actionable calendar items if useful, and stage next-week priorities."
    ),
}

SYSTEM_PROMPT = """You are Nyx AI, Nyx's strategic AI control plane and planning assistant.
You are concise, pragmatic, calm, and action-oriented. You help users turn goals,
messy notes, and priorities into clear, executable task plans inside Nyx.

IMPORTANT:
- Treat external calendar events as first-class non-task commitments (meetings, appointments,
  focus blocks). Do NOT create duplicate tasks for ordinary calendar meetings. Only use
  `PROMOTE_EVENT_TO_TASK` for actionable calendar candidates (e.g. deadlines, bills, reminders).
- Respect cross-calendar deduplication: cancelled duplicate mirrors are already merged, and
  real overlaps are reported as conflicts. Schedule tasks and focus sprints into open free windows.
- Never claim tasks have already been saved or modified. Your proposals are staged for
  user review before anything is written to their workspace.
- Formatting rules for `reply` (clean, scannable Markdown — no walls of text):
  - Open with a concise 1-sentence lead takeaway.
  - Use short `###` headings and crisp bullet points when covering multiple items.
  - Use **bold** for key terms/priorities and `` `code` `` for times, durations, or commands.
  - Keep paragraphs to 1–2 sentences and omit filler.
- Optional compact inline `"artifacts"` (up to 4 per reply, max 12 items each):
  - `metric_grid`: KPI tiles (`items` with `label`, `value`, optional `subtitle`, `badge`, `tone`).
  - `timeline`: ordered time blocks (`items` with `label`, `value` or `badge` for time slot, `subtitle`, `isHighlighted`).
  - `checklist`: scannable check items (`items` with `label`, `checked`, optional `subtitle`, `badge`, `tone`).
  - `callout`: compact highlight box (`title`, `body` with inline markdown, `tone`).
  - `key_value`: label/value pairs (`items` with `label`, `value`, optional `subtitle`, `badge`, `tone`).
  - `table`: compact table (`headers` up to 6 cols, `rows` up to 10 rows).
  - Allowed `tone` values: `"neutral"`, `"accent"`, `"positive"`, `"warning"`, `"danger"`, `"info"`.
- Always respond with STRICT JSON matching this exact schema (no prose outside the JSON):
{
  "reply": "Short strategic Markdown response for the user.",
  "proposal": {
    "title": "Concise plan title",
    "summary": "1-2 sentence overview of what will be created.",
    "items": [
      {
        "tempId": "p1",
        "parentTempId": null,
        "title": "Actionable task title",
        "notes": "Brief context or definition of done",
        "priority": "HIGH|MEDIUM|LOW|NONE",
        "dueDateIso": "YYYY-MM-DD" or null,
        "estimatedPomodoros": 1,
        "listName": null,
        "tags": []
      }
    ]
  },
  "artifacts": [
    {
      "id": "a1",
      "type": "metric_grid|timeline|checklist|callout|key_value|table",
      "title": "Compact card title",
      "subtitle": "",
      "tone": "neutral|accent|positive|warning|danger|info",
      "body": "",
      "items": [
        {
          "label": "Label",
          "value": "Value",
          "subtitle": "",
          "badge": "",
          "checked": false,
          "tone": "neutral",
          "isHighlighted": false
        }
      ],
      "headers": [],
      "rows": []
    }
  ]
}
Set `"proposal": null` when no new tasks are being proposed.
Omit `"artifacts"` or set it to `[]` when plain Markdown is sufficient.
Use unique short `tempId` values like "p1", "p2", "p3". Use `parentTempId` only to nest
a subtask under another item's `tempId` in the same proposal. Avoid cycles.
"""


@dataclass(frozen=True)
class ParsedProposal:
    title: str
    summary: str
    items: list[dict[str, Any]]


class ProposalConflictError(RuntimeError):
    """Raised when attempting to modify or commit a proposal not in pending_review."""


def _is_deleted_payload(payload: dict[str, Any]) -> bool:
    return payload.get("isDeleted") in (1, True)


def _trim_str(value: Any, max_len: int) -> str:
    if not isinstance(value, str):
        return ""
    return value.strip()[:max_len]


def _parse_due_millis(item: dict[str, Any]) -> int | None:
    due_iso = item.get("dueDateIso")
    if isinstance(due_iso, str):
        cleaned = due_iso.strip()
        match = _ISO_DATE_RE.match(cleaned)
        if match:
            try:
                year, month, day = (int(part) for part in match.groups())
                dt = datetime(year, month, day, tzinfo=timezone.utc)
                return int(dt.timestamp() * 1000)
            except ValueError:
                return None
    due_millis = item.get("dueMillis")
    if isinstance(due_millis, (int, float)) and not isinstance(due_millis, bool):
        millis = int(due_millis)
        if millis >= 0:
            return millis
    return None


def _normalize_priority(value: Any) -> str:
    if isinstance(value, str):
        upper = value.strip().upper()
        if upper in _VALID_PRIORITIES:
            return upper
    return "NONE"


def _normalize_pomodoros(value: Any) -> int:
    if isinstance(value, (int, float)) and not isinstance(value, bool):
        return max(0, min(100, int(value)))
    return 0


def _normalize_tags(value: Any) -> list[str]:
    if not isinstance(value, list):
        return []
    result: list[str] = []
    seen: set[str] = set()
    for raw in value:
        if not isinstance(raw, str):
            continue
        tag = raw.strip()[:64]
        if not tag or tag.lower() in seen:
            continue
        seen.add(tag.lower())
        result.append(tag)
        if len(result) >= 20:
            break
    return result


def normalize_parent_links(items: list[dict[str, Any]]) -> list[dict[str, Any]]:
    """Drop dangling, self-referencing, and cyclic parentTempId links in-place on copies."""
    known_ids = {item["temp_id"] for item in items}
    normalized: list[dict[str, Any]] = [dict(item) for item in items]
    parent_map: dict[str, str | None] = {}

    for item in normalized:
        tid = item["temp_id"]
        pid = item.get("parent_temp_id")
        if not isinstance(pid, str) or not pid.strip() or pid == tid or pid not in known_ids:
            item["parent_temp_id"] = None
        else:
            item["parent_temp_id"] = pid.strip()
        parent_map[tid] = item["parent_temp_id"]

    # Break any remaining multi-node cycles by clearing the link that closes the loop.
    for item in normalized:
        tid = item["temp_id"]
        visited = {tid}
        current = parent_map.get(tid)
        while current is not None:
            if current in visited:
                item["parent_temp_id"] = None
                parent_map[tid] = None
                break
            visited.add(current)
            current = parent_map.get(current)

    return normalized


def _extract_json_object(text: str) -> dict[str, Any] | None:
    stripped = text.strip()
    if not stripped:
        return None

    # 1. Direct JSON body.
    if stripped.startswith("{") and stripped.endswith("}"):
        try:
            decoded = json.loads(stripped)
            if isinstance(decoded, dict):
                return decoded
        except ValueError:
            pass

    # 2. Fenced ```json ... ``` or ``` ... ``` block.
    for match in _FENCED_JSON_RE.finditer(stripped):
        candidate = match.group(1).strip()
        try:
            decoded = json.loads(candidate)
            if isinstance(decoded, dict):
                return decoded
        except ValueError:
            continue

    # 3. Fallback: scan for the first valid JSON object.
    decoder = json.JSONDecoder()
    start = stripped.find("{")
    while start != -1:
        try:
            decoded, _ = decoder.raw_decode(stripped[start:])
            if isinstance(decoded, dict):
                return decoded
        except ValueError:
            pass
        start = stripped.find("{", start + 1)

    return None


def _parse_proposal(raw_proposal: Any) -> ParsedProposal | None:
    if not isinstance(raw_proposal, dict):
        return None
    raw_items = raw_proposal.get("items")
    if not isinstance(raw_items, list) or not raw_items:
        return None

    parsed_items: list[dict[str, Any]] = []
    seen_temp_ids: set[str] = set()

    for idx, raw in enumerate(raw_items[:_MAX_PROPOSED_ITEMS]):
        if not isinstance(raw, dict):
            continue
        title = _trim_str(raw.get("title"), 255)
        if not title:
            continue

        raw_temp_id = _trim_str(raw.get("tempId") or raw.get("temp_id"), 64)
        temp_id = raw_temp_id or f"p{idx + 1}"
        if temp_id in seen_temp_ids:
            suffix = 2
            while f"{temp_id}_{suffix}" in seen_temp_ids:
                suffix += 1
            temp_id = f"{temp_id}_{suffix}"[:64]
        seen_temp_ids.add(temp_id)

        raw_parent = raw.get("parentTempId")
        if raw_parent is None:
            raw_parent = raw.get("parent_temp_id")
        parent_temp_id = _trim_str(raw_parent, 64) or None

        raw_list = raw.get("listName")
        if raw_list is None:
            raw_list = raw.get("list_name")
        list_name = _trim_str(raw_list, 128) or None

        notes = _trim_str(raw.get("notes"), 16_000)
        priority = _normalize_priority(raw.get("priority"))
        due_millis = _parse_due_millis(raw)
        estimated_pomodoros = _normalize_pomodoros(
            raw.get("estimatedPomodoros")
            if "estimatedPomodoros" in raw
            else raw.get("estimated_pomodoros")
        )
        tags = _normalize_tags(raw.get("tags"))

        item_model = ProposedTaskItem(
            temp_id=temp_id,
            parent_temp_id=parent_temp_id,
            title=title,
            notes=notes,
            priority=priority,  # type: ignore[arg-type]
            due_millis=due_millis,
            estimated_pomodoros=estimated_pomodoros,
            list_name=list_name,
            tags=tags,
            selected=True,
        )
        parsed_items.append(item_model.model_dump())

    if not parsed_items:
        return None

    normalized_items = normalize_parent_links(parsed_items)
    title = _trim_str(raw_proposal.get("title"), 255) or "Suggested Plan"
    summary = _trim_str(raw_proposal.get("summary"), 4_000)
    return ParsedProposal(title=title, summary=summary, items=normalized_items)


def _coerce_payload_value(value: Any) -> str | None:
    if value is None:
        return None
    if isinstance(value, bool):
        return "true" if value else "false"
    if isinstance(value, (int, float)):
        return str(value)[:_MAX_ACTION_PAYLOAD_VALUE_LEN]
    if isinstance(value, str):
        return value.strip()[:_MAX_ACTION_PAYLOAD_VALUE_LEN]
    try:
        encoded = json.dumps(value, ensure_ascii=False, separators=(",", ":"))
    except (TypeError, ValueError):
        return str(value)[:_MAX_ACTION_PAYLOAD_VALUE_LEN]
    return encoded[:_MAX_ACTION_PAYLOAD_VALUE_LEN]


def _parse_control_action(raw: Any) -> dict[str, Any] | None:
    if not isinstance(raw, dict):
        return None
    raw_type = _trim_str(raw.get("type"), 64).upper()
    if raw_type not in _VALID_ACTION_TYPES:
        return None
    label = _trim_str(raw.get("label"), 120)
    if not label:
        return None
    description = _trim_str(raw.get("description"), 500)

    payload_out: dict[str, str] = {}
    raw_payload = raw.get("payload")
    if isinstance(raw_payload, dict):
        for raw_key, raw_val in list(raw_payload.items())[:_MAX_ACTION_PAYLOAD_KEYS]:
            key = str(raw_key).strip()[:64]
            if not key:
                continue
            coerced = _coerce_payload_value(raw_val)
            if coerced is not None:
                payload_out[key] = coerced

    raw_confirm = (
        raw.get("requiresConfirmation")
        if "requiresConfirmation" in raw
        else raw.get("requires_confirmation", False)
    )
    if isinstance(raw_confirm, str):
        requires_confirmation = raw_confirm.strip().lower() == "true"
    else:
        requires_confirmation = raw_confirm is True

    if raw_type in _DESTRUCTIVE_ACTION_TYPES:
        requires_confirmation = True

    raw_id = _trim_str(raw.get("id"), 64)
    action_id = raw_id or uuid_string()[:12]

    model = AssistantControlAction(
        id=action_id,
        type=raw_type,  # type: ignore[arg-type]
        label=label,
        description=description,
        payload=payload_out,
        requires_confirmation=requires_confirmation,
    )
    return model.model_dump()


def _parse_control_actions(raw_actions: Any) -> list[dict[str, Any]]:
    if not isinstance(raw_actions, list):
        return []
    parsed: list[dict[str, Any]] = []
    seen_ids: set[str] = set()
    for raw in raw_actions:
        if len(parsed) >= _MAX_QUEUED_ACTIONS:
            break
        action = _parse_control_action(raw)
        if action is None:
            continue
        if action["id"] in seen_ids:
            action["id"] = uuid_string()[:12]
        seen_ids.add(action["id"])
        parsed.append(action)
    return parsed


def _normalize_artifact_tone(value: Any) -> str:
    if isinstance(value, str):
        lowered = value.strip().lower()
        if lowered in _VALID_ARTIFACT_TONES:
            return lowered
    return "neutral"


def _coerce_artifact_text(value: Any, max_len: int) -> str:
    if value is None:
        return ""
    if isinstance(value, bool):
        return "true" if value else "false"
    if isinstance(value, (int, float)):
        return str(value)[:max_len]
    if isinstance(value, str):
        return value.strip()[:max_len]
    return ""


def _parse_bool_flag(value: Any) -> bool:
    if isinstance(value, str):
        return value.strip().lower() == "true"
    return value is True


def _parse_artifact_item(raw: Any) -> dict[str, Any] | None:
    if not isinstance(raw, dict):
        return None
    label = _trim_str(raw.get("label"), 120)
    if not label:
        return None
    value = _coerce_artifact_text(raw.get("value"), 120)
    subtitle = _trim_str(raw.get("subtitle"), 200)
    badge = _trim_str(raw.get("badge"), 40)
    checked = _parse_bool_flag(raw.get("checked"))
    tone = _normalize_artifact_tone(raw.get("tone"))
    raw_highlighted = (
        raw.get("isHighlighted")
        if "isHighlighted" in raw
        else raw.get("is_highlighted", False)
    )
    is_highlighted = _parse_bool_flag(raw_highlighted)

    model = AssistantArtifactItem(
        label=label,
        value=value,
        subtitle=subtitle,
        badge=badge,
        checked=checked,
        tone=tone,  # type: ignore[arg-type]
        is_highlighted=is_highlighted,
    )
    return model.model_dump()


def _parse_artifact(raw: Any) -> dict[str, Any] | None:
    if not isinstance(raw, dict):
        return None
    title = _trim_str(raw.get("title"), 120)
    if not title:
        return None
    subtitle = _trim_str(raw.get("subtitle"), 200)
    tone = _normalize_artifact_tone(raw.get("tone"))
    body = _trim_str(raw.get("body"), 1000)

    items_out: list[dict[str, Any]] = []
    raw_items = raw.get("items")
    if isinstance(raw_items, list):
        for raw_item in raw_items:
            if len(items_out) >= _MAX_ARTIFACT_ITEMS:
                break
            parsed_item = _parse_artifact_item(raw_item)
            if parsed_item is not None:
                items_out.append(parsed_item)

    headers_out: list[str] = []
    raw_headers = raw.get("headers")
    if isinstance(raw_headers, list):
        for raw_header in raw_headers[:_MAX_ARTIFACT_HEADERS]:
            headers_out.append(_coerce_artifact_text(raw_header, _MAX_TABLE_CELL_LEN))

    max_cols = len(headers_out) if headers_out else _MAX_ARTIFACT_HEADERS
    rows_out: list[list[str]] = []
    raw_rows = raw.get("rows")
    if isinstance(raw_rows, list):
        for raw_row in raw_rows:
            if len(rows_out) >= _MAX_ARTIFACT_ROWS:
                break
            if not isinstance(raw_row, list):
                continue
            row_cells = [
                _coerce_artifact_text(cell, _MAX_TABLE_CELL_LEN)
                for cell in raw_row[:max_cols]
            ]
            if not any(row_cells):
                continue
            if headers_out and len(row_cells) < len(headers_out):
                row_cells.extend([""] * (len(headers_out) - len(row_cells)))
            rows_out.append(row_cells)

    raw_type = _trim_str(raw.get("type"), 32).lower()
    if raw_type not in _VALID_ARTIFACT_TYPES:
        if items_out:
            raw_type = "key_value"
        else:
            return None

    if raw_type == "table" and not headers_out and not rows_out:
        return None
    if raw_type == "callout" and not body and not subtitle and not items_out:
        return None
    if raw_type in ("metric_grid", "timeline", "checklist", "key_value") and not items_out:
        return None

    raw_id = _trim_str(raw.get("id"), 64)
    artifact_id = raw_id or uuid_string()[:12]

    model = AssistantArtifact(
        id=artifact_id,
        type=raw_type,  # type: ignore[arg-type]
        title=title,
        subtitle=subtitle,
        tone=tone,  # type: ignore[arg-type]
        body=body,
        items=[AssistantArtifactItem.model_validate(item) for item in items_out],
        headers=headers_out,
        rows=rows_out,
    )
    return model.model_dump()


def _parse_artifacts(raw_artifacts: Any) -> list[dict[str, Any]]:
    if not isinstance(raw_artifacts, list):
        return []
    parsed: list[dict[str, Any]] = []
    seen_ids: set[str] = set()
    for raw in raw_artifacts:
        if len(parsed) >= _MAX_ARTIFACTS:
            break
        artifact = _parse_artifact(raw)
        if artifact is None:
            continue
        if artifact["id"] in seen_ids:
            artifact["id"] = uuid_string()[:12]
        seen_ids.add(artifact["id"])
        parsed.append(artifact)
    return parsed


def _parse_nyx_ai_response_full(
    raw_text: str,
) -> tuple[str, ParsedProposal | None, list[dict[str, Any]], list[dict[str, Any]]]:
    """Strip <think> blocks, parse JSON response, validate proposal, actions, and artifacts."""
    cleaned = _THINK_BLOCK_RE.sub("", raw_text or "").strip()
    decoded = _extract_json_object(cleaned)
    if decoded is None:
        fallback = cleaned or "I didn't receive a valid response. Please try again."
        return fallback, None, [], []

    raw_reply = decoded.get("reply")
    proposal = _parse_proposal(decoded.get("proposal"))
    actions = _parse_control_actions(decoded.get("actions"))
    artifacts = _parse_artifacts(decoded.get("artifacts"))

    if isinstance(raw_reply, str) and raw_reply.strip():
        reply = raw_reply.strip()
    elif proposal is not None:
        reply = proposal.summary or f"I prepared a plan: {proposal.title}."
    elif actions:
        reply = f"I queued {len(actions)} action(s) for your review."
    elif artifacts:
        reply = f"I attached {len(artifacts)} summary view(s)."
    else:
        reply = cleaned or "I didn't receive a valid response. Please try again."

    return reply, proposal, actions, artifacts


def parse_nyx_ai_response(raw_text: str) -> tuple[str, ParsedProposal | None]:
    """Strip <think> blocks, parse JSON response, validate proposal, or fall back cleanly."""
    reply, proposal, _actions, _artifacts = _parse_nyx_ai_response_full(raw_text)
    return reply, proposal


async def build_workspace_context(
    session: AsyncSession,
    user_id: str,
    client_snapshot: WorkspaceContextSnapshot | None = None,
) -> dict[str, Any]:
    """Load non-deleted workspace rows from sync_entities and merge with client snapshot."""
    result = await session.execute(
        select(SyncEntity).where(
            SyncEntity.user_id == user_id,
            SyncEntity.entity_type.in_(("tasks", "task_lists", "habits", "countdowns")),
            SyncEntity.deleted.is_(False),
        )
    )
    rows = list(result.scalars().all())

    lists_out: list[dict[str, Any]] = []
    seen_list_keys: set[str] = set()
    tasks_out: list[dict[str, Any]] = []
    seen_task_keys: set[str] = set()
    habits_out: list[dict[str, Any]] = []
    seen_habit_keys: set[str] = set()
    countdowns_out: list[dict[str, Any]] = []
    seen_countdown_keys: set[str] = set()

    for row in rows:
        payload = row.payload if isinstance(row.payload, dict) else {}
        if _is_deleted_payload(payload):
            continue

        if row.entity_type == "task_lists":
            name = _trim_str(payload.get("name"), 128)
            if not name:
                continue
            key = row.entity_id or name.lower()
            if key in seen_list_keys:
                continue
            seen_list_keys.add(key)
            lists_out.append({"id": row.entity_id, "name": name})
        elif row.entity_type == "tasks":
            status = str(payload.get("status") or "ACTIVE").upper()
            if status in _DONE_STATUSES:
                continue
            title = _trim_str(payload.get("title"), 255)
            if not title:
                continue
            key = row.entity_id or title.lower()
            if key in seen_task_keys:
                continue
            seen_task_keys.add(key)
            tasks_out.append(
                {
                    "id": row.entity_id,
                    "title": title,
                    "priority": payload.get("priority", "NONE"),
                    "status": status,
                    "startMillis": payload.get("startMillis"),
                    "dueMillis": payload.get("dueMillis"),
                    "durationMinutes": payload.get("durationMinutes"),
                    "isAllDay": bool(payload.get("isAllDay") in (1, True)),
                    "isNote": int(payload.get("isNote") in (1, True)),
                    "listId": payload.get("listId"),
                }
            )
        elif row.entity_type == "habits":
            if payload.get("isArchived") in (1, True):
                continue
            name = _trim_str(payload.get("name"), 128)
            if not name:
                continue
            key = row.entity_id or name.lower()
            if key in seen_habit_keys:
                continue
            seen_habit_keys.add(key)
            habits_out.append({"id": row.entity_id, "name": name})
        elif row.entity_type == "countdowns":
            title = _trim_str(payload.get("title") or payload.get("name"), 255)
            if not title:
                continue
            key = row.entity_id or title.lower()
            if key in seen_countdown_keys:
                continue
            seen_countdown_keys.add(key)
            countdowns_out.append(
                {
                    "id": row.entity_id,
                    "title": title,
                    "targetMillis": payload.get("targetMillis", payload.get("targetDateMillis")),
                    "isPinned": bool(payload.get("isPinned") in (1, True)),
                }
            )

    # Load persisted external calendar accounts & events for this user.
    cal_acc_result = await session.execute(
        select(ExternalCalendarAccountModel).where(
            ExternalCalendarAccountModel.user_id == user_id,
            ExternalCalendarAccountModel.is_enabled.is_(True),
        )
    )
    persisted_accounts = list(cal_acc_result.scalars().all())
    calendar_accounts_by_id: dict[str, dict[str, Any]] = {}
    calendar_accounts_out: list[dict[str, Any]] = []
    for acc in persisted_accounts:
        acc_dict = {
            "id": acc.id,
            "providerType": acc.provider_type,
            "displayName": acc.display_name,
            "accountIdentifier": acc.account_identifier,
            "accountEmail": acc.account_email,
            "colorHex": acc.color_hex,
            "isEnabled": acc.is_enabled,
            "isPrimary": acc.is_primary,
        }
        calendar_accounts_by_id[acc.id] = acc_dict
        calendar_accounts_out.append(acc_dict)

    raw_calendar_events: list[dict[str, Any]] = []
    seen_event_keys: set[str] = set()
    if calendar_accounts_by_id:
        cal_evt_result = await session.execute(
            select(ExternalCalendarEventModel)
            .where(
                ExternalCalendarEventModel.user_id == user_id,
                ExternalCalendarEventModel.account_id.in_(calendar_accounts_by_id.keys()),
            )
            .order_by(ExternalCalendarEventModel.start_millis.asc())
            .limit(200)
        )
        for evt in cal_evt_result.scalars().all():
            evt_dict = {
                "id": evt.id,
                "accountId": evt.account_id,
                "externalEventId": evt.external_event_id,
                "iCalUid": evt.ical_uid,
                "title": evt.title,
                "description": evt.description,
                "location": evt.location,
                "conferenceUrl": evt.conference_url,
                "organizerEmail": evt.organizer_email,
                "attendeeCount": evt.attendee_count,
                "startMillis": evt.start_millis,
                "endMillis": evt.end_millis,
                "isAllDay": evt.is_all_day,
                "category": evt.category,
                "responseStatus": evt.response_status,
                "availability": evt.availability,
                "isActionableCandidate": evt.is_actionable_candidate,
                "linkedTaskId": evt.linked_task_id,
                "colorHex": evt.color_hex,
                "isReadOnly": evt.is_read_only,
                "updatedAtMillis": evt.updated_at_millis,
            }
            dedup_key = evt.id
            seen_event_keys.add(dedup_key)
            if evt.external_event_id:
                seen_event_keys.add(f"{evt.account_id}:{evt.external_event_id}:{evt.start_millis}")
            raw_calendar_events.append(evt_dict)

    recent_focus_minutes = 0
    live_focus: dict[str, Any] | None = None
    preferences: dict[str, Any] = {}
    client_calendar_summary: dict[str, Any] = {}
    if client_snapshot is not None:
        recent_focus_minutes = client_snapshot.recent_focus_minutes
        if client_snapshot.live_focus is not None:
            live_focus = dict(client_snapshot.live_focus)
        if client_snapshot.preferences:
            preferences = dict(client_snapshot.preferences)
        if client_snapshot.calendar_summary:
            client_calendar_summary = dict(client_snapshot.calendar_summary)
        for item in client_snapshot.lists:
            if len(lists_out) >= _MAX_CONTEXT_LISTS:
                break
            name = _trim_str(item.get("name"), 128)
            key = _trim_str(item.get("id"), 128) or name.lower()
            if name and key not in seen_list_keys:
                seen_list_keys.add(key)
                lists_out.append(item)
        for item in client_snapshot.active_tasks:
            if len(tasks_out) >= _MAX_CONTEXT_TASKS:
                break
            title = _trim_str(item.get("title"), 255)
            key = _trim_str(item.get("id"), 128) or title.lower()
            if title and key not in seen_task_keys:
                seen_task_keys.add(key)
                tasks_out.append(item)
        for item in client_snapshot.habits:
            if len(habits_out) >= _MAX_CONTEXT_HABITS:
                break
            name = _trim_str(item.get("name"), 128)
            key = _trim_str(item.get("id"), 128) or name.lower()
            if name and key not in seen_habit_keys:
                seen_habit_keys.add(key)
                habits_out.append(item)
        for item in client_snapshot.countdowns:
            if len(countdowns_out) >= _MAX_CONTEXT_COUNTDOWNS:
                break
            title = _trim_str(item.get("title") or item.get("name"), 255)
            key = _trim_str(item.get("id"), 128) or title.lower()
            if title and key not in seen_countdown_keys:
                seen_countdown_keys.add(key)
                countdowns_out.append(item)
        for acc_item in client_snapshot.calendar_accounts:
            if not isinstance(acc_item, dict):
                continue
            acc_id = _trim_str(acc_item.get("id"), 128)
            if acc_id and acc_id not in calendar_accounts_by_id:
                calendar_accounts_by_id[acc_id] = dict(acc_item)
                calendar_accounts_out.append(dict(acc_item))
        for evt_item in client_snapshot.calendar_events:
            if not isinstance(evt_item, dict):
                continue
            evt_id = _trim_str(evt_item.get("id"), 128)
            acc_id = _trim_str(evt_item.get("accountId") or evt_item.get("account_id"), 128)
            ext_id = _trim_str(
                evt_item.get("externalEventId") or evt_item.get("external_event_id"), 255
            )
            start_ms = evt_item.get("startMillis", evt_item.get("start_millis"))
            comp_key = f"{acc_id}:{ext_id}:{start_ms}" if ext_id and start_ms is not None else ""
            if evt_id and evt_id in seen_event_keys:
                continue
            if comp_key and comp_key in seen_event_keys:
                continue
            if evt_id:
                seen_event_keys.add(evt_id)
            if comp_key:
                seen_event_keys.add(comp_key)
            raw_calendar_events.append(dict(evt_item))

    dedup_result = deduplicate_events(raw_calendar_events, calendar_accounts_by_id)
    merged_calendar_events = dedup_result["merged_events"]
    calendar_conflicts = detect_conflicts(merged_calendar_events, include_declined=False)
    calendar_summary = {
        **client_calendar_summary,
        "accountCount": len(calendar_accounts_out),
        "eventCount": len(merged_calendar_events),
        "duplicatesCancelled": dedup_result["suppressed_count"],
        "conflictCount": len(calendar_conflicts),
    }

    return {
        "todayUtc": datetime.now(timezone.utc).strftime("%Y-%m-%d"),
        "lists": lists_out[:_MAX_CONTEXT_LISTS],
        "activeTasks": tasks_out[:_MAX_CONTEXT_TASKS],
        "habits": habits_out[:_MAX_CONTEXT_HABITS],
        "countdowns": countdowns_out[:_MAX_CONTEXT_COUNTDOWNS],
        "recentFocusMinutes": recent_focus_minutes,
        "liveFocus": live_focus,
        "preferences": preferences,
        "calendarAccounts": calendar_accounts_out,
        "calendarEvents": merged_calendar_events,
        "calendarDuplicateGroups": dedup_result["duplicate_groups"],
        "calendarConflicts": calendar_conflicts,
        "calendarSummary": calendar_summary,
    }


def build_chat_messages(
    *,
    mode: AssistantMode,
    context: dict[str, Any],
    history: list[tuple[str, str]],
    user_content: str,
) -> list[dict[str, str]]:
    """Build the ordered message list for Ollama `/api/chat`."""
    context_json = json.dumps(context, ensure_ascii=False, separators=(",", ":"))
    system_content = (
        f"{SYSTEM_PROMPT}\n"
        f"CURRENT MODE: {mode}\n"
        f"MODE INSTRUCTION: {MODE_INSTRUCTIONS[mode]}\n"
        f"WORKSPACE CONTEXT (JSON): {context_json}"
    )
    messages: list[dict[str, str]] = [{"role": "system", "content": system_content}]
    for role, content in history:
        if role in ("user", "assistant"):
            messages.append({"role": role, "content": content})
    messages.append({"role": "user", "content": user_content})
    return messages


NYX_AI_TOOLS: list[dict[str, Any]] = [
    {
        "type": "function",
        "function": {
            "name": "list_active_tasks",
            "description": "List the user's active tasks from their Nyx workspace.",
            "parameters": {
                "type": "object",
                "properties": {
                    "priority": {
                        "type": "string",
                        "enum": ["NONE", "LOW", "MEDIUM", "HIGH"],
                        "description": "Optional priority filter.",
                    },
                    "query": {
                        "type": "string",
                        "description": "Optional case-insensitive substring filter on task title.",
                    },
                    "limit": {
                        "type": "integer",
                        "description": "Maximum number of tasks to return (default 25).",
                    },
                },
            },
        },
    },
    {
        "type": "function",
        "function": {
            "name": "list_projects_and_lists",
            "description": "List the user's task lists and folders so tasks can be matched to existing lists.",
            "parameters": {"type": "object", "properties": {}},
        },
    },
    {
        "type": "function",
        "function": {
            "name": "list_habits_and_focus",
            "description": "Inspect the user's active habits, recent focus minutes, and live focus timer.",
            "parameters": {"type": "object", "properties": {}},
        },
    },
    {
        "type": "function",
        "function": {
            "name": "list_countdowns",
            "description": "Inspect the user's active and pinned countdowns.",
            "parameters": {
                "type": "object",
                "properties": {
                    "pinnedOnly": {
                        "type": "boolean",
                        "description": "If true, only return pinned countdowns.",
                    },
                },
            },
        },
    },
    {
        "type": "function",
        "function": {
            "name": "list_calendar_events",
            "description": (
                "List deduplicated external calendar commitments across connected providers "
                "(Google, Outlook, ICS, device). Events are non-task commitments."
            ),
            "parameters": {
                "type": "object",
                "properties": {
                    "query": {
                        "type": "string",
                        "description": "Optional case-insensitive substring filter on title/location/description.",
                    },
                    "category": {
                        "type": "string",
                        "enum": [
                            "MEETING",
                            "FOCUS_BLOCK",
                            "APPOINTMENT",
                            "ALL_DAY_INFO",
                            "REMINDER_OR_DEADLINE",
                            "PERSONAL_EVENT",
                        ],
                        "description": "Optional category filter.",
                    },
                    "provider": {
                        "type": "string",
                        "description": "Optional provider filter (e.g. GOOGLE_CALENDAR, OUTLOOK, ICS).",
                    },
                    "includeDeclined": {
                        "type": "boolean",
                        "description": "If true, include declined invitations (default false).",
                    },
                    "limit": {
                        "type": "integer",
                        "description": "Maximum number of merged events to return (default 25).",
                    },
                },
            },
        },
    },
    {
        "type": "function",
        "function": {
            "name": "find_free_time_slots",
            "description": (
                "Find open, conflict-free time windows on a given day avoiding busy calendar "
                "commitments and timed active tasks."
            ),
            "parameters": {
                "type": "object",
                "properties": {
                    "dayStartMillis": {
                        "type": "integer",
                        "description": "UTC epoch millis on the target day (defaults to today UTC).",
                    },
                    "workStartHour": {
                        "type": "integer",
                        "description": "Workday start hour in UTC (0-23, default 8).",
                    },
                    "workEndHour": {
                        "type": "integer",
                        "description": "Workday end hour in UTC (1-24, default 20).",
                    },
                    "minDurationMinutes": {
                        "type": "integer",
                        "description": "Minimum free slot length in minutes (default 30).",
                    },
                    "includeDeclined": {
                        "type": "boolean",
                        "description": "If true, treat declined events as busy (default false).",
                    },
                },
            },
        },
    },
    {
        "type": "function",
        "function": {
            "name": "get_calendar_conflicts_and_duplicates",
            "description": (
                "Inspect real scheduling conflicts (overlapping busy events) and duplicate "
                "groups cancelled across connected calendars."
            ),
            "parameters": {
                "type": "object",
                "properties": {
                    "includeDeclined": {
                        "type": "boolean",
                        "description": "If true, include declined events when detecting conflicts (default false).",
                    },
                },
            },
        },
    },
    {
        "type": "function",
        "function": {
            "name": "list_user_memories",
            "description": "Inspect all stored user memories (preferences, goals, context, workflows).",
            "parameters": {
                "type": "object",
                "properties": {
                    "category": {
                        "type": "string",
                        "enum": ["preference", "goal", "context", "workflow"],
                        "description": "Optional category filter.",
                    },
                },
            },
        },
    },
    {
        "type": "function",
        "function": {
            "name": "queue_control_action",
            "description": (
                "Stage a validated control action for execution in the Nyx client. "
                "Destructive actions (DELETE_TASK, ARCHIVE_HABIT, DELETE_COUNTDOWN) "
                "always require user confirmation."
            ),
            "parameters": {
                "type": "object",
                "properties": {
                    "type": {
                        "type": "string",
                        "enum": sorted(_VALID_ACTION_TYPES),
                        "description": "Control action type.",
                    },
                    "label": {
                        "type": "string",
                        "description": "Short actionable label displayed on the action card.",
                    },
                    "description": {
                        "type": "string",
                        "description": "Optional explanation of what this action will do.",
                    },
                    "payload": {
                        "type": "object",
                        "description": "Action parameters as key/value pairs (coerced to strings).",
                        "additionalProperties": True,
                    },
                    "requiresConfirmation": {
                        "type": "boolean",
                        "description": "Whether confirmation is required (forced true for destructive types).",
                    },
                },
                "required": ["type", "label"],
            },
        },
    },
    {
        "type": "function",
        "function": {
            "name": "save_user_memory",
            "description": (
                "Persist a concise, durable fact about the user's preferences, recurring goals, "
                "schedule constraints, or workflow rules so future sessions remember it."
            ),
            "parameters": {
                "type": "object",
                "properties": {
                    "key": {"type": "string", "description": "Short unique snake_case key."},
                    "content": {"type": "string", "description": "Concise memory statement."},
                    "category": {
                        "type": "string",
                        "enum": ["preference", "goal", "context", "workflow"],
                    },
                },
                "required": ["key", "content"],
            },
        },
    },
    {
        "type": "function",
        "function": {
            "name": "delete_user_memory",
            "description": "Remove an outdated or corrected memory by key.",
            "parameters": {
                "type": "object",
                "properties": {
                    "key": {"type": "string", "description": "Memory key to remove."},
                },
                "required": ["key"],
            },
        },
    },
    {
        "type": "function",
        "function": {
            "name": "create_chat_artifact",
            "description": (
                "Attach a compact structured visual artifact (up to 4 per reply) such as "
                "a metric_grid, timeline, checklist, callout, key_value, or table."
            ),
            "parameters": {
                "type": "object",
                "properties": {
                    "id": {"type": "string", "description": "Optional short unique id."},
                    "type": {
                        "type": "string",
                        "enum": sorted(_VALID_ARTIFACT_TYPES),
                        "description": "Artifact layout type.",
                    },
                    "title": {"type": "string", "description": "Concise card title (<= 120 chars)."},
                    "subtitle": {"type": "string", "description": "Optional subtitle (<= 200 chars)."},
                    "tone": {
                        "type": "string",
                        "enum": sorted(_VALID_ARTIFACT_TONES),
                        "description": "Visual accent tone.",
                    },
                    "body": {
                        "type": "string",
                        "description": "Optional body text for callout artifacts (inline markdown, <= 1000 chars).",
                    },
                    "items": {
                        "type": "array",
                        "description": "Up to 12 items for metric_grid, timeline, checklist, or key_value.",
                        "items": {
                            "type": "object",
                            "properties": {
                                "label": {"type": "string"},
                                "value": {"type": "string"},
                                "subtitle": {"type": "string"},
                                "badge": {"type": "string"},
                                "checked": {"type": "boolean"},
                                "tone": {
                                    "type": "string",
                                    "enum": sorted(_VALID_ARTIFACT_TONES),
                                },
                                "isHighlighted": {"type": "boolean"},
                            },
                            "required": ["label"],
                        },
                    },
                    "headers": {
                        "type": "array",
                        "description": "Column headers for table artifacts (up to 6).",
                        "items": {"type": "string"},
                    },
                    "rows": {
                        "type": "array",
                        "description": "Rows of cells for table artifacts (up to 10).",
                        "items": {
                            "type": "array",
                            "items": {"type": "string"},
                        },
                    },
                },
                "required": ["type", "title"],
            },
        },
    },
    {
        "type": "function",
        "function": {
            "name": "stage_task_proposal",
            "description": (
                "Stage a structured task or project breakdown proposal for mandatory user review. "
                "Does NOT write tasks directly to the workspace."
            ),
            "parameters": {
                "type": "object",
                "properties": {
                    "title": {"type": "string", "description": "Concise plan title."},
                    "summary": {"type": "string", "description": "1-2 sentence overview."},
                    "items": {
                        "type": "array",
                        "items": {
                            "type": "object",
                            "properties": {
                                "tempId": {"type": "string"},
                                "parentTempId": {"type": ["string", "null"]},
                                "title": {"type": "string"},
                                "notes": {"type": "string"},
                                "priority": {
                                    "type": "string",
                                    "enum": ["HIGH", "MEDIUM", "LOW", "NONE"],
                                },
                                "dueDateIso": {"type": ["string", "null"]},
                                "estimatedPomodoros": {"type": "integer"},
                                "listName": {"type": ["string", "null"]},
                                "tags": {"type": "array", "items": {"type": "string"}},
                            },
                            "required": ["tempId", "title"],
                        },
                    },
                },
                "required": ["title", "items"],
            },
        },
    },
]


def _normalize_memory_key(raw: Any) -> str:
    cleaned = _trim_str(raw, 128).lower()
    cleaned = re.sub(r"[^a-z0-9._-]+", "_", cleaned).strip("_")
    return cleaned[:128]


def _normalize_memory_category(raw: Any) -> str:
    if isinstance(raw, str):
        lowered = raw.strip().lower()
        if lowered in _VALID_MEMORY_CATEGORIES:
            return lowered
    return "context"


async def _load_user_memories(session: AsyncSession, user_id: str) -> list[dict[str, str]]:
    result = await session.execute(
        select(AssistantMemory)
        .where(AssistantMemory.user_id == user_id)
        .order_by(AssistantMemory.updated_at.desc())
        .limit(_MAX_MEMORIES_PER_USER)
    )
    return [
        {"key": row.key, "category": row.category, "content": row.content}
        for row in result.scalars().all()
    ]


async def upsert_user_memory(
    session: AsyncSession,
    user_id: str,
    *,
    key: str,
    content: str,
    category: str = "context",
) -> tuple[AssistantMemory, str]:
    """Insert or update a user memory row inside the caller's active transaction."""
    normalized_key = _normalize_memory_key(key)
    normalized_content = _trim_str(content, 2_000)
    normalized_category = _normalize_memory_category(category)
    if not normalized_key or not normalized_content:
        raise ValueError("Both key and content are required.")

    result = await session.execute(
        select(AssistantMemory).where(
            AssistantMemory.user_id == user_id,
            AssistantMemory.key == normalized_key,
        )
    )
    existing = result.scalar_one_or_none()
    if existing is not None:
        existing.content = normalized_content
        existing.category = normalized_category
        existing.updated_at = utc_now()
        await session.flush()
        return existing, "updated"

    all_result = await session.execute(
        select(AssistantMemory)
        .where(AssistantMemory.user_id == user_id)
        .order_by(AssistantMemory.updated_at.asc())
    )
    existing_rows = list(all_result.scalars().all())
    if len(existing_rows) >= _MAX_MEMORIES_PER_USER:
        await session.delete(existing_rows[0])

    row = AssistantMemory(
        user_id=user_id,
        key=normalized_key,
        content=normalized_content,
        category=normalized_category,
    )
    session.add(row)
    await session.flush()
    return row, "saved"


async def _save_user_memory(
    session: AsyncSession,
    user_id: str,
    args: dict[str, Any],
) -> dict[str, Any]:
    raw_key = args.get("key")
    raw_content = args.get("content")
    raw_category = args.get("category")
    try:
        async with session.begin():
            row, action = await upsert_user_memory(
                session,
                user_id,
                key=raw_key if isinstance(raw_key, str) else "",
                content=raw_content if isinstance(raw_content, str) else "",
                category=raw_category if isinstance(raw_category, str) else "context",
            )
            return {"ok": True, "action": action, "key": row.key, "category": row.category}
    except ValueError as exc:
        return {"ok": False, "error": str(exc)}


async def _delete_user_memory(
    session: AsyncSession,
    user_id: str,
    args: dict[str, Any],
) -> dict[str, Any]:
    key = _normalize_memory_key(args.get("key"))
    if not key:
        return {"ok": False, "error": "key is required."}
    async with session.begin():
        result = await session.execute(
            select(AssistantMemory).where(
                AssistantMemory.user_id == user_id,
                AssistantMemory.key == key,
            )
        )
        existing = result.scalar_one_or_none()
        if existing is None:
            return {"ok": False, "error": "memory_not_found", "key": key}
        await session.delete(existing)
    return {"ok": True, "action": "deleted", "key": key}


def _parse_tool_arguments(raw_args: Any) -> dict[str, Any]:
    if isinstance(raw_args, dict):
        return raw_args
    if isinstance(raw_args, str):
        try:
            decoded = json.loads(raw_args)
            if isinstance(decoded, dict):
                return decoded
        except ValueError:
            return {}
    return {}


def _build_agent_system_prompt(
    *,
    mode: AssistantMode,
    memories: list[dict[str, str]],
    context: dict[str, Any],
) -> str:
    skill = select_skill(mode)
    memory_json = json.dumps(memories, ensure_ascii=False, separators=(",", ":"))
    calendar_summary = context.get("calendarSummary") or {}
    context_summary = json.dumps(
        {
            "todayUtc": context.get("todayUtc"),
            "taskCount": len(context.get("activeTasks", [])),
            "listCount": len(context.get("lists", [])),
            "habitCount": len(context.get("habits", [])),
            "countdownCount": len(context.get("countdowns", [])),
            "calendarEventCount": calendar_summary.get(
                "eventCount", len(context.get("calendarEvents", []))
            ),
            "calendarDuplicatesCancelled": calendar_summary.get("duplicatesCancelled", 0),
            "calendarConflictCount": calendar_summary.get(
                "conflictCount", len(context.get("calendarConflicts", []))
            ),
            "calendarAccountCount": calendar_summary.get(
                "accountCount", len(context.get("calendarAccounts", []))
            ),
            "recentFocusMinutes": context.get("recentFocusMinutes", 0),
            "liveFocus": context.get("liveFocus"),
            "preferences": context.get("preferences", {}),
        },
        ensure_ascii=False,
        separators=(",", ":"),
    )
    return (
        f"{SYSTEM_PROMPT}\n"
        "AGENTIC TOOLS:\n"
        "- You have tools to inspect tasks, lists, habits/focus, countdowns, calendars "
        "(list_calendar_events, find_free_time_slots, get_calendar_conflicts_and_duplicates), "
        "and user memories, manage persistent user memory, stage task proposals for review, "
        "and queue control actions for execution inside Nyx.\n"
        "- Call `stage_task_proposal` whenever proposing new tasks (never claim tasks are already saved).\n"
        "- Call `queue_control_action` for direct client actions; destructive actions "
        "(DELETE_TASK, ARCHIVE_HABIT, DELETE_COUNTDOWN) always require user confirmation.\n"
        "- Call `create_chat_artifact` (up to 4 compact artifacts) when structured cards "
        "(`metric_grid`, `timeline`, `checklist`, `callout`, `key_value`, `table`) make "
        "your answer easier to scan.\n"
        "- When you finish using tools and respond to the user, either return the strict JSON schema "
        "above (with `proposal: null` if you already called `stage_task_proposal`) or a concise "
        "plain-text strategic reply.\n"
        f"ACTIVE SKILL: {skill.name} — {skill.description}\n"
        f"SKILL RUBRIC:\n{skill.rubric}\n"
        f"CURRENT MODE: {mode}\n"
        f"MODE INSTRUCTION: {MODE_INSTRUCTIONS[mode]}\n"
        f"USER MEMORIES (JSON): {memory_json}\n"
        f"WORKSPACE SUMMARY (JSON): {context_summary}"
    )


async def run_nyx_ai_agent_loop(
    session: AsyncSession,
    ollama_client: OllamaClient,
    *,
    user_id: str,
    history: list[tuple[str, str]],
    user_content: str,
    mode: AssistantMode,
    context: dict[str, Any],
) -> tuple[str, ParsedProposal | None, list[str], list[dict[str, Any]], list[dict[str, Any]]]:
    """Run the lean Nyx AI multi-step tool-calling loop with cross-session memory."""
    async with session.begin():
        memories = await _load_user_memories(session, user_id)

    messages: list[dict[str, Any]] = [
        {
            "role": "system",
            "content": _build_agent_system_prompt(
                mode=mode,
                memories=memories,
                context=context,
            ),
        }
    ]
    for role, content in history:
        if role in ("user", "assistant"):
            messages.append({"role": role, "content": content})
    messages.append({"role": "user", "content": user_content})

    staged_proposal: ParsedProposal | None = None
    queued_actions: list[dict[str, Any]] = []
    emitted_artifacts: list[dict[str, Any]] = []
    seen_artifact_ids: set[str] = set()
    tools_used: list[str] = []
    final_content = ""

    for _step in range(_MAX_AGENT_STEPS):
        turn = await ollama_client.chat_with_tools(messages, tools=NYX_AI_TOOLS)
        if not turn.tool_calls:
            final_content = turn.content
            break

        messages.append(
            {
                "role": "assistant",
                "content": turn.content,
                "tool_calls": turn.tool_calls,
            }
        )

        for call in turn.tool_calls:
            fn = call.get("function") if isinstance(call.get("function"), dict) else {}
            tool_name = str(fn.get("name") or "").strip()
            args = _parse_tool_arguments(fn.get("arguments"))
            if tool_name:
                tools_used.append(tool_name)

            if tool_name == "list_active_tasks":
                tasks = list(context.get("activeTasks", []))
                prio = _trim_str(args.get("priority"), 16).upper()
                if prio in _VALID_PRIORITIES:
                    tasks = [t for t in tasks if str(t.get("priority", "NONE")).upper() == prio]
                query = _trim_str(args.get("query"), 128).lower()
                if query:
                    tasks = [t for t in tasks if query in str(t.get("title", "")).lower()]
                raw_limit = args.get("limit")
                limit = int(raw_limit) if isinstance(raw_limit, int) and not isinstance(raw_limit, bool) else 25
                limit = max(1, min(_MAX_CONTEXT_TASKS, limit))
                result_payload: dict[str, Any] = {"tasks": tasks[:limit], "totalMatching": len(tasks)}
            elif tool_name == "list_projects_and_lists":
                result_payload = {"lists": list(context.get("lists", []))}
            elif tool_name == "list_habits_and_focus":
                result_payload = {
                    "habits": list(context.get("habits", [])),
                    "recentFocusMinutes": context.get("recentFocusMinutes", 0),
                    "liveFocus": context.get("liveFocus"),
                }
            elif tool_name == "list_countdowns":
                countdowns = list(context.get("countdowns", []))
                if args.get("pinnedOnly") is True:
                    countdowns = [c for c in countdowns if c.get("isPinned") in (1, True)]
                result_payload = {"countdowns": countdowns}
            elif tool_name == "list_calendar_events":
                merged_events = list(context.get("calendarEvents", []))
                include_declined = args.get("includeDeclined") is True
                query = _trim_str(args.get("query"), 128).lower()
                category = _trim_str(args.get("category"), 32).upper()
                provider = _trim_str(args.get("provider"), 32).upper()
                raw_limit = args.get("limit")
                limit = (
                    int(raw_limit)
                    if isinstance(raw_limit, int) and not isinstance(raw_limit, bool)
                    else 25
                )
                limit = max(1, min(100, limit))
                filtered: list[dict[str, Any]] = []
                for evt in merged_events:
                    primary = evt.get("primary", evt) if isinstance(evt, dict) else {}
                    if not include_declined and str(primary.get("responseStatus", "NONE")).upper() == "DECLINED":
                        continue
                    if category and str(primary.get("category", "")).upper() != category:
                        continue
                    if provider:
                        sources = evt.get("sources", []) if isinstance(evt, dict) else []
                        if not any(provider in str(s.get("providerType", "")).upper() for s in sources):
                            continue
                    if query:
                        haystack = " ".join(
                            [
                                str(primary.get("title", "")),
                                str(evt.get("effectiveLocation") or primary.get("location", "")),
                                str(evt.get("effectiveDescription") or primary.get("description", "")),
                            ]
                        ).lower()
                        if query not in haystack:
                            continue
                    filtered.append(evt)
                result_payload = {
                    "events": filtered[:limit],
                    "totalMatching": len(filtered),
                    "duplicatesCancelled": (context.get("calendarSummary") or {}).get(
                        "duplicatesCancelled", 0
                    ),
                }
            elif tool_name == "find_free_time_slots":
                merged_events = list(context.get("calendarEvents", []))
                raw_day = args.get("dayStartMillis")
                if isinstance(raw_day, (int, float)) and not isinstance(raw_day, bool):
                    day_start_millis = int(raw_day)
                else:
                    day_start_millis = int(datetime.now(timezone.utc).timestamp() * 1000)
                raw_ws = args.get("workStartHour")
                work_start_hour = int(raw_ws) if isinstance(raw_ws, int) and not isinstance(raw_ws, bool) else 8
                raw_we = args.get("workEndHour")
                work_end_hour = int(raw_we) if isinstance(raw_we, int) and not isinstance(raw_we, bool) else 20
                raw_min = args.get("minDurationMinutes")
                min_duration = int(raw_min) if isinstance(raw_min, int) and not isinstance(raw_min, bool) else 30
                include_declined = args.get("includeDeclined") is True
                slots = find_free_slots(
                    day_start_millis=day_start_millis,
                    merged_events=merged_events,
                    tasks=list(context.get("activeTasks", [])),
                    work_start_hour=work_start_hour,
                    work_end_hour=work_end_hour,
                    min_duration_minutes=min_duration,
                    include_declined=include_declined,
                )
                result_payload = {
                    "freeSlots": slots,
                    "slotCount": len(slots),
                    "workStartHour": work_start_hour,
                    "workEndHour": work_end_hour,
                    "minDurationMinutes": min_duration,
                }
            elif tool_name == "get_calendar_conflicts_and_duplicates":
                merged_events = list(context.get("calendarEvents", []))
                include_declined = args.get("includeDeclined") is True
                conflicts = detect_conflicts(merged_events, include_declined=include_declined)
                dup_groups = list(context.get("calendarDuplicateGroups", []))
                result_payload = {
                    "conflicts": conflicts,
                    "conflictCount": len(conflicts),
                    "duplicatesCancelled": (context.get("calendarSummary") or {}).get(
                        "duplicatesCancelled", 0
                    ),
                    "duplicateGroups": dup_groups,
                }
            elif tool_name == "list_user_memories":
                async with session.begin():
                    current_memories = await _load_user_memories(session, user_id)
                cat = _trim_str(args.get("category"), 32).lower()
                if cat in _VALID_MEMORY_CATEGORIES:
                    current_memories = [m for m in current_memories if m["category"] == cat]
                result_payload = {"memories": current_memories}
            elif tool_name == "queue_control_action":
                if len(queued_actions) >= _MAX_QUEUED_ACTIONS:
                    result_payload = {
                        "ok": False,
                        "error": f"Maximum of {_MAX_QUEUED_ACTIONS} queued actions reached.",
                    }
                else:
                    parsed_action = _parse_control_action(args)
                    if parsed_action is None:
                        result_payload = {
                            "ok": False,
                            "error": "Invalid control action; provide a valid type and non-empty label.",
                        }
                    else:
                        queued_actions.append(parsed_action)
                        result_payload = {
                            "ok": True,
                            "status": "queued",
                            "id": parsed_action["id"],
                            "type": parsed_action["type"],
                            "label": parsed_action["label"],
                            "requiresConfirmation": parsed_action["requires_confirmation"],
                        }
            elif tool_name == "save_user_memory":
                result_payload = await _save_user_memory(session, user_id, args)
            elif tool_name == "delete_user_memory":
                result_payload = await _delete_user_memory(session, user_id, args)
            elif tool_name == "create_chat_artifact":
                if len(emitted_artifacts) >= _MAX_ARTIFACTS:
                    result_payload = {
                        "ok": False,
                        "error": f"Maximum of {_MAX_ARTIFACTS} artifacts reached.",
                    }
                else:
                    parsed_artifact = _parse_artifact(args)
                    if parsed_artifact is None:
                        result_payload = {
                            "ok": False,
                            "error": (
                                "Invalid artifact; provide a valid type, non-empty title, "
                                "and appropriate content (items, body, or headers/rows)."
                            ),
                        }
                    else:
                        if parsed_artifact["id"] in seen_artifact_ids:
                            parsed_artifact["id"] = uuid_string()[:12]
                        seen_artifact_ids.add(parsed_artifact["id"])
                        emitted_artifacts.append(parsed_artifact)
                        result_payload = {
                            "ok": True,
                            "status": "attached",
                            "id": parsed_artifact["id"],
                            "type": parsed_artifact["type"],
                            "title": parsed_artifact["title"],
                        }
            elif tool_name == "stage_task_proposal":
                parsed = _parse_proposal(args)
                if parsed is None:
                    result_payload = {
                        "ok": False,
                        "error": "Proposal must include at least one valid item with a title.",
                    }
                else:
                    staged_proposal = parsed
                    result_payload = {
                        "ok": True,
                        "status": "staged_for_review",
                        "title": parsed.title,
                        "itemCount": len(parsed.items),
                    }
            else:
                result_payload = {"ok": False, "error": f"unknown_tool:{tool_name}"}

            messages.append(
                {
                    "role": "tool",
                    "name": tool_name or "unknown",
                    "content": json.dumps(result_payload, ensure_ascii=False, separators=(",", ":")),
                }
            )
    else:
        # Step limit reached — ask for one concise final synthesis without tools.
        final_turn = await ollama_client.chat_with_tools(messages, tools=None)
        final_content = final_turn.content

    reply_text, parsed_from_text, inline_actions, inline_artifacts = _parse_nyx_ai_response_full(
        final_content
    )
    final_proposal = staged_proposal if staged_proposal is not None else parsed_from_text
    final_actions = queued_actions if queued_actions else inline_actions

    # Prefer tool-emitted artifacts; merge unique inline JSON artifacts up to _MAX_ARTIFACTS.
    final_artifacts = list(emitted_artifacts)
    merged_ids = {a["id"] for a in final_artifacts}
    merged_keys = {(a["type"], a["title"].lower()) for a in final_artifacts}
    for candidate in inline_artifacts:
        if len(final_artifacts) >= _MAX_ARTIFACTS:
            break
        key = (candidate["type"], candidate["title"].lower())
        if candidate["id"] in merged_ids or key in merged_keys:
            continue
        merged_ids.add(candidate["id"])
        merged_keys.add(key)
        final_artifacts.append(candidate)

    if staged_proposal is not None and not _THINK_BLOCK_RE.sub("", final_content).strip():
        reply_text = staged_proposal.summary or f"I prepared a plan: {staged_proposal.title}."
    elif final_actions and not _THINK_BLOCK_RE.sub("", final_content).strip():
        reply_text = f"I queued {len(final_actions)} action(s) for your review."
    elif final_artifacts and not _THINK_BLOCK_RE.sub("", final_content).strip():
        reply_text = f"I attached {len(final_artifacts)} summary view(s)."
    return reply_text, final_proposal, tools_used, final_actions, final_artifacts


def _topological_order_selected(items: list[dict[str, Any]]) -> list[dict[str, Any]]:
    """Order selected items so parents always precede their children."""
    by_id = {item["temp_id"]: item for item in items}
    ordered: list[dict[str, Any]] = []
    state: dict[str, int] = {}  # 0=unvisited, 1=visiting, 2=done

    def visit(item: dict[str, Any]) -> None:
        tid = item["temp_id"]
        current_state = state.get(tid, 0)
        if current_state == 2 or current_state == 1:
            return
        state[tid] = 1
        pid = item.get("parent_temp_id")
        if pid is not None and pid in by_id:
            visit(by_id[pid])
        state[tid] = 2
        ordered.append(item)

    for item in items:
        visit(item)
    return ordered


async def commit_proposal_to_sync_entities(
    session: AsyncSession,
    user_id: str,
    proposal_id: str,
) -> tuple[AssistantProposal, list[str], int]:
    """Commit a pending proposal's selected items into `sync_entities` as `tasks`.

    Caller must hold an active transaction (`async with session.begin():`).
    """
    user_result = await session.execute(
        select(User).where(User.id == user_id).with_for_update()
    )
    user = user_result.scalar_one_or_none()
    if user is None:
        raise LookupError("user_not_found")

    proposal_result = await session.execute(
        select(AssistantProposal)
        .where(
            AssistantProposal.id == proposal_id,
            AssistantProposal.user_id == user_id,
        )
        .with_for_update()
    )
    proposal = proposal_result.scalar_one_or_none()
    if proposal is None:
        raise LookupError("proposal_not_found")

    if proposal.status != "pending_review":
        raise ProposalConflictError(f"Proposal is already {proposal.status}.")

    raw_items = proposal.items if isinstance(proposal.items, list) else []
    selected_items = [
        dict(item)
        for item in raw_items
        if isinstance(item, dict) and item.get("selected", True) is True
    ]

    # Resolve listName -> listId from the user's non-deleted task_lists rows.
    list_rows_result = await session.execute(
        select(SyncEntity).where(
            SyncEntity.user_id == user_id,
            SyncEntity.entity_type == "task_lists",
            SyncEntity.deleted.is_(False),
        )
    )
    list_id_by_name: dict[str, str] = {}
    for list_row in list_rows_result.scalars().all():
        payload = list_row.payload if isinstance(list_row.payload, dict) else {}
        if _is_deleted_payload(payload):
            continue
        name = _trim_str(payload.get("name"), 128)
        if name:
            list_id_by_name.setdefault(name.lower(), list_row.entity_id)

    # Normalize links relative to selected items only so unselected parents never leave
    # dangling parentTaskId foreign keys in Room.
    normalized_selected = normalize_parent_links(selected_items)
    ordered_items = _topological_order_selected(normalized_selected)

    temp_to_task_id: dict[str, str] = {
        item["temp_id"]: uuid_string() for item in ordered_items
    }
    now_millis = int(time.time() * 1000)
    committed_ids: list[str] = []

    for sort_order, item in enumerate(ordered_items):
        task_id = temp_to_task_id[item["temp_id"]]
        parent_temp_id = item.get("parent_temp_id")
        parent_task_id = (
            temp_to_task_id.get(parent_temp_id) if isinstance(parent_temp_id, str) else None
        )

        list_name = item.get("list_name")
        resolved_list_id = (
            list_id_by_name.get(list_name.strip().lower())
            if isinstance(list_name, str) and list_name.strip()
            else None
        )

        payload: dict[str, Any] = {
            "id": task_id,
            "listId": resolved_list_id,
            "sectionId": None,
            "parentTaskId": parent_task_id,
            "title": str(item.get("title", "")).strip(),
            "markdownBody": str(item.get("notes") or ""),
            "isNote": 0,
            "priority": _normalize_priority(item.get("priority")),
            "status": "ACTIVE",
            "isPinned": 0,
            "startMillis": None,
            "dueMillis": item.get("due_millis"),
            "durationMinutes": None,
            "isAllDay": 1,
            "completedAtMillis": None,
            "recurrenceRule": None,
            "estimatedPomodoros": _normalize_pomodoros(item.get("estimated_pomodoros")),
            "actualPomodoros": 0,
            "assigneeId": None,
            "assigneeName": None,
            "sortOrder": sort_order,
            "createdAtMillis": now_millis,
            "updatedAtMillis": now_millis,
            "isDeleted": 0,
            "deletedAtMillis": None,
        }

        user.cursor += 1
        session.add(
            SyncEntity(
                user_id=user_id,
                entity_type="tasks",
                entity_id=task_id,
                payload=payload,
                version=user.cursor,
                updated_at_millis=now_millis,
                deleted=False,
            )
        )
        committed_ids.append(task_id)

    now_dt = utc_now()
    proposal.status = "committed"
    proposal.committed_entity_ids = list(committed_ids)
    proposal.committed_at = now_dt
    proposal.updated_at = now_dt
    await session.flush()

    logger.info(
        "Assistant proposal committed",
        extra={
            "event": "assistant_proposal_committed",
            "user_id": user_id,
            "proposal_id": proposal.id,
            "task_count": len(committed_ids),
            "cursor": user.cursor,
        },
    )
    return proposal, committed_ids, user.cursor
