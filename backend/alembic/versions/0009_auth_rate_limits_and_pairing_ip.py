"""Add shared auth rate-limit table and pairing requester address.

Revision ID: 0009_auth_rate_limits
Revises: 0008_assistant_message_artifacts
"""

from collections.abc import Sequence

import sqlalchemy as sa
from alembic import op

revision: str = "0009_auth_rate_limits"
down_revision: str | None = "0008_assistant_message_artifacts"
branch_labels: str | Sequence[str] | None = None
depends_on: str | Sequence[str] | None = None


def upgrade() -> None:
    op.create_table(
        "auth_rate_limits",
        sa.Column("key", sa.String(length=128), nullable=False),
        sa.Column("window_started_at", sa.DateTime(timezone=True), nullable=False),
        sa.Column("attempts", sa.Integer(), nullable=False, server_default=sa.text("0")),
        sa.PrimaryKeyConstraint("key"),
    )
    op.add_column(
        "device_pairing_requests",
        sa.Column("requester_ip", sa.String(length=64), nullable=True),
    )


def downgrade() -> None:
    op.drop_column("device_pairing_requests", "requester_ip")
    op.drop_table("auth_rate_limits")
