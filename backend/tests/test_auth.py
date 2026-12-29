import hashlib
import importlib.util
import json
from datetime import timedelta
from pathlib import Path
from urllib.parse import parse_qs, urlparse

import pytest
from httpx import ASGITransport, AsyncClient
from pydantic import ValidationError
from sqlalchemy import select, update

from app.config import Settings
from app.database import Base
from app.main import create_app
from app.models import (
    DevicePairingRequest,
    PasskeyCredential,
    RefreshToken,
    RefreshTokenFamily,
    User,
    WebAuthnChallenge,
)
from app.routers.auth import utc_now
from tests.conftest import (
    TEST_JWT_SECRET,
    SoftwareAuthenticator,
    android_apk_key_hash_origin,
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
@pytest.mark.parametrize(
    ("path", "payload"),
    [
        ("/v1/auth/register", {"username": "alice", "password": "correct horse battery"}),
        ("/v1/auth/login", {"username": "alice", "password": "correct horse battery"}),
        (
            "/v1/auth/recover",
            {
                "username": "alice",
                "recoveryCode": "AAAA-BBBB-CCCC-DDDD",
                "newPassword": "brand new password",
            },
        ),
        (
            "/v1/auth/password",
            {"currentPassword": "correct horse battery", "newPassword": "brand new password"},
        ),
        ("/v1/auth/recovery-code", None),
        ("/v1/auth/google", {"idToken": "anything"}),
    ],
)
async def test_removed_password_and_google_endpoints_return_404(
    client: AsyncClient, path: str, payload: dict | None
) -> None:
    response = await client.post(path, json=payload)
    assert response.status_code == 404


@pytest.mark.asyncio
async def test_passkey_registration_persists_user_credential_and_family(
    client: AsyncClient, app
) -> None:
    auth = SoftwareAuthenticator(
        sign_count=0,
        backup_eligible=True,
        backup_state=True,
        transports=("internal", "hybrid"),
    )
    response = await register(
        client,
        "Alice.Example",
        device_label="Pixel 9",
        authenticator=auth,
    )

    assert response.status_code == 201, response.text
    body = response.json()
    assert set(body) == {
        "accessToken",
        "refreshToken",
        "tokenType",
        "expiresIn",
        "user",
        "passkey",
    }
    assert body["tokenType"] == "bearer"
    assert body["expiresIn"] == 1800
    assert body["user"]["username"] == "alice.example"
    assert body["user"]["displayName"] == "Alice.Example"
    assert body["passkey"]["credentialId"] == auth.credential_id_b64
    assert body["passkey"]["deviceLabel"] == "Pixel 9"
    assert body["passkey"]["transports"] == ["internal", "hybrid"]

    async with app.state.database.sessions() as session:
        user = (
            await session.execute(select(User).where(User.username == "alice.example"))
        ).scalar_one()
        cred = (
            await session.execute(
                select(PasskeyCredential).where(PasskeyCredential.user_id == user.id)
            )
        ).scalar_one()
        family = (
            await session.execute(
                select(RefreshTokenFamily).where(RefreshTokenFamily.user_id == user.id)
            )
        ).scalar_one()

    assert user.password_hash is None
    assert cred.user_id == user.id
    assert cred.credential_id == auth.credential_id_b64
    assert len(cred.public_key) > 20
    assert cred.sign_count == 0
    assert cred.device_label == "Pixel 9"
    assert cred.backup_eligible is True
    assert cred.backup_state is True
    assert cred.aaguid == "ea9b8d66-4d01-1d21-3ce4-b6b48cb575d4"
    assert family.device_label == "Pixel 9"
    assert family.revoked_at is None


@pytest.mark.asyncio
@pytest.mark.parametrize("username", ["ab", "has space", "no/slash", "x" * 33, ""])
async def test_passkey_register_rejects_invalid_usernames(
    client: AsyncClient, username: str
) -> None:
    response = await client.post(
        "/v1/auth/passkeys/register/options",
        json={"username": username},
    )
    assert response.status_code == 422


@pytest.mark.asyncio
async def test_passkey_register_requires_username_when_unauthenticated(
    client: AsyncClient,
) -> None:
    response = await client.post("/v1/auth/passkeys/register/options", json={})
    assert response.status_code == 422


@pytest.mark.asyncio
async def test_passkey_register_rejects_duplicate_username_case_insensitively(
    client: AsyncClient,
) -> None:
    assert (await register(client, "Taken")).status_code == 201
    duplicate = await register(client, "TAKEN")
    assert duplicate.status_code == 409
    assert duplicate.json() == {"detail": "username_taken"}


@pytest.mark.asyncio
async def test_authenticated_user_can_add_additional_passkey_with_exclude_credentials(
    client: AsyncClient,
) -> None:
    first_tokens = await login(client, "multi-key-user", device_label="Phone")

    opt_resp = await client.post(
        "/v1/auth/passkeys/register/options",
        headers=bearer(first_tokens),
        json={"deviceLabel": "Tablet"},
    )
    assert opt_resp.status_code == 200, opt_resp.text
    opt_body = opt_resp.json()
    parsed_opts = json.loads(opt_body["optionsJson"])
    assert len(parsed_opts["excludeCredentials"]) == 1

    second_auth = SoftwareAuthenticator()
    cred_json = second_auth.create_registration_credential(opt_body["optionsJson"])
    verify_resp = await client.post(
        "/v1/auth/passkeys/register/verify",
        headers=bearer(first_tokens),
        json={
            "challengeId": opt_body["challengeId"],
            "credentialJson": cred_json,
            "deviceLabel": "Tablet",
        },
    )
    assert verify_resp.status_code == 201, verify_resp.text
    assert verify_resp.json()["user"]["id"] == first_tokens["user"]["id"]
    assert verify_resp.json()["passkey"]["deviceLabel"] == "Tablet"

    # Both the original and newly added passkeys can sign in.
    second_signin = await sign_in(client, "multi-key-user", authenticator=second_auth)
    assert second_signin["user"]["id"] == first_tokens["user"]["id"]


@pytest.mark.asyncio
async def test_passkey_register_verify_enforces_challenge_user_binding(
    client: AsyncClient,
) -> None:
    alice = await login(client, "alice-bind")
    bob = await login(client, "bob-bind")

    # Authenticated challenge cannot be completed anonymously or by another user.
    auth_opt = (
        await client.post(
            "/v1/auth/passkeys/register/options",
            headers=bearer(alice),
            json={"deviceLabel": "Laptop"},
        )
    ).json()
    cred_json = SoftwareAuthenticator().create_registration_credential(auth_opt["optionsJson"])

    anon_attempt = await client.post(
        "/v1/auth/passkeys/register/verify",
        json={"challengeId": auth_opt["challengeId"], "credentialJson": cred_json},
    )
    assert anon_attempt.status_code == 401

    other_user_attempt = await client.post(
        "/v1/auth/passkeys/register/verify",
        headers=bearer(bob),
        json={"challengeId": auth_opt["challengeId"], "credentialJson": cred_json},
    )
    assert other_user_attempt.status_code == 403
    assert other_user_attempt.json() == {"detail": "challenge_user_mismatch"}

    # Unauthenticated new-user challenge cannot be hijacked with a Bearer token.
    new_user_opt = (
        await client.post(
            "/v1/auth/passkeys/register/options",
            json={"username": "charlie-bind"},
        )
    ).json()
    new_cred_json = SoftwareAuthenticator().create_registration_credential(
        new_user_opt["optionsJson"]
    )
    hijack = await client.post(
        "/v1/auth/passkeys/register/verify",
        headers=bearer(bob),
        json={"challengeId": new_user_opt["challengeId"], "credentialJson": new_cred_json},
    )
    assert hijack.status_code == 403
    assert hijack.json() == {"detail": "challenge_user_mismatch"}


@pytest.mark.asyncio
async def test_default_max_users_cap_blocks_fourth_user_but_allows_existing_user_passkey(
    tmp_path,
) -> None:
    settings = Settings(
        environment="test",
        database_url=f"sqlite+aiosqlite:///{tmp_path / 'nyx-cap.db'}",
        jwt_secret=TEST_JWT_SECRET,
        # Default max_users is 3.
    )
    assert settings.max_users == 3
    application = create_app(settings)
    async with application.state.database.engine.begin() as connection:
        await connection.run_sync(Base.metadata.create_all)

    try:
        async with AsyncClient(
            transport=ASGITransport(app=application),
            base_url="http://test",
        ) as capped_client:
            first = await register(capped_client, "user-1")
            assert first.status_code == 201

            # Request an options challenge for user-4 while only 1 user exists, to also test verify-time cap.
            premature_opt = (
                await capped_client.post(
                    "/v1/auth/passkeys/register/options",
                    json={"username": "user-4"},
                )
            ).json()

            assert (await register(capped_client, "user-2")).status_code == 201
            assert (await register(capped_client, "user-3")).status_code == 201

            fourth_options = await capped_client.post(
                "/v1/auth/passkeys/register/options",
                json={"username": "another-user"},
            )
            assert fourth_options.status_code == 403
            assert fourth_options.json() == {"detail": "registration_closed"}

            fourth_verify = await capped_client.post(
                "/v1/auth/passkeys/register/verify",
                json={
                    "challengeId": premature_opt["challengeId"],
                    "credentialJson": SoftwareAuthenticator().create_registration_credential(
                        premature_opt["optionsJson"]
                    ),
                },
            )
            assert fourth_verify.status_code == 403
            assert fourth_verify.json() == {"detail": "registration_closed"}

            # Existing user can still add another passkey even when cap is full.
            existing_opt = await capped_client.post(
                "/v1/auth/passkeys/register/options",
                headers=bearer(first.json()),
                json={"deviceLabel": "Backup Key"},
            )
            assert existing_opt.status_code == 200
            existing_verify = await capped_client.post(
                "/v1/auth/passkeys/register/verify",
                headers=bearer(first.json()),
                json={
                    "challengeId": existing_opt.json()["challengeId"],
                    "credentialJson": SoftwareAuthenticator().create_registration_credential(
                        existing_opt.json()["optionsJson"]
                    ),
                },
            )
            assert existing_verify.status_code == 201
    finally:
        await application.state.database.dispose()


@pytest.mark.asyncio
async def test_passkey_authentication_discoverable_and_android_origin(
    client: AsyncClient, app
) -> None:
    debug_origin = android_apk_key_hash_origin(app.state.settings.parsed_assetlinks_fingerprints()[0])
    auth = SoftwareAuthenticator(origin=debug_origin, sign_count=0)

    reg_resp = await register(
        client,
        "android-user",
        device_label="Pixel 9",
        authenticator=auth,
        origin=debug_origin,
    )
    assert reg_resp.status_code == 201, reg_resp.text
    user_id = reg_resp.json()["user"]["id"]

    # Unknown username returns options with no allowCredentials (no enumeration oracle).
    unknown_opt = await client.post(
        "/v1/auth/passkeys/authenticate/options",
        json={"username": "does-not-exist"},
    )
    assert unknown_opt.status_code == 200
    assert json.loads(unknown_opt.json()["optionsJson"]).get("allowCredentials", []) == []

    # Discoverable (usernameless) authentication with android:apk-key-hash origin and sign_count 0 -> 0.
    disc_opt = await client.post("/v1/auth/passkeys/authenticate/options", json={})
    assert disc_opt.status_code == 200
    assert json.loads(disc_opt.json()["optionsJson"]).get("allowCredentials", []) == []

    disc_cred = auth.create_authentication_credential(
        disc_opt.json()["optionsJson"],
        origin=debug_origin,
        sign_count=0,
        user_handle=user_id.encode("utf-8"),
    )
    disc_verify = await client.post(
        "/v1/auth/passkeys/authenticate/verify",
        json={
            "challengeId": disc_opt.json()["challengeId"],
            "credentialJson": disc_cred,
            "deviceLabel": "Pixel 9 Discoverable",
        },
    )
    assert disc_verify.status_code == 200, disc_verify.text
    assert disc_verify.json()["user"]["id"] == user_id


@pytest.mark.asyncio
async def test_passkey_sign_count_monotonic_increment_and_rollback_rejection(
    client: AsyncClient, app
) -> None:
    auth = SoftwareAuthenticator(sign_count=1)
    reg = await register(client, "counter-user", authenticator=auth)
    assert reg.status_code == 201

    # Increment 1 -> 2 -> 5 succeeds.
    await sign_in(client, "counter-user", authenticator=auth, increment_sign_count=1)
    await sign_in(client, "counter-user", authenticator=auth, increment_sign_count=3)

    async with app.state.database.sessions() as session:
        cred = (
            await session.execute(
                select(PasskeyCredential).where(
                    PasskeyCredential.credential_id == auth.credential_id_b64
                )
            )
        ).scalar_one()
    assert cred.sign_count == 5
    assert cred.last_used_at is not None

    # Replay (5 -> 5) and rollback (5 -> 4) are both rejected with 401.
    for bad_count in (5, 4):
        opt = (
            await client.post(
                "/v1/auth/passkeys/authenticate/options",
                json={"username": "counter-user"},
            )
        ).json()
        bad_cred = auth.create_authentication_credential(opt["optionsJson"], sign_count=bad_count)
        resp = await client.post(
            "/v1/auth/passkeys/authenticate/verify",
            json={"challengeId": opt["challengeId"], "credentialJson": bad_cred},
        )
        assert resp.status_code == 401
        assert resp.json() == {"detail": "invalid_passkey"}

    async with app.state.database.sessions() as session:
        cred_after = (
            await session.execute(
                select(PasskeyCredential).where(
                    PasskeyCredential.credential_id == auth.credential_id_b64
                )
            )
        ).scalar_one()
    assert cred_after.sign_count == 5


@pytest.mark.asyncio
async def test_failed_verification_burns_challenge_and_rejects_bad_origin_rp_sig_uv(
    client: AsyncClient,
) -> None:
    auth = SoftwareAuthenticator()
    reg = await register(client, "strict-user", authenticator=auth)
    assert reg.status_code == 201

    # Registration failure burns the challenge (400 then 409 on replay with same challengeId).
    reg_opt = (
        await client.post(
            "/v1/auth/passkeys/register/options",
            json={"username": "strict-user-2"},
        )
    ).json()
    wrong_origin_reg = SoftwareAuthenticator().create_registration_credential(
        reg_opt["optionsJson"],
        origin="https://evil.example",
    )
    first_reg_fail = await client.post(
        "/v1/auth/passkeys/register/verify",
        json={"challengeId": reg_opt["challengeId"], "credentialJson": wrong_origin_reg},
    )
    assert first_reg_fail.status_code == 400
    assert first_reg_fail.json() == {"detail": "invalid_passkey_registration"}

    replay_reg = await client.post(
        "/v1/auth/passkeys/register/verify",
        json={
            "challengeId": reg_opt["challengeId"],
            "credentialJson": SoftwareAuthenticator().create_registration_credential(
                reg_opt["optionsJson"]
            ),
        },
    )
    assert replay_reg.status_code == 409
    assert replay_reg.json() == {"detail": "challenge_already_used"}

    # Authentication failures (tampered signature, wrong origin, wrong RP ID, UV=False) all burn the challenge.
    bad_cases = [
        {"tamper_signature": True},
        {"origin": "https://evil.example"},
        {"rp_id": "evil.example"},
        {"user_verified": False},
    ]
    for kwargs in bad_cases:
        opt = (
            await client.post(
                "/v1/auth/passkeys/authenticate/options",
                json={"username": "strict-user"},
            )
        ).json()
        bad_assertion = auth.create_authentication_credential(opt["optionsJson"], **kwargs)
        fail_resp = await client.post(
            "/v1/auth/passkeys/authenticate/verify",
            json={"challengeId": opt["challengeId"], "credentialJson": bad_assertion},
        )
        assert fail_resp.status_code == 401
        assert fail_resp.json() == {"detail": "invalid_passkey"}

        valid_replay = auth.create_authentication_credential(opt["optionsJson"])
        burned_resp = await client.post(
            "/v1/auth/passkeys/authenticate/verify",
            json={"challengeId": opt["challengeId"], "credentialJson": valid_replay},
        )
        assert burned_resp.status_code == 409
        assert burned_resp.json() == {"detail": "challenge_already_used"}


@pytest.mark.asyncio
async def test_expired_and_reused_challenges_return_410_and_409(
    client: AsyncClient, app
) -> None:
    auth = SoftwareAuthenticator()
    await register(client, "expiry-user", authenticator=auth)

    reg_opt = (
        await client.post(
            "/v1/auth/passkeys/register/options",
            json={"username": "expiry-user-2"},
        )
    ).json()
    auth_opt = (
        await client.post(
            "/v1/auth/passkeys/authenticate/options",
            json={"username": "expiry-user"},
        )
    ).json()

    past = utc_now() - timedelta(seconds=10)
    async with app.state.database.sessions() as session:
        async with session.begin():
            await session.execute(
                update(WebAuthnChallenge)
                .where(WebAuthnChallenge.id.in_([reg_opt["challengeId"], auth_opt["challengeId"]]))
                .values(expires_at=past)
            )

    reg_expired = await client.post(
        "/v1/auth/passkeys/register/verify",
        json={
            "challengeId": reg_opt["challengeId"],
            "credentialJson": SoftwareAuthenticator().create_registration_credential(
                reg_opt["optionsJson"]
            ),
        },
    )
    assert reg_expired.status_code == 410
    assert reg_expired.json() == {"detail": "challenge_expired"}

    auth_expired = await client.post(
        "/v1/auth/passkeys/authenticate/verify",
        json={
            "challengeId": auth_opt["challengeId"],
            "credentialJson": auth.create_authentication_credential(auth_opt["optionsJson"]),
        },
    )
    assert auth_expired.status_code == 410
    assert auth_expired.json() == {"detail": "challenge_expired"}

    # Successful challenge cannot be reused (409).
    fresh_opt = (
        await client.post(
            "/v1/auth/passkeys/authenticate/options",
            json={"username": "expiry-user"},
        )
    ).json()
    assertion = auth.create_authentication_credential(fresh_opt["optionsJson"])
    ok_resp = await client.post(
        "/v1/auth/passkeys/authenticate/verify",
        json={"challengeId": fresh_opt["challengeId"], "credentialJson": assertion},
    )
    assert ok_resp.status_code == 200
    reused = await client.post(
        "/v1/auth/passkeys/authenticate/verify",
        json={"challengeId": fresh_opt["challengeId"], "credentialJson": assertion},
    )
    assert reused.status_code == 409
    assert reused.json() == {"detail": "challenge_already_used"}


@pytest.mark.asyncio
async def test_passkey_and_device_management_endpoints(client: AsyncClient) -> None:
    first_auth = SoftwareAuthenticator()
    reg = (
        await register(
            client,
            "manage-user",
            device_label="Primary Phone",
            authenticator=first_auth,
        )
    ).json()
    other = await login(client, "other-manage-user")

    # Add a second passkey + second session.
    opt2 = (
        await client.post(
            "/v1/auth/passkeys/register/options",
            headers=bearer(reg),
            json={"deviceLabel": "Secondary Tablet"},
        )
    ).json()
    second_auth = SoftwareAuthenticator()
    reg2 = (
        await client.post(
            "/v1/auth/passkeys/register/verify",
            headers=bearer(reg),
            json={
                "challengeId": opt2["challengeId"],
                "credentialJson": second_auth.create_registration_credential(opt2["optionsJson"]),
            },
        )
    ).json()

    passkeys_resp = await client.get("/v1/auth/passkeys", headers=bearer(reg))
    assert passkeys_resp.status_code == 200
    passkeys = passkeys_resp.json()
    assert len(passkeys) == 2
    assert {p["deviceLabel"] for p in passkeys} == {"Primary Phone", "Secondary Tablet"}

    # Another user cannot delete my passkey.
    target_passkey_id = reg2["passkey"]["id"]
    assert (
        await client.delete(f"/v1/auth/passkeys/{target_passkey_id}", headers=bearer(other))
    ).status_code == 404

    assert (
        await client.delete(f"/v1/auth/passkeys/{target_passkey_id}", headers=bearer(reg))
    ).status_code == 204
    assert len((await client.get("/v1/auth/passkeys", headers=bearer(reg))).json()) == 1

    # Deleted passkey can no longer authenticate.
    deleted_opt = (
        await client.post(
            "/v1/auth/passkeys/authenticate/options",
            json={"username": "manage-user"},
        )
    ).json()
    deleted_login = await client.post(
        "/v1/auth/passkeys/authenticate/verify",
        json={
            "challengeId": deleted_opt["challengeId"],
            "credentialJson": second_auth.create_authentication_credential(
                deleted_opt["optionsJson"]
            ),
        },
    )
    assert deleted_login.status_code == 401

    # List devices and revoke only the secondary device family.
    devices_resp = await client.get("/v1/auth/devices", headers=bearer(reg))
    assert devices_resp.status_code == 200
    devices = devices_resp.json()
    assert len(devices) == 2
    tablet_device = next(d for d in devices if d["deviceLabel"] == "Secondary Tablet")

    assert (
        await client.delete(f"/v1/auth/devices/{tablet_device['id']}", headers=bearer(other))
    ).status_code == 404
    assert (
        await client.delete(f"/v1/auth/devices/{tablet_device['id']}", headers=bearer(reg))
    ).status_code == 204
    assert (
        await client.delete(f"/v1/auth/devices/{tablet_device['id']}", headers=bearer(reg))
    ).status_code == 404

    # Tablet's refresh token is revoked, while Primary Phone's refresh token still works.
    assert (
        await client.post("/v1/auth/refresh", json={"refreshToken": reg2["refreshToken"]})
    ).status_code == 401
    primary_refresh = await client.post(
        "/v1/auth/refresh", json={"refreshToken": reg["refreshToken"]}
    )
    assert primary_refresh.status_code == 200


@pytest.mark.asyncio
async def test_refresh_rotation_detects_reuse_and_revokes_family(
    client: AsyncClient,
    app,
) -> None:
    assert (await register(client, "rotation-user")).status_code == 201
    original = await sign_in(client, "rotation-user")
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


@pytest.mark.asyncio
async def test_pairing_create_lookup_approve_status_and_independent_family(
    client: AsyncClient, app
) -> None:
    approver_tokens = await login(client, "pair-owner", device_label="Pixel 9")

    # 1. Create pairing request on unauthenticated new device.
    created_resp = await client.post(
        "/v1/auth/pairing/create",
        json={"deviceLabel": "Pixel Tablet"},
    )
    assert created_resp.status_code == 201, created_resp.text
    created = created_resp.json()
    assert 120 <= created["expiresIn"] <= 180
    assert len(created["shortCode"]) == 9
    assert created["shortCode"][4] == "-"

    parsed_qr = urlparse(created["qrPayload"])
    assert parsed_qr.scheme == "nyx"
    assert parsed_qr.netloc == "pair"
    qr_params = parse_qs(parsed_qr.query)
    assert qr_params["v"] == ["1"]
    assert qr_params["id"] == [created["pairingId"]]
    assert qr_params["code"] == [created["shortCode"].replace("-", "")]
    qr_token = qr_params["token"][0]

    # 2. Poll token header enforcement & initial pending status.
    assert (
        await client.get(f"/v1/auth/pairing/{created['pairingId']}/status")
    ).status_code == 401
    assert (
        await client.get(
            f"/v1/auth/pairing/{created['pairingId']}/status",
            headers={"X-Pairing-Poll-Token": "wrong-poll-token"},
        )
    ).status_code == 401

    pending_resp = await client.get(
        f"/v1/auth/pairing/{created['pairingId']}/status",
        headers={"X-Pairing-Poll-Token": created["pollToken"]},
    )
    assert pending_resp.status_code == 200
    assert pending_resp.json()["status"] == "pending"
    assert pending_resp.json()["tokens"] is None

    # 3. Lookup via QR token and via normalized shortCode.
    qr_lookup = await client.post(
        "/v1/auth/pairing/lookup",
        headers=bearer(approver_tokens),
        json={"pairingId": created["pairingId"], "qrToken": qr_token},
    )
    assert qr_lookup.status_code == 200
    assert qr_lookup.json()["deviceLabel"] == "Pixel Tablet"
    assert qr_lookup.json()["shortCode"] == created["shortCode"]

    code_lookup = await client.post(
        "/v1/auth/pairing/lookup",
        headers=bearer(approver_tokens),
        json={"shortCode": created["shortCode"].replace("-", "").lower()},
    )
    assert code_lookup.status_code == 200
    assert code_lookup.json()["pairingId"] == created["pairingId"]

    # 4. Approving device approves pairing -> independent RefreshTokenFamily created.
    approve_resp = await client.post(
        "/v1/auth/pairing/approve",
        headers=bearer(approver_tokens),
        json={"pairingId": created["pairingId"], "qrToken": qr_token},
    )
    assert approve_resp.status_code == 200, approve_resp.text
    approved_body = approve_resp.json()
    assert approved_body["status"] == "approved"
    assert approved_body["deviceLabel"] == "Pixel Tablet"
    new_family_id = approved_body["familyId"]

    # Re-approving an already approved pairing fails with 409.
    reapprove = await client.post(
        "/v1/auth/pairing/approve",
        headers=bearer(approver_tokens),
        json={"shortCode": created["shortCode"]},
    )
    assert reapprove.status_code == 409
    assert reapprove.json() == {"detail": "pairing_already_used"}

    # 5. New device polls status -> receives tokens once; second poll returns 410 pairing_already_used.
    status_resp = await client.get(
        f"/v1/auth/pairing/{created['pairingId']}/status",
        headers={"X-Pairing-Poll-Token": created["pollToken"]},
    )
    assert status_resp.status_code == 200, status_resp.text
    status_body = status_resp.json()
    assert status_body["status"] == "approved"
    linked_tokens = status_body["tokens"]
    assert linked_tokens["user"]["id"] == approver_tokens["user"]["id"]

    replay_status = await client.get(
        f"/v1/auth/pairing/{created['pairingId']}/status",
        headers={"X-Pairing-Poll-Token": created["pollToken"]},
    )
    assert replay_status.status_code == 410
    assert replay_status.json() == {"detail": "pairing_already_used"}

    # 6. Verify distinct RefreshTokenFamily rows, independent refresh, and independent revocation.
    async with app.state.database.sessions() as session:
        families = list(
            (
                await session.execute(
                    select(RefreshTokenFamily).where(
                        RefreshTokenFamily.user_id == approver_tokens["user"]["id"]
                    )
                )
            ).scalars()
        )
    assert len(families) == 2
    assert new_family_id in {f.id for f in families}

    linked_refresh = await client.post(
        "/v1/auth/refresh",
        json={"refreshToken": linked_tokens["refreshToken"]},
    )
    assert linked_refresh.status_code == 200, linked_refresh.text
    rotated_linked = linked_refresh.json()

    # Revoke the newly linked device -> approver's session stays alive!
    revoke_resp = await client.delete(
        f"/v1/auth/devices/{new_family_id}",
        headers=bearer(approver_tokens),
    )
    assert revoke_resp.status_code == 204

    assert (
        await client.post(
            "/v1/auth/refresh",
            json={"refreshToken": rotated_linked["refreshToken"]},
        )
    ).status_code == 401
    approver_refresh = await client.post(
        "/v1/auth/refresh",
        json={"refreshToken": approver_tokens["refreshToken"]},
    )
    assert approver_refresh.status_code == 200


@pytest.mark.asyncio
@pytest.mark.parametrize(
    "bad_body",
    [
        {},
        {"pairingId": "some-id"},
        {"qrToken": "some-token"},
        {"pairingId": "some-id", "qrToken": "some-token", "shortCode": "ABCD-EFGH"},
        {"pairingId": "some-id", "shortCode": "ABCD-EFGH"},
        {"shortCode": "----"},
    ],
)
async def test_pairing_lookup_mutual_exclusivity_validation(
    client: AsyncClient, bad_body: dict
) -> None:
    tokens = await login(client, "lookup-validator")
    resp = await client.post(
        "/v1/auth/pairing/lookup",
        headers=bearer(tokens),
        json=bad_body,
    )
    assert resp.status_code == 422


@pytest.mark.asyncio
async def test_pairing_brute_force_cancels_row_and_rate_limits_user(
    client: AsyncClient,
) -> None:
    tokens = await login(client, "bruteforce-user")
    created = (
        await client.post("/v1/auth/pairing/create", json={"deviceLabel": "Target"})
    ).json()

    # 5 bad qrToken attempts against the same pairingId cancel the pending pairing row.
    for attempt in range(5):
        resp = await client.post(
            "/v1/auth/pairing/lookup",
            headers=bearer(tokens),
            json={"pairingId": created["pairingId"], "qrToken": f"bad-token-{attempt}"},
        )
        assert resp.status_code == 404

    status_after = await client.get(
        f"/v1/auth/pairing/{created['pairingId']}/status",
        headers={"X-Pairing-Poll-Token": created["pollToken"]},
    )
    assert status_after.status_code == 410
    assert status_after.json() == {"detail": "pairing_cancelled"}

    # 5 more failed attempts hit the 10-failure per-user sliding-window rate limit -> 429.
    for attempt in range(5):
        resp = await client.post(
            "/v1/auth/pairing/lookup",
            headers=bearer(tokens),
            json={"shortCode": f"ZZZZ-ZZZ{attempt}"},
        )
        assert resp.status_code == 404

    rate_limited = await client.post(
        "/v1/auth/pairing/lookup",
        headers=bearer(tokens),
        json={"shortCode": "ABCD-EFGH"},
    )
    assert rate_limited.status_code == 429
    assert rate_limited.json() == {"detail": "too_many_pairing_attempts"}


@pytest.mark.asyncio
async def test_pairing_ttl_expiry_cancellation_and_revoked_family_guard(
    client: AsyncClient, app
) -> None:
    tokens = await login(client, "pairing-edge-user")

    # 1. TTL expiry -> 410 pairing_expired on lookup, approve, and status.
    expired = (
        await client.post("/v1/auth/pairing/create", json={"deviceLabel": "Expired Device"})
    ).json()
    past = utc_now() - timedelta(seconds=5)
    async with app.state.database.sessions() as session:
        async with session.begin():
            await session.execute(
                update(DevicePairingRequest)
                .where(DevicePairingRequest.id == expired["pairingId"])
                .values(expires_at=past)
            )

    assert (
        await client.post(
            "/v1/auth/pairing/lookup",
            headers=bearer(tokens),
            json={"shortCode": expired["shortCode"]},
        )
    ).status_code == 410
    assert (
        await client.get(
            f"/v1/auth/pairing/{expired['pairingId']}/status",
            headers={"X-Pairing-Poll-Token": expired["pollToken"]},
        )
    ).status_code == 410

    # 2. Explicit cancel -> 204, then status returns 410 pairing_cancelled.
    cancelled = (
        await client.post("/v1/auth/pairing/create", json={"deviceLabel": "Cancelled Device"})
    ).json()
    assert (
        await client.post(
            f"/v1/auth/pairing/{cancelled['pairingId']}/cancel",
            headers={"X-Pairing-Poll-Token": "wrong"},
        )
    ).status_code == 401
    cancel_resp = await client.post(
        f"/v1/auth/pairing/{cancelled['pairingId']}/cancel",
        headers={"X-Pairing-Poll-Token": cancelled["pollToken"]},
    )
    assert cancel_resp.status_code == 204

    cancelled_status = await client.get(
        f"/v1/auth/pairing/{cancelled['pairingId']}/status",
        headers={"X-Pairing-Poll-Token": cancelled["pollToken"]},
    )
    assert cancelled_status.status_code == 410
    assert cancelled_status.json() == {"detail": "pairing_cancelled"}

    # 3. Family revoked after approval but before status consumption -> 410 pairing_cancelled.
    revoked_pair = (
        await client.post("/v1/auth/pairing/create", json={"deviceLabel": "Revoked Early"})
    ).json()
    approve = await client.post(
        "/v1/auth/pairing/approve",
        headers=bearer(tokens),
        json={"shortCode": revoked_pair["shortCode"]},
    )
    assert approve.status_code == 200
    family_id = approve.json()["familyId"]
    assert (
        await client.delete(f"/v1/auth/devices/{family_id}", headers=bearer(tokens))
    ).status_code == 204

    revoked_status = await client.get(
        f"/v1/auth/pairing/{revoked_pair['pairingId']}/status",
        headers={"X-Pairing-Poll-Token": revoked_pair["pollToken"]},
    )
    assert revoked_status.status_code == 410
    assert revoked_status.json() == {"detail": "pairing_cancelled"}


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


def test_alembic_0006_migration_chain() -> None:
    migration_path = (
        Path(__file__).resolve().parent.parent
        / "alembic"
        / "versions"
        / "0006_passwordless_auth.py"
    )
    spec = importlib.util.spec_from_file_location("0006_passwordless_auth", migration_path)
    assert spec is not None and spec.loader is not None
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    assert module.revision == "0006_passwordless_auth"
    assert module.down_revision == "0005_assistant_memories"


@pytest.mark.asyncio
async def test_concurrent_passkey_register_verify_consumes_challenge_once(
    client: AsyncClient, app
) -> None:
    import asyncio

    owner = await login(client, "concurrent-reg-owner")
    opt = (
        await client.post(
            "/v1/auth/passkeys/register/options",
            headers=bearer(owner),
            json={"deviceLabel": "Concurrent Key"},
        )
    ).json()

    async def attempt() -> int:
        auth = SoftwareAuthenticator()
        cred_json = auth.create_registration_credential(opt["optionsJson"])
        resp = await client.post(
            "/v1/auth/passkeys/register/verify",
            headers=bearer(owner),
            json={"challengeId": opt["challengeId"], "credentialJson": cred_json},
        )
        return resp.status_code

    statuses = await asyncio.gather(*(attempt() for _ in range(6)))
    assert statuses.count(201) == 1, statuses
    assert statuses.count(409) == 5, statuses

    async with app.state.database.sessions() as session:
        cred_count = len(
            (
                await session.execute(
                    select(PasskeyCredential).where(
                        PasskeyCredential.user_id == owner["user"]["id"]
                    )
                )
            ).scalars().all()
        )
    assert cred_count == 2


@pytest.mark.asyncio
async def test_concurrent_passkey_authenticate_verify_consumes_challenge_once(
    client: AsyncClient,
) -> None:
    import asyncio

    auth = SoftwareAuthenticator(sign_count=0)
    assert (await register(client, "concurrent-auth-user", authenticator=auth)).status_code == 201
    opt = (
        await client.post(
            "/v1/auth/passkeys/authenticate/options",
            json={"username": "concurrent-auth-user"},
        )
    ).json()
    cred_json = auth.create_authentication_credential(opt["optionsJson"], sign_count=0)

    async def attempt() -> int:
        resp = await client.post(
            "/v1/auth/passkeys/authenticate/verify",
            json={"challengeId": opt["challengeId"], "credentialJson": cred_json},
        )
        return resp.status_code

    statuses = await asyncio.gather(*(attempt() for _ in range(6)))
    assert statuses.count(200) == 1, statuses
    assert statuses.count(409) == 5, statuses


@pytest.mark.asyncio
async def test_concurrent_passkey_sign_count_rejects_parallel_same_counter(
    client: AsyncClient,
) -> None:
    import asyncio

    auth = SoftwareAuthenticator(sign_count=1)
    assert (await register(client, "concurrent-sc-user", authenticator=auth)).status_code == 201

    challenges_and_creds: list[tuple[str, str]] = []
    for _ in range(4):
        opt = (
            await client.post(
                "/v1/auth/passkeys/authenticate/options",
                json={"username": "concurrent-sc-user"},
            )
        ).json()
        cred_json = auth.create_authentication_credential(opt["optionsJson"], sign_count=2)
        challenges_and_creds.append((opt["challengeId"], cred_json))

    async def attempt(cid: str, cred: str) -> int:
        resp = await client.post(
            "/v1/auth/passkeys/authenticate/verify",
            json={"challengeId": cid, "credentialJson": cred},
        )
        return resp.status_code

    statuses = await asyncio.gather(*(attempt(cid, cred) for cid, cred in challenges_and_creds))
    assert statuses.count(200) == 1, statuses
    assert statuses.count(401) == 3, statuses


@pytest.mark.asyncio
async def test_concurrent_pairing_approve_is_single_use(
    client: AsyncClient,
) -> None:
    import asyncio

    owner = await login(client, "concurrent-pair-approve-owner")
    created_approve = (
        await client.post("/v1/auth/pairing/create", json={"deviceLabel": "Race Approve"})
    ).json()

    async def approve_attempt() -> int:
        resp = await client.post(
            "/v1/auth/pairing/approve",
            headers=bearer(owner),
            json={"shortCode": created_approve["shortCode"]},
        )
        return resp.status_code

    approve_statuses = await asyncio.gather(*(approve_attempt() for _ in range(6)))
    assert approve_statuses.count(200) == 1, approve_statuses
    assert approve_statuses.count(409) == 5, approve_statuses


@pytest.mark.asyncio
async def test_concurrent_pairing_status_issues_tokens_at_most_once(
    client: AsyncClient,
) -> None:
    import asyncio

    owner = await login(client, "concurrent-pair-status-owner")
    created_status = (
        await client.post("/v1/auth/pairing/create", json={"deviceLabel": "Race Status"})
    ).json()
    assert (
        await client.post(
            "/v1/auth/pairing/approve",
            headers=bearer(owner),
            json={"shortCode": created_status["shortCode"]},
        )
    ).status_code == 200

    async def status_attempt() -> int:
        resp = await client.get(
            f"/v1/auth/pairing/{created_status['pairingId']}/status",
            headers={"X-Pairing-Poll-Token": created_status["pollToken"]},
        )
        return resp.status_code

    poll_statuses = await asyncio.gather(*(status_attempt() for _ in range(6)))
    assert poll_statuses.count(200) == 1, poll_statuses
    assert poll_statuses.count(410) == 5, poll_statuses


@pytest.mark.asyncio
async def test_passkey_begin_registers_new_user_and_authenticates_existing_user(
    client: AsyncClient,
) -> None:
    auth = SoftwareAuthenticator()

    # Blank username returns discoverable authentication options.
    blank_begin = await client.post(
        "/v1/auth/passkeys/begin",
        json={"username": "   ", "deviceLabel": "Pixel 9"},
    )
    assert blank_begin.status_code == 200
    blank_body = blank_begin.json()
    assert blank_body["flow"] == "authenticate"
    blank_opts = json.loads(blank_body["optionsJson"])
    assert not blank_opts.get("allowCredentials")

    # Unknown username returns registration options and completes registration.
    reg_begin = await client.post(
        "/v1/auth/passkeys/begin",
        json={"username": "UnifiedUser", "deviceLabel": "Pixel 9"},
    )
    assert reg_begin.status_code == 200
    reg_body = reg_begin.json()
    assert reg_body["flow"] == "register"
    reg_verify = await client.post(
        "/v1/auth/passkeys/register/verify",
        json={
            "challengeId": reg_body["challengeId"],
            "credentialJson": auth.create_registration_credential(reg_body["optionsJson"]),
            "deviceLabel": "Pixel 9",
        },
    )
    assert reg_verify.status_code == 201
    assert reg_verify.json()["user"]["username"] == "unifieduser"

    # Existing username (different case) returns authentication options scoped to that user.
    auth_begin = await client.post(
        "/v1/auth/passkeys/begin",
        json={"username": "UNIFIEDUSER", "deviceLabel": "Pixel 9"},
    )
    assert auth_begin.status_code == 200
    auth_body = auth_begin.json()
    assert auth_body["flow"] == "authenticate"
    auth_opts = json.loads(auth_body["optionsJson"])
    assert len(auth_opts.get("allowCredentials", [])) == 1
    auth_verify = await client.post(
        "/v1/auth/passkeys/authenticate/verify",
        json={
            "challengeId": auth_body["challengeId"],
            "credentialJson": auth.create_authentication_credential(auth_body["optionsJson"]),
            "deviceLabel": "Pixel 9",
        },
    )
    assert auth_verify.status_code == 200
    assert auth_verify.json()["user"]["username"] == "unifieduser"

    # Discoverable flow (omitted username) also signs in the registered user.
    disc_begin = await client.post(
        "/v1/auth/passkeys/begin",
        json={"deviceLabel": "Pixel 9"},
    )
    assert disc_begin.status_code == 200
    disc_body = disc_begin.json()
    assert disc_body["flow"] == "authenticate"
    disc_verify = await client.post(
        "/v1/auth/passkeys/authenticate/verify",
        json={
            "challengeId": disc_body["challengeId"],
            "credentialJson": auth.create_authentication_credential(disc_body["optionsJson"]),
            "deviceLabel": "Pixel 9",
        },
    )
    assert disc_verify.status_code == 200
    assert disc_verify.json()["user"]["username"] == "unifieduser"


@pytest.mark.asyncio
async def test_passkey_begin_respects_max_users_cap_for_new_users_but_allows_existing(
    tmp_path,
) -> None:
    settings = Settings(
        environment="test",
        database_url=f"sqlite+aiosqlite:///{tmp_path / 'nyx-begin-cap.db'}",
        jwt_secret=TEST_JWT_SECRET,
        max_users=1,
    )
    application = create_app(settings)
    async with application.state.database.engine.begin() as connection:
        await connection.run_sync(Base.metadata.create_all)

    try:
        async with AsyncClient(
            transport=ASGITransport(app=application),
            base_url="http://test",
        ) as capped_client:
            auth = SoftwareAuthenticator()
            first = await capped_client.post(
                "/v1/auth/passkeys/begin",
                json={"username": "only-user", "deviceLabel": "Phone"},
            )
            assert first.status_code == 200
            assert first.json()["flow"] == "register"
            created = await capped_client.post(
                "/v1/auth/passkeys/register/verify",
                json={
                    "challengeId": first.json()["challengeId"],
                    "credentialJson": auth.create_registration_credential(first.json()["optionsJson"]),
                    "deviceLabel": "Phone",
                },
            )
            assert created.status_code == 201

            # New user blocked when cap reached.
            second = await capped_client.post(
                "/v1/auth/passkeys/begin",
                json={"username": "second-user", "deviceLabel": "Phone"},
            )
            assert second.status_code == 403
            assert second.json() == {"detail": "registration_closed"}

            # Existing user still gets authenticate options even when cap is full.
            existing = await capped_client.post(
                "/v1/auth/passkeys/begin",
                json={"username": "only-user", "deviceLabel": "Phone"},
            )
            assert existing.status_code == 200
            assert existing.json()["flow"] == "authenticate"
    finally:
        await application.state.database.dispose()


@pytest.mark.asyncio
async def test_passkey_begin_edge_cases_no_passkeys_and_invalid_username(
    client: AsyncClient,
    app,
) -> None:
    # Invalid short username rejected with 422.
    invalid = await client.post(
        "/v1/auth/passkeys/begin",
        json={"username": "ab", "deviceLabel": "Phone"},
    )
    assert invalid.status_code == 422

    # Existing legacy user with zero passkeys returns 409 account_has_no_passkeys.
    async with app.state.database.sessions() as session:
        async with session.begin():
            session.add(User(username="legacy-nopk", display_name="Legacy"))

    legacy = await client.post(
        "/v1/auth/passkeys/begin",
        json={"username": "legacy-nopk", "deviceLabel": "Phone"},
    )
    assert legacy.status_code == 409
    assert legacy.json() == {"detail": "account_has_no_passkeys"}


@pytest.mark.asyncio
async def test_pairing_create_is_rate_limited_per_ip(client: AsyncClient) -> None:
    from app.routers.auth import PAIRING_CREATE_RATE_LIMIT

    statuses: list[int] = []
    for _ in range(PAIRING_CREATE_RATE_LIMIT):
        response = await client.post(
            "/v1/auth/pairing/create",
            json={"deviceLabel": "Attacker phone"},
            headers={"X-Forwarded-For": "198.51.100.9"},
        )
        statuses.append(response.status_code)
    assert statuses == [201] * PAIRING_CREATE_RATE_LIMIT

    blocked = await client.post(
        "/v1/auth/pairing/create",
        json={"deviceLabel": "Attacker phone"},
        headers={"X-Forwarded-For": "198.51.100.9"},
    )
    assert blocked.status_code == 429
    assert blocked.json() == {"detail": "rate_limited"}
    assert blocked.headers.get("retry-after") == "60"

    # A different address has its own budget: the limit is per client, not global.
    other = await client.post(
        "/v1/auth/pairing/create",
        json={"deviceLabel": "Legit phone"},
        headers={"X-Forwarded-For": "198.51.100.10"},
    )
    assert other.status_code == 201


@pytest.mark.asyncio
async def test_pairing_create_caps_concurrent_pending_requests(
    client: AsyncClient, monkeypatch: pytest.MonkeyPatch
) -> None:
    import app.routers.auth as auth_router

    monkeypatch.setattr(auth_router, "MAX_PENDING_PAIRING_REQUESTS", 2)
    statuses = []
    for index in range(3):
        response = await client.post(
            "/v1/auth/pairing/create",
            json={"deviceLabel": f"Phone {index}"},
            headers={"X-Forwarded-For": f"198.51.100.{20 + index}"},
        )
        statuses.append(response.status_code)
    assert statuses == [201, 201, 503]


@pytest.mark.asyncio
async def test_pairing_lookup_exposes_requester_address(client: AsyncClient) -> None:
    tokens = await login(client, "pairing-ip-user")
    created = await client.post(
        "/v1/auth/pairing/create",
        json={"deviceLabel": "New phone"},
        headers={"X-Forwarded-For": "203.0.113.7"},
    )
    assert created.status_code == 201
    payload = created.json()

    lookup = await client.post(
        "/v1/auth/pairing/lookup",
        json={"shortCode": payload["shortCode"]},
        headers=bearer(tokens),
    )
    assert lookup.status_code == 200
    body = lookup.json()
    assert body["deviceLabel"] == "New phone"
    assert body["requesterIp"] == "203.0.113.7"


@pytest.mark.asyncio
async def test_passkey_begin_is_rate_limited(client: AsyncClient) -> None:
    from app.routers.auth import PASSKEY_OPTIONS_RATE_LIMIT

    last_status = 200
    for _ in range(PASSKEY_OPTIONS_RATE_LIMIT + 1):
        response = await client.post(
            "/v1/auth/passkeys/begin",
            json={"username": None, "deviceLabel": "Phone"},
            headers={"X-Forwarded-For": "198.51.100.77"},
        )
        last_status = response.status_code
    assert last_status == 429


@pytest.mark.asyncio
async def test_prune_removes_expired_auth_rows(app) -> None:
    from app.maintenance import prune_ephemeral_auth_rows
    from app.models import AuthRateLimit, DevicePairingRequest, WebAuthnChallenge

    now = utc_now()
    stale = now - timedelta(days=2)
    async with app.state.database.sessions() as session:
        async with session.begin():
            session.add(
                WebAuthnChallenge(
                    id="challenge-stale",
                    challenge="challenge-stale",
                    flow="registration",
                    expires_at=stale,
                )
            )
            session.add(
                DevicePairingRequest(
                    id="pairing-stale",
                    short_code="STALE123",
                    qr_token_hash="a" * 64,
                    poll_token_hash="b" * 64,
                    device_label="Old phone",
                    status="expired",
                    expires_at=stale,
                    created_at=stale,
                )
            )
            session.add(
                AuthRateLimit(
                    key="pairing_create:1.2.3.4",
                    window_started_at=stale,
                    attempts=4,
                )
            )

    counts = await prune_ephemeral_auth_rows(app.state.database, now=now)
    assert counts["webauthn_challenges"] >= 1
    assert counts["device_pairing_requests"] >= 1
    assert counts["auth_rate_limits"] >= 1

    async with app.state.database.sessions() as session:
        leftover_challenge = await session.get(WebAuthnChallenge, "challenge-stale")
        leftover_pairing = await session.get(DevicePairingRequest, "pairing-stale")
        leftover_limit = await session.get(AuthRateLimit, "pairing_create:1.2.3.4")
    assert leftover_challenge is None
    assert leftover_pairing is None
    assert leftover_limit is None
