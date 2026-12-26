"""Add external calendar accounts and events tables.

Revision ID: 0007_calendar_sync
Revises: 0006_passwordless_auth
"""

from collections.abc import Sequence

import sqlalchemy as sa
from alembic import op

revision: str = "0007_calendar_sync"
down_revision: str | None = "0006_passwordless_auth"
branch_labels: str | Sequence[str] | None = None
depends_on: str | Sequence[str] | None = None


def upgrade() -> None:
    op.create_table(
        "external_calendar_accounts",
        sa.Column("id", sa.String(length=128), nullable=False),
        sa.Column("user_id", sa.String(length=36), nullable=False),
        sa.Column("provider_type", sa.String(length=32), nullable=False),
        sa.Column("display_name", sa.String(length=255), nullable=False),
        sa.Column("account_identifier", sa.String(length=255), nullable=False),
        sa.Column("account_email", sa.String(length=255), nullable=True),
        sa.Column("subscription_url", sa.Text(), nullable=True),
        sa.Column(
            "color_hex",
            sa.String(length=16),
            nullable=False,
            server_default="#6366F1",
        ),
        sa.Column(
            "is_enabled",
            sa.Boolean(),
            nullable=False,
            server_default=sa.true(),
        ),
        sa.Column(
            "is_primary",
            sa.Boolean(),
            nullable=False,
            server_default=sa.false(),
        ),
        sa.Column("last_synced_at", sa.DateTime(timezone=True), nullable=True),
        sa.Column("created_at", sa.DateTime(timezone=True), nullable=False),
        sa.Column("updated_at", sa.DateTime(timezone=True), nullable=False),
        sa.ForeignKeyConstraint(["user_id"], ["users.id"], ondelete="CASCADE"),
        sa.PrimaryKeyConstraint("id"),
    )
    op.create_index(
        "ix_external_calendar_accounts_user_id",
        "external_calendar_accounts",
        ["user_id"],
    )

    op.create_table(
        "external_calendar_events",
        sa.Column("id", sa.String(length=128), nullable=False),
        sa.Column("user_id", sa.String(length=36), nullable=False),
        sa.Column("account_id", sa.String(length=128), nullable=False),
        sa.Column("external_event_id", sa.String(length=255), nullable=False),
        sa.Column("ical_uid", sa.String(length=255), nullable=True),
        sa.Column("title", sa.String(length=512), nullable=False),
        sa.Column("description", sa.Text(), nullable=False, server_default=""),
        sa.Column("location", sa.String(length=512), nullable=False, server_default=""),
        sa.Column("conference_url", sa.Text(), nullable=True),
        sa.Column("organizer_email", sa.String(length=255), nullable=True),
        sa.Column("attendee_count", sa.Integer(), nullable=False, server_default="0"),
        sa.Column("start_millis", sa.BigInteger(), nullable=False),
        sa.Column("end_millis", sa.BigInteger(), nullable=False),
        sa.Column("is_all_day", sa.Boolean(), nullable=False, server_default=sa.false()),
        sa.Column(
            "category",
            sa.String(length=32),
            nullable=False,
            server_default="PERSONAL_EVENT",
        ),
        sa.Column(
            "response_status",
            sa.String(length=32),
            nullable=False,
            server_default="NONE",
        ),
        sa.Column(
            "availability",
            sa.String(length=32),
            nullable=False,
            server_default="BUSY",
        ),
        sa.Column(
            "is_actionable_candidate",
            sa.Boolean(),
            nullable=False,
            server_default=sa.false(),
        ),
        sa.Column("linked_task_id", sa.String(length=128), nullable=True),
        sa.Column(
            "color_hex",
            sa.String(length=16),
            nullable=False,
            server_default="#6366F1",
        ),
        sa.Column("is_read_only", sa.Boolean(), nullable=False, server_default=sa.false()),
        sa.Column("updated_at_millis", sa.BigInteger(), nullable=False, server_default="0"),
        sa.ForeignKeyConstraint(["user_id"], ["users.id"], ondelete="CASCADE"),
        sa.ForeignKeyConstraint(
            ["account_id"],
            ["external_calendar_accounts.id"],
            ondelete="CASCADE",
        ),
        sa.PrimaryKeyConstraint("id"),
    )
    op.create_index(
        "ix_external_calendar_events_user_id",
        "external_calendar_events",
        ["user_id"],
    )
    op.create_index(
        "ix_external_calendar_events_account_id",
        "external_calendar_events",
        ["account_id"],
    )
    op.create_index(
        "ix_external_calendar_events_user_time",
        "external_calendar_events",
        ["user_id", "start_millis", "end_millis"],
    )


def downgrade() -> None:
    op.drop_index(
        "ix_external_calendar_events_user_time",
        table_name="external_calendar_events",
    )
    op.drop_index(
        "ix_external_calendar_events_account_id",
        table_name="external_calendar_events",
    )
    op.drop_index(
        "ix_external_calendar_events_user_id",
        table_name="external_calendar_events",
    )
    op.drop_table("external_calendar_events")

    op.drop_index(
        "ix_external_calendar_accounts_user_id",
        table_name="external_calendar_accounts",
    )
    op.drop_table("external_calendar_accounts")
