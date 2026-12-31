import json
from datetime import datetime
import re
from typing import Any, Literal

from pydantic import BaseModel, ConfigDict, Field, field_validator, model_validator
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


def _normalize_optional_text(value: str | None) -> str | None:
    if value is None:
        return None
    stripped = value.strip()
    return stripped if stripped else None


def _normalize_device_label(value: object, default: str = "Android device") -> str:
    if not isinstance(value, str):
        return default
    stripped = value.strip()
    return stripped[:128] if stripped else default


class PasskeyBeginRequest(RequestModel):
    """Unified entry point: signs in if username exists (or is omitted), registers if new."""

    username: str | None = Field(default=None, max_length=32)
    device_label: str = Field(default="Android device", max_length=128)

    @field_validator("username", mode="before")
    @classmethod
    def clean_username(cls, value: object) -> str | None:
        if value is None:
            return None
        if not isinstance(value, str):
            raise ValueError("username must be a string")
        stripped = value.strip()
        if not stripped:
            return None
        if not 3 <= len(stripped) <= 32 or not re.fullmatch(USERNAME_PATTERN, stripped):
            raise ValueError(
                "Username must be 3-32 characters: letters, numbers, dots, underscores, or hyphens."
            )
        return stripped

    @field_validator("device_label", mode="before")
    @classmethod
    def clean_device_label(cls, value: object) -> str:
        return _normalize_device_label(value)


class PasskeyBeginResponse(ApiModel):
    flow: Literal["authenticate", "register"]
    challenge_id: str
    options_json: str
    expires_in: int


class PasskeyRegisterOptionsRequest(RequestModel):
    """Starts passkey registration (unauthenticated for new account, Bearer for additional key)."""

    username: str | None = Field(default=None, min_length=3, max_length=32, pattern=USERNAME_PATTERN)
    display_name: str | None = Field(default=None, max_length=255)
    device_label: str = Field(default="Android device", max_length=128)

    @field_validator("display_name", mode="before")
    @classmethod
    def clean_display_name(cls, value: object) -> object:
        return value.strip() if isinstance(value, str) else value

    @field_validator("device_label", mode="before")
    @classmethod
    def clean_device_label(cls, value: object) -> str:
        return _normalize_device_label(value)


class PasskeyRegisterVerifyRequest(RequestModel):
    challenge_id: str = Field(min_length=1, max_length=64)
    credential_json: str | dict[str, Any]
    device_label: str | None = Field(default=None, max_length=128)

    @field_validator("device_label", mode="before")
    @classmethod
    def clean_optional_device_label(cls, value: object) -> str | None:
        if value is None:
            return None
        if isinstance(value, str):
            stripped = value.strip()
            return stripped[:128] if stripped else None
        return None


class PasskeyAuthenticateOptionsRequest(RequestModel):
    username: str | None = Field(default=None, max_length=32)


class PasskeyAuthenticateVerifyRequest(RequestModel):
    challenge_id: str = Field(min_length=1, max_length=64)
    credential_json: str | dict[str, Any]
    device_label: str = Field(default="Android device", max_length=128)

    @field_validator("device_label", mode="before")
    @classmethod
    def clean_device_label(cls, value: object) -> str:
        return _normalize_device_label(value)


class PasskeyOptionsResponse(ApiModel):
    challenge_id: str
    options_json: str
    expires_in: int


class PasskeyCredentialResponse(ApiModel):
    id: str
    credential_id: str
    device_label: str
    transports: list[str]
    created_at: datetime
    last_used_at: datetime | None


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


class PasskeyRegistrationResponse(TokenResponse):
    passkey: PasskeyCredentialResponse


class LinkedDeviceResponse(ApiModel):
    id: str
    device_label: str
    created_at: datetime
    last_used_at: datetime | None


class PairingCreateRequest(RequestModel):
    device_label: str = Field(default="Android device", max_length=128)

    @field_validator("device_label", mode="before")
    @classmethod
    def clean_device_label(cls, value: object) -> str:
        return _normalize_device_label(value)


class PairingCreateResponse(ApiModel):
    pairing_id: str
    short_code: str
    qr_payload: str
    poll_token: str
    expires_at: datetime
    expires_in: int


