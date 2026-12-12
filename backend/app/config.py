from functools import cached_property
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
    google_client_ids: str = ""
    log_level: str = "INFO"
    max_request_bytes: int = Field(default=1_048_576, ge=1024, le=10_485_760)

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

    @model_validator(mode="after")
    def validate_production_safety(self) -> "Settings":
        secret = self.jwt_secret.get_secret_value().encode("utf-8")
        if len(secret) < 32:
            raise ValueError("JWT_SECRET must contain at least 32 UTF-8 bytes")
        if self.environment == "production" and not self.database_url.startswith(
            "postgresql+asyncpg://"
        ):
            raise ValueError("DATABASE_URL must be an async PostgreSQL URL in production")
        return self

    @cached_property
    def google_client_id_list(self) -> list[str]:
        return [client_id.strip() for client_id in self.google_client_ids.split(",") if client_id.strip()]
