import pytest
from httpx import ASGITransport, AsyncClient
from pydantic import ValidationError

from app.config import Settings
from app.database import Base
from app.main import create_app
from tests.conftest import TEST_JWT_SECRET

DEFAULT_APK_URL = "https://github.com/paragmraw/nyx/releases/latest/download/nyx-release.apk"


@pytest.mark.asyncio
async def test_download_get_redirects_to_default_latest_apk(client: AsyncClient) -> None:
    response = await client.get("/download", follow_redirects=False)

    assert response.status_code == 302
    assert response.headers["location"] == DEFAULT_APK_URL
    assert response.headers["cache-control"] == "no-store"


@pytest.mark.asyncio
async def test_download_head_redirects_to_default_latest_apk(client: AsyncClient) -> None:
    response = await client.head("/download", follow_redirects=False)

    assert response.status_code == 302
    assert response.headers["location"] == DEFAULT_APK_URL


@pytest.mark.asyncio
async def test_download_custom_url_override(tmp_path) -> None:
    custom_url = "https://downloads.example.com/nyx-v2.apk"
    settings = Settings(
        environment="test",
        database_url=f"sqlite+aiosqlite:///{tmp_path / 'download-custom.db'}",
        jwt_secret=TEST_JWT_SECRET,
        apk_download_url=custom_url,
    )
    app = create_app(settings)
    async with app.state.database.engine.begin() as conn:
        await conn.run_sync(Base.metadata.create_all)
    try:
        async with AsyncClient(
            transport=ASGITransport(app=app),
            base_url="https://test",
        ) as custom_client:
            response = await custom_client.get("/download", follow_redirects=False)
            assert response.status_code == 302
            assert response.headers["location"] == custom_url
    finally:
        await app.state.database.dispose()


@pytest.mark.asyncio
async def test_download_blank_url_returns_503(tmp_path) -> None:
    settings = Settings(
        environment="test",
        database_url=f"sqlite+aiosqlite:///{tmp_path / 'download-disabled.db'}",
        jwt_secret=TEST_JWT_SECRET,
        apk_download_url="",
    )
    app = create_app(settings)
    async with app.state.database.engine.begin() as conn:
        await conn.run_sync(Base.metadata.create_all)
    try:
        async with AsyncClient(
            transport=ASGITransport(app=app),
            base_url="https://test",
        ) as custom_client:
            response = await custom_client.get("/download", follow_redirects=False)
            assert response.status_code == 503
            assert response.json() == {"detail": "download_not_configured"}
    finally:
        await app.state.database.dispose()


@pytest.mark.parametrize(
    "bad_url",
    [
        "http://example.com/app.apk",
        "javascript:alert(1)",
        "https://",
        "not-a-url",
    ],
)
def test_invalid_apk_download_url_is_rejected(bad_url: str) -> None:
    with pytest.raises(ValidationError):
        Settings(
            environment="test",
            database_url="sqlite+aiosqlite:///:memory:",
            jwt_secret=TEST_JWT_SECRET,
            apk_download_url=bad_url,
        )
