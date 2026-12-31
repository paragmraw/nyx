"""HTTP endpoints for external calendar accounts, sync, ICS import, and unified deduplicated view."""

from __future__ import annotations

import asyncio
import ipaddress
import logging
import socket
import time
import uuid
from datetime import datetime, timedelta, timezone
from typing import Any
from urllib.parse import urlparse

import httpx
from fastapi import APIRouter, Depends, HTTPException, Query, Request, Response, status
from sqlalchemy import delete, select
from sqlalchemy.ext.asyncio import AsyncSession

from app.dependencies import Principal, get_current_principal, get_session
from app.models import ExternalCalendarAccountModel, ExternalCalendarEventModel, utc_now, uuid_string
from app.schemas import (
    CalendarAccountResponse,
    CalendarAccountUpsertRequest,
    CalendarEventsResponse,
    CalendarIcsSyncResponse,
    CalendarStatusResponse,
    CalendarSyncPushRequest,
    CalendarSyncPushResponse,
    MAX_INT64,
)
from app.services.calendar_dedup import (
    classify_event,
    deduplicate_events,
    detect_conflicts,
    parse_ics,
)

router = APIRouter(prefix="/v1/calendars", tags=["calendars"])
logger = logging.getLogger("nyx.calendars")

_MAX_ICS_BYTES = 2 * 1024 * 1024
_ICS_TIMEOUT_SECONDS = 15.0
_BLOCKED_HOSTNAMES = frozenset({"localhost", "ip6-localhost", "ip6-loopback"})
_BLOCKED_HOST_SUFFIXES = (".localhost", ".local", ".internal", ".localdomain", ".home.arpa")


def _is_public_address(ip: ipaddress.IPv4Address | ipaddress.IPv6Address) -> bool:
    """True only for globally routable unicast addresses."""
    if isinstance(ip, ipaddress.IPv6Address) and ip.ipv4_mapped is not None:
        ip = ip.ipv4_mapped
    return not (
        ip.is_loopback
        or ip.is_private
        or ip.is_link_local
        or ip.is_multicast
        or ip.is_reserved
        or ip.is_unspecified
    )


def _validate_ics_url(raw_url: str | None) -> str:
    if not raw_url or not raw_url.strip():
        raise HTTPException(
            status_code=status.HTTP_400_BAD_REQUEST,
            detail="missing_subscription_url",
        )
    url = raw_url.strip()
    parsed = urlparse(url)
    if parsed.scheme.lower() != "https":
        raise HTTPException(
            status_code=status.HTTP_400_BAD_REQUEST,
            detail="ics_url_must_be_https",
        )
    hostname = (parsed.hostname or "").strip().lower()
    if not hostname:
        raise HTTPException(
            status_code=status.HTTP_400_BAD_REQUEST,
            detail="invalid_ics_url_host",
        )
    if hostname in _BLOCKED_HOSTNAMES or hostname.endswith(_BLOCKED_HOST_SUFFIXES):
        raise HTTPException(
            status_code=status.HTTP_400_BAD_REQUEST,
            detail="ics_url_host_blocked",
        )
    # Check IP literals (including IPv4-mapped IPv6).
    stripped_host = hostname.strip("[]")
    try:
        ip = ipaddress.ip_address(stripped_host)
    except ValueError:
        ip = None
    if ip is not None:
        if not _is_public_address(ip):
            raise HTTPException(
                status_code=status.HTTP_400_BAD_REQUEST,
                detail="ics_url_host_blocked",
            )
    elif "." not in hostname:
        # A single-label name resolves through search domains to internal hosts.
        raise HTTPException(
            status_code=status.HTTP_400_BAD_REQUEST,
            detail="ics_url_host_blocked",
        )
    return url


