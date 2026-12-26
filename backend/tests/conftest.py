import os

# app.main creates the Uvicorn application at import time. These are test-only values.
os.environ.setdefault("DATABASE_URL", "sqlite+aiosqlite:///./nyx-import.db")
os.environ.setdefault("JWT_SECRET", "test-import-secret-with-at-least-32-bytes")

import hashlib
import json
import secrets
import struct
from collections.abc import AsyncIterator
from typing import Any
from weakref import WeakKeyDictionary

import cbor2
import pytest_asyncio
from cryptography.hazmat.primitives import hashes
from cryptography.hazmat.primitives.asymmetric import ec
from httpx import ASGITransport, AsyncClient, Response
from webauthn.helpers import base64url_to_bytes, bytes_to_base64url

from app.config import Settings
from app.database import Base
from app.main import create_app

TEST_JWT_SECRET = "test-application-secret-with-at-least-32-bytes"
DEFAULT_RP_ID = "nyx.parag.tech"
DEFAULT_ORIGIN = f"https://{DEFAULT_RP_ID}"
DEFAULT_AAGUID = bytes.fromhex("ea9b8d664d011d213ce4b6b48cb575d4")

_CLIENT_AUTHENTICATORS: WeakKeyDictionary[AsyncClient, dict[str, "SoftwareAuthenticator"]] = (
    WeakKeyDictionary()
)


class SoftwareAuthenticator:
    """Software WebAuthn CTAP2 / ECDSA P-256 authenticator for tests."""

    def __init__(
        self,
        *,
        rp_id: str = DEFAULT_RP_ID,
        origin: str = DEFAULT_ORIGIN,
        credential_id: bytes | None = None,
        aaguid: bytes = DEFAULT_AAGUID,
        sign_count: int = 0,
        backup_eligible: bool = True,
        backup_state: bool = True,
        transports: tuple[str, ...] = ("internal", "hybrid"),
    ) -> None:
        self.rp_id = rp_id
        self.origin = origin
        self.credential_id = credential_id or secrets.token_bytes(32)
        self.aaguid = aaguid
        self.sign_count = sign_count
        self.backup_eligible = backup_eligible
        self.backup_state = backup_state
        self.transports = list(transports)
        self.private_key = ec.generate_private_key(ec.SECP256R1())

    @property
    def credential_id_b64(self) -> str:
        return bytes_to_base64url(self.credential_id)

    def _cose_public_key(self) -> bytes:
        numbers = self.private_key.public_key().public_numbers()
        x_bytes = numbers.x.to_bytes(32, "big")
        y_bytes = numbers.y.to_bytes(32, "big")
        cose_key = {
            1: 2,  # kty: EC2
            3: -7,  # alg: ES256
            -1: 1,  # crv: P-256
            -2: x_bytes,
            -3: y_bytes,
        }
        return cbor2.dumps(cose_key)

    @staticmethod
    def _build_flags(
        *,
        user_present: bool,
        user_verified: bool,
        backup_eligible: bool,
        backup_state: bool,
        attested_data: bool,
    ) -> int:
        flags = 0
        if user_present:
            flags |= 0x01
        if user_verified:
            flags |= 0x04
        if backup_eligible:
            flags |= 0x08
        if backup_state:
            flags |= 0x10
        if attested_data:
            flags |= 0x40
        return flags

    def create_registration_credential(
        self,
        options_json: str,
        *,
        origin: str | None = None,
        rp_id: str | None = None,
        user_present: bool = True,
        user_verified: bool = True,
        sign_count: int | None = None,
        backup_eligible: bool | None = None,
        backup_state: bool | None = None,
        transports: list[str] | None = None,
    ) -> str:
        options = json.loads(options_json)
        effective_rp_id = rp_id or options["rp"]["id"]
        effective_origin = origin or self.origin
        effective_sign_count = self.sign_count if sign_count is None else sign_count
        effective_be = self.backup_eligible if backup_eligible is None else backup_eligible
        effective_bs = self.backup_state if backup_state is None else backup_state
        effective_transports = self.transports if transports is None else transports

        rp_id_hash = hashlib.sha256(effective_rp_id.encode("utf-8")).digest()
        flags = self._build_flags(
            user_present=user_present,
            user_verified=user_verified,
            backup_eligible=effective_be,
            backup_state=effective_bs,
            attested_data=True,
        )
        cose_key = self._cose_public_key()
        attested_cred_data = (
            self.aaguid
            + struct.pack(">H", len(self.credential_id))
            + self.credential_id
            + cose_key
        )
        auth_data = rp_id_hash + bytes([flags]) + struct.pack(">I", effective_sign_count) + attested_cred_data
        attestation_object = cbor2.dumps(
            {
                "fmt": "none",
                "attStmt": {},
                "authData": auth_data,
            }
        )
        client_data = json.dumps(
            {
                "type": "webauthn.create",
                "challenge": options["challenge"],
                "origin": effective_origin,
                "crossOrigin": False,
            },
            separators=(",", ":"),
        ).encode("utf-8")

        payload = {
            "id": self.credential_id_b64,
            "rawId": self.credential_id_b64,
            "type": "public-key",
            "authenticatorAttachment": "platform",
            "response": {
                "attestationObject": bytes_to_base64url(attestation_object),
                "clientDataJSON": bytes_to_base64url(client_data),
                "transports": effective_transports,
            },
        }
        return json.dumps(payload)

    def create_authentication_credential(
        self,
        options_json: str,
        *,
        origin: str | None = None,
        rp_id: str | None = None,
        user_present: bool = True,
        user_verified: bool = True,
        sign_count: int | None = None,
        increment_sign_count: int = 0,
        user_handle: bytes | None = None,
        tamper_signature: bool = False,
    ) -> str:
        options = json.loads(options_json)
        effective_rp_id = rp_id or options["rpId"]
        effective_origin = origin or self.origin
        if sign_count is not None:
            effective_sign_count = sign_count
        else:
            self.sign_count += increment_sign_count
            effective_sign_count = self.sign_count

        rp_id_hash = hashlib.sha256(effective_rp_id.encode("utf-8")).digest()
        flags = self._build_flags(
            user_present=user_present,
            user_verified=user_verified,
            backup_eligible=self.backup_eligible,
            backup_state=self.backup_state,
            attested_data=False,
        )
        auth_data = rp_id_hash + bytes([flags]) + struct.pack(">I", effective_sign_count)
        client_data = json.dumps(
            {
                "type": "webauthn.get",
                "challenge": options["challenge"],
                "origin": effective_origin,
                "crossOrigin": False,
            },
            separators=(",", ":"),
        ).encode("utf-8")

        signed_payload = auth_data + hashlib.sha256(client_data).digest()
        signature = bytearray(self.private_key.sign(signed_payload, ec.ECDSA(hashes.SHA256())))
        if tamper_signature:
            signature[-1] ^= 0xFF

        response_obj: dict[str, Any] = {
            "authenticatorData": bytes_to_base64url(auth_data),
            "clientDataJSON": bytes_to_base64url(client_data),
            "signature": bytes_to_base64url(bytes(signature)),
        }
        if user_handle is not None:
            response_obj["userHandle"] = bytes_to_base64url(user_handle)

        payload = {
            "id": self.credential_id_b64,
            "rawId": self.credential_id_b64,
            "type": "public-key",
            "authenticatorAttachment": "platform",
            "response": response_obj,
        }
        return json.dumps(payload)


