"""Public endpoints the Android client uses to update itself without an APK hand-off.

Both routes are unauthenticated, exactly like ``GET /download``: the app has to be able to ask
"is there a newer build?" before it can sign in. Neither reads the database, so they keep
working while PostgreSQL is unavailable.
"""

from __future__ import annotations

from fastapi import APIRouter, Request
from fastapi.responses import JSONResponse

from app.config import Settings
from app.schemas import AppConfigResponse, AppReleaseResponse
from app.services.app_release import AppReleaseCache, ManifestFetcher, resolve_manifest

router = APIRouter(prefix="/v1/app", tags=["app-release"])

# No per-route Cache-Control here: SecurityAndBodyLimitMiddleware stamps `no-store` on every
# response, which would silently overwrite it. Caching happens server-side instead, in
# AppReleaseCache, so a fleet of devices still costs one GitHub fetch per TTL window.


@router.get("/latest", response_model=AppReleaseResponse)
async def latest_release(request: Request) -> JSONResponse:
    settings: Settings = request.app.state.settings
    cache: AppReleaseCache = request.app.state.app_release_cache
    fetcher: ManifestFetcher = request.app.state.app_release_fetcher

    manifest = await resolve_manifest(settings, cache, fetcher)

    if manifest is None:
        # Nothing published yet, or GitHub is unreachable. Still hand back a usable link so the
        # client can offer a manual install; versionCode 0 means "unknown" and the app treats it
        # as "no update to offer" rather than as a downgrade.
        payload = AppReleaseResponse(
            channel=settings.app_update_channel,
            download_url=settings.apk_download_url,
        )
    else:
        payload = AppReleaseResponse(
            channel=settings.app_update_channel,
            version_code=manifest.version_code,
            version_name=manifest.version_name,
            download_url=manifest.download_url or settings.apk_download_url,
            sha256=manifest.sha256,
            size_bytes=manifest.size_bytes,
            commit=manifest.commit,
            built_at=manifest.built_at,
        )

    return JSONResponse(content=payload.model_dump(by_alias=True))


@router.get("/config", response_model=AppConfigResponse)
async def app_config(request: Request) -> JSONResponse:
    payload: AppConfigResponse = request.app.state.app_config
    return JSONResponse(content=payload.model_dump(by_alias=True))