async def _assert_host_resolves_to_public_address(url: str) -> None:
    """Resolves the URL host and rejects any non-public address.

    The literal-host checks cannot see a hostname that resolves to an internal address
    (``metadata.google.internal``, ``postgres.railway.internal`` or a DNS-rebinding domain), which
    turned the ICS sync endpoint into an SSRF oracle into the private network / cloud metadata.
    """
    parsed = urlparse(url)
    host = (parsed.hostname or "").strip().lower().strip("[]")
    port = parsed.port or 443
    try:
        infos = await asyncio.get_running_loop().getaddrinfo(host, port, type=socket.SOCK_STREAM)
    except socket.gaierror as exc:
        raise HTTPException(
            status_code=status.HTTP_400_BAD_REQUEST,
            detail="ics_url_host_unresolvable",
        ) from exc
    addresses = {info[4][0] for info in infos if info[4]}
    if not addresses:
        raise HTTPException(
            status_code=status.HTTP_400_BAD_REQUEST,
            detail="ics_url_host_blocked",
        )
    for raw_address in addresses:
        try:
            ip = ipaddress.ip_address(raw_address)
        except ValueError as exc:
            raise HTTPException(
                status_code=status.HTTP_400_BAD_REQUEST,
                detail="ics_url_host_blocked",
            ) from exc
        if not _is_public_address(ip):
            raise HTTPException(
                status_code=status.HTTP_400_BAD_REQUEST,
                detail="ics_url_host_blocked",
            )


def _account_to_dict(account: ExternalCalendarAccountModel) -> dict[str, Any]:
    return {
        "id": account.id,
        "providerType": account.provider_type,
        "displayName": account.display_name,
        "accountIdentifier": account.account_identifier,
        "accountEmail": account.account_email,
        "colorHex": account.color_hex,
        "isEnabled": account.is_enabled,
        "isPrimary": account.is_primary,
    }


def _event_model_to_dict(event: ExternalCalendarEventModel) -> dict[str, Any]:
    return {
        "id": event.id,
        "accountId": event.account_id,
        "externalEventId": event.external_event_id,
        "iCalUid": event.ical_uid,
        "title": event.title,
        "description": event.description,
        "location": event.location,
        "conferenceUrl": event.conference_url,
        "organizerEmail": event.organizer_email,
        "attendeeCount": event.attendee_count,
        "startMillis": event.start_millis,
        "endMillis": event.end_millis,
        "isAllDay": event.is_all_day,
        "category": event.category,
        "responseStatus": event.response_status,
        "availability": event.availability,
        "isActionableCandidate": event.is_actionable_candidate,
        "linkedTaskId": event.linked_task_id,
        "colorHex": event.color_hex,
        "isReadOnly": event.is_read_only,
        "updatedAtMillis": event.updated_at_millis,
    }


def _scoped_event_id(
    user_id: str,
    account_id: str,
    external_event_id: str,
    start_millis: int,
    candidate_id: str | None = None,
) -> str:
    if candidate_id and candidate_id.strip():
        return candidate_id.strip()[:128]
    return str(
        uuid.uuid5(
            uuid.NAMESPACE_URL,
            f"nyx-cal:{user_id}:{account_id}:{external_event_id}:{start_millis}",
        )
    )


async def _upsert_account_row(
    session: AsyncSession,
    user_id: str,
    body: CalendarAccountUpsertRequest,
) -> ExternalCalendarAccountModel:
    account_id = body.id.strip() if body.id and body.id.strip() else uuid_string()
    existing = await session.get(ExternalCalendarAccountModel, account_id)
    now_dt = utc_now()
    if existing is not None:
        if existing.user_id != user_id:
            raise HTTPException(
                status_code=status.HTTP_409_CONFLICT,
                detail="account_id_conflict",
            )
        existing.provider_type = body.provider_type.strip().upper()
        existing.display_name = body.display_name.strip()
        existing.account_identifier = body.account_identifier.strip()
        existing.account_email = body.account_email.strip() if body.account_email else None
        existing.subscription_url = (
            body.subscription_url.strip() if body.subscription_url else None
        )
        existing.color_hex = (body.color_hex or "#6366F1").strip()
        existing.is_enabled = body.is_enabled
        existing.is_primary = body.is_primary
        existing.updated_at = now_dt
        await session.flush()
        return existing

    account = ExternalCalendarAccountModel(
        id=account_id,
        user_id=user_id,
        provider_type=body.provider_type.strip().upper(),
        display_name=body.display_name.strip(),
        account_identifier=body.account_identifier.strip(),
        account_email=body.account_email.strip() if body.account_email else None,
        subscription_url=body.subscription_url.strip() if body.subscription_url else None,
        color_hex=(body.color_hex or "#6366F1").strip(),
        is_enabled=body.is_enabled,
        is_primary=body.is_primary,
        created_at=now_dt,
        updated_at=now_dt,
    )
    session.add(account)
    await session.flush()
    return account


