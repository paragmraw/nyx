"""Comprehensive tests for calendar sync, deduplication, ICS import, SSRF guards,
Alembic migration 0007, and Nyx AI calendar tools & actions.
"""

from __future__ import annotations

import importlib.util
import asyncio
import json
import time
from datetime import datetime, timedelta, timezone
from pathlib import Path
from typing import Any

import httpx
import pytest
from fastapi import HTTPException
from httpx import AsyncClient

from app.config import Settings
from app.services.calendar_dedup import (
    classify_event,
    deduplicate_events,
    detect_conflicts,
    extract_conference_url,
    find_free_slots,
    is_blocker_title,
    normalize_title,
    parse_ics,
)
from app.services.ollama_client import OllamaChatTurn
from tests.conftest import TEST_JWT_SECRET, bearer, login


class FakeOllamaClient:
    def __init__(self, turns: list[OllamaChatTurn], reply: str = "") -> None:
        self._turns = list(turns)
        self.reply = reply or '{"reply": "Done.", "proposal": null}'
        self.is_configured = True
        self.default_model = "deepseek-v4.1-flash"
        self.base_url = "https://ollama.com/api"
        self.calls: list[dict[str, Any]] = []

    async def chat_with_tools(
        self,
        messages: list[dict[str, Any]],
        *,
        tools: list[dict[str, Any]] | None = None,
        api_key: str | None = None,
        model: str | None = None,
        base_url: str | None = None,
    ) -> OllamaChatTurn:
        self.calls.append({"messages": list(messages), "tools": tools})
        if self._turns:
            return self._turns.pop(0)
        return OllamaChatTurn(content=self.reply, tool_calls=[])

    async def close(self) -> None:
        return None


def _utc_ms(year: int, month: int, day: int, hour: int = 0, minute: int = 0) -> int:
    return int(datetime(year, month, day, hour, minute, tzinfo=timezone.utc).timestamp() * 1000)


# ---------------------------------------------------------------------------
# Pure engine tests: conference URL, classification, title normalization, dedup
# ---------------------------------------------------------------------------


def test_extract_conference_url_and_classify_event() -> None:
    assert (
        extract_conference_url("Join here: https://meet.google.com/abc-defg-hij?authuser=0, thanks")
        == "https://meet.google.com/abc-defg-hij?authuser=0"
    )
    assert (
        extract_conference_url("https://us02web.zoom.us/j/12345678901?pwd=xyz.")
        == "https://us02web.zoom.us/j/12345678901?pwd=xyz"
    )
    assert (
        extract_conference_url("https://teams.microsoft.com/l/meetup-join/19%3aabc")
        == "https://teams.microsoft.com/l/meetup-join/19%3aabc"
    )
    assert (
        extract_conference_url("https://acme.webex.com/meet/jdoe")
        == "https://acme.webex.com/meet/jdoe"
    )
    assert extract_conference_url("Room 402") is None

    meeting = classify_event(
        "Weekly Sync",
        description="Link: https://meet.google.com/xyz-abcd-efg",
    )
    assert meeting["category"] == "MEETING"
    assert meeting["is_actionable_candidate"] is False
    assert meeting["conference_url"] == "https://meet.google.com/xyz-abcd-efg"

    focus = classify_event("Deep Work Block")
    assert focus["category"] == "FOCUS_BLOCK"
    assert focus["is_actionable_candidate"] is False

    actionable = classify_event("Submit Q4 tax filing")
    assert actionable["category"] == "REMINDER_OR_DEADLINE"
    assert actionable["is_actionable_candidate"] is True

    all_day_info = classify_event("Company Offsite", is_all_day=True)
    assert all_day_info["category"] == "ALL_DAY_INFO"
    assert all_day_info["is_actionable_candidate"] is False

    all_day_due = classify_event("Rent due", is_all_day=True)
    assert all_day_due["category"] == "REMINDER_OR_DEADLINE"
    assert all_day_due["is_actionable_candidate"] is True

    appointment = classify_event("Dentist appointment")
    assert appointment["category"] == "APPOINTMENT"
    assert appointment["is_actionable_candidate"] is False

    personal = classify_event("Evening walk")
    assert personal["category"] == "PERSONAL_EVENT"


def test_normalize_title_and_blocker_detection() -> None:
    assert normalize_title("Copy of: [External] Re: Weekly Sync!") == "weekly sync"
    assert normalize_title("Fwd: Q4 Review") == "q4 review"
    assert is_blocker_title("Busy") is True
    assert is_blocker_title("Blocked - Personal") is True
    assert is_blocker_title("Out of Office") is True
    assert is_blocker_title("Hold") is True
    assert is_blocker_title("Design Review") is False


