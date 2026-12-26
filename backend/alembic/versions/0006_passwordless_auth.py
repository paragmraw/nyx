"""Add passkey credentials, WebAuthn challenges, and device pairing tables.

Revision ID: 0006_passwordless_auth
Revises: 0005_assistant_memories
"""

from collections.abc import Sequence

import sqlalchemy as sa
from alembic import op
from sqlalchemy.dialects import postgresql

revision: str = "0006_passwordless_auth"
down_revision: str | None = "0005_assistant_memories"
branch_labels: str | Sequence[str] | None = None
depends_on: str | Sequence[str] | None = None

JSON_PAYLOAD = sa.JSON().with_variant(postgresql.JSONB(astext_type=sa.Text()), "postgresql")


def upgrade() -> None:
    op.add_column(
        "refresh_token_families",
        sa.Column("device_label", sa.String(length=128), nullable=True),
    )
    op.add_column(
        "refresh_token_families",
        sa.Column("last_used_at", sa.DateTime(timezone=True), nullable=True),
    )

    op.create_table(
        "passkey_credentials",
        sa.Column("id", sa.String(length=36), nullable=False),
        sa.Column("user_id", sa.String(length=36), nullable=False),
        sa.Column("credential_id", sa.String(length=512), nullable=False),
        sa.Column("public_key", sa.Text(), nullable=False),
        sa.Column("sign_count", sa.BigInteger(), nullable=False, server_default="0"),
        sa.Column(
            "device_label",
            sa.String(length=128),
            nullable=False,
            server_default="Android device",
        ),
        sa.Column("transports", JSON_PAYLOAD, nullable=False),
        sa.Column("aaguid", sa.String(length=64), nullable=True),
        sa.Column("backup_eligible", sa.Boolean(), nullable=False, server_default=sa.false()),
        sa.Column("backup_state", sa.Boolean(), nullable=False, server_default=sa.false()),
        sa.Column("created_at", sa.DateTime(timezone=True), nullable=False),
        sa.Column("last_used_at", sa.DateTime(timezone=True), nullable=True),
        sa.ForeignKeyConstraint(["user_id"], ["users.id"], ondelete="CASCADE"),
        sa.PrimaryKeyConstraint("id"),
        sa.CheckConstraint(
            "sign_count >= 0",
            name="ck_passkey_credentials_sign_count_nonnegative",
        ),
    )
    op.create_index("ix_passkey_credentials_user_id", "passkey_credentials", ["user_id"])
    op.create_index(
        "ix_passkey_credentials_credential_id",
        "passkey_credentials",
        ["credential_id"],
        unique=True,
    )

    op.create_table(
        "webauthn_challenges",
        sa.Column("id", sa.String(length=36), nullable=False),
        sa.Column("challenge", sa.String(length=255), nullable=False),
        sa.Column("flow", sa.String(length=32), nullable=False),
        sa.Column("user_id", sa.String(length=36), nullable=True),
        sa.Column("pending_username", sa.String(length=32), nullable=True),
        sa.Column("pending_display_name", sa.String(length=255), nullable=True),
        sa.Column("device_label", sa.String(length=128), nullable=True),
        sa.Column("expires_at", sa.DateTime(timezone=True), nullable=False),
        sa.Column("used_at", sa.DateTime(timezone=True), nullable=True),
        sa.Column("created_at", sa.DateTime(timezone=True), nullable=False),
        sa.ForeignKeyConstraint(["user_id"], ["users.id"], ondelete="CASCADE"),
        sa.PrimaryKeyConstraint("id"),
        sa.CheckConstraint(
            "flow IN ('registration', 'authentication')",
            name="ck_webauthn_challenges_flow",
        ),
    )
    op.create_index(
        "ix_webauthn_challenges_challenge",
        "webauthn_challenges",
        ["challenge"],
        unique=True,
    )
    op.create_index("ix_webauthn_challenges_user_id", "webauthn_challenges", ["user_id"])

    op.create_table(
        "device_pairing_requests",
        sa.Column("id", sa.String(length=36), nullable=False),
        sa.Column("short_code", sa.String(length=16), nullable=False),
        sa.Column("qr_token_hash", sa.String(length=64), nullable=False),
        sa.Column("poll_token_hash", sa.String(length=64), nullable=False),
        sa.Column(
            "device_label",
            sa.String(length=128),
            nullable=False,
            server_default="New device",
        ),
        sa.Column(
            "status",
            sa.String(length=32),
            nullable=False,
            server_default="pending",
        ),
        sa.Column(
            "failed_lookup_attempts",
            sa.Integer(),
            nullable=False,
            server_default="0",
        ),
        sa.Column("user_id", sa.String(length=36), nullable=True),
        sa.Column("issued_family_id", sa.String(length=36), nullable=True),
        sa.Column("expires_at", sa.DateTime(timezone=True), nullable=False),
        sa.Column("approved_at", sa.DateTime(timezone=True), nullable=True),
        sa.Column("consumed_at", sa.DateTime(timezone=True), nullable=True),
        sa.Column("created_at", sa.DateTime(timezone=True), nullable=False),
        sa.ForeignKeyConstraint(["user_id"], ["users.id"], ondelete="CASCADE"),
        sa.ForeignKeyConstraint(
            ["issued_family_id"],
            ["refresh_token_families.id"],
            ondelete="SET NULL",
        ),
        sa.PrimaryKeyConstraint("id"),
        sa.CheckConstraint(
            "status IN ('pending', 'approved', 'consumed', 'expired', 'cancelled')",
            name="ck_device_pairing_status",
        ),
    )
    op.create_index(
        "ix_device_pairing_requests_short_code",
        "device_pairing_requests",
        ["short_code"],
    )
    op.create_index(
        "ix_device_pairing_requests_user_id",
        "device_pairing_requests",
        ["user_id"],
    )


def downgrade() -> None:
    op.drop_index("ix_device_pairing_requests_user_id", table_name="device_pairing_requests")
    op.drop_index("ix_device_pairing_requests_short_code", table_name="device_pairing_requests")
    op.drop_table("device_pairing_requests")

    op.drop_index("ix_webauthn_challenges_user_id", table_name="webauthn_challenges")
    op.drop_index("ix_webauthn_challenges_challenge", table_name="webauthn_challenges")
    op.drop_table("webauthn_challenges")

    op.drop_index("ix_passkey_credentials_credential_id", table_name="passkey_credentials")
    op.drop_index("ix_passkey_credentials_user_id", table_name="passkey_credentials")
    op.drop_table("passkey_credentials")

    op.drop_column("refresh_token_families", "last_used_at")
    op.drop_column("refresh_token_families", "device_label")
