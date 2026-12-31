"""Pure Python calendar classification, cross-calendar deduplication, conflict detection,
free-slot calculation, and ICS parsing engine mirroring the Android domain layer.
"""

from __future__ import annotations

import calendar
import re
import time
import uuid
from datetime import datetime, timedelta, timezone
from typing import Any
from zoneinfo import ZoneInfo, ZoneInfoNotFoundError

FIVE_MINUTES_MS = 5 * 60 * 1000
TEN_MINUTES_MS = 10 * 60 * 1000
MS_PER_MINUTE = 60 * 1000

_CONFERENCE_PATTERNS: tuple[re.Pattern[str], ...] = (
    re.compile(r"https://(?:[a-z0-9-]+\.)?zoom\.(?:us|com)/[^\s<>\"')]+", re.IGNORECASE),
    re.compile(r"https://meet\.google\.com/[a-z0-9-]+(?:\?[^\s<>\"')]+)?", re.IGNORECASE),
    re.compile(r"https://teams\.(?:microsoft|live)\.com/[^\s<>\"')]+", re.IGNORECASE),
    re.compile(r"https://(?:[a-z0-9-]+\.)?webex\.com/[^\s<>\"')]+", re.IGNORECASE),
)

_PREFIX_RE = re.compile(
    r"^(?:copy of|fwd?|re|canceled|cancelled|\[external\]|\[tentative\]|\[optional\])\s*:?\s*",
    re.IGNORECASE,
)
_NON_ALNUM_RE = re.compile(r"[^a-z0-9\s]+")
_MULTI_SPACE_RE = re.compile(r"\s+")

_BLOCKER_TITLES = frozenset(
    {
        "busy",
        "blocked",
        "block",
        "unavailable",
        "out of office",
        "ooo",
        "private",
        "private event",
        "private appointment",
        "hold",
        "calendar hold",
        "no title",
        "untitled",
        "personal",
        "time block",
        "focus hold",
        "tentative",
    }
)

_ALL_DAY_ACTIONABLE_KEYWORDS = ("deadline", "due", "pay", "submit", "renew")
_FOCUS_KEYWORDS = (
    "focus",
    "deep work",
    "heads down",
    "no meetings",
    "coding block",
    "study block",
)
_MEETING_KEYWORDS = (
    "standup",
    "sync",
    "1:1",
    "meeting",
    "call",
    "review",
    "retro",
    "sprint",
    "interview",
    "demo",
)
_ACTIONABLE_KEYWORDS = (
    "submit",
    "pay",
    "renew",
    "deadline",
    "due",
    "file ",
    "send ",
    "prepare",
    "finish",
    "complete",
    "todo",
    "task:",
)
_APPOINTMENT_KEYWORDS = (
    "doctor",
    "dentist",
    "flight",
    "train",
    "dinner",
    "lunch",
    "appointment",
    "clinic",
    "haircut",
    "pickup",
    "pick up",
)

_MATCH_REASON_PRIORITY: dict[str, int] = {
    "EXACT_ICAL_UID": 4,
    "SAME_TIME_AND_TITLE": 3,
    "BLOCKER_MIRROR": 2,
    "FUZZY_CROSS_PROVIDER": 1,
}

_MATCH_REASON_CONFIDENCE: dict[str, float] = {
    "EXACT_ICAL_UID": 1.0,
    "SAME_TIME_AND_TITLE": 0.95,
    "BLOCKER_MIRROR": 0.9,
    "FUZZY_CROSS_PROVIDER": 0.85,
}

_DONE_TASK_STATUSES = frozenset({"COMPLETED", "ARCHIVED", "CANCELLED", "DONE"})
_WEEKDAY_MAP: dict[str, int] = {
    "MO": 0,
    "TU": 1,
    "WE": 2,
    "TH": 3,
    "FR": 4,
    "SA": 5,
    "SU": 6,
}


def extract_conference_url(*texts: str | None) -> str | None:
    """Extract the first Zoom, Google Meet, Microsoft Teams, or Webex HTTPS URL."""
    for text in texts:
        if not text:
            continue
        for pattern in _CONFERENCE_PATTERNS:
            match = pattern.search(text)
            if match:
                return match.group(0).rstrip(".,;:)>]")
    return None


def _normalize_conference_url(url: str | None) -> str | None:
    if not url:
        return None
    cleaned = url.strip().rstrip("/").lower()
    if not cleaned:
        return None
    return cleaned.split("?", 1)[0]


def normalize_title(title: str | None) -> str:
    """Lowercase and strip common copy/forward/cancel prefixes and punctuation."""
    if not title:
        return ""
    cleaned = title.strip()
    while True:
        updated = _PREFIX_RE.sub("", cleaned).strip()
        if updated == cleaned:
            break
        cleaned = updated
    cleaned = cleaned.lower()
    cleaned = _NON_ALNUM_RE.sub(" ", cleaned)
    return _MULTI_SPACE_RE.sub(" ", cleaned).strip()