def test_deduplicate_events_all_four_tiers_and_same_account_guard() -> None:
    accounts = {
        "g-1": {"id": "g-1", "providerType": "GOOGLE_CALENDAR", "displayName": "Google", "colorHex": "#4285F4"},
        "o-1": {"id": "o-1", "providerType": "ICAL_SUBSCRIPTION", "displayName": "Work ICS", "colorHex": "#8B5CF6"},
    }
    day = (2026, 6, 15)

    events = [
        # Tier 1: EXACT_ICAL_UID (<= 5 min start diff)
        {
            "id": "uid-g",
            "accountId": "g-1",
            "externalEventId": "ext-uid-g",
            "iCalUid": "shared-uid-123",
            "title": "Architecture Sync",
            "location": "",
            "description": "",
            "conferenceUrl": None,
            "startMillis": _utc_ms(*day, 9, 0),
            "endMillis": _utc_ms(*day, 9, 30),
        },
        {
            "id": "uid-o",
            "accountId": "o-1",
            "externalEventId": "ext-uid-o",
            "iCalUid": "SHARED-UID-123",
            "title": "Architecture Sync (Work)",
            "location": "Room 3B",
            "description": "Review distributed cache",
            "conferenceUrl": "https://teams.microsoft.com/l/meetup-join/arch",
            "attendeeCount": 5,
            "startMillis": _utc_ms(*day, 9, 2),
            "endMillis": _utc_ms(*day, 9, 32),
        },
        # Tier 2: SAME_TIME_AND_TITLE with prefix stripped
        {
            "id": "title-g",
            "accountId": "g-1",
            "externalEventId": "ext-title-g",
            "title": "Product Roadmap Review",
            "location": "HQ Floor 2",
            "startMillis": _utc_ms(*day, 11, 0),
            "endMillis": _utc_ms(*day, 12, 0),
        },
        {
            "id": "title-o",
            "accountId": "o-1",
            "externalEventId": "ext-title-o",
            "title": "Copy of: [External] Product Roadmap Review",
            "description": "Q3 goals deck",
            "startMillis": _utc_ms(*day, 11, 3),
            "endMillis": _utc_ms(*day, 12, 5),
        },
        # Tier 3: BLOCKER_MIRROR (Busy vs real title)
        {
            "id": "blk-g",
            "accountId": "g-1",
            "externalEventId": "ext-blk-g",
            "title": "Busy",
            "description": "Blocked automatically",
            "startMillis": _utc_ms(*day, 14, 0),
            "endMillis": _utc_ms(*day, 15, 0),
        },
        {
            "id": "blk-o",
            "accountId": "o-1",
            "externalEventId": "ext-blk-o",
            "title": "1:1 with Sarah",
            "location": "",
            "startMillis": _utc_ms(*day, 14, 0),
            "endMillis": _utc_ms(*day, 15, 0),
        },
        # Tier 4: FUZZY_CROSS_PROVIDER via same conference URL
        {
            "id": "fuz-g",
            "accountId": "g-1",
            "externalEventId": "ext-fuz-g",
            "title": "Vendor Negotiation Call",
            "conferenceUrl": "https://meet.google.com/abc-defg-hij",
            "startMillis": _utc_ms(*day, 16, 0),
            "endMillis": _utc_ms(*day, 17, 0),
        },
        {
            "id": "fuz-o",
            "accountId": "o-1",
            "externalEventId": "ext-fuz-o",
            "title": "Contract Discussion",
            "conferenceUrl": "https://meet.google.com/abc-defg-hij?pli=1",
            "startMillis": _utc_ms(*day, 16, 5),
            "endMillis": _utc_ms(*day, 17, 5),
        },
        # Same account guard: same title & time, different externalEventId -> MUST NOT merge
        {
            "id": "same-1",
            "accountId": "g-1",
            "externalEventId": "ext-same-1",
            "title": "Standup",
            "startMillis": _utc_ms(*day, 18, 0),
            "endMillis": _utc_ms(*day, 18, 30),
        },
        {
            "id": "same-2",
            "accountId": "g-1",
            "externalEventId": "ext-same-2",
            "title": "Standup",
            "startMillis": _utc_ms(*day, 18, 0),
            "endMillis": _utc_ms(*day, 18, 30),
        },
    ]

    result = deduplicate_events(events, accounts)
    assert result["suppressed_count"] == 4
    assert len(result["merged_events"]) == 6
    assert len(result["duplicate_groups"]) == 4

    by_reason = {g["matchReason"]: g for g in result["duplicate_groups"]}
    assert set(by_reason.keys()) == {
        "EXACT_ICAL_UID",
        "SAME_TIME_AND_TITLE",
        "BLOCKER_MIRROR",
        "FUZZY_CROSS_PROVIDER",
    }

    # Survivor scoring picks richer ICS event for UID group.
    uid_group = by_reason["EXACT_ICAL_UID"]
    assert uid_group["primary"]["id"] == "uid-o"
    assert uid_group["duplicates"][0]["isDuplicateSuppressed"] is True
    assert len(uid_group["sources"]) == 2

    # Metadata enrichment inherits description from duplicate.
    title_group = by_reason["SAME_TIME_AND_TITLE"]
    assert title_group["effectiveLocation"] == "HQ Floor 2"
    assert title_group["effectiveDescription"] == "Q3 goals deck"

    # Real title beats generic "Busy" blocker.
    blocker_group = by_reason["BLOCKER_MIRROR"]
    assert blocker_group["primary"]["title"] == "1:1 with Sarah"

    # Same-account distinct events remained separate.
    standups = [m for m in result["merged_events"] if m["primary"]["title"] == "Standup"]
    assert len(standups) == 2


def test_detect_conflicts_and_find_free_slots() -> None:
    day = (2026, 6, 15)
    events = [
        {
            "primary": {
                "id": "e1",
                "title": "Morning Sync",
                "startMillis": _utc_ms(*day, 9, 0),
                "endMillis": _utc_ms(*day, 10, 0),
                "availability": "BUSY",
                "responseStatus": "ACCEPTED",
                "isAllDay": False,
            }
        },
        {
            "primary": {
                "id": "e2",
                "title": "Design Critique",
                "startMillis": _utc_ms(*day, 9, 30),
                "endMillis": _utc_ms(*day, 10, 30),
                "availability": "BUSY",
                "responseStatus": "ACCEPTED",
                "isAllDay": False,
            }
        },
        {
            "primary": {
                "id": "e-declined",
                "title": "Optional Webinar",
                "startMillis": _utc_ms(*day, 9, 0),
                "endMillis": _utc_ms(*day, 11, 0),
                "availability": "BUSY",
                "responseStatus": "DECLINED",
                "isAllDay": False,
            }
        },
        {
            "primary": {
                "id": "e-free",
                "title": "Reminder: Drink Water",
                "startMillis": _utc_ms(*day, 9, 0),
                "endMillis": _utc_ms(*day, 12, 0),
                "availability": "FREE",
                "responseStatus": "ACCEPTED",
                "isAllDay": False,
            }
        },
        {
            "primary": {
                "id": "e-allday",
                "title": "Holiday",
                "startMillis": _utc_ms(*day, 0, 0),
                "endMillis": _utc_ms(2026, 6, 16, 0, 0),
                "availability": "BUSY",
                "responseStatus": "ACCEPTED",
                "isAllDay": True,
            }
        },
    ]

    conflicts = detect_conflicts(events, include_declined=False)
    assert len(conflicts) == 1
    assert conflicts[0]["overlapMinutes"] == 30

    conflicts_incl_declined = detect_conflicts(events, include_declined=True)
    assert len(conflicts_incl_declined) == 3

    tasks = [
        {
            "id": "t1",
            "title": "Focused coding",
            "status": "ACTIVE",
            "isAllDay": False,
            "isNote": 0,
            "startMillis": _utc_ms(*day, 13, 0),
            "durationMinutes": 90,
        },
        {
            "id": "t-done",
            "title": "Already done",
            "status": "COMPLETED",
            "isAllDay": False,
            "isNote": 0,
            "startMillis": _utc_ms(*day, 15, 0),
            "durationMinutes": 60,
        },
    ]
    slots = find_free_slots(
        day_start_millis=_utc_ms(*day, 0, 0),
        merged_events=events,
        tasks=tasks,
        work_start_hour=8,
        work_end_hour=18,
        min_duration_minutes=30,
        include_declined=False,
    )
    assert slots == [
        {"startMillis": _utc_ms(*day, 8, 0), "endMillis": _utc_ms(*day, 9, 0), "durationMinutes": 60},
        {"startMillis": _utc_ms(*day, 10, 30), "endMillis": _utc_ms(*day, 13, 0), "durationMinutes": 150},
        {"startMillis": _utc_ms(*day, 14, 30), "endMillis": _utc_ms(*day, 18, 0), "durationMinutes": 210},
    ]


