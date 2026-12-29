"""Shared, database-backed rate limiting for the public authentication surface.

The original limiter lived in ``app.state``: it reset on every deploy, was per-process (so every
replica got its own budget) and protected only two pairing routes. Anonymous traffic to
``/v1/auth/passkeys/*`` and ``/v1/auth/pairing/create`` could still create unbounded rows in
``webauthn_challenges`` / ``device_pairing_requests``.

Counters live in the ``auth_rate_limits`` table, keyed by ``<bucket>:<client ip>``, so a limit is
shared across replicas and survives restarts.
"""

from __future__ import annotations

from datetime import datetime, timedelta, timezone

from fastapi import HTTPException, Request, status
from sqlalchemy.ext.asyncio import AsyncSession

from app.models import AuthRateLimit, utc_now


def _aware(value: datetime) -> datetime:
    """SQLite round-trips timestamps as naive datetimes; treat them as UTC."""
    return value.replace(tzinfo=timezone.utc) if value.tzinfo is None else value


def client_ip(request: Request) -> str:
    """Best-effort client address.

    Railway terminates TLS in front of the app, so ``request.client.host`` is the proxy. The first
    ``X-Forwarded-For`` hop is the real client; ``X-Real-IP`` is the fallback some proxies send.
    """
    forwarded = request.headers.get("x-forwarded-for")
    if forwarded:
        first = forwarded.split(",")[0].strip()
        if first:
            return first[:64]
    real_ip = request.headers.get("x-real-ip")
    if real_ip and real_ip.strip():
        return real_ip.strip()[:64]
    client = request.client
    return client.host if client is not None and client.host else "unknown"


async def enforce_rate_limit(
    request: Request,
    *,
    bucket: str,
    limit: int,
    window_seconds: int = 60,
) -> None:
    """Counts one hit for ``bucket`` from this client IP, raising 429 once past ``limit``.

    The increment is committed in its own short transaction before the endpoint runs, so a later
    rollback in the endpoint cannot erase the evidence of the attempt.
    """
    key = f"{bucket}:{client_ip(request)}"
    now = utc_now()
    window_start = now - timedelta(seconds=window_seconds)
    attempts = 0
    async with request.app.state.database.sessions() as session:
        async with session.begin():
            row = await session.get(AuthRateLimit, key, with_for_update=True)
            if row is None:
                session.add(AuthRateLimit(key=key, window_started_at=now, attempts=1))
                attempts = 1
            elif _aware(row.window_started_at) <= window_start:
                row.window_started_at = now
                row.attempts = 1
                attempts = 1
            else:
                row.attempts = row.attempts + 1
                attempts = row.attempts
    if attempts > limit:
        raise HTTPException(
            status_code=status.HTTP_429_TOO_MANY_REQUESTS,
            detail="rate_limited",
            headers={"Retry-After": str(window_seconds)},
        )


async def reset_rate_limit(session: AsyncSession, *, bucket: str, ip: str) -> None:
    """Clears a bucket, used after a successful sign-in so a good login does not stay throttled."""
    key = f"{bucket}:{ip}"
    row = await session.get(AuthRateLimit, key)
    if row is not None:
        await session.delete(row)
