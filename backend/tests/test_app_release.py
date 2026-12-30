import json
import time

import pytest
from httpx import AsyncClient
from pydantic import ValidationError

from app.config import Settings
from app.database import Base
from app.main import create_app
from app.remote_config import load_app_config
from app.schemas import AppReleaseManifest
from tests.conftest import TEST_JWT_SECRET

DEFAULT_APK_URL = "https://github.com/paragmraw/nyx/releases/latest/download/nyx-release.apk"
MANIFEST_URL = "https://github.com/paragmraw/nyx/releases/download/rolling-main/version.json"

SAMPLE_MANIFEST = AppReleaseManifest(
    version_code=48,
    version_name="1.0.48",
    download_url="https://github.com/paragmraw/nyx/releases/download/rolling-main/nyx-release.apk",
    sha256="a" * 64,
    size_bytes=12_345_678,
    commit="deadbee",
    built_at="2026-01-01T00:00:00Z",
)

# Ageing the cache by a fixed offset instead of zeroing it: AppReleaseCache is keyed on
# time.time(), and a zero timestamp only looks stale if the wall clock is past the TTL.
STALE_BY_SECONDS = 10_000


def recording_fetcher(result, calls: list[str]):
    """Returns a fetcher that records each URL it is asked for."""

    async def fetcher(url: str):
        calls.append(url)
        return result

    return fetcher


@pytest.mark.asyncio
async def test_latest_release_serves_manifest_fields(app, client: AsyncClient) -> None:
    app.state.app_release_fetcher = recording_fetcher(SAMPLE_MANIFEST, [])

    response = await client.get("/v1/app/latest")

    assert response.status_code == 200
    body = response.json()
    assert body["channel"] == "main"
    assert body["versionCode"] == 48
    assert body["versionName"] == "1.0.48"
    assert body["downloadUrl"] == SAMPLE_MANIFEST.download_url
    assert body["sha256"] == "a" * 64
    assert body["sizeBytes"] == 12_345_678
    assert body["commit"] == "deadbee"
    assert body["builtAt"] == "2026-01-01T00:00:00Z"
    # SecurityAndBodyLimitMiddleware stamps no-store on every response; the shared caching that
    # keeps a fleet of devices off GitHub lives in AppReleaseCache, not in a client cache header.
    assert response.headers["cache-control"] == "no-store"


@pytest.mark.asyncio
async def test_latest_release_is_public(app, client: AsyncClient) -> None:
    """The updater has to work before sign-in, so the endpoint must not require a token."""
    app.state.app_release_fetcher = recording_fetcher(SAMPLE_MANIFEST, [])

    response = await client.get("/v1/app/latest", headers={})

    assert response.status_code == 200


@pytest.mark.asyncio
async def test_latest_release_caches_within_ttl(app, client: AsyncClient) -> None:
    calls: list[str] = []
    app.state.app_release_fetcher = recording_fetcher(SAMPLE_MANIFEST, calls)

    await client.get("/v1/app/latest")
    await client.get("/v1/app/latest")
    await client.get("/v1/app/latest")

    assert calls == [MANIFEST_URL]


@pytest.mark.asyncio
async def test_release_cache_timestamp_is_wall_clock(app, client: AsyncClient) -> None:
    """Regression: fetched_at was time.monotonic().

    Railway runs this service serverless, and a suspended-then-resumed container can leave
    CLOCK_MONOTONIC barely advanced — the TTL never elapsed and /v1/app/latest served its
    first-ever manifest while newer releases piled up behind it.
    """
    app.state.app_release_fetcher = recording_fetcher(SAMPLE_MANIFEST, [])

    await client.get("/v1/app/latest")

    assert app.state.app_release_cache.fetched_at == pytest.approx(time.time(), abs=60)


@pytest.mark.asyncio
async def test_latest_release_refetches_once_cache_is_stale(app, client: AsyncClient) -> None:
    calls: list[str] = []
    app.state.app_release_fetcher = recording_fetcher(SAMPLE_MANIFEST, calls)

    await client.get("/v1/app/latest")
    app.state.app_release_cache.fetched_at = time.time() - STALE_BY_SECONDS
    await client.get("/v1/app/latest")

    assert len(calls) == 2