@router.get("/status", response_model=CalendarStatusResponse)
async def get_calendar_status(
    request: Request,
    principal: Principal = Depends(get_current_principal),
    session: AsyncSession = Depends(get_session),
) -> CalendarStatusResponse:
    settings = request.app.state.settings
    async with session.begin():
        result = await session.execute(
            select(ExternalCalendarAccountModel).where(
                ExternalCalendarAccountModel.user_id == principal.user_id
            )
        )
        accounts = list(result.scalars().all())

    google_configured = bool(
        settings.google_oauth_client_id
        and settings.google_oauth_client_secret is not None
        and settings.google_oauth_client_secret.get_secret_value().strip()
    )
    return CalendarStatusResponse(
        connected_account_count=len(accounts),
        enabled_account_count=sum(1 for a in accounts if a.is_enabled),
        google_oauth_configured=google_configured,
        ics_sync_supported=True,
        device_sync_supported=True,
    )


@router.get("/accounts", response_model=list[CalendarAccountResponse])
async def list_accounts(
    principal: Principal = Depends(get_current_principal),
    session: AsyncSession = Depends(get_session),
) -> list[CalendarAccountResponse]:
    async with session.begin():
        result = await session.execute(
            select(ExternalCalendarAccountModel)
            .where(ExternalCalendarAccountModel.user_id == principal.user_id)
            .order_by(
                ExternalCalendarAccountModel.is_primary.desc(),
                ExternalCalendarAccountModel.display_name.asc(),
            )
        )
        rows = list(result.scalars().all())
    return [CalendarAccountResponse.model_validate(row) for row in rows]


@router.post(
    "/accounts",
    response_model=CalendarAccountResponse,
    status_code=status.HTTP_201_CREATED,
)
async def upsert_account(
    body: CalendarAccountUpsertRequest,
    principal: Principal = Depends(get_current_principal),
    session: AsyncSession = Depends(get_session),
) -> CalendarAccountResponse:
    if body.provider_type.strip().upper() == "OUTLOOK":
        raise HTTPException(
            status_code=status.HTTP_400_BAD_REQUEST,
            detail="unsupported_calendar_provider",
        )
    async with session.begin():
        account = await _upsert_account_row(session, principal.user_id, body)
        return CalendarAccountResponse.model_validate(account)


@router.delete("/accounts/{account_id}", status_code=status.HTTP_204_NO_CONTENT)
async def delete_account(
    account_id: str,
    principal: Principal = Depends(get_current_principal),
    session: AsyncSession = Depends(get_session),
) -> Response:
    async with session.begin():
        account = await session.get(ExternalCalendarAccountModel, account_id)
        if account is None or account.user_id != principal.user_id:
            raise HTTPException(
                status_code=status.HTTP_404_NOT_FOUND,
                detail="account_not_found",
            )
        await session.delete(account)
    return Response(status_code=status.HTTP_204_NO_CONTENT)


