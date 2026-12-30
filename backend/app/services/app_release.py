"""Release manifest fetching for the in-app updater.

The rolling release workflow publishes version.json next to nyx-release.apk. The phone asks
``GET /v1/app/latest`` for it instead of talking to GitHub itself, so the published location
stays a server-side detail and one cached fetch serves every client.

Nothing here raises: an unreachable or malformed manifest degrades to the configured download
link with ``version_code`` 0, which the client reads as "no update information".
"""

from __future__ import annotations

import logging
import time
from collections.abc import Awaitable, Callable
from dataclasses import dataclass

import httpx
from pydantic import ValidationError

from app.config import Settings
from app.schemas import AppReleaseManifest

logger = logging.getLogger("nyx.app_release")

MANIFEST_TIMEOUT_SECONDS = 10.0

ManifestFetcher = Callable[[str], Awaitable[AppReleaseManifest | None]]


async def fetch_manifest(url: str) -> AppReleaseManifest | None:
    """Downloads and validates the published manifest, or returns None."""
    if not url:
        return None
    try:
        async with httpx.AsyncClient(
            timeout=MANIFEST_TIMEOUT_SECONDS, follow_redirects=True
        ) as client:
            response = await client.get(url)
        if response.status_code != 200:
            logger.warning(
                "Release manifest returned HTTP %s",
                response.status_code,
                extra={"event": "app_release_manifest_status"},
            )
            return None
        return AppReleaseManifest.model_validate(response.json())
    except (httpx.HTTPError, ValueError, TypeError, ValidationError):
        # A bad or unreachable manifest must never take the endpoint or a deploy down.
        logger.warning(
            "Release manifest unavailable",
            extra={"event": "app_release_manifest_error"},
        )
        return None


@dataclass
class AppReleaseCache:
    """Last successfully fetched manifest plus the wall-clock time it arrived.

    Keyed on `time.time()`, not `time.monotonic()`: Railway runs this service serverless, and a
    suspended-then-resumed container can leave CLOCK_MONOTONIC barely advanced, so `now -
    fetched_at` never reached the TTL and the endpoint served its first-ever manifest forever.
    """

    manifest: AppReleaseManifest | None = None
    fetched_at: float = 0.0

    def is_stale(self, ttl_seconds: int, now: float) -> bool:
        if self.manifest is None:
            return True
        return (now - self.fetched_at) >= ttl_seconds

    def store(self, manifest: AppReleaseManifest, now: float) -> None:
        self.manifest = manifest
        self.fetched_at = now


async def resolve_manifest(
    settings: Settings,
    cache: AppReleaseCache,
    fetcher: ManifestFetcher,
    *,
    now: float | None = None,
) -> AppReleaseManifest | None:
    """Returns the freshest manifest available, preferring a cached one over no answer."""
    current = time.time() if now is None else now
    if not cache.is_stale(settings.app_release_cache_seconds, current):
        return cache.manifest
    if not settings.app_release_manifest_url:
        # No manifest configured: nothing to fetch, and the caller falls back to the APK link.
        return cache.manifest
    latest = await fetcher(settings.app_release_manifest_url)
    if latest is not None:
        cache.store(latest, current)
        return latest
    # Keep serving the last good manifest rather than downgrading a working client to "unknown".
    return cache.manifest
