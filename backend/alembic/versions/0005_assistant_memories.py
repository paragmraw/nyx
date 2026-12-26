"""Add per-user cross-session memory table for the Nyx AI assistant.

Revision ID: 0005_assistant_memories
Revises: 0004_assistant_tables
"""

from collections.abc import Sequence

import sqlalchemy as sa
from alembic import op

revision: str = "0005_assistant_memories"
down_revision: str | None = "0004_assistant_tables"
branch_labels: str | Sequence[str] | None = None
depends_on: str | Sequence[str] | None = None


def upgrade() -> None:
    op.create_table(
        "assistant_memories",
        sa.Column("id", sa.String(length=36), nullable=False),
        sa.Column("user_id", sa.String(length=36), nullable=False),
        sa.Column("key", sa.String(length=128), nullable=False),
        sa.Column("content", sa.Text(), nullable=False),
        sa.Column("category", sa.String(length=32), nullable=False, server_default="context"),
        sa.Column("created_at", sa.DateTime(timezone=True), nullable=False),
        sa.Column("updated_at", sa.DateTime(timezone=True), nullable=False),
        sa.ForeignKeyConstraint(["user_id"], ["users.id"], ondelete="CASCADE"),
        sa.PrimaryKeyConstraint("id"),
        sa.UniqueConstraint("user_id", "key", name="uq_assistant_memories_user_key"),
        sa.CheckConstraint(
            "category IN ('preference', 'goal', 'context', 'workflow')",
            name="ck_assistant_memories_category",
        ),
    )
    op.create_index("ix_assistant_memories_user_id", "assistant_memories", ["user_id"])


def downgrade() -> None:
    op.drop_index("ix_assistant_memories_user_id", table_name="assistant_memories")
    op.drop_table("assistant_memories")