def test_parse_ics_folded_all_day_utc_cancelled_and_rrule() -> None:
    ics = (
        "BEGIN:VCALENDAR\r\n"
        "VERSION:2.0\r\n"
        "BEGIN:VEVENT\r\n"
        "UID:daily-standup@nyx.test\r\n"
        "SUMMARY:Daily Team Stan\r\n"
        " dup\r\n"
        "DESCRIPTION:Join at https://meet.google.com/abc-defg-hij\r\n"
        "  and check Jira board\\, please\\nThanks!\r\n"
        "LOCATION:Remote\r\n"
        "ORGANIZER;CN=Lead:mailto:lead@example.com\r\n"
        "ATTENDEE;PARTSTAT=ACCEPTED:mailto:dev@example.com\r\n"
        "DTSTART:20260615T090000Z\r\n"
        "DTEND:20260615T093000Z\r\n"
        "RRULE:FREQ=DAILY;INTERVAL=1;COUNT=3\r\n"
        "END:VEVENT\r\n"
        "BEGIN:VEVENT\r\n"
        "UID:holiday-1@nyx.test\r\n"
        "SUMMARY:Submit quarterly report\r\n"
        "DTSTART;VALUE=DATE:20260616\r\n"
        "DTEND;VALUE=DATE:20260617\r\n"
        "TRANSP:TRANSPARENT\r\n"
        "END:VEVENT\r\n"
        "BEGIN:VEVENT\r\n"
        "UID:cancelled-1@nyx.test\r\n"
        "SUMMARY:Cancelled Meeting\r\n"
        "STATUS:CANCELLED\r\n"
        "DTSTART:20260615T120000Z\r\n"
        "DTEND:20260615T130000Z\r\n"
        "END:VEVENT\r\n"
        "END:VCALENDAR\r\n"
    )
    events = parse_ics(
        ics,
        account_id="ics-acc-1",
        window_start_millis=_utc_ms(2026, 6, 15, 0, 0),
        window_end_millis=_utc_ms(2026, 6, 20, 0, 0),
        default_color_hex="#10B981",
    )
    # 3 daily standups + 1 all-day event; cancelled skipped.
    assert len(events) == 4
    standups = [e for e in events if e["title"] == "Daily Team Standup"]
    assert len(standups) == 3
    assert standups[0]["category"] == "MEETING"
    assert standups[0]["conferenceUrl"] == "https://meet.google.com/abc-defg-hij"
    assert "check Jira board, please\nThanks!" in standups[0]["description"]
    assert standups[0]["organizerEmail"] == "lead@example.com"
    assert standups[0]["attendeeCount"] == 1
    assert standups[0]["responseStatus"] == "ACCEPTED"
    assert standups[0]["colorHex"] == "#10B981"

    all_day = [e for e in events if e["isAllDay"]]
    assert len(all_day) == 1
    assert all_day[0]["availability"] == "FREE"
    assert all_day[0]["category"] == "REMINDER_OR_DEADLINE"
    assert all_day[0]["isActionableCandidate"] is True


# ---------------------------------------------------------------------------
# API endpoints, user isolation, push sync, ICS SSRF guard, migrations
# ---------------------------------------------------------------------------


@pytest.mark.asyncio
async def test_calendar_endpoints_require_auth(client: AsyncClient) -> None:
    checks = [
        ("GET", "/v1/calendars/status", None),
        ("GET", "/v1/calendars/accounts", None),
        ("POST", "/v1/calendars/accounts", {"providerType": "ICS", "displayName": "X", "accountIdentifier": "x"}),
        ("DELETE", "/v1/calendars/accounts/acc-1", None),
        ("POST", "/v1/calendars/sync/push", {"accounts": [], "events": []}),
        ("POST", "/v1/calendars/accounts/acc-1/sync-ics", None),
        ("GET", "/v1/calendars/events", None),
    ]
    for method, url, body in checks:
        resp = await client.request(method, url, json=body)
        assert resp.status_code == 401, f"{method} {url} -> {resp.status_code}"


