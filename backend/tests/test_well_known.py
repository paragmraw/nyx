import base64

import pytest
from httpx import ASGITransport, AsyncClient
from pydantic import ValidationError

from app.config import Settings
from app.database import Base
from app.main import create_app
from tests.conftest import TEST_JWT_SECRET

DEBUG_SHA256 = "A5:54:6F:81:A7:96:99:A2:65:5B:7D:58:2C:7E:88:62:A6:95:24:05:F4:31:51:2B:40:F5:73:58:E0:90:AF:1C"
UPLOAD_SHA256 = "55:54:38:FD:99:A4:09:A0:C2:FD:D7:3B:45:9E:FA:E1:95:17:B0:E8:D3:C9:4C:61:7B:CA:87:52:7B:2C:84:B2"


@pytest.mark.asyncio
async def test_assetlinks_json_returns_expected_relations_package_and_fingerprints(
    client: AsyncClient,
) -> None:
    response = await client.get("/.well-known/assetlinks.json")

    assert response.status_code == 200
    assert response.headers["content-type"].startswith("application/json")
    body = response.json()
    assert isinstance(body, list)
    assert len(body) == 1

    statement = body[0]
    assert statement["relation"] == [
        "delegate_permission/common.handle_all_urls",
        "delegate_permission/common.get_login_creds",
    ]
    assert statement["target"] == {
        "namespace": "android_app",
        "package_name": "tech.parag.nyx",
        "sha256_cert_fingerprints": [DEBUG_SHA256, UPLOAD_SHA256],
    }


@pytest.mark.asyncio
async def test_assetlinks_json_reflects_custom_settings(tmp_path) -> None:
    custom_fp = "00:11:22:33:44:55:66:77:88:99:AA:BB:CC:DD:EE:FF:00:11:22:33:44:55:66:77:88:99:AA:BB:CC:DD:EE:FF"
    settings = Settings(
        environment="test",
        database_url=f"sqlite+aiosqlite:///{tmp_path / 'custom-assetlinks.db'}",
        jwt_secret=TEST_JWT_SECRET,
        assetlinks_package_name="com.nyx.staging",
        assetlinks_sha256_fingerprints=custom_fp.lower(),
    )
    application = create_app(settings)
    async with application.state.database.engine.begin() as connection:
        await connection.run_sync(Base.metadata.create_all)
    try:
        async with AsyncClient(
            transport=ASGITransport(app=application),
            base_url="http://test",
        ) as custom_client:
            response = await custom_client.get("/.well-known/assetlinks.json")
            assert response.status_code == 200
            assert response.json()[0]["target"] == {
                "namespace": "android_app",
                "package_name": "com.nyx.staging",
                "sha256_cert_fingerprints": [custom_fp],
            }
    finally:
        await application.state.database.dispose()


def test_expected_webauthn_origins_derives_android_apk_key_hash_accurately() -> None:
    settings = Settings(
        database_url="sqlite+aiosqlite:///:memory:",
        jwt_secret=TEST_JWT_SECRET,
        webauthn_rp_id="nyx.example.com",
        webauthn_allowed_origins="http://10.0.2.2:8000, https://nyx.example.com",
        assetlinks_sha256_fingerprints=f"{DEBUG_SHA256}, {UPLOAD_SHA256}",
    )

    expected_debug_hash = (
        base64.urlsafe_b64encode(bytes.fromhex(DEBUG_SHA256.replace(":", "")))
        .rstrip(b"=")
        .decode("ascii")
    )
    expected_upload_hash = (
        base64.urlsafe_b64encode(bytes.fromhex(UPLOAD_SHA256.replace(":", "")))
        .rstrip(b"=")
        .decode("ascii")
    )

    origins = settings.expected_webauthn_origins()
    assert origins == [
        "https://nyx.example.com",
        "http://10.0.2.2:8000",
        f"android:apk-key-hash:{expected_debug_hash}",
        f"android:apk-key-hash:{expected_upload_hash}",
    ]
    assert origins[2] == "android:apk-key-hash:pVRvgaeWmaJlW31YLH6IYqaVJAX0MVErQPVzWOCQrxw"


@pytest.mark.parametrize(
    "bad_fingerprint",
    [
        "not-hex",
        "AA:BB:CC",
        "ZZ:54:6F:81:A7:96:99:A2:65:5B:7D:58:2C:7E:88:62:A6:95:24:05:F4:31:51:2B:40:F5:73:58:E0:90:AF:1C",
    ],
)
def test_invalid_assetlinks_fingerprint_is_rejected(bad_fingerprint: str) -> None:
    with pytest.raises(ValidationError):
        Settings(
            database_url="sqlite+aiosqlite:///:memory:",
            jwt_secret=TEST_JWT_SECRET,
            assetlinks_sha256_fingerprints=bad_fingerprint,
        )