@router.post("/sync/push", response_model=CalendarSyncPushResponse)
async def push_calendar_sync(
    body: CalendarSyncPushRequest,
    principal: Principal = Depends(get_current_principal),
    session: AsyncSession = Depends(get_session),
) -> CalendarSyncPushResponse:
    now_dt = utc_now()
    now_millis = int(time.time() * 1000)

    async with session.begin():
        pushed_account_ids: set[str] = set()
        skipped_outlook_account_ids: set[str] = set()
        for acc_req in body.accounts:
            if acc_req.provider_type.strip().upper() == "OUTLOOK":
                if acc_req.id:
                    skipped_outlook_account_ids.add(acc_req.id.strip())
                continue
            account = await _upsert_account_row(session, principal.user_id, acc_req)
            account.last_synced_at = now_dt
            pushed_account_ids.add(account.id)

        # Purge pre-existing OUTLOOK accounts for this user and honor remove_account_ids.
        outlook_rows = await session.execute(
            select(ExternalCalendarAccountModel.id).where(
                ExternalCalendarAccountModel.user_id == principal.user_id,
                ExternalCalendarAccountModel.provider_type == "OUTLOOK",
            )
        )
        accounts_to_remove: set[str] = set(outlook_rows.scalars().all())
        for raw_id in body.remove_account_ids:
            cleaned = raw_id.strip()
            if cleaned and cleaned not in pushed_account_ids:
                accounts_to_remove.add(cleaned)
        if accounts_to_remove:
            await session.execute(
                delete(ExternalCalendarEventModel).where(
                    ExternalCalendarEventModel.user_id == principal.user_id,
                    ExternalCalendarEventModel.account_id.in_(accounts_to_remove),
                )
            )
            await session.execute(
                delete(ExternalCalendarAccountModel).where(
                    ExternalCalendarAccountModel.user_id == principal.user_id,
                    ExternalCalendarAccountModel.id.in_(accounts_to_remove),
                )
            )
            await session.flush()

        # Filter out events referencing skipped OUTLOOK accounts or accounts just removed.
        events_to_insert = [
            evt
            for evt in body.events
            if evt.account_id not in skipped_outlook_account_ids
            and evt.account_id not in accounts_to_remove
        ]

        # Ensure every event references an account owned by this user.
        event_account_ids = {evt.account_id for evt in events_to_insert}
        missing_account_ids = event_account_ids - pushed_account_ids
        if missing_account_ids:
            existing_result = await session.execute(
                select(ExternalCalendarAccountModel).where(
                    ExternalCalendarAccountModel.user_id == principal.user_id,
                    ExternalCalendarAccountModel.id.in_(missing_account_ids),
                )
            )
            owned_missing = {row.id for row in existing_result.scalars().all()}
            unauthorized_ids = missing_account_ids - owned_missing
            if unauthorized_ids:
                raise HTTPException(
                    status_code=status.HTTP_404_NOT_FOUND,
                    detail="account_not_found",
                )
            pushed_account_ids.update(owned_missing)

        # Replace events per pushed account (user-scoped).
        if pushed_account_ids:
            await session.execute(
                delete(ExternalCalendarEventModel).where(
                    ExternalCalendarEventModel.user_id == principal.user_id,
                    ExternalCalendarEventModel.account_id.in_(pushed_account_ids),
                )
            )
            await session.flush()

        candidate_ids = [
            _scoped_event_id(
                principal.user_id,
                evt.account_id,
                evt.external_event_id,
                evt.start_millis,
                evt.id,
            )
            for evt in events_to_insert
        ]
        unique_candidate_ids = list(dict.fromkeys(candidate_ids))
        existing_db_ids: set[str] = set()
        for i in range(0, len(unique_candidate_ids), 500):
            chunk = unique_candidate_ids[i : i + 500]
            existing_result = await session.execute(
                select(ExternalCalendarEventModel.id).where(
                    ExternalCalendarEventModel.id.in_(chunk)
                )
            )
            existing_db_ids.update(existing_result.scalars().all())

        inserted_ids: set[str] = set()
        for evt, candidate_id in zip(events_to_insert, candidate_ids):
            end_millis = max(evt.start_millis, evt.end_millis)
            classified = classify_event(
                title=evt.title,
                description=evt.description,
                location=evt.location,
                is_all_day=evt.is_all_day,
                organizer_email=evt.organizer_email,
                attendee_count=evt.attendee_count,
                conference_url=evt.conference_url,
            )
            category = (
                evt.category.strip().upper()
                if evt.category and evt.category.strip()
                else classified["category"]
            )
            actionable = (
                evt.is_actionable_candidate
                if evt.is_actionable_candidate is not None
                else classified["is_actionable_candidate"]
            )
            if candidate_id in existing_db_ids or candidate_id in inserted_ids:
                candidate_id = str(
                    uuid.uuid5(
                        uuid.NAMESPACE_URL,
                        f"nyx-cal-alt:{principal.user_id}:{evt.account_id}:{evt.external_event_id}:{evt.start_millis}:{len(inserted_ids)}",
                    )
                )
            inserted_ids.add(candidate_id)
            session.add(
                ExternalCalendarEventModel(
                    id=candidate_id,
                    user_id=principal.user_id,
                    account_id=evt.account_id,
                    external_event_id=evt.external_event_id,
                    ical_uid=evt.ical_uid.strip() if evt.ical_uid else None,
                    title=evt.title.strip() or "(No title)",
                    description=evt.description,
                    location=evt.location,
                    conference_url=classified["conference_url"],
                    organizer_email=evt.organizer_email.strip() if evt.organizer_email else None,
                    attendee_count=evt.attendee_count,
                    start_millis=evt.start_millis,
                    end_millis=end_millis,
                    is_all_day=evt.is_all_day,
                    category=category,
                    response_status=evt.response_status.strip().upper(),
                    availability=evt.availability.strip().upper(),
                    is_actionable_candidate=actionable,
                    linked_task_id=evt.linked_task_id,
                    color_hex=evt.color_hex or "#6366F1",
                    is_read_only=evt.is_read_only,
                    updated_at_millis=evt.updated_at_millis or now_millis,
                )
            )
        await session.flush()

        # Recompute deduplicated summary over user's enabled accounts.
        acc_result = await session.execute(
            select(ExternalCalendarAccountModel).where(
                ExternalCalendarAccountModel.user_id == principal.user_id,
                ExternalCalendarAccountModel.is_enabled.is_(True),
            )
        )
        enabled_accounts = list(acc_result.scalars().all())
        accounts_by_id = {a.id: _account_to_dict(a) for a in enabled_accounts}
        evt_result = await session.execute(
            select(ExternalCalendarEventModel).where(
                ExternalCalendarEventModel.user_id == principal.user_id,
                ExternalCalendarEventModel.account_id.in_(accounts_by_id.keys())
                if accounts_by_id
                else False,
            )
        )
        event_dicts = [_event_model_to_dict(e) for e in evt_result.scalars().all()]

    dedup = deduplicate_events(event_dicts, accounts_by_id)
    conflicts = detect_conflicts(dedup["merged_events"], include_declined=False)

    logger.info(
        "Calendar sync push completed",
        extra={
            "event": "calendar_sync_push",
            "user_id": principal.user_id,
            "accounts": len(pushed_account_ids),
            "events": len(events_to_insert),
            "duplicates_cancelled": dedup["suppressed_count"],
        },
    )
    return CalendarSyncPushResponse(
        account_count=len(pushed_account_ids),
        event_count=len(events_to_insert),
        merged_event_count=len(dedup["merged_events"]),
        duplicates_cancelled=dedup["suppressed_count"],
        conflicts_count=len(conflicts),
    )