def is_blocker_title(title: str | None) -> bool:
    """Return True if the event title represents a generic busy/placeholder mirror."""
    norm = normalize_title(title)
    if not norm:
        return True
    if norm in _BLOCKER_TITLES:
        return True
    return norm.startswith("busy ") or norm.startswith("blocked ")


def classify_event(
    title: str,
    description: str = "",
    location: str = "",
    is_all_day: bool = False,
    organizer_email: str | None = None,
    attendee_count: int = 0,
    conference_url: str | None = None,
) -> dict[str, Any]:
    """Classify a calendar event and detect conference URL + actionable candidacy."""
    resolved_conf = (
        conference_url.strip()
        if isinstance(conference_url, str) and conference_url.strip()
        else extract_conference_url(location, description, title)
    )
    lower_title = (title or "").strip().lower()
    lower_organizer = organizer_email.strip().lower() if isinstance(organizer_email, str) and organizer_email.strip() else None

    if is_all_day:
        if any(kw in lower_title for kw in _ALL_DAY_ACTIONABLE_KEYWORDS):
            return {
                "category": "REMINDER_OR_DEADLINE",
                "is_actionable_candidate": True,
                "conference_url": resolved_conf,
            }
        return {
            "category": "ALL_DAY_INFO",
            "is_actionable_candidate": False,
            "conference_url": resolved_conf,
        }

    if any(kw in lower_title for kw in _FOCUS_KEYWORDS):
        return {
            "category": "FOCUS_BLOCK",
            "is_actionable_candidate": False,
            "conference_url": resolved_conf,
        }

    if (
        resolved_conf is not None
        or attendee_count > 0
        or lower_organizer is not None
        or any(kw in lower_title for kw in _MEETING_KEYWORDS)
    ):
        return {
            "category": "MEETING",
            "is_actionable_candidate": False,
            "conference_url": resolved_conf,
        }

    if any(kw in lower_title for kw in _ACTIONABLE_KEYWORDS):
        return {
            "category": "REMINDER_OR_DEADLINE",
            "is_actionable_candidate": True,
            "conference_url": resolved_conf,
        }

    if any(kw in lower_title for kw in _APPOINTMENT_KEYWORDS):
        return {
            "category": "APPOINTMENT",
            "is_actionable_candidate": False,
            "conference_url": resolved_conf,
        }

    return {
        "category": "PERSONAL_EVENT",
        "is_actionable_candidate": False,
        "conference_url": resolved_conf,
    }


def _get(obj: dict[str, Any], camel: str, snake: str, default: Any = None) -> Any:
    if camel in obj and obj[camel] is not None:
        return obj[camel]
    if snake in obj and obj[snake] is not None:
        return obj[snake]
    return default


def _normalize_event_dict(raw: dict[str, Any]) -> dict[str, Any]:
    title = str(raw.get("title") or "").strip()
    description = str(raw.get("description") or "")
    location = str(raw.get("location") or "")
    is_all_day = bool(_get(raw, "isAllDay", "is_all_day", False))
    organizer_raw = _get(raw, "organizerEmail", "organizer_email")
    organizer_email = str(organizer_raw).strip() if isinstance(organizer_raw, str) and organizer_raw.strip() else None
    attendee_count = int(_get(raw, "attendeeCount", "attendee_count", 0) or 0)
    conf_raw = _get(raw, "conferenceUrl", "conference_url")
    conference_url = str(conf_raw).strip() if isinstance(conf_raw, str) and conf_raw.strip() else None

    if not conference_url:
        conference_url = extract_conference_url(location, description, title)

    category_raw = str(raw.get("category") or "").strip().upper()
    actionable_raw = _get(raw, "isActionableCandidate", "is_actionable_candidate")
    if not category_raw or actionable_raw is None:
        classified = classify_event(
            title=title,
            description=description,
            location=location,
            is_all_day=is_all_day,
            organizer_email=organizer_email,
            attendee_count=attendee_count,
            conference_url=conference_url,
        )
        if not category_raw:
            category_raw = classified["category"]
        if actionable_raw is None:
            actionable_raw = classified["is_actionable_candidate"]
        if not conference_url:
            conference_url = classified["conference_url"]

    start_millis = int(_get(raw, "startMillis", "start_millis", 0) or 0)
    end_millis = int(_get(raw, "endMillis", "end_millis", start_millis) or start_millis)
    if end_millis < start_millis:
        end_millis = start_millis

    ical_raw = _get(raw, "iCalUid", "ical_uid")
    if ical_raw is None and "iCalUID" in raw:
        ical_raw = raw["iCalUID"]
    ical_uid = str(ical_raw).strip() if isinstance(ical_raw, str) and ical_raw.strip() else None

    return {
        "id": str(raw.get("id") or uuid.uuid4()),
        "accountId": str(_get(raw, "accountId", "account_id", "")),
        "externalEventId": str(_get(raw, "externalEventId", "external_event_id", "")),
        "iCalUid": ical_uid,
        "title": title,
        "description": description,
        "location": location,
        "conferenceUrl": conference_url,
        "organizerEmail": organizer_email,
        "attendeeCount": max(0, attendee_count),
        "startMillis": start_millis,
        "endMillis": end_millis,
        "isAllDay": is_all_day,
        "category": category_raw or "PERSONAL_EVENT",
        "responseStatus": str(_get(raw, "responseStatus", "response_status", "NONE")).upper(),
        "availability": str(raw.get("availability") or "BUSY").upper(),
        "isActionableCandidate": bool(actionable_raw),
        "linkedTaskId": _get(raw, "linkedTaskId", "linked_task_id"),
        "colorHex": str(_get(raw, "colorHex", "color_hex", "#6366F1") or "#6366F1"),
        "isReadOnly": bool(_get(raw, "isReadOnly", "is_read_only", False)),
        "dedupGroupId": _get(raw, "dedupGroupId", "dedup_group_id"),
        "isDuplicateSuppressed": bool(_get(raw, "isDuplicateSuppressed", "is_duplicate_suppressed", False)),
        "updatedAtMillis": int(_get(raw, "updatedAtMillis", "updated_at_millis", 0) or 0),
    }


