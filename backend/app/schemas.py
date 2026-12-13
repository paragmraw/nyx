import json
from typing import Any, Literal

from pydantic import BaseModel, ConfigDict, Field, field_validator
from pydantic.alias_generators import to_camel

ALLOWED_ENTITY_TYPES = frozenset(
    {
        "folders",
        "task_lists",
        "task_sections",
        "tags",
        "tasks",
        "task_tag_cross_ref",
        "checklist_items",
        "task_reminders",
        "task_comments",
        "task_templates",
        "habits",
        "habit_logs",
        "focus_sessions",
        "countdowns",
        "custom_filters",
        "eisenhower_matrix_views",
        "matrix_quadrant_configs",
    }
)
MAX_PAYLOAD_BYTES = 65_536
MAX_INT64 = 9_223_372_036_854_775_807


class ApiModel(BaseModel):
    model_config = ConfigDict(
        alias_generator=to_camel,
        populate_by_name=True,
        from_attributes=True,
    )


class RequestModel(ApiModel):
    model_config = ConfigDict(
        alias_generator=to_camel,
        populate_by_name=True,
        extra="forbid",
    )


class HealthResponse(ApiModel):
    status: Literal["ok", "degraded"]
    database: Literal["ready", "unavailable"]


USERNAME_PATTERN = r"^[A-Za-z0-9._-]+$"


class RegisterRequest(RequestModel):
    """A new account. The username is stored lowercased, so uniqueness is case-insensitive."""

    username: str = Field(min_length=3, max_length=32, pattern=USERNAME_PATTERN)
    password: str = Field(min_length=8, max_length=128)


class LoginRequest(RequestModel):
    # Login is deliberately laxer than registration: unknown or legacy usernames must fail with
    # one generic credential error instead of a distinguishing 422 shape.
    username: str = Field(min_length=1, max_length=32)
    password: str = Field(min_length=1, max_length=128)


class RecoverRequest(RequestModel):
    username: str = Field(min_length=1, max_length=32)
    # Grouping hyphens and case are normalised server-side, so the field only bounds the size.
    recovery_code: str = Field(min_length=1, max_length=64)
    new_password: str = Field(min_length=8, max_length=128)


class ChangePasswordRequest(RequestModel):
    current_password: str = Field(min_length=1, max_length=128)
    new_password: str = Field(min_length=8, max_length=128)


class RefreshRequest(RequestModel):
    refresh_token: str = Field(min_length=1, max_length=8192)


class LogoutRequest(RequestModel):
    refresh_token: str = Field(min_length=1, max_length=8192)


class UserResponse(ApiModel):
    id: str
    username: str
    display_name: str


class TokenResponse(ApiModel):
    access_token: str
    refresh_token: str
    token_type: Literal["bearer"] = "bearer"
    expires_in: int
    user: UserResponse


class CredentialResponse(TokenResponse):
    """A token pair plus the one-and-only-once view of the account's recovery code."""

    recovery_code: str


class RecoveryCodeResponse(ApiModel):
    recovery_code: str


class RemoteChange(ApiModel):
    entity_type: str
    entity_id: str
    version: int = Field(ge=1, le=MAX_INT64)
    updated_at_millis: int = Field(ge=0, le=MAX_INT64)
    deleted: bool
    payload: dict[str, Any]


class PullResponse(ApiModel):
    changes: list[RemoteChange]
    next_cursor: int = Field(ge=0)
    has_more: bool


class PushChange(RequestModel):
    entity_type: str = Field(min_length=1, max_length=64)
    entity_id: str = Field(min_length=1, max_length=128)
    base_version: int = Field(ge=0, le=MAX_INT64)
    updated_at_millis: int = Field(ge=0, le=MAX_INT64)
    deleted: bool = False
    payload: dict[str, Any]

    @field_validator("entity_type")
    @classmethod
    def validate_entity_type(cls, value: str) -> str:
        if value not in ALLOWED_ENTITY_TYPES:
            raise ValueError("unsupported entityType")
        return value

    @field_validator("entity_id")
    @classmethod
    def validate_entity_id(cls, value: str) -> str:
        if any(ord(character) < 32 or ord(character) == 127 for character in value):
            raise ValueError("entityId cannot contain control characters")
        return value

    @field_validator("payload")
    @classmethod
    def validate_payload(cls, value: dict[str, Any]) -> dict[str, Any]:
        try:
            encoded = json.dumps(
                value,
                ensure_ascii=False,
                separators=(",", ":"),
                allow_nan=False,
            ).encode("utf-8")
        except (TypeError, ValueError, RecursionError) as exc:
            raise ValueError("payload must contain finite JSON values") from exc
        if len(encoded) > MAX_PAYLOAD_BYTES:
            raise ValueError("payload exceeds 65536 UTF-8 bytes")
        return value


class PushRequest(RequestModel):
    client_id: str = Field(min_length=1, max_length=128)
    changes: list[PushChange] = Field(max_length=100)

    @field_validator("client_id")
    @classmethod
    def validate_client_id(cls, value: str) -> str:
        if any(ord(character) < 32 or ord(character) == 127 for character in value):
            raise ValueError("clientId cannot contain control characters")
        return value


class PushResult(ApiModel):
    entity_type: str
    entity_id: str
    status: Literal["applied", "conflict"]
    version: int = Field(ge=0)
    change: RemoteChange | None


class PushResponse(ApiModel):
    results: list[PushResult]
    next_cursor: int = Field(ge=0)