class PairingLookupRequest(RequestModel):
    pairing_id: str | None = Field(default=None, max_length=64)
    qr_token: str | None = Field(default=None, max_length=256)
    short_code: str | None = Field(default=None, max_length=32)

    @model_validator(mode="after")
    def validate_exclusive_lookup_mode(self) -> "PairingLookupRequest":
        self.pairing_id = _normalize_optional_text(self.pairing_id)
        self.qr_token = _normalize_optional_text(self.qr_token)
        self.short_code = _normalize_optional_text(self.short_code)

        qr_mode = self.pairing_id is not None and self.qr_token is not None and self.short_code is None
        short_alnum = (
            "".join(ch for ch in self.short_code.upper() if ch.isalnum())
            if self.short_code is not None
            else ""
        )
        code_mode = (
            self.short_code is not None
            and len(short_alnum) > 0
            and self.pairing_id is None
            and self.qr_token is None
        )
        if not (qr_mode or code_mode):
            raise ValueError(
                "Provide either pairingId and qrToken, or shortCode, not both."
            )
        return self


class PairingLookupResponse(ApiModel):
    pairing_id: str
    device_label: str
    short_code: str
    # Address the requesting device paired from, so the approver can spot a request they did not
    # initiate from a network they recognise.
    requester_ip: str | None = None
    expires_at: datetime
    expires_in: int


class PairingApproveResponse(ApiModel):
    pairing_id: str
    status: Literal["approved"] = "approved"
    device_label: str
    family_id: str


class PairingStatusResponse(ApiModel):
    status: Literal["pending", "approved"]
    expires_in: int
    tokens: TokenResponse | None = None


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


AssistantMode = Literal[
    "chat",
    "plan_day",
    "break_down_project",
    "brain_dump",
    "backlog_audit",
    "habit_coach",
    "focus_sprint",
    "weekly_review",
]
ControlActionType = Literal[
    "COMPLETE_TASK",
    "UPDATE_TASK",
    "DELETE_TASK",
    "CREATE_LIST",
    "START_FOCUS",
    "PAUSE_FOCUS",
    "RESUME_FOCUS",
    "STOP_FOCUS",
    "CREATE_HABIT",
    "CHECK_IN_HABIT",
    "ARCHIVE_HABIT",
    "CREATE_COUNTDOWN",
    "DELETE_COUNTDOWN",
    "UPDATE_PREFERENCE",
    "NAVIGATE",
    "SYNC_CALENDARS",
    "PROMOTE_EVENT_TO_TASK",
    "CREATE_CALENDAR_EVENT",
    "TIME_BLOCK_TASK",
    "TOGGLE_CALENDAR_ACCOUNT",
]
ProposalStatus = Literal["pending_review", "committed", "rejected"]
TaskPriorityLiteral = Literal["NONE", "LOW", "MEDIUM", "HIGH"]
ArtifactType = Literal[
    "metric_grid",
    "timeline",
    "checklist",
    "callout",
    "key_value",
    "table",
]
ArtifactTone = Literal[
    "neutral",
    "accent",
    "positive",
    "warning",
    "danger",
    "info",
]


class AssistantArtifactItem(ApiModel):
    label: str = Field(min_length=1, max_length=120)
    value: str = Field(default="", max_length=120)
    subtitle: str = Field(default="", max_length=200)
    badge: str = Field(default="", max_length=40)
    checked: bool = False
    tone: ArtifactTone = "neutral"
    is_highlighted: bool = False


class AssistantArtifact(ApiModel):
    id: str = Field(min_length=1, max_length=64)
    type: ArtifactType
    title: str = Field(min_length=1, max_length=120)
    subtitle: str = Field(default="", max_length=200)
    tone: ArtifactTone = "neutral"
    body: str = Field(default="", max_length=1000)
    items: list[AssistantArtifactItem] = Field(default_factory=list, max_length=12)
    headers: list[str] = Field(default_factory=list, max_length=6)
    rows: list[list[str]] = Field(default_factory=list, max_length=10)


class AssistantControlAction(ApiModel):
    id: str = Field(min_length=1, max_length=64)
    type: ControlActionType
    label: str = Field(min_length=1, max_length=120)
    description: str = Field(default="", max_length=500)
    payload: dict[str, str] = Field(default_factory=dict)
    requires_confirmation: bool = False