@pytest.mark.asyncio
async def test_calendar_crud_isolation_push_dedup_and_events(client: AsyncClient) -> None:
    alice = await login(client, "cal-alice")
    bob = await login(client, "cal-bob")

    status_resp = await client.get("/v1/calendars/status", headers=bearer(alice))
    assert status_resp.status_code == 200
    assert status_resp.json() == {
        "connectedAccountCount": 0,
        "enabledAccountCount": 0,
        "googleOAuthConfigured": False,
        "icsSyncSupported": True,
        "deviceSyncSupported": True,
    }

    acc_resp = await client.post(
        "/v1/calendars/accounts",
        headers=bearer(alice),
        json={
            "id": "acc-google-alice",
            "providerType": "GOOGLE_CALENDAR",
            "displayName": "Alice Google",
            "accountIdentifier": "alice@gmail.com",
            "accountEmail": "alice@gmail.com",
            "colorHex": "#4285F4",
            "isPrimary": True,
        },
    )
    assert acc_resp.status_code == 201, acc_resp.text
    assert acc_resp.json()["id"] == "acc-google-alice"

    # Bob cannot list, hijack, or delete Alice's account.
    assert (await client.get("/v1/calendars/accounts", headers=bearer(bob))).json() == []
    assert (
        await client.delete("/v1/calendars/accounts/acc-google-alice", headers=bearer(bob))
    ).status_code == 404
    assert (
        await client.post(
            "/v1/calendars/accounts",
            headers=bearer(bob),
            json={
                "id": "acc-google-alice",
                "providerType": "GOOGLE_CALENDAR",
                "displayName": "Hijack",
                "accountIdentifier": "bob@gmail.com",
            },
        )
    ).status_code == 409

    # Alice pushes Google + ICS accounts with duplicate and conflicting events.
    day = (2026, 7, 10)
    push_resp = await client.post(
        "/v1/calendars/sync/push",
        headers=bearer(alice),
        json={
            "accounts": [
                {
                    "id": "acc-google-alice",
                    "providerType": "GOOGLE_CALENDAR",
                    "displayName": "Alice Google",
                    "accountIdentifier": "alice@gmail.com",
                    "colorHex": "#4285F4",
                    "isPrimary": True,
                },
                {
                    "id": "acc-ics-alice",
                    "providerType": "ICAL_SUBSCRIPTION",
                    "displayName": "Alice ICS",
                    "accountIdentifier": "https://calendar.example.com/alice.ics",
                    "colorHex": "#8B5CF6",
                },
            ],
            "events": [
                {
                    "id": "evt-g-1",
                    "accountId": "acc-google-alice",
                    "externalEventId": "g-ext-1",
                    "iCalUid": "sync-uid-99",
                    "title": "Sprint Planning",
                    "startMillis": _utc_ms(*day, 10, 0),
                    "endMillis": _utc_ms(*day, 11, 0),
                },
                {
                    "id": "evt-o-1",
                    "accountId": "acc-ics-alice",
                    "externalEventId": "o-ext-1",
                    "iCalUid": "sync-uid-99",
                    "title": "Busy",
                    "conferenceUrl": "https://teams.microsoft.com/l/meetup-join/sprint",
                    "startMillis": _utc_ms(*day, 10, 0),
                    "endMillis": _utc_ms(*day, 11, 0),
                },
                {
                    "id": "evt-g-2",
                    "accountId": "acc-google-alice",
                    "externalEventId": "g-ext-2",
                    "title": "Client Demo",
                    "startMillis": _utc_ms(*day, 10, 30),
                    "endMillis": _utc_ms(*day, 11, 30),
                },
                {
                    "id": "evt-g-declined",
                    "accountId": "acc-google-alice",
                    "externalEventId": "g-ext-3",
                    "title": "Skipped Meeting",
                    "responseStatus": "DECLINED",
                    "startMillis": _utc_ms(*day, 10, 0),
                    "endMillis": _utc_ms(*day, 12, 0),
                },
            ],
        },
    )
    assert push_resp.status_code == 200, push_resp.text
    summary = push_resp.json()
    assert summary["accountCount"] == 2
    assert summary["eventCount"] == 4
    assert summary["duplicatesCancelled"] == 1
    assert summary["conflictsCount"] == 1

    # Query unified events endpoint.
    events_resp = await client.get(
        f"/v1/calendars/events?startMillis={_utc_ms(*day, 0, 0)}&endMillis={_utc_ms(*day, 23, 59)}",
        headers=bearer(alice),
    )
    assert events_resp.status_code == 200, events_resp.text
    data = events_resp.json()
    assert data["duplicatesCancelled"] == 1
    assert len(data["duplicateGroups"]) == 1
    assert len(data["conflicts"]) == 1
    assert len(data["events"]) == 2  # declined excluded by default
    primary_titles = {e["primary"]["title"] for e in data["events"]}
    assert primary_titles == {"Sprint Planning", "Client Demo"}

    # Check enrichment on Sprint Planning.
    sprint = next(e for e in data["events"] if e["primary"]["title"] == "Sprint Planning")
    assert sprint["effectiveConferenceUrl"] == "https://teams.microsoft.com/l/meetup-join/sprint"

    # Including declined shows Skipped Meeting too.
    incl_resp = await client.get(
        f"/v1/calendars/events?startMillis={_utc_ms(*day, 0, 0)}&endMillis={_utc_ms(*day, 23, 59)}&includeDeclined=true",
        headers=bearer(alice),
    )
    assert len(incl_resp.json()["events"]) == 3

    # Bob sees zero events.
    bob_events = await client.get(
        f"/v1/calendars/events?startMillis={_utc_ms(*day, 0, 0)}&endMillis={_utc_ms(*day, 23, 59)}",
        headers=bearer(bob),
    )
    assert bob_events.json()["events"] == []

    # Delete account cascades events.
    assert (
        await client.delete("/v1/calendars/accounts/acc-google-alice", headers=bearer(alice))
    ).status_code == 204
    remaining = await client.get("/v1/calendars/accounts", headers=bearer(alice))
    assert [a["id"] for a in remaining.json()] == ["acc-ics-alice"]


@pytest.mark.asyncio
async def test_ics_sync_ssrf_guards_and_mock_fetch(app, client: AsyncClient) -> None:
    tokens = await login(client, "ics-user")

    for bad_id, bad_url in [
        ("bad-http", "http://example.com/cal.ics"),
        ("bad-loopback", "https://127.0.0.1/cal.ics"),
        ("bad-localhost", "https://localhost/cal.ics"),
        ("bad-private", "https://192.168.1.10/cal.ics"),
        ("bad-meta", "https://169.254.169.254/latest/meta-data/"),
    ]:
        acc = await client.post(
            "/v1/calendars/accounts",
            headers=bearer(tokens),
            json={
                "id": bad_id,
                "providerType": "ICS",
                "displayName": bad_id,
                "accountIdentifier": bad_id,
                "subscriptionUrl": bad_url,
            },
        )
        assert acc.status_code == 201
        sync_resp = await client.post(
            f"/v1/calendars/accounts/{bad_id}/sync-ics",
            headers=bearer(tokens),
        )
        assert sync_resp.status_code == 400, f"{bad_url} should be rejected, got {sync_resp.status_code}"

    # Valid HTTPS ICS fetch via MockTransport.
    sample_ics = (
        "BEGIN:VCALENDAR\r\n"
        "VERSION:2.0\r\n"
        "BEGIN:VEVENT\r\n"
        "UID:remote-1@example.com\r\n"
        "SUMMARY:Board Meeting\r\n"
        "DTSTART:20260715T140000Z\r\n"
        "DTEND:20260715T150000Z\r\n"
        "END:VEVENT\r\n"
        "END:VCALENDAR\r\n"
    )

    def handler(request: httpx.Request) -> httpx.Response:
        assert str(request.url) == "https://calendars.example.com/feed.ics"
        return httpx.Response(200, text=sample_ics, headers={"content-type": "text/calendar"})

    app.state.calendar_http_transport = httpx.MockTransport(handler)
    good_acc = await client.post(
        "/v1/calendars/accounts",
        headers=bearer(tokens),
        json={
            "id": "good-ics",
            "providerType": "ICS",
            "displayName": "Work ICS",
            "accountIdentifier": "feed.ics",
            "subscriptionUrl": "https://calendars.example.com/feed.ics",
        },
    )
    assert good_acc.status_code == 201

    sync_ok = await client.post(
        f"/v1/calendars/accounts/good-ics/sync-ics"
        f"?windowStartMillis={_utc_ms(2026, 7, 1)}&windowEndMillis={_utc_ms(2026, 7, 30)}",
        headers=bearer(tokens),
    )
    assert sync_ok.status_code == 200, sync_ok.text
    assert sync_ok.json()["eventCount"] == 1
    assert sync_ok.json()["lastSyncedAt"] is not None

    events = await client.get(
        f"/v1/calendars/events?startMillis={_utc_ms(2026, 7, 1)}&endMillis={_utc_ms(2026, 7, 30)}",
        headers=bearer(tokens),
    )
    assert events.status_code == 200
    assert events.json()["events"][0]["primary"]["title"] == "Board Meeting"


