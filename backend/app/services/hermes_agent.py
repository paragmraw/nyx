"""Hermes-style AI planning agent: prompts, context builder, parser, and sync commit."""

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

from app.models import AssistantProposal, SyncEntity, User, utc_now, uuid_string
from app.schemas import AssistantMode, ProposedTaskItem, WorkspaceContextSnapshot

logger = logging.getLogger("nyx.hermes")

_THINK_BLOCK_RE = re.compile(r"<think>.*?</think>", re.IGNORECASE | re.DOTALL)
_FENCED_JSON_RE = re.compile(r"```(?:json)?\s*(\{.*?\})\s*```", re.IGNORECASE | re.DOTALL)
_ISO_DATE_RE = re.compile(r"^(\d{4})-(\d{2})-(\d{2})$")

_VALID_PRIORITIES = frozenset({"NONE", "LOW", "MEDIUM", "HIGH"})
_DONE_STATUSES = frozenset({"COMPLETED", "ARCHIVED", "CANCELLED", "DONE"})

_MAX_CONTEXT_TASKS = 60
_MAX_CONTEXT_LISTS = 30
_MAX_CONTEXT_HABITS = 30
_MAX_PROPOSED_ITEMS = 100

MODE_INSTRUCTIONS: dict[AssistantMode, str] = {
    "chat": (
        "Answer clearly and strategically. Propose concrete tasks only when the user "
        "asks for a plan, tasks, or actionable next steps; otherwise set proposal to null."
    ),
    "plan_day": (
        "Build a realistic, focused daily plan ordered by leverage and urgency. "
        "Return a proposal with prioritized tasks, time estimates in pomodoros (25 min each), "
        "and concise notes."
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
}

SYSTEM_PROMPT = """You are Hermes, Nyx's strategic AI planning assistant.
You are concise, pragmatic, calm, and action-oriented. You help users turn goals,
messy notes, and priorities into clear, executable task plans inside Nyx.

IMPORTANT:
- Never claim tasks have already been saved or modified. Your proposals are staged for
  user review before anything is written to their workspace.
- Keep `reply` concise and helpful (markdown allowed, no filler).
- Always respond with STRICT JSON matching this exact schema (no prose outside the JSON):
{
  "reply": "Short strategic response for the user.",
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
  }
}
Set `"proposal": null` when no new tasks are being proposed.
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


def parse_hermes_response(raw_text: str) -> tuple[str, ParsedProposal | None]:
    """Strip <think> blocks, parse JSON response, validate proposal, or fall back cleanly."""
    cleaned = _THINK_BLOCK_RE.sub("", raw_text or "").strip()
    decoded = _extract_json_object(cleaned)
    if decoded is None:
        fallback = cleaned or "I didn't receive a valid response. Please try again."
        return fallback, None

    raw_reply = decoded.get("reply")
    proposal = _parse_proposal(decoded.get("proposal"))

    if isinstance(raw_reply, str) and raw_reply.strip():
        reply = raw_reply.strip()
    elif proposal is not None:
        reply = proposal.summary or f"I prepared a plan: {proposal.title}."
    else:
        reply = cleaned or "I didn't receive a valid response. Please try again."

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
            SyncEntity.entity_type.in_(("tasks", "task_lists", "habits")),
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
                    "dueMillis": payload.get("dueMillis"),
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

    recent_focus_minutes = 0
    if client_snapshot is not None:
        recent_focus_minutes = client_snapshot.recent_focus_minutes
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

    return {
        "todayUtc": datetime.now(timezone.utc).strftime("%Y-%m-%d"),
        "lists": lists_out[:_MAX_CONTEXT_LISTS],
        "activeTasks": tasks_out[:_MAX_CONTEXT_TASKS],
        "habits": habits_out[:_MAX_CONTEXT_HABITS],
        "recentFocusMinutes": recent_focus_minutes,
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