def _normalize_account_info(account: dict[str, Any] | Any, account_id: str) -> dict[str, str]:
    if isinstance(account, dict):
        provider = str(_get(account, "providerType", "provider_type", "UNKNOWN")).upper()
        display_name = str(_get(account, "displayName", "display_name", account_id))
        color_hex = str(_get(account, "colorHex", "color_hex", "#6366F1") or "#6366F1")
    else:
        provider = str(getattr(account, "provider_type", "UNKNOWN")).upper()
        display_name = str(getattr(account, "display_name", account_id))
        color_hex = str(getattr(account, "color_hex", "#6366F1") or "#6366F1")
    return {
        "accountId": account_id,
        "providerType": provider,
        "displayName": display_name,
        "colorHex": color_hex,
    }


def _token_jaccard(title_a: str, title_b: str) -> float:
    tokens_a = {t for t in normalize_title(title_a).split() if len(t) > 1 or t.isdigit()}
    tokens_b = {t for t in normalize_title(title_b).split() if len(t) > 1 or t.isdigit()}
    if not tokens_a or not tokens_b:
        return 0.0
    union = tokens_a | tokens_b
    return len(tokens_a & tokens_b) / len(union)


def _match_reason(
    a: dict[str, Any],
    b: dict[str, Any],
    *,
    suppress_blocker_mirrors: bool,
) -> str | None:
    same_account = a["accountId"] == b["accountId"]
    if same_account:
        ext_a = a["externalEventId"].strip()
        ext_b = b["externalEventId"].strip()
        if ext_a and ext_a == ext_b and a["startMillis"] == b["startMillis"]:
            return "EXACT_ICAL_UID"
        return None

    start_diff = abs(a["startMillis"] - b["startMillis"])
    end_diff = abs(a["endMillis"] - b["endMillis"])

    # Tier 1: EXACT_ICAL_UID
    uid_a = (a["iCalUid"] or "").strip().lower()
    uid_b = (b["iCalUid"] or "").strip().lower()
    if uid_a and uid_b and uid_a == uid_b and start_diff <= FIVE_MINUTES_MS:
        return "EXACT_ICAL_UID"

    norm_a = normalize_title(a["title"])
    norm_b = normalize_title(b["title"])

    # Tier 2: SAME_TIME_AND_TITLE
    if (
        a["isAllDay"] == b["isAllDay"]
        and start_diff <= FIVE_MINUTES_MS
        and end_diff <= TEN_MINUTES_MS
        and norm_a
        and norm_a == norm_b
    ):
        return "SAME_TIME_AND_TITLE"

    # Tier 3: BLOCKER_MIRROR
    if (
        suppress_blocker_mirrors
        and not a["isAllDay"]
        and not b["isAllDay"]
        and start_diff <= FIVE_MINUTES_MS
        and end_diff <= FIVE_MINUTES_MS
    ):
        blocker_a = is_blocker_title(a["title"])
        blocker_b = is_blocker_title(b["title"])
        if blocker_a != blocker_b:
            real_norm = norm_b if blocker_a else norm_a
            if real_norm:
                return "BLOCKER_MIRROR"

    # Tier 4: FUZZY_CROSS_PROVIDER
    if not a["isAllDay"] and not b["isAllDay"] and start_diff <= TEN_MINUTES_MS:
        dur_a = max(0, a["endMillis"] - a["startMillis"])
        dur_b = max(0, b["endMillis"] - b["startMillis"])
        max_dur = max(dur_a, dur_b)
        overlap = min(a["endMillis"], b["endMillis"]) - max(a["startMillis"], b["startMillis"])
        if max_dur > 0 and overlap > 0 and (overlap / max_dur) >= 0.85:
            jaccard = _token_jaccard(a["title"], b["title"])
            conf_a = _normalize_conference_url(a["conferenceUrl"])
            conf_b = _normalize_conference_url(b["conferenceUrl"])
            org_a = (a["organizerEmail"] or "").strip().lower()
            org_b = (b["organizerEmail"] or "").strip().lower()
            if (
                jaccard >= 0.75
                or (conf_a and conf_b and conf_a == conf_b)
                or (org_a and org_b and org_a == org_b and jaccard >= 0.5)
            ):
                return "FUZZY_CROSS_PROVIDER"

    return None