def test_ics_url_validation_blocks_internal_suffixes_and_single_label_hosts() -> None:
    from app.routers.calendars import _validate_ics_url

    for bad_url in [
        "https://postgres.railway.internal/feed.ics",
        "https://metadata.google.internal/computeMetadata/v1/",
        "https://intranet/feed.ics",
        "https://[::ffff:127.0.0.1]/feed.ics",
    ]:
        with pytest.raises(HTTPException):
            _validate_ics_url(bad_url)
    assert _validate_ics_url("https://calendars.example.com/feed.ics") == (
        "https://calendars.example.com/feed.ics"
    )


@pytest.mark.asyncio
async def test_ics_host_resolution_rejects_private_addresses(monkeypatch: pytest.MonkeyPatch) -> None:
    from app.routers.calendars import _assert_host_resolves_to_public_address

    loop = asyncio.get_running_loop()

    async def fake_private(host: str, port: int, **kwargs: object) -> list[tuple]:
        return [(2, 1, 6, "", ("10.0.0.5", port))]

    monkeypatch.setattr(loop, "getaddrinfo", fake_private)
    with pytest.raises(HTTPException):
        await _assert_host_resolves_to_public_address("https://rebind.example.com/feed.ics")

    async def fake_public(host: str, port: int, **kwargs: object) -> list[tuple]:
        return [(2, 1, 6, "", ("93.184.216.34", port))]

    monkeypatch.setattr(loop, "getaddrinfo", fake_public)
    await _assert_host_resolves_to_public_address("https://calendars.example.com/feed.ics")


def test_alembic_0007_migration_chain() -> None:
    migration_path = (
        Path(__file__).resolve().parent.parent / "alembic" / "versions" / "0007_calendar_sync.py"
    )
    spec = importlib.util.spec_from_file_location("0007_calendar_sync", migration_path)
    assert spec is not None and spec.loader is not None
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    assert module.revision == "0007_calendar_sync"
    assert module.down_revision == "0006_passwordless_auth"


def test_oauth_config_status_flags() -> None:
    settings = Settings(
        environment="test",
        database_url="sqlite+aiosqlite:///./unused.db",
        jwt_secret=TEST_JWT_SECRET,
        google_oauth_client_id="gid-123",
        google_oauth_client_secret="gsec-456",
        calendar_oauth_redirect_base_url="https://api.nyx.test",
    )
    assert settings.google_oauth_client_id == "gid-123"
    assert settings.google_oauth_client_secret is not None
    assert settings.google_oauth_client_secret.get_secret_value() == "gsec-456"
    assert settings.calendar_oauth_redirect_base_url == "https://api.nyx.test"


# ---------------------------------------------------------------------------
# Nyx AI calendar tools, context summary, and new control actions
# ---------------------------------------------------------------------------


@pytest.mark.asyncio
async def test_nyx_ai_calendar_tools_and_new_control_actions(app, client: AsyncClient) -> None:
    tokens = await login(client, "ai-cal-user")
    day = (2026, 7, 20)

    # Seed persisted Google + ICS events with 1 duplicate and 1 conflict.
    await client.post(
        "/v1/calendars/sync/push",
        headers=bearer(tokens),
        json={
            "accounts": [
                {
                    "id": "g-ai",
                    "providerType": "GOOGLE_CALENDAR",
                    "displayName": "Google",
                    "accountIdentifier": "g@example.com",
                },
                {
                    "id": "o-ai",
                    "providerType": "ICAL_SUBSCRIPTION",
                    "displayName": "Work ICS",
                    "accountIdentifier": "https://calendar.example.com/o.ics",
                },
            ],
            "events": [
                {
                    "id": "ai-evt-1",
                    "accountId": "g-ai",
                    "externalEventId": "gx-1",
                    "iCalUid": "ai-dup-uid",
                    "title": "Architecture Review",
                    "startMillis": _utc_ms(*day, 10, 0),
                    "endMillis": _utc_ms(*day, 11, 0),
                },
                {
                    "id": "ai-evt-2",
                    "accountId": "o-ai",
                    "externalEventId": "ox-1",
                    "iCalUid": "ai-dup-uid",
                    "title": "Busy",
                    "conferenceUrl": "https://zoom.us/j/999",
                    "startMillis": _utc_ms(*day, 10, 0),
                    "endMillis": _utc_ms(*day, 11, 0),
                },
                {
                    "id": "ai-evt-3",
                    "accountId": "g-ai",
                    "externalEventId": "gx-2",
                    "title": "Pay invoice deadline",
                    "startMillis": _utc_ms(*day, 10, 30),
                    "endMillis": _utc_ms(*day, 11, 30),
                },
            ],
        },
    )

    fake = FakeOllamaClient(
        turns=[
            OllamaChatTurn(
                content="",
                tool_calls=[
                    {
                        "function": {
                            "name": "list_calendar_events",
                            "arguments": {"provider": "GOOGLE"},
                        }
                    },
                    {
                        "function": {
                            "name": "find_free_time_slots",
                            "arguments": {
                                "dayStartMillis": _utc_ms(*day, 0, 0),
                                "workStartHour": 9,
                                "workEndHour": 17,
                                "minDurationMinutes": 30,
                            },
                        }
                    },
                    {
                        "function": {
                            "name": "get_calendar_conflicts_and_duplicates",
                            "arguments": {},
                        }
                    },
                    {
                        "function": {
                            "name": "queue_control_action",
                            "arguments": {
                                "type": "PROMOTE_EVENT_TO_TASK",
                                "label": "Promote invoice deadline to task",
                                "payload": {"eventId": "ai-evt-3"},
                            },
                        }
                    },
                    {
                        "function": {
                            "name": "queue_control_action",
                            "arguments": {
                                "type": "TIME_BLOCK_TASK",
                                "label": "Block 11:30-13:00 for deep work",
                                "payload": {"taskId": "t-1", "startMillis": _utc_ms(*day, 11, 30)},
                            },
                        }
                    },
                    {
                        "function": {
                            "name": "queue_control_action",
                            "arguments": {
                                "type": "SYNC_CALENDARS",
                                "label": "Sync calendars now",
                            },
                        }
                    },
                    {
                        "function": {
                            "name": "queue_control_action",
                            "arguments": {
                                "type": "CREATE_CALENDAR_EVENT",
                                "label": "Add dentist appointment",
                            },
                        }
                    },
                    {
                        "function": {
                            "name": "queue_control_action",
                            "arguments": {
                                "type": "TOGGLE_CALENDAR_ACCOUNT",
                                "label": "Mute secondary calendar",
                                "payload": {"accountId": "o-ai", "enabled": False},
                            },
                        }
                    },
                ],
            ),
            OllamaChatTurn(
                content='{"reply": "I reviewed your deduplicated calendar and open windows.", "proposal": null}',
                tool_calls=[],
            ),
        ]
    )
    app.state.ollama_client = fake

    session_id = (
        await client.post("/v1/assistant/sessions", headers=bearer(tokens), json={})
    ).json()["id"]

    resp = await client.post(
        f"/v1/assistant/sessions/{session_id}/messages",
        headers=bearer(tokens),
        json={
            "content": "Plan my day around my meetings",
            "mode": "plan_day",
            "workspaceContext": {
                "calendarEvents": [],
                "calendarAccounts": [],
                "calendarSummary": None,
            },
        },
    )
    assert resp.status_code == 200, resp.text
    body = resp.json()
    assert body["toolsUsed"] == [
        "list_calendar_events",
        "find_free_time_slots",
        "get_calendar_conflicts_and_duplicates",
        "queue_control_action",
        "queue_control_action",
        "queue_control_action",
        "queue_control_action",
        "queue_control_action",
    ]
    action_types = [a["type"] for a in body["actions"]]
    assert action_types == [
        "PROMOTE_EVENT_TO_TASK",
        "TIME_BLOCK_TASK",
        "SYNC_CALENDARS",
        "CREATE_CALENDAR_EVENT",
        "TOGGLE_CALENDAR_ACCOUNT",
    ]

    sys_prompt = fake.calls[0]["messages"][0]["content"]
    assert '"calendarEventCount":2' in sys_prompt
    assert '"calendarDuplicatesCancelled":1' in sys_prompt
    assert '"calendarConflictCount":1' in sys_prompt
    assert '"calendarAccountCount":2' in sys_prompt
    assert "ACTIVE SKILL: daily_timeblock" in sys_prompt

    tool_msgs = [m for m in fake.calls[1]["messages"] if m.get("role") == "tool"]
    listed = json.loads(tool_msgs[0]["content"])
    assert listed["totalMatching"] == 2
    assert listed["duplicatesCancelled"] == 1

    slots_payload = json.loads(tool_msgs[1]["content"])
    assert slots_payload["slotCount"] == 2
    assert slots_payload["freeSlots"][0]["durationMinutes"] == 60  # 09:00-10:00
    assert slots_payload["freeSlots"][1]["durationMinutes"] == 330  # 11:30-17:00

    conflicts_payload = json.loads(tool_msgs[2]["content"])
    assert conflicts_payload["conflictCount"] == 1
    assert conflicts_payload["duplicatesCancelled"] == 1
    assert len(conflicts_payload["duplicateGroups"]) == 1