class AssistantStatusResponse(ApiModel):
    configured: bool
    default_model: str
    base_url: str


class ProposedTaskItem(ApiModel):
    temp_id: str = Field(min_length=1, max_length=64)
    parent_temp_id: str | None = Field(default=None, max_length=64)
    title: str = Field(min_length=1, max_length=255)
    notes: str = Field(default="", max_length=16_000)
    priority: TaskPriorityLiteral = "NONE"
    due_millis: int | None = Field(default=None, ge=0, le=MAX_INT64)
    estimated_pomodoros: int = Field(default=0, ge=0, le=100)
    list_name: str | None = Field(default=None, max_length=128)
    tags: list[str] = Field(default_factory=list, max_length=20)
    selected: bool = True


class AssistantProposalResponse(ApiModel):
    id: str
    session_id: str
    title: str
    summary: str
    status: ProposalStatus
    items: list[ProposedTaskItem]
    committed_entity_ids: list[str]
    created_at: datetime
    updated_at: datetime
    committed_at: datetime | None


class AssistantMessageResponse(ApiModel):
    id: str
    session_id: str
    role: Literal["user", "assistant"]
    content: str
    proposal_id: str | None
    artifacts: list[AssistantArtifact] = Field(default_factory=list)
    created_at: datetime


class AssistantSessionSummary(ApiModel):
    id: str
    title: str
    created_at: datetime
    updated_at: datetime
    pending_proposal_count: int = 0


class AssistantSessionDetail(ApiModel):
    id: str
    title: str
    created_at: datetime
    updated_at: datetime
    messages: list[AssistantMessageResponse]
    proposals: list[AssistantProposalResponse]


class CreateSessionRequest(RequestModel):
    title: str | None = Field(default=None, max_length=255)


class WorkspaceContextSnapshot(ApiModel):
    active_tasks: list[dict[str, Any]] = Field(default_factory=list, max_length=100)
    lists: list[dict[str, Any]] = Field(default_factory=list, max_length=50)
    habits: list[dict[str, Any]] = Field(default_factory=list, max_length=50)
    recent_focus_minutes: int = Field(default=0, ge=0, le=100_000)
    countdowns: list[dict[str, Any]] = Field(default_factory=list, max_length=50)
    live_focus: dict[str, Any] | None = None
    preferences: dict[str, Any] = Field(default_factory=dict)
    calendar_events: list[dict[str, Any]] = Field(default_factory=list, max_length=100)
    calendar_accounts: list[dict[str, Any]] = Field(default_factory=list, max_length=30)
    calendar_summary: dict[str, Any] = Field(default_factory=dict)

    @field_validator("preferences", "calendar_summary", mode="before")
    @classmethod
    def coerce_none_dicts(cls, value: Any) -> Any:
        return {} if value is None else value


class SendMessageRequest(RequestModel):
    content: str = Field(min_length=1, max_length=16_000)
    mode: AssistantMode = "chat"
    workspace_context: WorkspaceContextSnapshot | None = None


class SendMessageResponse(ApiModel):
    user_message: AssistantMessageResponse
    assistant_message: AssistantMessageResponse
    proposal: AssistantProposalResponse | None = None
    actions: list[AssistantControlAction] = Field(default_factory=list)
    tools_used: list[str] = Field(default_factory=list)


class UpdateProposalRequest(RequestModel):
    title: str | None = Field(default=None, min_length=1, max_length=255)
    summary: str | None = Field(default=None, max_length=4_000)
    items: list[ProposedTaskItem] = Field(max_length=100)


class ApproveProposalResponse(ApiModel):
    proposal: AssistantProposalResponse
    committed_task_ids: list[str]
    next_cursor: int = Field(ge=0)


MemoryCategory = Literal["preference", "goal", "context", "workflow"]


class UpsertMemoryRequest(RequestModel):
    key: str = Field(min_length=1, max_length=128)
    content: str = Field(min_length=1, max_length=2_000)
    category: MemoryCategory = "context"


class AssistantMemoryResponse(ApiModel):
    id: str
    key: str
    content: str
    category: MemoryCategory
    created_at: datetime
    updated_at: datetime