def _survivor_score(
    event: dict[str, Any],
    account_info: dict[str, str],
    preferred_provider: str | None,
) -> int:
    score = 0
    if not is_blocker_title(event["title"]):
        score += 50
    if (event["conferenceUrl"] or "").strip():
        score += 20
    if (event["location"] or "").strip():
        score += 10
    if (event["description"] or "").strip():
        score += 10
    if event["attendeeCount"] > 0:
        score += 10
    if (event["organizerEmail"] or "").strip():
        score += 5
    provider = account_info.get("providerType", "").upper()
    if preferred_provider and provider == preferred_provider.upper():
        score += 5
    if provider in ("GOOGLE_CALENDAR", "OUTLOOK"):
        score += 3
    return score


def deduplicate_events(
    events: list[dict[str, Any]],
    accounts_by_id: dict[str, Any] | None = None,
    preferred_provider: str | None = None,
    suppress_blocker_mirrors: bool = True,
) -> dict[str, Any]:
    """Deduplicate calendar events across accounts/providers and enrich canonical survivors."""
    accounts_by_id = accounts_by_id or {}
    normalized_events = [_normalize_event_dict(evt) for evt in events]
    normalized_events.sort(key=lambda e: (e["startMillis"], e["endMillis"], e["id"]))

    active_groups: list[dict[str, Any]] = []
    finished_groups: list[dict[str, Any]] = []
    # Each group: {"members": list[dict], "reason": str | None, "max_start": int}
    for evt in normalized_events:
        evt_start = evt["startMillis"]
        if active_groups:
            still_active: list[dict[str, Any]] = []
            for grp in active_groups:
                if evt_start - grp["max_start"] > TEN_MINUTES_MS:
                    finished_groups.append(grp)
                else:
                    still_active.append(grp)
            active_groups = still_active

        best_idx: int | None = None
        best_reason: str | None = None
        best_priority = 0

        for idx, group in enumerate(active_groups):
            group_reason: str | None = None
            group_priority = 0
            compatible = True
            for member in group["members"]:
                if member["accountId"] == evt["accountId"]:
                    ext_m = member["externalEventId"].strip()
                    ext_e = evt["externalEventId"].strip()
                    if not (ext_m and ext_m == ext_e and member["startMillis"] == evt_start):
                        compatible = False
                        break
            if not compatible:
                continue

            for member in group["members"]:
                reason = _match_reason(
                    member,
                    evt,
                    suppress_blocker_mirrors=suppress_blocker_mirrors,
                )
                if reason is not None:
                    prio = _MATCH_REASON_PRIORITY[reason]
                    if prio > group_priority:
                        group_priority = prio
                        group_reason = reason

            if group_reason is not None and group_priority > best_priority:
                best_priority = group_priority
                best_reason = group_reason
                best_idx = idx

        if best_idx is not None and best_reason is not None:
            grp = active_groups[best_idx]
            grp["members"].append(evt)
            grp["max_start"] = max(grp["max_start"], evt_start)
            existing_reason = grp["reason"]
            if (
                existing_reason is None
                or _MATCH_REASON_PRIORITY[best_reason] > _MATCH_REASON_PRIORITY[existing_reason]
            ):
                grp["reason"] = best_reason
        else:
            active_groups.append({"members": [evt], "reason": None, "max_start": evt_start})

    all_groups = finished_groups + active_groups
    merged_events: list[dict[str, Any]] = []
    suppressed_count = 0

    for grp in all_groups:
        members: list[dict[str, Any]] = grp["members"]
        reason: str | None = grp["reason"]

        scored = [
            (
                _survivor_score(
                    m,
                    _normalize_account_info(accounts_by_id.get(m["accountId"]), m["accountId"]),
                    preferred_provider,
                ),
                -idx,
                m,
            )
            for idx, m in enumerate(members)
        ]
        scored.sort(key=lambda item: (item[0], item[1]), reverse=True)
        primary_raw = dict(scored[0][2])
        duplicates_raw = [dict(item[2]) for item in scored[1:]]

        group_id = f"dedup-{primary_raw['id']}" if duplicates_raw else primary_raw.get("dedupGroupId")

        effective_location = primary_raw["location"].strip()
        effective_conference_url = primary_raw["conferenceUrl"]
        effective_description = primary_raw["description"].strip()

        for dup in duplicates_raw:
            if not effective_location and dup["location"].strip():
                effective_location = dup["location"].strip()
            if not effective_conference_url and dup["conferenceUrl"]:
                effective_conference_url = dup["conferenceUrl"]
            if not effective_description and dup["description"].strip():
                effective_description = dup["description"].strip()

        primary = dict(primary_raw)
        primary["dedupGroupId"] = group_id
        primary["isDuplicateSuppressed"] = False
        if not primary["location"].strip() and effective_location:
            primary["location"] = effective_location
        if not primary["conferenceUrl"] and effective_conference_url:
            primary["conferenceUrl"] = effective_conference_url
        if not primary["description"].strip() and effective_description:
            primary["description"] = effective_description

        duplicates: list[dict[str, Any]] = []
        for dup in duplicates_raw:
            dup_copy = dict(dup)
            dup_copy["dedupGroupId"] = group_id
            dup_copy["isDuplicateSuppressed"] = True
            duplicates.append(dup_copy)
        suppressed_count += len(duplicates)

        sources: list[dict[str, Any]] = []
        seen_source_accounts: set[str] = set()
        for member in [primary] + duplicates:
            acc_id = member["accountId"]
            if acc_id in seen_source_accounts:
                continue
            seen_source_accounts.add(acc_id)
            acc_info = _normalize_account_info(accounts_by_id.get(acc_id), acc_id)
            sources.append(
                {
                    "accountId": acc_id,
                    "providerType": acc_info["providerType"],
                    "displayName": acc_info["displayName"],
                    "colorHex": acc_info["colorHex"] or member["colorHex"],
                    "eventId": member["id"],
                }
            )

        confidence = _MATCH_REASON_CONFIDENCE[reason] if reason else 1.0
        merged_events.append(
            {
                "primary": primary,
                "duplicates": duplicates,
                "sources": sources,
                "matchReason": reason,
                "confidence": confidence,
                "effectiveLocation": effective_location,
                "effectiveConferenceUrl": effective_conference_url,
                "effectiveDescription": effective_description,
            }
        )

    merged_events.sort(key=lambda m: (m["primary"]["startMillis"], m["primary"]["endMillis"], m["primary"]["id"]))
    duplicate_groups = [m for m in merged_events if m["duplicates"]]
    return {
        "merged_events": merged_events,
        "suppressed_count": suppressed_count,
        "duplicate_groups": duplicate_groups,
    }