@router.post("/accounts/{account_id}/sync-ics", response_model=CalendarIcsSyncResponse)
async def sync_account_ics(
    account_id: str,
    request: Request,
    window_start_millis: int | None = Query(default=None, alias="windowStartMillis", ge=0, le=MAX_INT64),
    window_end_millis: int | None = Query(default=None, alias="windowEndMillis", ge=0, le=MAX_INT64),
    principal: Principal = Depends(get_current_principal),
    session: AsyncSession = Depends(get_session),
) -> CalendarIcsSyncResponse:
    async with session.begin():
        account = await session.get(ExternalCalendarAccountModel, account_id)
        if account is None or account.user_id != principal.user_id:
            raise HTTPException(
                status_code=status.HTTP_404_NOT_FOUND,
                detail="account_not_found",
            )
        subscription_url = account.subscription_url
        default_color_hex = account.color_hex or "#6366F1"

    validated_url = _validate_ics_url(subscription_url)

    transport = getattr(request.app.state, "calendar_http_transport", None)
    if transport is None:
        # Only the real network path resolves DNS; the injected MockTransport is a test seam.
        await _assert_host_resolves_to_public_address(validated_url)
    try:
        async with httpx.AsyncClient(
            timeout=_ICS_TIMEOUT_SECONDS,
            follow_redirects=False,
            transport=transport,
        ) as client:
            async with client.stream("GET", validated_url) as resp:
                if resp.status_code >= 300:
                    raise HTTPException(
                        status_code=status.HTTP_502_BAD_GATEWAY,
                        detail="ics_fetch_failed",
                    )
                content_length = resp.headers.get("content-length")
                if content_length and content_length.isdigit() and int(content_length) > _MAX_ICS_BYTES:
                    raise HTTPException(
                        status_code=status.HTTP_413_CONTENT_TOO_LARGE,
                        detail="ics_feed_too_large",
                    )
                chunks: list[bytes] = []
                total = 0
                async for chunk in resp.aiter_bytes():
                    total += len(chunk)
                    if total > _MAX_ICS_BYTES:
                        raise HTTPException(
                            status_code=status.HTTP_413_CONTENT_TOO_LARGE,
                            detail="ics_feed_too_large",
                        )
                    chunks.append(chunk)
                ics_text = b"".join(chunks).decode("utf-8", errors="replace")
    except httpx.HTTPError as exc:
        raise HTTPException(
            status_code=status.HTTP_502_BAD_GATEWAY,
            detail="ics_fetch_failed",
        ) from exc

    now_dt = utc_now()
    if window_start_millis is None:
        window_start_millis = int((now_dt - timedelta(days=30)).timestamp() * 1000)
    if window_end_millis is None:
        window_end_millis = int((now_dt + timedelta(days=90)).timestamp() * 1000)

    parsed_events = parse_ics(
        ics_text,
        account_id=account_id,
        window_start_millis=window_start_millis,
        window_end_millis=window_end_millis,
        default_color_hex=default_color_hex,
    )

    async with session.begin():
        account = await session.get(ExternalCalendarAccountModel, account_id)
        if account is None or account.user_id != principal.user_id:
            raise HTTPException(
                status_code=status.HTTP_404_NOT_FOUND,
                detail="account_not_found",
            )
        await session.execute(
            delete(ExternalCalendarEventModel).where(
                ExternalCalendarEventModel.user_id == principal.user_id,
                ExternalCalendarEventModel.account_id == account_id,
            )
        )
        await session.flush()

        for evt in parsed_events:
            session.add(
                ExternalCalendarEventModel(
                    id=evt["id"],
                    user_id=principal.user_id,
                    account_id=account_id,
                    external_event_id=evt["externalEventId"],
                    ical_uid=evt["iCalUid"],
                    title=evt["title"],
                    description=evt["description"],
                    location=evt["location"],
                    conference_url=evt["conferenceUrl"],
                    organizer_email=evt["organizerEmail"],
                    attendee_count=evt["attendeeCount"],
                    start_millis=evt["startMillis"],
                    end_millis=evt["endMillis"],
                    is_all_day=evt["isAllDay"],
                    category=evt["category"],
                    response_status=evt["responseStatus"],
                    availability=evt["availability"],
                    is_actionable_candidate=evt["isActionableCandidate"],
                    linked_task_id=evt["linkedTaskId"],
                    color_hex=evt["colorHex"],
                    is_read_only=evt["isReadOnly"],
                    updated_at_millis=evt["updatedAtMillis"],
                )
            )
        account.last_synced_at = now_dt
        account.updated_at = now_dt
        await session.flush()

    return CalendarIcsSyncResponse(
        account_id=account_id,
        event_count=len(parsed_events),
        last_synced_at=now_dt,
    )