def test_deduplicate_events_large_multi_provider_scale() -> None:
    accounts = {
        "g-1": {"id": "g-1", "providerType": "GOOGLE_CALENDAR", "displayName": "Google Main", "colorHex": "#4285F4"},
        "g-2": {"id": "g-2", "providerType": "GOOGLE_CALENDAR", "displayName": "Google Side", "colorHex": "#34A853"},
        "o-1": {"id": "o-1", "providerType": "ICAL_SUBSCRIPTION", "displayName": "Work ICS", "colorHex": "#8B5CF6"},
        "o-2": {"id": "o-2", "providerType": "LOCAL_ANDROID_PROVIDER", "displayName": "Hold Feed", "colorHex": "#6366F1"},
    }
    base_ms = _utc_ms(2026, 8, 1, 0, 0)
    events: list[dict[str, Any]] = []

    slot_count = 500
    for i in range(slot_count):
        slot_start = base_ms + i * 60 * 60 * 1000
        events.append(
            {
                "id": f"g1-{i}",
                "accountId": "g-1",
                "externalEventId": f"ext-g1-{i}",
                "iCalUid": f"shared-uid-{i}",
                "title": f"Architecture Review {i}",
                "startMillis": slot_start,
                "endMillis": slot_start + 30 * 60 * 1000,
            }
        )
        events.append(
            {
                "id": f"o1-{i}",
                "accountId": "o-1",
                "externalEventId": f"ext-o1-{i}",
                "iCalUid": f"shared-uid-{i}",
                "title": f"Architecture Review {i}",
                "conferenceUrl": f"https://teams.microsoft.com/l/meetup-join/room-{i}",
                "startMillis": slot_start + 2 * 60 * 1000,
                "endMillis": slot_start + 32 * 60 * 1000,
            }
        )
        events.append(
            {
                "id": f"o2-{i}",
                "accountId": "o-2",
                "externalEventId": f"ext-o2-{i}",
                "title": "Busy",
                "startMillis": slot_start,
                "endMillis": slot_start + 30 * 60 * 1000,
            }
        )
        if i < 100:
            events.append(
                {
                    "id": f"g2-{i}",
                    "accountId": "g-2",
                    "externalEventId": f"ext-g2-{i}",
                    "title": f"Solo Focus {i}",
                    "startMillis": slot_start + 35 * 60 * 1000,
                    "endMillis": slot_start + 55 * 60 * 1000,
                }
            )

    # Chain across >10 min total span (0, +7m, +14m) to verify max_start keeps active group open.
    chain_start = base_ms + (slot_count + 5) * 60 * 60 * 1000
    events.extend(
        [
            {
                "id": "chain-g1",
                "accountId": "g-1",
                "externalEventId": "ext-chain-g1",
                "title": "Quarterly Sync A",
                "conferenceUrl": "https://meet.google.com/chain-abc-def",
                "startMillis": chain_start,
                "endMillis": chain_start + 60 * 60 * 1000,
            },
            {
                "id": "chain-o1",
                "accountId": "o-1",
                "externalEventId": "ext-chain-o1",
                "title": "Quarterly Sync B",
                "conferenceUrl": "https://meet.google.com/chain-abc-def",
                "startMillis": chain_start + 7 * 60 * 1000,
                "endMillis": chain_start + 67 * 60 * 1000,
            },
            {
                "id": "chain-o2",
                "accountId": "o-2",
                "externalEventId": "ext-chain-o2",
                "title": "Quarterly Sync C",
                "conferenceUrl": "https://meet.google.com/chain-abc-def",
                "startMillis": chain_start + 14 * 60 * 1000,
                "endMillis": chain_start + 74 * 60 * 1000,
            },
        ]
    )

    assert len(events) == 1603
    started = time.perf_counter()
    result = deduplicate_events(events, accounts)
    elapsed = time.perf_counter() - started

    assert elapsed < 2.0, f"deduplicate_events took {elapsed:.3f}s for {len(events)} events"
    assert result["suppressed_count"] == 1002
    assert len(result["merged_events"]) == 601
    assert len(result["duplicate_groups"]) == 501

    slot_groups = [g for g in result["duplicate_groups"] if g["matchReason"] == "EXACT_ICAL_UID"]
    assert len(slot_groups) == slot_count
    assert all(g["primary"]["accountId"] == "o-1" and len(g["duplicates"]) == 2 for g in slot_groups)

    chain_group = next(g for g in result["duplicate_groups"] if g["matchReason"] == "FUZZY_CROSS_PROVIDER")
    assert {chain_group["primary"]["id"]} | {d["id"] for d in chain_group["duplicates"]} == {
        "chain-g1",
        "chain-o1",
        "chain-o2",
    }