def _unwrap_primary(event_or_merged: dict[str, Any]) -> dict[str, Any]:
    if "primary" in event_or_merged and isinstance(event_or_merged["primary"], dict):
        return event_or_merged["primary"]
    return event_or_merged


def _is_busy_event(event: dict[str, Any], include_declined: bool) -> bool:
    if bool(_get(event, "isAllDay", "is_all_day", False)):
        return False
    availability = str(event.get("availability") or "BUSY").upper()
    if availability == "FREE":
        return False
    if not include_declined:
        response_status = str(_get(event, "responseStatus", "response_status", "NONE")).upper()
        if response_status == "DECLINED":
            return False
    start = int(_get(event, "startMillis", "start_millis", 0) or 0)
    end = int(_get(event, "endMillis", "end_millis", start) or start)
    return end > start


def detect_conflicts(
    merged_events: list[dict[str, Any]],
    include_declined: bool = False,
) -> list[dict[str, Any]]:
    """Detect overlapping timed busy events."""
    active: list[tuple[dict[str, Any], dict[str, Any]]] = []
    for item in merged_events:
        primary = _unwrap_primary(item)
        if _is_busy_event(primary, include_declined=include_declined):
            active.append((item, primary))

    active.sort(key=lambda pair: (int(_get(pair[1], "startMillis", "start_millis", 0)), int(_get(pair[1], "endMillis", "end_millis", 0))))

    conflicts: list[dict[str, Any]] = []
    for i in range(len(active)):
        item_a, evt_a = active[i]
        start_a = int(_get(evt_a, "startMillis", "start_millis", 0))
        end_a = int(_get(evt_a, "endMillis", "end_millis", start_a))
        for j in range(i + 1, len(active)):
            item_b, evt_b = active[j]
            start_b = int(_get(evt_b, "startMillis", "start_millis", 0))
            end_b = int(_get(evt_b, "endMillis", "end_millis", start_b))
            if start_b >= end_a:
                break
            overlap_start = max(start_a, start_b)
            overlap_end = min(end_a, end_b)
            if overlap_end > overlap_start:
                conflicts.append(
                    {
                        "eventA": item_a,
                        "eventB": item_b,
                        "overlapStartMillis": overlap_start,
                        "overlapEndMillis": overlap_end,
                        "overlapMinutes": (overlap_end - overlap_start) // MS_PER_MINUTE,
                    }
                )
    return conflicts


