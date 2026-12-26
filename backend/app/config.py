from typing import Literal

from pydantic import Field, SecretStr, field_validator, model_validator
from pydantic_settings import BaseSettings, SettingsConfigDict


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

    # Hermes AI planning assistant (Ollama Cloud or self-hosted compatible endpoint).
    ollama_base_url: str = "https://ollama.com/api"
    ollama_model: str = "deepseek-v4.1-flash"
    ollama_api_key: SecretStr | None = None
    ollama_timeout_seconds: float = Field(default=90.0, ge=5.0, le=300.0)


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

    @field_validator("ollama_base_url", "ollama_model", mode="before")
    @classmethod
    def normalize_ollama_strings(cls, value: object) -> object:
        return value.strip() if isinstance(value, str) else value

    @field_validator("ollama_api_key", mode="before")
    @classmethod
    def normalize_ollama_api_key(cls, value: object) -> object:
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