@pytest.mark.asyncio
async def test_push_sync_sequential_batches_and_id_collisions(client: AsyncClient) -> None:
    alice = await login(client, "batch-alice")
    bob = await login(client, "batch-bob")
    day = (2026, 8, 10)
    day_start = _utc_ms(*day, 0, 0)
    day_end = _utc_ms(2026, 8, 25, 0, 0)

    # Batch 1: ICS account + shared event ID + whitespace-only title.
    b1 = await client.post(
        "/v1/calendars/sync/push",
        headers=bearer(alice),
        json={
            "accounts": [
                {
                    "id": "acc-o1-alice",
                    "providerType": "ICAL_SUBSCRIPTION",
                    "displayName": "Alice ICS 1",
                    "accountIdentifier": "https://calendar.example.com/alice1.ics",
                    "colorHex": "#8B5CF6",
                }
            ],
            "events": [
                {
                    "id": "evt-shared-1",
                    "accountId": "acc-o1-alice",
                    "externalEventId": "ext-o1-1",
                    "title": "Team Planning",
                    "startMillis": _utc_ms(*day, 9, 0),
                    "endMillis": _utc_ms(*day, 10, 0),
                },
                {
                    "id": "evt-blank-title",
                    "accountId": "acc-o1-alice",
                    "externalEventId": "ext-o1-blank",
                    "title": "   ",
                    "startMillis": _utc_ms(*day, 11, 0),
                    "endMillis": _utc_ms(*day, 11, 30),
                },
            ],
        },
    )
    assert b1.status_code == 200, b1.text
    assert b1.json()["eventCount"] == 2
    assert b1.json()["mergedEventCount"] == 2

    # Batch 2: Google account in a separate push must NOT wipe Batch 1's ICS account/events.
    b2 = await client.post(
        "/v1/calendars/sync/push",
        headers=bearer(alice),
        json={
            "accounts": [
                {
                    "id": "acc-g1-alice",
                    "providerType": "GOOGLE_CALENDAR",
                    "displayName": "Alice Google",
                    "accountIdentifier": "alice@gmail.com",
                    "colorHex": "#4285F4",
                }
            ],
            "events": [
                {
                    "id": "evt-g1-batch",
                    "accountId": "acc-g1-alice",
                    "externalEventId": "ext-g1-1",
                    "title": "Google Retrospective",
                    "startMillis": _utc_ms(*day, 13, 0),
                    "endMillis": _utc_ms(*day, 14, 0),
                }
            ],
        },
    )
    assert b2.status_code == 200, b2.text
    assert b2.json()["eventCount"] == 1
    assert b2.json()["mergedEventCount"] == 3

    # Batch 3: Same-user cross-account ID collision ("evt-shared-1") and >500 events (exercises chunking).
    chunk_events = [
        {
            "id": "evt-shared-1",
            "accountId": "acc-o2-alice",
            "externalEventId": "ext-o2-collide",
            "title": "Second Feed Event",
            "startMillis": _utc_ms(*day, 15, 0),
            "endMillis": _utc_ms(*day, 15, 30),
        }
    ]
    for i in range(520):
        slot = _utc_ms(2026, 8, 11, 0, 0) + i * 30 * 60 * 1000
        chunk_events.append(
            {
                "id": f"evt-o2-bulk-{i}",
                "accountId": "acc-o2-alice",
                "externalEventId": f"ext-o2-bulk-{i}",
                "title": f"Bulk Item {i}",
                "startMillis": slot,
                "endMillis": slot + 15 * 60 * 1000,
            }
        )
    # Also collide with an ID inside the same batch.
    chunk_events.append(
        {
            "id": "evt-o2-bulk-0",
            "accountId": "acc-o2-alice",
            "externalEventId": "ext-o2-dup-in-batch",
            "title": "In-Batch Collision",
            "startMillis": _utc_ms(*day, 16, 0),
            "endMillis": _utc_ms(*day, 16, 30),
        }
    )

    b3 = await client.post(
        "/v1/calendars/sync/push",
        headers=bearer(alice),
        json={
            "accounts": [
                {
                    "id": "acc-o2-alice",
                    "providerType": "ICAL_SUBSCRIPTION",
                    "displayName": "Alice ICS 2",
                    "accountIdentifier": "https://calendar.example.com/alice2.ics",
                    "colorHex": "#6366F1",
                }
            ],
            "events": chunk_events,
        },
    )
    assert b3.status_code == 200, b3.text
    assert b3.json()["eventCount"] == 522
    assert b3.json()["mergedEventCount"] == 525

    # Cross-user ID collision: Bob reuses Alice's "evt-shared-1" without 500 or cross-user overwrite.
    bob_push = await client.post(
        "/v1/calendars/sync/push",
        headers=bearer(bob),
        json={
            "accounts": [
                {
                    "id": "acc-o-bob",
                    "providerType": "GOOGLE_CALENDAR",
                    "displayName": "Bob Google",
                    "accountIdentifier": "bob@gmail.com",
                    "colorHex": "#4285F4",
                }
            ],
            "events": [
                {
                    "id": "evt-shared-1",
                    "accountId": "acc-o-bob",
                    "externalEventId": "ext-bob-1",
                    "title": "Bob Private Event",
                    "startMillis": _utc_ms(*day, 9, 0),
                    "endMillis": _utc_ms(*day, 10, 0),
                }
            ],
        },
    )
    assert bob_push.status_code == 200, bob_push.text
    assert bob_push.json()["eventCount"] == 1

    alice_accounts = await client.get("/v1/calendars/accounts", headers=bearer(alice))
    assert {a["id"] for a in alice_accounts.json()} == {"acc-o1-alice", "acc-g1-alice", "acc-o2-alice"}

    alice_events = await client.get(
        f"/v1/calendars/events?startMillis={day_start}&endMillis={day_end}",
        headers=bearer(alice),
    )
    assert alice_events.status_code == 200
    alice_titles = {e["primary"]["title"] for e in alice_events.json()["events"]}
    assert {
        "Team Planning",
        "(No title)",
        "Google Retrospective",
        "Second Feed Event",
        "In-Batch Collision",
    }.issubset(alice_titles)
    assert "Bob Private Event" not in alice_titles

    bob_events = await client.get(
        f"/v1/calendars/events?startMillis={day_start}&endMillis={day_end}",
        headers=bearer(bob),
    )
    assert bob_events.status_code == 200
    assert [e["primary"]["title"] for e in bob_events.json()["events"]] == ["Bob Private Event"]


