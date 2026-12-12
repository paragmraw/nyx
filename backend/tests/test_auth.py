import hashlib

import pytest
from google.auth.exceptions import GoogleAuthError
from httpx import AsyncClient
from pydantic import ValidationError
from sqlalchemy import select

from app.config import Settings
from app.models import RefreshToken
from app.security import google_id_token
from tests.conftest import (
    TEST_JWT_SECRET,
    bearer,
    login,
    signed_google_token,
)


@pytest.mark.asyncio
async def test_health_is_public_and_has_security_headers(client: AsyncClient) -> None:
    response = await client.get("/health")
    assert response.status_code == 200
    assert response.json() == {"status": "ok", "database": "ready"}
    assert response.headers["x-content-type-options"] == "nosniff"
    assert response.headers["x-frame-options"] == "DENY"
    assert response.headers["cache-control"] == "no-store"


@pytest.mark.asyncio
async def test_google_login_persists_by_subject_and_returns_camel_case(
    client: AsyncClient,
) -> None:
    raw = signed_google_token()
    first = await client.post("/v1/auth/google", json={"idToken": raw})
    assert first.status_code == 200, first.text
    body = first.json()
    assert set(body) == {"accessToken", "refreshToken", "tokenType", "expiresIn", "user"}
    assert body["tokenType"] == "bearer"
    assert body["expiresIn"] == 1800
    assert body["user"] == {
        "id": body["user"]["id"],
        "email": "person@example.com",
        "displayName": "Daycraft User",
        "avatarUrl": "https://example.com/avatar.png",
    }

    second = await client.post("/v1/auth/google", json={"idToken": raw})
    assert second.status_code == 200
    assert second.json()["user"]["id"] == body["user"]["id"]


@pytest.mark.asyncio
async def test_google_profile_absence_uses_android_compatible_defaults(
    client: AsyncClient,
) -> None:
    response = await client.post(
        "/v1/auth/google",
        json={"idToken": signed_google_token(name=None, picture=None)},
    )
    assert response.status_code == 200
    assert response.json()["user"]["displayName"] == ""
    assert response.json()["user"]["avatarUrl"] is None


@pytest.mark.asyncio
async def test_google_audience_issuer_and_configuration_fail_safely(
    client: AsyncClient,
    app,
) -> None:
    wrong_audience = await client.post(
        "/v1/auth/google",
        json={"idToken": signed_google_token(audience="some-other-client")},
    )
    assert wrong_audience.status_code == 401
    assert wrong_audience.json() == {"detail": "invalid_google_token"}

    wrong_issuer = await client.post(
        "/v1/auth/google",
        json={"idToken": signed_google_token(issuer="https://attacker.invalid")},
    )
    assert wrong_issuer.status_code == 401

    expired = await client.post(
        "/v1/auth/google",
        json={"idToken": signed_google_token(expires_in=-10)},
    )
    assert expired.status_code == 401

    settings = app.state.settings
    settings.google_client_ids = ""
    settings.__dict__.pop("google_client_id_list", None)
    missing_config = await client.post(
        "/v1/auth/google",
        json={"idToken": signed_google_token()},
    )
    assert missing_config.status_code == 503
    assert missing_config.json() == {"detail": "google_auth_not_configured"}


@pytest.mark.asyncio
async def test_google_library_auth_errors_return_401(
    client: AsyncClient,
    monkeypatch: pytest.MonkeyPatch,
) -> None:
    def reject_token(*args, **kwargs) -> None:
        raise GoogleAuthError("wrong issuer")

    monkeypatch.setattr(google_id_token, "verify_oauth2_token", reject_token)
    response = await client.post(
        "/v1/auth/google",
        json={"idToken": signed_google_token()},
    )
    assert response.status_code == 401
    assert response.json() == {"detail": "invalid_google_token"}


