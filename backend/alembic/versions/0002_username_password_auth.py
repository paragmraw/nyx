"""Replace Google identity with username and password credentials.

Revision ID: 0002_username_password_auth
Revises: 0001_initial

The new columns are nullable on purpose. Accounts created while Google sign-in was the only
option have no password that can be invented for them, and dropping their rows would cascade
into refresh tokens and every synced row. They are therefore kept but left unauthenticatable:
`users.username` stays NULL, and login only matches a non-NULL username with a stored hash.

Operators who want the dead rows gone can run, after verifying no legacy account matters:

    DELETE FROM users WHERE username IS NULL;

The same migration run in reverse restores the Google columns, which are filled with placeholders
because the original Google subject and email cannot be recovered from a password hash.
"""

from collections.abc import Sequence

import sqlalchemy as sa
from alembic import op

revision: str = "0002_username_password_auth"
down_revision: str | None = "0001_initial"
branch_labels: str | Sequence[str] | None = None
depends_on: str | Sequence[str] | None = None


def upgrade() -> None:
    op.add_column("users", sa.Column("username", sa.String(length=32), nullable=True))
    op.add_column("users", sa.Column("password_hash", sa.String(length=255), nullable=True))
    op.create_index("ix_users_username", "users", ["username"], unique=True)

    op.drop_index("ix_users_google_sub", table_name="users")
    op.drop_index("ix_users_email", table_name="users")
    op.drop_column("users", "google_sub")
    op.drop_column("users", "email")
    op.drop_column("users", "avatar_url")


def downgrade() -> None:
    op.add_column("users", sa.Column("google_sub", sa.String(length=255), nullable=True))
    op.add_column("users", sa.Column("email", sa.String(length=320), nullable=True))
    op.add_column("users", sa.Column("avatar_url", sa.String(length=2048), nullable=True))
    op.execute("UPDATE users SET google_sub = id WHERE google_sub IS NULL")
    op.execute("UPDATE users SET email = '' WHERE email IS NULL")
    op.alter_column("users", "google_sub", nullable=False)
    op.alter_column("users", "email", nullable=False)
    op.create_index("ix_users_google_sub", "users", ["google_sub"], unique=True)
    op.create_index("ix_users_email", "users", ["email"], unique=False)

    op.drop_index("ix_users_username", table_name="users")
    op.drop_column("users", "password_hash")
    op.drop_column("users", "username")
