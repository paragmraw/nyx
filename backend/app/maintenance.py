"""Periodic cleanup of ephemeral auth rows.

``device_pairing_requests``, ``webauthn_challenges``, ``refresh_tokens`` and ``auth_rate_limits``
are created per request and were never deleted; an anonymous flood grew them without bound.
"""

from __future__ import annotations

import logging
from datetime import datetime, timedelta, timezone

from sqlalchemy import or_, delete

from app.database import Database
from app.models import (
    AuthRateLimit,
    DevicePairingRequest,
    RefreshToken,
    WebAuthnChallenge,
)

logger = logging.getLogger("nyx.maintenance")

_TERMINAL_PAIRING_STATUSES = ("consumed", "expired", "cancelled")


def _utc(value: datetime | None = None) -> datetime:
    value = value or datetime.now(timezone.utc)
    return value.replace(tzinfo=timezone.utc) if value.tzinfo is None else value


async def prune_ephemeral_auth_rows(
    database: Database,
    now: datetime | None = None,
    *,
    grace_seconds: int = 3_600,
    terminal_retention_seconds: int = 86_400,
) -> dict[str, int]:
    """Deletes expired auth artefacts. Returns the number of rows removed per table."""
    now = _utc(now)
    expired_before = now - timedelta(seconds=grace_seconds)
    terminal_before = now - timedelta(seconds=terminal_retention_seconds)
    counts: dict[str, int] = {}

    async with database.sessions() as session:
        async with session.begin():
            pairings = await session.execute(
                delete(DevicePairingRequest).where(
                    or_(
                        DevicePairingRequest.expires_at < expired_before,
                        (
                            DevicePairingRequest.status.in_(_TERMINAL_PAIRING_STATUSES)
                            & (DevicePairingRequest.created_at < terminal_before)
                        ),
                    )
                )
            )
            counts["device_pairing_requests"] = pairings.rowcount or 0

            challenges = await session.execute(
                delete(WebAuthnChallenge).where(WebAuthnChallenge.expires_at < expired_before)
            )
            counts["webauthn_challenges"] = challenges.rowcount or 0

            tokens = await session.execute(
                delete(RefreshToken).where(RefreshToken.expires_at < expired_before)
            )
            counts["refresh_tokens"] = tokens.rowcount or 0

            limits = await session.execute(
                delete(AuthRateLimit).where(AuthRateLimit.window_started_at < expired_before)
            )
            counts["auth_rate_limits"] = limits.rowcount or 0

    pruned = {table: count for table, count in counts.items() if count}
    if pruned:
        logger.info("Pruned ephemeral auth rows", extra={"event": "auth_prune", **pruned})
    return counts