class CalendarStatusResponse(ApiModel):
    connected_account_count: int
    enabled_account_count: int
    google_oauth_configured: bool = Field(alias="googleOAuthConfigured")
    ics_sync_supported: bool = True
    device_sync_supported: bool = True


class CalendarAccountUpsertRequest(RequestModel):
    id: str | None = Field(default=None, max_length=128)
    provider_type: str = Field(min_length=1, max_length=32)
    display_name: str = Field(min_length=1, max_length=255)
    account_identifier: str = Field(min_length=1, max_length=255)
    account_email: str | None = Field(default=None, max_length=255)
    subscription_url: str | None = Field(default=None, max_length=2048)
    color_hex: str = Field(default="#6366F1", max_length=16)
    is_enabled: bool = True
    is_primary: bool = False


class CalendarAccountResponse(ApiModel):
    id: str
    provider_type: str
    display_name: str
    account_identifier: str
    account_email: str | None = None
    subscription_url: str | None = None
    color_hex: str
    is_enabled: bool
    is_primary: bool
    last_synced_at: datetime | None = None
    created_at: datetime
    updated_at: datetime


class CalendarEventPushItem(RequestModel):
    id: str | None = Field(default=None, max_length=128)
    account_id: str = Field(min_length=1, max_length=128)
    external_event_id: str = Field(min_length=1, max_length=255)
    ical_uid: str | None = Field(default=None, alias="iCalUid", max_length=255)
    title: str = Field(min_length=1, max_length=512)
    description: str = Field(default="", max_length=16_000)
    location: str = Field(default="", max_length=512)
    conference_url: str | None = Field(default=None, max_length=2048)
    organizer_email: str | None = Field(default=None, max_length=255)
    attendee_count: int = Field(default=0, ge=0, le=10_000)
    start_millis: int = Field(ge=0, le=MAX_INT64)
    end_millis: int = Field(ge=0, le=MAX_INT64)
    is_all_day: bool = False
    category: str | None = Field(default=None, max_length=32)
    response_status: str = Field(default="NONE", max_length=32)
    availability: str = Field(default="BUSY", max_length=32)
    is_actionable_candidate: bool | None = None
    linked_task_id: str | None = Field(default=None, max_length=128)
    color_hex: str = Field(default="#6366F1", max_length=16)
    is_read_only: bool = False
    updated_at_millis: int = Field(default=0, ge=0, le=MAX_INT64)

    model_config = ConfigDict(
        alias_generator=to_camel,
        populate_by_name=True,
        extra="ignore",
    )


class CalendarSyncPushRequest(RequestModel):
    accounts: list[CalendarAccountUpsertRequest] = Field(default_factory=list, max_length=50)
    events: list[CalendarEventPushItem] = Field(default_factory=list, max_length=2000)
    remove_account_ids: list[str] = Field(default_factory=list, max_length=100)


class CalendarSyncPushResponse(ApiModel):
    account_count: int
    event_count: int
    merged_event_count: int
    duplicates_cancelled: int
    conflicts_count: int


class CalendarIcsSyncResponse(ApiModel):
    account_id: str
    event_count: int
    last_synced_at: datetime


class CalendarEventsResponse(ApiModel):
    events: list[dict[str, Any]]
    duplicates_cancelled: int
    duplicate_groups: list[dict[str, Any]]
    conflicts: list[dict[str, Any]]


class AppReleaseManifest(ApiModel):
    """The version.json asset published next to the APK by the rolling release workflow.

    Missing fields are tolerated: an older manifest that predates a field must still parse, and
    `version_code: 0` is the sentinel the client reads as "no update information".
    """

    version_code: int = Field(default=0, ge=0)
    version_name: str = ""
    download_url: str = ""
    sha256: str | None = None
    size_bytes: int | None = Field(default=None, ge=0)
    commit: str | None = None
    built_at: str | None = None


class AppReleaseResponse(AppReleaseManifest):
    channel: str = "main"


class AppConfigResponse(ApiModel):
    """Remote app configuration. Edit app_config.json and push to main to ship a change."""

    config_version: int = Field(default=0, ge=0)
    flags: dict[str, bool] = Field(default_factory=dict)
    values: dict[str, Any] = Field(default_factory=dict)
