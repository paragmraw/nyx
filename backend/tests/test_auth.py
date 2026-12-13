import hashlib

import pytest
from httpx import AsyncClient
from pydantic import ValidationError
from sqlalchemy import select

from app.config import Settings
from app.models import RefreshToken, User
from app.security import (
    SCRYPT_N,
    SCRYPT_P,
    SCRYPT_R,
    hash_password,
    needs_rehash,
    normalize_recovery_code,
    verify_password,
)
from tests.conftest import (
    DEFAULT_PASSWORD,
    TEST_JWT_SECRET,
    bearer,
    login,
    register,
    sign_in,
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
async def test_register_returns_tokens_and_normalized_username(client: AsyncClient) -> None:
    response = await register(client, "Alice.Example")

    assert response.status_code == 201, response.text
    body = response.json()
    assert set(body) == {"accessToken", "refreshToken", "tokenType", "expiresIn", "user", "recoveryCode"}
    assert body["tokenType"] == "bearer"
    assert body["expiresIn"] == 1800
    assert body["user"] == {
        "id": body["user"]["id"],
        "username": "alice.example",
        "displayName": "Alice.Example",
    }


@pytest.mark.asyncio
async def test_register_rejects_duplicate_username_case_insensitively(
    client: AsyncClient,
) -> None:
    assert (await register(client, "Taken")).status_code == 201
    duplicate = await register(client, "TAKEN")

    assert duplicate.status_code == 409
    assert duplicate.json() == {"detail": "username_taken"}


@pytest.mark.asyncio
@pytest.mark.parametrize(
    "username",
    ["ab", "has space", "no/slash", "x" * 33, ""],
)
async def test_register_rejects_invalid_usernames(client: AsyncClient, username: str) -> None:
    assert (await register(client, username)).status_code == 422


@pytest.mark.asyncio
async def test_register_rejects_short_passwords(client: AsyncClient) -> None:
    assert (await register(client, "short-password", "1234567")).status_code == 422


@pytest.mark.asyncio
async def test_password_is_never_stored_in_plaintext(client: AsyncClient, app) -> None:
    await register(client, "hashed-user", "super-secret-password")

    async with app.state.database.sessions() as session:
        user = (
            await session.execute(select(User).where(User.username == "hashed-user"))
        ).scalar_one()

    assert user.password_hash is not None
    assert "super-secret-password" not in user.password_hash
    assert user.password_hash.startswith("scrypt$")
    # A per-user salt means the same password registered twice yields different hashes.
    second = hash_password("super-secret-password")
    assert second != user.password_hash
    assert verify_password("super-secret-password", user.password_hash)
    assert verify_password("super-secret-password", second)


@pytest.mark.asyncio
async def test_login_succeeds_and_is_username_case_insensitive(client: AsyncClient) -> None:
    first = await register(client, "case-user", DEFAULT_PASSWORD)
    assert first.status_code == 201

    response = await client.post(
        "/v1/auth/login",
        json={"username": "CASE-User", "password": DEFAULT_PASSWORD},
    )

    assert response.status_code == 200, response.text
    assert response.json()["user"]["id"] == first.json()["user"]["id"]
    assert response.json()["user"]["username"] == "case-user"


@pytest.mark.asyncio
@pytest.mark.parametrize(
    ("username", "password"),
    [
        ("missing-user", DEFAULT_PASSWORD),
        ("wrong-password", "not-the-right-password"),
    ],
)
async def test_login_failures_share_one_generic_error(
    client: AsyncClient, username: str, password: str
) -> None:
    await register(client, "wrong-password", DEFAULT_PASSWORD)

    response = await client.post(
        "/v1/auth/login",
        json={"username": username, "password": password},
    )

    # A distinct message for "unknown user" would turn login into a username oracle.
    assert response.status_code == 401
    assert response.json() == {"detail": "invalid_credentials"}


@pytest.mark.asyncio
async def test_legacy_account_without_password_cannot_log_in(client: AsyncClient, app) -> None:
    async with app.state.database.sessions() as session:
        async with session.begin():
            session.add(User(username=None, password_hash=None, display_name=None))

    response = await client.post(
        "/v1/auth/login",
        json={"username": "whatever", "password": DEFAULT_PASSWORD},
    )

    assert response.status_code == 401
    assert response.json() == {"detail": "invalid_credentials"}


@pytest.mark.asyncio
async def test_login_upgrades_outdated_password_hash(client: AsyncClient, app) -> None:
    await register(client, "rehash-user", DEFAULT_PASSWORD)
    weak = hash_password(DEFAULT_PASSWORD, n=2**12, r=SCRYPT_R, p=SCRYPT_P)
    assert needs_rehash(weak)
    async with app.state.database.sessions() as session:
        async with session.begin():
            user = (
                await session.execute(select(User).where(User.username == "rehash-user"))
            ).scalar_one()
            user.password_hash = weak

    response = await client.post(
        "/v1/auth/login",
        json={"username": "rehash-user", "password": DEFAULT_PASSWORD},
    )

    assert response.status_code == 200, response.text
    async with app.state.database.sessions() as session:
        user = (
            await session.execute(select(User).where(User.username == "rehash-user"))
        ).scalar_one()
    assert not needs_rehash(user.password_hash)
    assert user.password_hash.startswith(f"scrypt${SCRYPT_N}${SCRYPT_R}${SCRYPT_P}$")


def test_verify_password_rejects_malformed_stored_hashes() -> None:
    for encoded in ("", "plaintext", "scrypt$1", "scrypt$x$8$1$AAAA$AAAA", "argon2$1$2$3$a$b"):
        assert not verify_password("whatever", encoded)
    assert not verify_password("whatever", None)


def test_hash_password_rejects_passwords_outside_the_policy() -> None:
    with pytest.raises(ValueError):
        hash_password("short")
    with pytest.raises(ValueError):
        hash_password("x" * 129)


@pytest.mark.asyncio
async def test_refresh_rotation_detects_reuse_and_revokes_family(
    client: AsyncClient,
    app,
) -> None:
    # Registration already issued a token pair, so sign in separately: this test counts rows.
    assert (await register(client, "rotation-user", DEFAULT_PASSWORD)).status_code == 201
    original = await sign_in(client, "rotation-user", DEFAULT_PASSWORD)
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
    issued = [original, rotated]
    expected_hashes = [hashlib.sha256(item["refreshToken"].encode()).hexdigest() for item in issued]
    family_rows = [row for row in rows if row.token_hash in expected_hashes]
    # The sign-in and its rotation share one family; registration opened a second, separate one
    # because every authentication starts a new device family.
    assert len(family_rows) == 2
    assert family_rows[0].family_id == family_rows[1].family_id
    assert sorted(row.token_hash for row in family_rows) == sorted(expected_hashes)
    assert len({row.family_id for row in rows}) == 2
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


NEW_PASSWORD = "brand new password"


def grouped(code: str) -> bool:
    return len(code.replace("-", "")) == 16 and code.count("-") == 3


@pytest.mark.asyncio
async def test_register_issues_a_recovery_code_and_stores_only_its_hash(
    client: AsyncClient, app
) -> None:
    response = await register(client, "code-user", DEFAULT_PASSWORD)

    assert response.status_code == 201
    code = response.json()["recoveryCode"]
    assert grouped(code)
    async with app.state.database.sessions() as session:
        user = (
            await session.execute(select(User).where(User.username == "code-user"))
        ).scalar_one()
    assert user.recovery_code_hash is not None
    assert code not in user.recovery_code_hash
    assert verify_password(normalize_recovery_code(code), user.recovery_code_hash)


@pytest.mark.asyncio
async def test_recovery_accepts_retyped_case_and_missing_hyphens(client: AsyncClient) -> None:
    code = (await register(client, "case-code", DEFAULT_PASSWORD)).json()["recoveryCode"]

    response = await client.post(
        "/v1/auth/recover",
        json={
            "username": "Case-Code",
            "recoveryCode": code.replace("-", "").lower(),
            "newPassword": NEW_PASSWORD,
        },
    )

    assert response.status_code == 200, response.text
    login_response = await client.post(
        "/v1/auth/login",
        json={"username": "case-code", "password": NEW_PASSWORD},
    )
    assert login_response.status_code == 200


@pytest.mark.asyncio
async def test_recovery_rotates_the_code_and_revokes_previous_sessions(
    client: AsyncClient,
) -> None:
    registration = (await register(client, "rotate-code", DEFAULT_PASSWORD)).json()
    first_code = registration["recoveryCode"]

    recovered = await client.post(
        "/v1/auth/recover",
        json={
            "username": "rotate-code",
            "recoveryCode": first_code,
            "newPassword": NEW_PASSWORD,
        },
    )

    assert recovered.status_code == 200, recovered.text
    new_code = recovered.json()["recoveryCode"]
    assert new_code != first_code
    # The device that was signed in before the reset no longer has a live refresh token.
    assert (
        await client.post(
            "/v1/auth/refresh", json={"refreshToken": registration["refreshToken"]}
        )
    ).status_code == 401
    old_password = await client.post(
        "/v1/auth/login",
        json={"username": "rotate-code", "password": DEFAULT_PASSWORD},
    )
    assert old_password.status_code == 401
    # A used recovery code is spent; only the rotated one works.
    reused = await client.post(
        "/v1/auth/recover",
        json={
            "username": "rotate-code",
            "recoveryCode": first_code,
            "newPassword": "another password",
        },
    )
    assert reused.status_code == 401
    assert reused.json() == {"detail": "invalid_recovery_code"}


@pytest.mark.asyncio
async def test_recovery_rejects_wrong_code_and_unknown_user_identically(
    client: AsyncClient,
) -> None:
    await register(client, "known-user", DEFAULT_PASSWORD)

    for username in ("known-user", "nobody-at-all"):
        response = await client.post(
            "/v1/auth/recover",
            json={
                "username": username,
                "recoveryCode": "AAAA-BBBB-CCCC-DDDD",
                "newPassword": NEW_PASSWORD,
            },
        )
        assert response.status_code == 401
        assert response.json() == {"detail": "invalid_recovery_code"}


@pytest.mark.asyncio
async def test_account_without_a_recovery_code_cannot_recover(
    client: AsyncClient, app
) -> None:
    async with app.state.database.sessions() as session:
        async with session.begin():
            session.add(
                User(username="legacy-user", password_hash=hash_password(DEFAULT_PASSWORD))
            )

    response = await client.post(
        "/v1/auth/recover",
        json={
            "username": "legacy-user",
            "recoveryCode": "AAAA-BBBB-CCCC-DDDD",
            "newPassword": NEW_PASSWORD,
        },
    )

    assert response.status_code == 401
    assert response.json() == {"detail": "invalid_recovery_code"}


@pytest.mark.asyncio
async def test_change_password_requires_auth_and_the_current_password(
    client: AsyncClient,
) -> None:
    tokens = await login(client, "change-user")
    body = {"currentPassword": DEFAULT_PASSWORD, "newPassword": NEW_PASSWORD}

    unauthenticated = await client.post("/v1/auth/password", json=body)
    assert unauthenticated.status_code == 401

    wrong_current = await client.post(
        "/v1/auth/password",
        headers=bearer(tokens),
        json={"currentPassword": "not my password", "newPassword": NEW_PASSWORD},
    )
    assert wrong_current.status_code == 401
    assert wrong_current.json() == {"detail": "invalid_credentials"}


@pytest.mark.asyncio
async def test_change_password_rotates_the_credential_and_signs_devices_out(
    client: AsyncClient,
) -> None:
    tokens = await login(client, "rotate-password")

    response = await client.post(
        "/v1/auth/password",
        headers=bearer(tokens),
        json={"currentPassword": DEFAULT_PASSWORD, "newPassword": NEW_PASSWORD},
    )

    assert response.status_code == 204
    assert response.content == b""
    assert (
        await client.post(
            "/v1/auth/refresh", json={"refreshToken": tokens["refreshToken"]}
        )
    ).status_code == 401
    assert (
        await client.post(
            "/v1/auth/login",
            json={"username": "rotate-password", "password": DEFAULT_PASSWORD},
        )
    ).status_code == 401
    assert (
        await client.post(
            "/v1/auth/login",
            json={"username": "rotate-password", "password": NEW_PASSWORD},
        )
    ).status_code == 200


@pytest.mark.asyncio
async def test_recovery_code_can_be_reissued_from_a_signed_in_device(
    client: AsyncClient,
) -> None:
    tokens = await login(client, "issue-user")

    assert (await client.post("/v1/auth/recovery-code")).status_code == 401
    issued = await client.post("/v1/auth/recovery-code", headers=bearer(tokens))
    assert issued.status_code == 200
    code = issued.json()["recoveryCode"]
    assert grouped(code)
    # The freshly issued code is what a forgotten-password recovery then accepts.
    recovered = await client.post(
        "/v1/auth/recover",
        json={"username": "issue-user", "recoveryCode": code, "newPassword": NEW_PASSWORD},
    )
    assert recovered.status_code == 200, recovered.text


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


@pytest.mark.asyncio
async def test_google_credential_endpoint_is_gone(client: AsyncClient) -> None:
    response = await client.post("/v1/auth/google", json={"idToken": "anything"})

    # A 404 (not 401/422) proves the Google flow is removed rather than merely disabled.
    assert response.status_code == 404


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
        database_url="postgres://user:password@example.com/nyx",
        jwt_secret=TEST_JWT_SECRET,
    )
    assert settings.database_url == "postgresql+asyncpg://user:password@example.com/nyx"