@router.get("/events", response_model=CalendarEventsResponse)
async def list_unified_events(
    start_millis: int | None = Query(default=None, alias="startMillis", ge=0, le=MAX_INT64),
    end_millis: int | None = Query(default=None, alias="endMillis", ge=0, le=MAX_INT64),
    include_declined: bool = Query(default=False, alias="includeDeclined"),
    principal: Principal = Depends(get_current_principal),
    session: AsyncSession = Depends(get_session),
) -> CalendarEventsResponse:
    now_dt = utc_now()
    if start_millis is None:
        start_millis = int((now_dt - timedelta(days=7)).timestamp() * 1000)
    if end_millis is None:
        end_millis = int((now_dt + timedelta(days=30)).timestamp() * 1000)

    async with session.begin():
        acc_result = await session.execute(
            select(ExternalCalendarAccountModel).where(
                ExternalCalendarAccountModel.user_id == principal.user_id,
                ExternalCalendarAccountModel.is_enabled.is_(True),
            )
        )
        accounts = list(acc_result.scalars().all())
        accounts_by_id = {a.id: _account_to_dict(a) for a in accounts}
        if not accounts_by_id:
            return CalendarEventsResponse(
                events=[],
                duplicates_cancelled=0,
                duplicate_groups=[],
                conflicts=[],
            )

        evt_result = await session.execute(
            select(ExternalCalendarEventModel)
            .where(
                ExternalCalendarEventModel.user_id == principal.user_id,
                ExternalCalendarEventModel.account_id.in_(accounts_by_id.keys()),
                ExternalCalendarEventModel.end_millis >= start_millis,
                ExternalCalendarEventModel.start_millis <= end_millis,
            )
            .order_by(ExternalCalendarEventModel.start_millis.asc())
        )
        event_dicts = [_event_model_to_dict(e) for e in evt_result.scalars().all()]

    dedup = deduplicate_events(event_dicts, accounts_by_id)
    merged = dedup["merged_events"]
    if not include_declined:
        visible_events = [
            m
            for m in merged
            if str(m["primary"].get("responseStatus", "NONE")).upper() != "DECLINED"
        ]
    else:
        visible_events = merged
    conflicts = detect_conflicts(merged, include_declined=include_declined)

    return CalendarEventsResponse(
        events=visible_events,
        duplicates_cancelled=dedup["suppressed_count"],
        duplicate_groups=dedup["duplicate_groups"],
        conflicts=conflicts,
    )
