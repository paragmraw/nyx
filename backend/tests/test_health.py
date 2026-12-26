import logging

import pytest
from httpx import AsyncClient
from sqlalchemy.exc import OperationalError

try:
    from asyncpg import InterfaceError as AsyncpgInterfaceError
    from asyncpg import PostgresConnectionError as AsyncpgPostgresConnectionError
except ImportError:  # pragma: no cover - optional in SQLite-only environments
    AsyncpgInterfaceError = None
    AsyncpgPostgresConnectionError = None


def _failing_sessions(exc: BaseException):
    class _FailingSessionContext:
        async def __aenter__(self):
            raise exc

        async def __aexit__(self, exc_type, exc_val, exc_tb):
            return False

    return _FailingSessionContext


def _db_unavailable_cases() -> list[BaseException]:
    cases: list[BaseException] = [
        TimeoutError("connect timed out"),
        OSError("connection refused"),
        OperationalError("SELECT 1", {}, Exception("postgresql://secret:pass@db/nyx")),
    ]
    if AsyncpgPostgresConnectionError is not None:
        cases.append(AsyncpgPostgresConnectionError("connection reset"))
    if AsyncpgInterfaceError is not None:
        cases.append(AsyncpgInterfaceError("connection is closed"))
    return cases


@pytest.mark.asyncio
async def test_liveness_is_database_free(client: AsyncClient) -> None:
    response = await client.get("/health/live")

    assert response.status_code == 200
    assert response.json() == {"status": "ok"}


@pytest.mark.asyncio
async def test_readiness_reports_database(client: AsyncClient) -> None:
    response = await client.get("/health")

    assert response.status_code == 200
    assert response.json() == {"status": "ok", "database": "ready"}


@pytest.mark.asyncio
@pytest.mark.parametrize("error", _db_unavailable_cases())
async def test_database_error_returns_503_on_api_route(
    app,
    client: AsyncClient,
    monkeypatch: pytest.MonkeyPatch,
    caplog: pytest.LogCaptureFixture,
    error: BaseException,
) -> None:
    monkeypatch.setattr(app.state.database, "sessions", _failing_sessions(error))

    with caplog.at_level(logging.WARNING, logger="nyx.database"):
        response = await client.post(
            "/v1/auth/refresh",
            json={"refreshToken": "not-a-real-token"},
        )

    assert response.status_code == 503
    assert response.json() == {"detail": "database_unavailable"}
    assert "secret" not in response.text
    assert any(getattr(record, "event", None) == "database_unavailable" for record in caplog.records)
    assert all("secret" not in record.getMessage() for record in caplog.records)


@pytest.mark.asyncio
@pytest.mark.parametrize(
    "error",
    [
        TimeoutError("connect timed out"),
        OperationalError("SELECT 1", {}, Exception("db down")),
    ],
)
async def test_readiness_returns_503_degraded_when_database_unavailable(
    app,
    client: AsyncClient,
    monkeypatch: pytest.MonkeyPatch,
    error: BaseException,
) -> None:
    monkeypatch.setattr(app.state.database, "sessions", _failing_sessions(error))

    response = await client.get("/health")

    assert response.status_code == 503
    assert response.json() == {"status": "degraded", "database": "unavailable"}