def find_free_slots(
    day_start_millis: int,
    merged_events: list[dict[str, Any]],
    tasks: list[dict[str, Any]] | None = None,
    work_start_hour: int = 8,
    work_end_hour: int = 20,
    min_duration_minutes: int = 30,
    include_declined: bool = False,
) -> list[dict[str, Any]]:
    """Find free time slots within a UTC workday window avoiding busy events and timed tasks."""
    work_start_hour = max(0, min(23, int(work_start_hour)))
    work_end_hour = max(work_start_hour + 1, min(24, int(work_end_hour)))
    min_duration_ms = max(1, int(min_duration_minutes)) * MS_PER_MINUTE

    dt = datetime.fromtimestamp(day_start_millis / 1000.0, tz=timezone.utc)
    midnight = datetime(dt.year, dt.month, dt.day, tzinfo=timezone.utc)
    window_start = int((midnight + timedelta(hours=work_start_hour)).timestamp() * 1000)
    window_end = int((midnight + timedelta(hours=work_end_hour)).timestamp() * 1000)

    busy: list[tuple[int, int]] = []
    for item in merged_events:
        primary = _unwrap_primary(item)
        if not _is_busy_event(primary, include_declined=include_declined):
            continue
        s = int(_get(primary, "startMillis", "start_millis", 0))
        e = int(_get(primary, "endMillis", "end_millis", s))
        clamped_s = max(s, window_start)
        clamped_e = min(e, window_end)
        if clamped_e > clamped_s:
            busy.append((clamped_s, clamped_e))

    for task in tasks or []:
        if not isinstance(task, dict):
            continue
        if bool(_get(task, "isAllDay", "is_all_day", False)):
            continue
        if _get(task, "isNote", "is_note", 0) in (1, True):
            continue
        status = str(task.get("status") or "ACTIVE").upper()
        if status in _DONE_TASK_STATUSES:
            continue
        start_val = _get(task, "startMillis", "start_millis")
        if start_val is None:
            continue
        s = int(start_val)
        duration_mins = _get(task, "durationMinutes", "duration_minutes")
        due_val = _get(task, "dueMillis", "due_millis")
        if duration_mins is not None and int(duration_mins) > 0:
            e = s + int(duration_mins) * MS_PER_MINUTE
        elif due_val is not None and int(due_val) > s:
            e = int(due_val)
        else:
            e = s + 30 * MS_PER_MINUTE
        clamped_s = max(s, window_start)
        clamped_e = min(e, window_end)
        if clamped_e > clamped_s:
            busy.append((clamped_s, clamped_e))

    if not busy:
        if window_end - window_start >= min_duration_ms:
            return [
                {
                    "startMillis": window_start,
                    "endMillis": window_end,
                    "durationMinutes": (window_end - window_start) // MS_PER_MINUTE,
                }
            ]
        return []

    busy.sort(key=lambda pair: (pair[0], pair[1]))
    merged_busy: list[tuple[int, int]] = [busy[0]]
    for s, e in busy[1:]:
        prev_s, prev_e = merged_busy[-1]
        if s <= prev_e:
            merged_busy[-1] = (prev_s, max(prev_e, e))
        else:
            merged_busy.append((s, e))

    slots: list[dict[str, Any]] = []
    cursor = window_start
    for s, e in merged_busy:
        if s - cursor >= min_duration_ms:
            slots.append(
                {
                    "startMillis": cursor,
                    "endMillis": s,
                    "durationMinutes": (s - cursor) // MS_PER_MINUTE,
                }
            )
        cursor = max(cursor, e)

    if window_end - cursor >= min_duration_ms:
        slots.append(
            {
                "startMillis": cursor,
                "endMillis": window_end,
                "durationMinutes": (window_end - cursor) // MS_PER_MINUTE,
            }
        )
    return slots


def _unfold_ics_lines(ics_content: str) -> list[str]:
    normalized = ics_content.replace("\r\n", "\n").replace("\r", "\n")
    unfolded = re.sub(r"\n[ \t]", "", normalized)
    return unfolded.split("\n")


def _unescape_ics_text(value: str) -> str:
    return (
        value.replace("\\n", "\n")
        .replace("\\N", "\n")
        .replace("\\,", ",")
        .replace("\\;", ";")
        .replace("\\\\", "\\")
    )


def _split_ics_line(line: str) -> tuple[str, dict[str, str], str] | None:
    if ":" not in line:
        return None
    left, value = line.split(":", 1)
    parts = left.split(";")
    name = parts[0].strip().upper()
    params: dict[str, str] = {}
    for param in parts[1:]:
        if "=" in param:
            k, v = param.split("=", 1)
            params[k.strip().upper()] = v.strip().strip('"')
    return name, params, value.strip()


def _parse_ics_datetime(value: str, params: dict[str, str]) -> tuple[datetime, bool]:
    raw = value.strip()
    is_date_only = params.get("VALUE", "").upper() == "DATE" or (
        len(raw) == 8 and raw.isdigit()
    )
    if is_date_only:
        dt = datetime.strptime(raw[:8], "%Y%m%d").replace(tzinfo=timezone.utc)
        return dt, True

    if raw.endswith("Z"):
        dt = datetime.strptime(raw, "%Y%m%dT%H%M%SZ").replace(tzinfo=timezone.utc)
        return dt, False

    tzid = params.get("TZID")
    naive = datetime.strptime(raw[:15], "%Y%m%dT%H%M%S")
    if tzid:
        try:
            tz = ZoneInfo(tzid)
            return naive.replace(tzinfo=tz).astimezone(timezone.utc), False
        except ZoneInfoNotFoundError:
            pass
    return naive.replace(tzinfo=timezone.utc), False