def android_apk_key_hash_origin(fingerprint: str) -> str:
    raw_bytes = bytes.fromhex(fingerprint.replace(":", ""))
    return f"android:apk-key-hash:{bytes_to_base64url(raw_bytes)}"


@pytest_asyncio.fixture
async def app(tmp_path) -> AsyncIterator:
    settings = Settings(
        environment="test",
        database_url=f"sqlite+aiosqlite:///{tmp_path / 'nyx-test.db'}",
        jwt_secret=TEST_JWT_SECRET,
        access_token_minutes=30,
        refresh_token_days=30,
        max_users=0,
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
    *,
    display_name: str | None = None,
    device_label: str = "Test Android",
    authenticator: SoftwareAuthenticator | None = None,
    origin: str | None = None,
) -> Response:
    options_payload: dict[str, Any] = {
        "username": username,
        "deviceLabel": device_label,
    }
    if display_name is not None:
        options_payload["displayName"] = display_name

    options_resp = await client.post(
        "/v1/auth/passkeys/register/options",
        json=options_payload,
    )
    if options_resp.status_code != 200:
        return options_resp

    options_body = options_resp.json()
    auth = authenticator or SoftwareAuthenticator(origin=origin or DEFAULT_ORIGIN)
    credential_json = auth.create_registration_credential(
        options_body["optionsJson"],
        origin=origin,
    )
    verify_resp = await client.post(
        "/v1/auth/passkeys/register/verify",
        json={
            "challengeId": options_body["challengeId"],
            "credentialJson": credential_json,
            "deviceLabel": device_label,
        },
    )
    if verify_resp.status_code == 201:
        registry = _CLIENT_AUTHENTICATORS.setdefault(client, {})
        registry[username.strip().lower()] = auth
    return verify_resp


async def sign_in(
    client: AsyncClient,
    username: str | None = "test-user",
    *,
    authenticator: SoftwareAuthenticator | None = None,
    device_label: str = "Test Android",
    origin: str | None = None,
    increment_sign_count: int = 0,
) -> dict[str, Any]:
    """Signs in to an already registered account using its software passkey."""
    auth = authenticator
    if auth is None:
        assert username is not None, "Provide authenticator or registered username"
        auth = _CLIENT_AUTHENTICATORS[client][username.strip().lower()]

    req_body: dict[str, Any] = {}
    if username is not None:
        req_body["username"] = username

    options_resp = await client.post(
        "/v1/auth/passkeys/authenticate/options",
        json=req_body,
    )
    assert options_resp.status_code == 200, options_resp.text
    options_body = options_resp.json()
    credential_json = auth.create_authentication_credential(
        options_body["optionsJson"],
        origin=origin,
        increment_sign_count=increment_sign_count,
    )
    verify_resp = await client.post(
        "/v1/auth/passkeys/authenticate/verify",
        json={
            "challengeId": options_body["challengeId"],
            "credentialJson": credential_json,
            "deviceLabel": device_label,
        },
    )
    assert verify_resp.status_code == 200, verify_resp.text
    return verify_resp.json()


async def login(
    client: AsyncClient,
    username: str = "test-user",
    *,
    device_label: str = "Test Android",
    origin: str | None = None,
) -> dict[str, Any]:
    """Creates the account via passkey if it does not exist yet, or signs in to it."""
    key = username.strip().lower()
    registry = _CLIENT_AUTHENTICATORS.get(client, {})
    if key in registry:
        return await sign_in(
            client,
            username=username,
            authenticator=registry[key],
            device_label=device_label,
            origin=origin,
        )

    created = await register(
        client,
        username=username,
        device_label=device_label,
        origin=origin,
    )
    assert created.status_code == 201, created.text
    return created.json()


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