@pytest.mark.asyncio
async def test_refresh_rotation_detects_reuse_and_revokes_family(
    client: AsyncClient,
    app,
) -> None:
    original = await login(client)
    rotated_response = await client.post(
        "/v1/auth/refresh",
        json={"refreshToken": original["refreshToken"]},
    )
    assert rotated_response.status_code == 200, rotated_response.text
    rotated = rotated_response.json()
    assert rotated["refreshToken"] != original["refreshToken"]
    assert rotated["user"]["id"] == original["user"]["id"]

    async with app.state.database.sessions() as session:
        rows = list((await session.execute(select(RefreshToken))).scalars())
        assert len(rows) == 2
        assert rows[0].family_id == rows[1].family_id
        assert all(row.token_hash == hashlib.sha256(
            (original if index == 0 else rotated)["refreshToken"].encode()
        ).hexdigest() for index, row in enumerate(rows))
        assert original["refreshToken"] not in repr(rows)
        assert rotated["refreshToken"] not in repr(rows)

    reuse = await client.post(
        "/v1/auth/refresh",
        json={"refreshToken": original["refreshToken"]},
    )
    assert reuse.status_code == 401

    # Reusing the old token revoked the newly rotated token too.
    revoked_latest = await client.post(
        "/v1/auth/refresh",
        json={"refreshToken": rotated["refreshToken"]},
    )
    assert revoked_latest.status_code == 401


@pytest.mark.asyncio
async def test_access_auth_rejects_missing_malformed_and_refresh_tokens(
    client: AsyncClient,
) -> None:
    missing = await client.get("/v1/sync/pull")
    assert missing.status_code == 401
    assert missing.headers["www-authenticate"] == "Bearer"

    malformed = await client.get(
        "/v1/sync/pull", headers={"Authorization": "Bearer not-a-jwt"}
    )
    assert malformed.status_code == 401

    tokens = await login(client)
    wrong_type = await client.get(
        "/v1/sync/pull",
        headers={"Authorization": f"Bearer {tokens['refreshToken']}"},
    )
    assert wrong_type.status_code == 401


@pytest.mark.asyncio
async def test_logout_requires_access_auth_and_revokes_presented_family(
    client: AsyncClient,
) -> None:
    tokens = await login(client)
    body = {"refreshToken": tokens["refreshToken"]}
    assert (await client.post("/v1/auth/logout", json=body)).status_code == 401

    response = await client.post(
        "/v1/auth/logout",
        headers=bearer(tokens),
        json=body,
    )
    assert response.status_code == 204
    assert response.content == b""

    refresh = await client.post("/v1/auth/refresh", json=body)
    assert refresh.status_code == 401


@pytest.mark.asyncio
async def test_access_only_logout_revokes_all_user_families_not_other_users(
    client: AsyncClient,
) -> None:
    first = await login(client, "same-user")
    second = await login(client, "same-user")
    other = await login(client, "other-user")
    response = await client.post("/v1/auth/logout", headers=bearer(first))
    assert response.status_code == 204

    for tokens in (first, second):
        refresh = await client.post(
            "/v1/auth/refresh",
            json={"refreshToken": tokens["refreshToken"]},
        )
        assert refresh.status_code == 401
    other_refresh = await client.post(
        "/v1/auth/refresh",
        json={"refreshToken": other["refreshToken"]},
    )
    assert other_refresh.status_code == 200


@pytest.mark.asyncio
async def test_user_cannot_log_out_another_users_refresh_token(
    client: AsyncClient,
) -> None:
    first = await login(client, "first-user")
    second = await login(client, "second-user")
    response = await client.post(
        "/v1/auth/logout",
        headers=bearer(second),
        json={"refreshToken": first["refreshToken"]},
    )
    assert response.status_code == 401


def test_short_jwt_secrets_and_non_hs256_algorithms_are_rejected() -> None:
    with pytest.raises(ValidationError):
        Settings(database_url="sqlite+aiosqlite:///:memory:", jwt_secret="too-short")
    with pytest.raises(ValidationError):
        Settings(
            database_url="sqlite+aiosqlite:///:memory:",
            jwt_secret=TEST_JWT_SECRET,
            jwt_algorithm="HS512",
        )


def test_production_requires_postgresql_and_normalizes_railway_url() -> None:
    with pytest.raises(ValidationError):
        Settings(
            environment="production",
            database_url="sqlite+aiosqlite:///:memory:",
            jwt_secret=TEST_JWT_SECRET,
        )
    settings = Settings(
        database_url="postgres://user:password@example.com/daycraft",
        jwt_secret=TEST_JWT_SECRET,
    )
    assert settings.database_url == "postgresql+asyncpg://user:password@example.com/daycraft"