def _parse_iso_duration(value: str) -> timedelta:
    match = re.fullmatch(
        r"P(?:(\d+)W)?(?:(\d+)D)?(?:T(?:(\d+)H)?(?:(\d+)M)?(?:(\d+)S)?)?",
        value.strip().upper(),
    )
    if not match:
        return timedelta(hours=1)
    weeks, days, hours, minutes, seconds = (int(g) if g else 0 for g in match.groups())
    return timedelta(weeks=weeks, days=days, hours=hours, minutes=minutes, seconds=seconds)


def _parse_rrule(raw: str) -> dict[str, str]:
    result: dict[str, str] = {}
    for part in raw.split(";"):
        if "=" in part:
            k, v = part.split("=", 1)
            result[k.strip().upper()] = v.strip().upper()
    return result


def _add_months(dt: datetime, months: int) -> datetime:
    month_idx = dt.month - 1 + months
    year = dt.year + month_idx // 12
    month = month_idx % 12 + 1
    last_day = calendar.monthrange(year, month)[1]
    return dt.replace(year=year, month=month, day=min(dt.day, last_day))


def _expand_occurrences(
    start_dt: datetime,
    duration: timedelta,
    rrule_raw: str | None,
    window_start_dt: datetime,
    window_end_dt: datetime,
) -> list[tuple[datetime, datetime]]:
    if not rrule_raw:
        end_dt = start_dt + duration
        if end_dt > window_start_dt and start_dt < window_end_dt:
            return [(start_dt, end_dt)]
        return []

    rule = _parse_rrule(rrule_raw)
    freq = rule.get("FREQ")
    if freq not in ("DAILY", "WEEKLY", "MONTHLY"):
        end_dt = start_dt + duration
        if end_dt > window_start_dt and start_dt < window_end_dt:
            return [(start_dt, end_dt)]
        return []

    interval = max(1, int(rule.get("INTERVAL", "1") or "1"))
    max_count = int(rule["COUNT"]) if rule.get("COUNT", "").isdigit() else 500
    max_count = min(max_count, 500)

    until_dt: datetime | None = None
    if "UNTIL" in rule:
        try:
            until_dt, _ = _parse_ics_datetime(rule["UNTIL"], {})
        except ValueError:
            until_dt = None

    bydays: list[int] = []
    if "BYDAY" in rule:
        for token in rule["BYDAY"].split(","):
            code = token.strip()[-2:]
            if code in _WEEKDAY_MAP:
                bydays.append(_WEEKDAY_MAP[code])

    occurrences: list[tuple[datetime, datetime]] = []
    produced = 0

    def _emit(candidate_start: datetime) -> bool:
        nonlocal produced
        if candidate_start < start_dt:
            return True
        if until_dt is not None and candidate_start > until_dt:
            return False
        if candidate_start >= window_end_dt:
            return False
        if produced >= max_count:
            return False
        produced += 1
        candidate_end = candidate_start + duration
        if candidate_end > window_start_dt and candidate_start < window_end_dt:
            occurrences.append((candidate_start, candidate_end))
        return True

    if freq == "DAILY":
        step = 0
        while step < 2000:
            cand = start_dt + timedelta(days=step * interval)
            if not _emit(cand):
                break
            step += 1
    elif freq == "WEEKLY":
        week_start = start_dt - timedelta(days=start_dt.weekday())
        weekdays = sorted(set(bydays)) if bydays else [start_dt.weekday()]
        step = 0
        stop = False
        while not stop and step < 500:
            base = week_start + timedelta(weeks=step * interval)
            for wd in weekdays:
                cand = base + timedelta(days=wd)
                cand = cand.replace(
                    hour=start_dt.hour,
                    minute=start_dt.minute,
                    second=start_dt.second,
                    microsecond=start_dt.microsecond,
                )
                if cand < start_dt:
                    continue
                if not _emit(cand):
                    stop = True
                    break
            step += 1
    elif freq == "MONTHLY":
        step = 0
        while step < 200:
            cand = _add_months(start_dt, step * interval)
            if not _emit(cand):
                break
            step += 1

    return occurrences


def _map_partstat(raw: str | None) -> str:
    if not raw:
        return "NONE"
    upper = raw.strip().upper()
    if upper in ("ACCEPTED", "TENTATIVE", "DECLINED"):
        return upper
    if upper == "NEEDS-ACTION":
        return "NEEDS_ACTION"
    return "NONE"