@pytest.mark.asyncio
async def test_latest_release_falls_back_when_manifest_unavailable(app, client: AsyncClient) -> None:
    app.state.app_release_fetcher = recording_fetcher(None, [])

    response = await client.get("/v1/app/latest")

    assert response.status_code == 200
    body = response.json()
    # versionCode 0 is the "unknown" sentinel: the client must not treat this as a downgrade.
    assert body["versionCode"] == 0
    assert body["versionName"] == ""
    assert body["downloadUrl"] == DEFAULT_APK_URL
    assert body["channel"] == "main"


@pytest.mark.asyncio
async def test_latest_release_keeps_last_good_manifest_when_a_later_fetch_fails(
    app, client: AsyncClient
) -> None:
    app.state.app_release_fetcher = recording_fetcher(SAMPLE_MANIFEST, [])
    await client.get("/v1/app/latest")

    app.state.app_release_cache.fetched_at = time.time() - STALE_BY_SECONDS
    app.state.app_release_fetcher = recording_fetcher(None, [])

    response = await client.get("/v1/app/latest")

    # Degrading a working client to "unknown" because GitHub blipped would hide a real update.
    assert response.json()["versionCode"] == 48


@pytest.mark.asyncio
async def test_latest_release_falls_back_to_apk_url_when_manifest_omits_it(
    app, client: AsyncClient
) -> None:
    app.state.app_release_fetcher = recording_fetcher(
        AppReleaseManifest(version_code=9, version_name="1.0.9"), []
    )

    response = await client.get("/v1/app/latest")

    assert response.json()["downloadUrl"] == DEFAULT_APK_URL


@pytest.mark.asyncio
async def test_latest_release_blank_manifest_url_never_calls_the_fetcher(
    tmp_path, client: AsyncClient
) -> None:
    calls: list[str] = []
    settings = Settings(
        environment="test",
        database_url=f"sqlite+aiosqlite:///{tmp_path / 'no-manifest.db'}",
        jwt_secret=TEST_JWT_SECRET,
        app_release_manifest_url="",
    )
    app = create_app(settings)
    app.state.app_release_fetcher = recording_fetcher(SAMPLE_MANIFEST, calls)
    async with app.state.database.engine.begin() as connection:
        await connection.run_sync(Base.metadata.create_all)
    try:
        from httpx import ASGITransport

        async with AsyncClient(transport=ASGITransport(app=app), base_url="https://test") as c:
            response = await c.get("/v1/app/latest")
        assert calls == []
        assert response.json()["versionCode"] == 0
    finally:
        await app.state.database.dispose()


@pytest.mark.asyncio
async def test_app_config_serves_the_committed_file(client: AsyncClient) -> None:
    expected = load_app_config()

    response = await client.get("/v1/app/config")

    assert response.status_code == 200
    body = response.json()
    # Compared against the file, not against today's numbers: app_config.json exists to be edited
    # and pushed, so pinning a value here fails every deliberate bump for no reason.
    assert body["configVersion"] == expected.config_version
    assert body["flags"] == expected.flags
    assert body["values"] == expected.values
    assert body["configVersion"] >= 1


def test_remote_config_missing_file_degrades_to_defaults(tmp_path) -> None:
    config = load_app_config(tmp_path / "does-not-exist.json")

    assert config.config_version == 0
    assert config.flags == {}
    assert config.values == {}


def test_remote_config_reads_camel_case_keys(tmp_path) -> None:
    path = tmp_path / "app_config.json"
    path.write_text(
        json.dumps({"configVersion": 7, "flags": {"beta": True}, "values": {"n": 3}}),
        encoding="utf-8",
    )

    config = load_app_config(path)

    assert config.config_version == 7
    assert config.flags == {"beta": True}
    assert config.values == {"n": 3}


@pytest.mark.parametrize(
    "bad_url",
    ["http://example.com/version.json", "not-a-url", "https://"],
)
def test_release_manifest_url_must_be_https(bad_url: str) -> None:
    with pytest.raises(ValidationError):
        Settings(
            environment="test",
            database_url="sqlite+aiosqlite:///:memory:",
            jwt_secret=TEST_JWT_SECRET,
            app_release_manifest_url=bad_url,
        )


def test_release_cache_seconds_bounds_are_enforced() -> None:
    with pytest.raises(ValidationError):
        Settings(
            environment="test",
            database_url="sqlite+aiosqlite:///:memory:",
            jwt_secret=TEST_JWT_SECRET,
            app_release_cache_seconds=1,
        )