@pytest.mark.asyncio
async def test_rejects_outlook_provider_and_purges_stale_accounts_scoped_to_user(app, client: AsyncClient) -> None:
    from app.models import ExternalCalendarAccountModel, ExternalCalendarEventModel, utc_now

    alice = await login(client, "purge-alice")
    bob = await login(client, "purge-bob")

    # 1. POST /v1/calendars/accounts rejects OUTLOOK with 400.
    rejected = await client.post(
        "/v1/calendars/accounts",
        headers=bearer(alice),
        json={
            "id": "acc-out-reject",
            "providerType": "OUTLOOK",
            "displayName": "Blocked Outlook",
            "accountIdentifier": "alice@corp.com",
        },
    )
    assert rejected.status_code == 400
    assert rejected.json()["detail"] == "unsupported_calendar_provider"

    # 2. Pre-seed legacy OUTLOOK + secondary accounts in DB for Alice, and another account for Bob.
    # Extract user IDs from /v1/calendars/accounts after creating normal accounts.
    alice_keep = await client.post(
        "/v1/calendars/accounts",
        headers=bearer(alice),
        json={
            "id": "acc-alice-google",
            "providerType": "GOOGLE_CALENDAR",
            "displayName": "Alice Google",
            "accountIdentifier": "alice@gmail.com",
            "isPrimary": True,
        },
    )
    alice_remove = await client.post(
        "/v1/calendars/accounts",
        headers=bearer(alice),
        json={
            "id": "acc-alice-secondary",
            "providerType": "GOOGLE_CALENDAR",
            "displayName": "Birthdays",
            "accountIdentifier": "alice@gmail.com",
        },
    )
    bob_keep = await client.post(
        "/v1/calendars/accounts",
        headers=bearer(bob),
        json={
            "id": "acc-bob-google",
            "providerType": "GOOGLE_CALENDAR",
            "displayName": "Bob Google",
            "accountIdentifier": "bob@gmail.com",
            "isPrimary": True,
        },
    )
    assert alice_keep.status_code == 201
    assert alice_remove.status_code == 201
    assert bob_keep.status_code == 201

    now_dt = utc_now()
    day_ms = _utc_ms(2026, 9, 1, 10, 0)
    async with app.state.database.sessions() as session:
        async with session.begin():
            from sqlalchemy import select
            alice_row = (
                await session.execute(
                    select(ExternalCalendarAccountModel).where(ExternalCalendarAccountModel.id == "acc-alice-google")
                )
            ).scalar_one()
            session.add(
                ExternalCalendarAccountModel(
                    id="acc-alice-legacy-outlook",
                    user_id=alice_row.user_id,
                    provider_type="OUTLOOK",
                    display_name="Legacy Outlook",
                    account_identifier="alice@corp.com",
                    color_hex="#0078D4",
                    is_enabled=True,
                    is_primary=False,
                    created_at=now_dt,
                    updated_at=now_dt,
                )
            )
            session.add(
                ExternalCalendarEventModel(
                    id="evt-alice-legacy-outlook",
                    user_id=alice_row.user_id,
                    account_id="acc-alice-legacy-outlook",
                    external_event_id="legacy-1",
                    title="Old Outlook Event",
                    description="",
                    location="",
                    start_millis=day_ms,
                    end_millis=day_ms + 3_600_000,
                    is_all_day=False,
                    category="MEETING",
                    response_status="ACCEPTED",
                    availability="BUSY",
                    is_actionable_candidate=False,
                    color_hex="#0078D4",
                    is_read_only=True,
                    updated_at_millis=day_ms,
                )
            )

    # 3. Push sync as Alice with a skipped OUTLOOK payload, removeAccountIds including both her
    #    secondary account and Bob's account (must NOT delete Bob's account).
    push_resp = await client.post(
        "/v1/calendars/sync/push",
        headers=bearer(alice),
        json={
            "accounts": [
                {
                    "id": "acc-alice-google",
                    "providerType": "GOOGLE_CALENDAR",
                    "displayName": "Alice Google",
                    "accountIdentifier": "alice@gmail.com",
                    "isPrimary": True,
                },
                {
                    "id": "acc-alice-incoming-outlook",
                    "providerType": "OUTLOOK",
                    "displayName": "Old Client Outlook",
                    "accountIdentifier": "alice@corp.com",
                },
            ],
            "events": [
                {
                    "id": "evt-alice-g-keep",
                    "accountId": "acc-alice-google",
                    "externalEventId": "g-keep-1",
                    "title": "Google Standup",
                    "startMillis": day_ms,
                    "endMillis": day_ms + 1_800_000,
                },
                {
                    "id": "evt-alice-o-skip",
                    "accountId": "acc-alice-incoming-outlook",
                    "externalEventId": "o-skip-1",
                    "title": "Skipped Outlook Event",
                    "startMillis": day_ms,
                    "endMillis": day_ms + 1_800_000,
                },
            ],
            "removeAccountIds": ["acc-alice-secondary", "acc-bob-google"],
        },
    )
    assert push_resp.status_code == 200, push_resp.text
    assert push_resp.json()["accountCount"] == 1
    assert push_resp.json()["eventCount"] == 1

    alice_accs = (await client.get("/v1/calendars/accounts", headers=bearer(alice))).json()
    assert [a["id"] for a in alice_accs] == ["acc-alice-google"]

    bob_accs = (await client.get("/v1/calendars/accounts", headers=bearer(bob))).json()
    assert [a["id"] for a in bob_accs] == ["acc-bob-google"]

    alice_evts = (
        await client.get(
            f"/v1/calendars/events?startMillis={day_ms - 3_600_000}&endMillis={day_ms + 86_400_000}",
            headers=bearer(alice),
        )
    ).json()["events"]
    assert [e["primary"]["title"] for e in alice_evts] == ["Google Standup"]