def parse_ics(
    ics_content: str,
    account_id: str,
    window_start_millis: int,
    window_end_millis: int,
    default_color_hex: str = "#6366F1",
) -> list[dict[str, Any]]:
    """Parse an ICS calendar string into normalized event dictionaries within the window."""
    lines = _unfold_ics_lines(ics_content or "")
    window_start_dt = datetime.fromtimestamp(window_start_millis / 1000.0, tz=timezone.utc)
    window_end_dt = datetime.fromtimestamp(window_end_millis / 1000.0, tz=timezone.utc)
    now_millis = int(time.time() * 1000)

    in_event = False
    current_props: list[tuple[str, dict[str, str], str]] = []
    events: list[dict[str, Any]] = []

    for line in lines:
        stripped = line.strip()
        if not stripped:
            continue
        upper = stripped.upper()
        if upper == "BEGIN:VEVENT":
            in_event = True
            current_props = []
            continue
        if upper == "END:VEVENT" and in_event:
            in_event = False
            parsed = _build_ics_events(
                props=current_props,
                account_id=account_id,
                window_start_dt=window_start_dt,
                window_end_dt=window_end_dt,
                default_color_hex=default_color_hex,
                now_millis=now_millis,
            )
            events.extend(parsed)
            current_props = []
            continue
        if in_event:
            split = _split_ics_line(line)
            if split is not None:
                current_props.append(split)

    events.sort(key=lambda e: (e["startMillis"], e["endMillis"], e["id"]))
    return events


def _build_ics_events(
    *,
    props: list[tuple[str, dict[str, str], str]],
    account_id: str,
    window_start_dt: datetime,
    window_end_dt: datetime,
    default_color_hex: str,
    now_millis: int,
) -> list[dict[str, Any]]:
    uid: str | None = None
    summary = ""
    description = ""
    location = ""
    dtstart_pair: tuple[str, dict[str, str]] | None = None
    dtend_pair: tuple[str, dict[str, str]] | None = None
    duration_raw: str | None = None
    organizer_email: str | None = None
    attendee_count = 0
    status = "CONFIRMED"
    transp = "OPAQUE"
    response_status = "NONE"
    rrule_raw: str | None = None

    for name, params, value in props:
        if name == "UID":
            uid = _unescape_ics_text(value).strip() or None
        elif name == "SUMMARY":
            summary = _unescape_ics_text(value).strip()
        elif name == "DESCRIPTION":
            description = _unescape_ics_text(value)
        elif name == "LOCATION":
            location = _unescape_ics_text(value).strip()
        elif name == "DTSTART":
            dtstart_pair = (value, params)
        elif name == "DTEND":
            dtend_pair = (value, params)
        elif name == "DURATION":
            duration_raw = value
        elif name == "ORGANIZER":
            cleaned = value.strip()
            if cleaned.lower().startswith("mailto:"):
                cleaned = cleaned[7:]
            organizer_email = cleaned.strip() or None
        elif name == "ATTENDEE":
            attendee_count += 1
            if "PARTSTAT" in params and response_status == "NONE":
                response_status = _map_partstat(params["PARTSTAT"])
        elif name == "STATUS":
            status = value.strip().upper()
        elif name == "TRANSP":
            transp = value.strip().upper()
        elif name == "RRULE":
            rrule_raw = value.strip()

    if status == "CANCELLED" or dtstart_pair is None:
        return []

    try:
        start_dt, is_all_day = _parse_ics_datetime(dtstart_pair[0], dtstart_pair[1])
    except ValueError:
        return []

    if dtend_pair is not None:
        try:
            end_dt, _ = _parse_ics_datetime(dtend_pair[0], dtend_pair[1])
            duration = max(timedelta(0), end_dt - start_dt)
        except ValueError:
            duration = timedelta(days=1) if is_all_day else timedelta(hours=1)
    elif duration_raw is not None:
        duration = _parse_iso_duration(duration_raw)
    else:
        duration = timedelta(days=1) if is_all_day else timedelta(hours=1)

    availability = "FREE" if transp == "TRANSPARENT" else "BUSY"
    classified = classify_event(
        title=summary or "(No title)",
        description=description,
        location=location,
        is_all_day=is_all_day,
        organizer_email=organizer_email,
        attendee_count=attendee_count,
    )

    base_ext_id = uid or str(uuid.uuid5(uuid.NAMESPACE_URL, f"{account_id}:{summary}:{int(start_dt.timestamp())}"))
    occurrences = _expand_occurrences(start_dt, duration, rrule_raw, window_start_dt, window_end_dt)

    out: list[dict[str, Any]] = []
    for occ_start, occ_end in occurrences:
        start_ms = int(occ_start.timestamp() * 1000)
        end_ms = int(occ_end.timestamp() * 1000)
        event_id = str(
            uuid.uuid5(
                uuid.NAMESPACE_URL,
                f"nyx-ics:{account_id}:{base_ext_id}:{start_ms}",
            )
        )
        out.append(
            {
                "id": event_id,
                "accountId": account_id,
                "externalEventId": base_ext_id,
                "iCalUid": uid,
                "title": summary or "(No title)",
                "description": description,
                "location": location,
                "conferenceUrl": classified["conference_url"],
                "organizerEmail": organizer_email,
                "attendeeCount": attendee_count,
                "startMillis": start_ms,
                "endMillis": end_ms,
                "isAllDay": is_all_day,
                "category": classified["category"],
                "responseStatus": response_status,
                "availability": availability,
                "isActionableCandidate": classified["is_actionable_candidate"],
                "linkedTaskId": None,
                "colorHex": default_color_hex,
                "isReadOnly": True,
                "updatedAtMillis": now_millis,
            }
        )
    return out
