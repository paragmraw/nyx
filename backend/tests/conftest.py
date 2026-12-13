import os

# app.main creates the Uvicorn application at import time. These are test-only values.
os.environ.setdefault("DATABASE_URL", "sqlite+aiosqlite:///./nyx-import.db")
os.environ.setdefault("JWT_SECRET", "test-import-secret-with-at-least-32-bytes")

from collections.abc import AsyncIterator
from typing import Any

import pytest_asyncio
from httpx import ASGITransport, AsyncClient

from app.config import Settings
from app.database import Base
from app.main import create_app

TEST_JWT_SECRET = "test-application-secret-with-at-least-32-bytes"
DEFAULT_PASSWORD = "correct horse battery"


@pytest_asyncio.fixture
async def app(tmp_path) -> AsyncIterator:
    settings = Settings(
        environment="test",
        database_url=f"sqlite+aiosqlite:///{tmp_path / 'nyx-test.db'}",
        jwt_secret=TEST_JWT_SECRET,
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


async def register(
    client: AsyncClient,
    username: str = "test-user",
    password: str = DEFAULT_PASSWORD,
) -> Any:
    return await client.post(
        "/v1/auth/register",
        json={"username": username, "password": password},
    )


async def login(
    client: AsyncClient,
    username: str = "test-user",
    password: str = DEFAULT_PASSWORD,
) -> dict[str, Any]:
    """Creates the account when it does not exist yet, then signs in.

    Repeated logins for the same username are used by the logout-family tests, so an existing
    account (409) is expected rather than a failure.
    """
    created = await register(client, username, password)
    assert created.status_code in (201, 409), created.text
    response = await client.post(
        "/v1/auth/login",
        json={"username": username, "password": password},
    )
    assert response.status_code == 200, response.text
    return response.json()


async def sign_in(
    client: AsyncClient,
    username: str = "test-user",
    password: str = DEFAULT_PASSWORD,
) -> dict[str, Any]:
    """Signs in to an already registered account, for tests that count issued tokens."""
    response = await client.post(
        "/v1/auth/login",
        json={"username": username, "password": password},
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
