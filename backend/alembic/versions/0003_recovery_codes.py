"""Add the hashed recovery code used to reset a forgotten password.

Revision ID: 0003_recovery_codes
Revises: 0002_username_password_auth

The column is nullable because accounts created before this revision have no code. Such an account
can still sign in and can mint a code from Settings, so no existing row needs a fabricated value.
"""

from collections.abc import Sequence

import sqlalchemy as sa
from alembic import op

revision: str = "0003_recovery_codes"
down_revision: str | None = "0002_username_password_auth"
branch_labels: str | Sequence[str] | None = None
depends_on: str | Sequence[str] | None = None


def upgrade() -> None:
    op.add_column("users", sa.Column("recovery_code_hash", sa.String(length=255), nullable=True))


def downgrade() -> None:
    op.drop_column("users", "recovery_code_hash")
