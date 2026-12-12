import os

# app.main creates the Uvicorn application at import time. These are test-only values.
os.environ.setdefault("DATABASE_URL", "sqlite+aiosqlite:///./daycraft-import.db")
os.environ.setdefault("JWT_SECRET", "test-import-secret-with-at-least-32-bytes")
os.environ.setdefault("GOOGLE_CLIENT_IDS", "test-client-id")

import time
from collections.abc import AsyncIterator
from typing import Any

import jwt
import pytest
import pytest_asyncio
from httpx import ASGITransport, AsyncClient

from app.config import Settings
from app.database import Base
from app.main import create_app
from app.security import google_id_token

TEST_JWT_SECRET = "test-application-secret-with-at-least-32-bytes"
GOOGLE_SIGNING_KEY = "local-test-google-signing-key-not-for-production"
GOOGLE_CLIENT_ID = "test-client-id"


@pytest.fixture(autouse=True)
def mock_google_verification(monkeypatch: pytest.MonkeyPatch) -> None:
    """Verify local test signatures at the same Google library boundary used in prod."""

    def verify(
        raw: str,
        request: Any,
        audience: list[str],
    ) -> dict[str, Any]:
        assert request is not None
        assert audience == [GOOGLE_CLIENT_ID]
        return jwt.decode(
            raw,
            GOOGLE_SIGNING_KEY,
            algorithms=["HS256"],
            audience=audience,
            options={"require": ["sub", "exp", "iat", "aud", "iss"]},
        )

    monkeypatch.setattr(google_id_token, "verify_oauth2_token", verify)


@pytest_asyncio.fixture
async def app(tmp_path) -> AsyncIterator:
    settings = Settings(
        environment="test",
        database_url=f"sqlite+aiosqlite:///{tmp_path / 'daycraft-test.db'}",
        jwt_secret=TEST_JWT_SECRET,
        google_client_ids=GOOGLE_CLIENT_ID,
        access_token_minutes=30,
        refresh_token_days=30,
    )
    application = create_app(settings)
    async with application.state.database.engine.begin() as connection:
        await connection.run_sync(Base.metadata.create_all)
    yield application
    await application.state.database.dispose()


@pytest_asyncio.fixture
async def client(app) -> AsyncIterator[AsyncClient]:
    transport = ASGITransport(app=app)
    async with AsyncClient(transport=transport, base_url="http://test") as test_client:
        yield test_client


def signed_google_token(
    sub: str = "google-subject-1",
    *,
    email: str = "person@example.com",
    audience: str = GOOGLE_CLIENT_ID,
    issuer: str = "https://accounts.google.com",
    expires_in: int = 300,
    name: str | None = "Daycraft User",
    picture: str | None = "https://example.com/avatar.png",
) -> str:
    now = int(time.time())
    claims = {
        "iss": issuer,
        "aud": audience,
        "sub": sub,
        "iat": now,
        "exp": now + expires_in,
        "email": email,
        "email_verified": True,
    }
    if name is not None:
        claims["name"] = name
    if picture is not None:
        claims["picture"] = picture
    return jwt.encode(
        claims,
        GOOGLE_SIGNING_KEY,
        algorithm="HS256",
        headers={"kid": "local-test-key"},
    )


async def login(client: AsyncClient, sub: str = "google-subject-1") -> dict[str, Any]:
    response = await client.post(
        "/v1/auth/google",
        json={"idToken": signed_google_token(sub=sub, email=f"{sub}@example.com")},
    )
    assert response.status_code == 200, response.text
    return response.json()


def bearer(tokens: dict[str, Any]) -> dict[str, str]:
    return {"Authorization": f"Bearer {tokens['accessToken']}"}


def change(
    entity_id: str,
    *,
    base_version: int = 0,
    payload: dict[str, Any] | None = None,
    deleted: bool = False,
    updated_at_millis: int = 1_700_000_000_000,
) -> dict[str, Any]:
    return {
        "entityType": "tasks",
        "entityId": entity_id,
        "baseVersion": base_version,
        "updatedAtMillis": updated_at_millis,
        "deleted": deleted,
        "payload": payload if payload is not None else {"title": entity_id, "done": False},
    }


async def push(
    client: AsyncClient,
    tokens: dict[str, Any],
    changes: list[dict[str, Any]],
    *,
    client_id: str = "test-android",
):
    return await client.post(
        "/v1/sync/push",
        headers=bearer(tokens),
        json={"clientId": client_id, "changes": changes},
    )
