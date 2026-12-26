"""Add artifacts JSON column to assistant_messages.

Revision ID: 0008_assistant_message_artifacts
Revises: 0007_calendar_sync
"""

from collections.abc import Sequence

import sqlalchemy as sa
from alembic import op
from sqlalchemy.dialects import postgresql

revision: str = "0008_assistant_message_artifacts"
down_revision: str | None = "0007_calendar_sync"
branch_labels: str | Sequence[str] | None = None
depends_on: str | Sequence[str] | None = None

JSON_PAYLOAD = sa.JSON().with_variant(postgresql.JSONB(astext_type=sa.Text()), "postgresql")


def upgrade() -> None:
    op.add_column(
        "assistant_messages",
        sa.Column(
            "artifacts",
            JSON_PAYLOAD,
            nullable=False,
            server_default=sa.text("'[]'"),
        ),
    )


def downgrade() -> None:
    op.drop_column("assistant_messages", "artifacts")
