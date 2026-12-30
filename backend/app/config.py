import base64
import re
from typing import Literal
from urllib.parse import urlparse

from pydantic import Field, SecretStr, field_validator, model_validator
from pydantic_settings import BaseSettings, SettingsConfigDict

_SHA256_FINGERPRINT_RE = re.compile(r"^([0-9A-F]{2}:){31}[0-9A-F]{2}$")
_DEFAULT_ASSETLINKS_FINGERPRINTS = (
    "A5:54:6F:81:A7:96:99:A2:65:5B:7D:58:2C:7E:88:62:A6:95:24:05:F4:31:51:2B:40:F5:73:58:E0:90:AF:1C,"
    "55:54:38:FD:99:A4:09:A0:C2:FD:D7:3B:45:9E:FA:E1:95:17:B0:E8:D3:C9:4C:61:7B:CA:87:52:7B:2C:84:B2"
)


class Settings(BaseSettings):
    """Environment-backed settings. Secrets are never included in logs."""

    model_config = SettingsConfigDict(
        env_file=".env",
        env_file_encoding="utf-8",
        case_sensitive=False,
        extra="ignore",
    )

    environment: str = "development"
    database_url: str
    jwt_secret: SecretStr
    jwt_algorithm: Literal["HS256"] = "HS256"
    access_token_minutes: int = Field(default=30, ge=5, le=1440)
    refresh_token_days: int = Field(default=30, ge=1, le=365)
    log_level: str = "INFO"
    max_request_bytes: int = Field(default=1_048_576, ge=1024, le=10_485_760)

    # Railway serverless: a null pool avoids idle PostgreSQL connections keeping the
    # container awake. Pooled mode is the better choice for an always-on deployment.
    database_pool_mode: Literal["pooled", "null"] = "pooled"
    database_pool_size: int = Field(default=5, ge=1, le=50)
    database_max_overflow: int = Field(default=10, ge=0, le=100)
    database_pool_timeout_seconds: int = Field(default=30, ge=1, le=300)

    # "local" is correct for one replica. "postgres" fans invalidations out over
    # LISTEN/NOTIFY so any replica can deliver a push to a socket on any other replica.
    realtime_mode: Literal["local", "postgres", "off"] = "local"
    realtime_channel: str = "nyx_realtime"

    # Passwordless WebAuthn / AssetLinks / QR Device Pairing
    webauthn_rp_id: str = "nyx.parag.tech"
    webauthn_rp_name: str = "Nyx"
    webauthn_allowed_origins: str = ""
    assetlinks_package_name: str = "tech.parag.nyx"
    assetlinks_sha256_fingerprints: str = _DEFAULT_ASSETLINKS_FINGERPRINTS
    apk_download_url: str = (
        "https://github.com/paragmraw/nyx/releases/latest/download/nyx-release.apk"
    )
    # Rolling update channel. .github/workflows/android-rolling-release.yml publishes a prerelease
    # tagged rolling-main on every push to main; version.json sits next to the APK and is what the
    # phone reads to decide whether an update exists. A blank manifest URL disables the fetch and
    # /v1/app/latest then serves the plain download link with versionCode 0 ("unknown").
    app_update_channel: str = "main"
    app_release_manifest_url: str = (
        "https://github.com/paragmraw/nyx/releases/download/rolling-main/version.json"
    )
    app_release_cache_seconds: int = Field(default=300, ge=30, le=86_400)
    webauthn_challenge_ttl_seconds: int = Field(default=300, ge=30, le=900)
    pairing_ttl_seconds: int = Field(default=150, ge=60, le=300)
    max_users: int = Field(default=3, ge=0, le=100)

    # Nyx AI planning assistant (Ollama Cloud or self-hosted compatible endpoint).
    ollama_base_url: str = "https://ollama.com/api"
    ollama_model: str = "deepseek-v4.1-flash"
    ollama_api_key: SecretStr | None = None
    ollama_timeout_seconds: float = Field(default=90.0, ge=5.0, le=300.0)

    # External Calendar OAuth (optional)
    google_oauth_client_id: str = ""
    google_oauth_client_secret: SecretStr | None = None
    microsoft_oauth_client_id: str = ""
    microsoft_oauth_client_secret: SecretStr | None = None
    calendar_oauth_redirect_base_url: str = ""


    @field_validator("database_url", mode="before")
    @classmethod
    def normalize_database_url(cls, value: object) -> object:
        if not isinstance(value, str):
            return value
        value = value.strip()
        if value.startswith("postgres://"):
            return value.replace("postgres://", "postgresql+asyncpg://", 1)
        if value.startswith("postgresql://"):
            return value.replace("postgresql://", "postgresql+asyncpg://", 1)
        return value

    @field_validator("environment", "log_level", mode="before")
    @classmethod
    def normalize_strings(cls, value: object) -> object:
        return value.strip().lower() if isinstance(value, str) else value

    @field_validator(
        "webauthn_rp_id",
        "webauthn_rp_name",
        "webauthn_allowed_origins",
        "assetlinks_package_name",
        "apk_download_url",
        "app_update_channel",
        "app_release_manifest_url",
        "ollama_base_url",
        "ollama_model",
        "google_oauth_client_id",
        "microsoft_oauth_client_id",
        "calendar_oauth_redirect_base_url",
        mode="before",
    )
    @classmethod
    def strip_strings(cls, value: object) -> object:
        return value.strip() if isinstance(value, str) else value

    @field_validator("webauthn_rp_id", "webauthn_rp_name", "assetlinks_package_name")
    @classmethod
    def validate_non_empty_auth_setting(cls, value: str) -> str:
        if not value:
            raise ValueError("WebAuthn/AssetLinks setting must not be empty")
        return value

    @field_validator("apk_download_url")
    @classmethod
    def validate_apk_download_url(cls, value: str) -> str:
        if not value:
            return ""
        parsed = urlparse(value)
        if parsed.scheme != "https" or not parsed.netloc:
            raise ValueError("APK_DOWNLOAD_URL must be an https:// URL")
        return value

    @field_validator("app_release_manifest_url")
    @classmethod
    def validate_app_release_manifest_url(cls, value: str) -> str:
        if not value:
            return ""
        parsed = urlparse(value)
        if parsed.scheme != "https" or not parsed.netloc:
            raise ValueError("APP_RELEASE_MANIFEST_URL must be an https:// URL")
        return value

    @field_validator("assetlinks_sha256_fingerprints", mode="before")
    @classmethod
    def normalize_and_validate_fingerprints(cls, value: object) -> object:
        if not isinstance(value, str):
            return value
        tokens: list[str] = []
        for raw in value.split(","):
            cleaned = raw.strip().upper()
            if not cleaned:
                continue
            if not _SHA256_FINGERPRINT_RE.match(cleaned):
                raise ValueError(
                    "ASSETLINKS_SHA256_FINGERPRINTS entries must be colon-separated 32-byte uppercase hex SHA-256 digests"
                )
            if cleaned not in tokens:
                tokens.append(cleaned)
        return ",".join(tokens)

    @field_validator(
        "ollama_api_key",
        "google_oauth_client_secret",
        "microsoft_oauth_client_secret",
        mode="before",
    )
    @classmethod
    def normalize_optional_secret(cls, value: object) -> object:
        if isinstance(value, str):
            stripped = value.strip()
            return stripped if stripped else None
        return value

    @field_validator("realtime_channel")
    @classmethod
    def validate_realtime_channel(cls, value: str) -> str:
        if not value.isidentifier():
            raise ValueError("REALTIME_CHANNEL must be a PostgreSQL identifier")
        return value

    @model_validator(mode="after")
    def validate_production_safety(self) -> "Settings":
        secret = self.jwt_secret.get_secret_value().encode("utf-8")
        if len(secret) < 32:
            raise ValueError("JWT_SECRET must contain at least 32 UTF-8 bytes")
        if self.environment == "production" and not self.database_url.startswith(
            "postgresql+asyncpg://"
        ):
            raise ValueError("DATABASE_URL must be an async PostgreSQL URL in production")
        if self.realtime_mode == "postgres" and self.database_url.startswith("sqlite"):
            raise ValueError("REALTIME_MODE=postgres requires a PostgreSQL DATABASE_URL")
        return self

    def parsed_assetlinks_fingerprints(self) -> list[str]:
        result: list[str] = []
        for raw in self.assetlinks_sha256_fingerprints.split(","):
            cleaned = raw.strip().upper()
            if cleaned and cleaned not in result:
                result.append(cleaned)
        return result

    def expected_webauthn_origins(self) -> list[str]:
        origins: list[str] = [f"https://{self.webauthn_rp_id}"]
        for raw in self.webauthn_allowed_origins.split(","):
            cleaned = raw.strip()
            if cleaned and cleaned not in origins:
                origins.append(cleaned)
        for fingerprint in self.parsed_assetlinks_fingerprints():
            raw_bytes = bytes.fromhex(fingerprint.replace(":", ""))
            b64url = base64.urlsafe_b64encode(raw_bytes).rstrip(b"=").decode("ascii")
            android_origin = f"android:apk-key-hash:{b64url}"
            if android_origin not in origins:
                origins.append(android_origin)
        return origins
