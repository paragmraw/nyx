import asyncio
import logging
import os
from logging.config import fileConfig

from alembic import context
from sqlalchemy import pool
from sqlalchemy.exc import OperationalError
from sqlalchemy.ext.asyncio import async_engine_from_config

try:
    from asyncpg import PostgresConnectionError as AsyncpgPostgresConnectionError
except ImportError:  # pragma: no cover - optional in SQLite-only environments
    AsyncpgPostgresConnectionError = None

from app.database import Base
from app import models  # noqa: F401

logger = logging.getLogger("alembic.env")

MIGRATION_CONNECT_ATTEMPTS = 5
MIGRATION_CONNECT_BACKOFF_SECONDS = (2, 4, 6, 8)
TRANSIENT_DB_ERRORS: tuple[type[BaseException], ...] = (
    TimeoutError,
    OSError,
    OperationalError,
) + ((AsyncpgPostgresConnectionError,) if AsyncpgPostgresConnectionError is not None else ())

config = context.config
if config.config_file_name is not None:
    fileConfig(config.config_file_name)

# Serializes migrations across pre-deploy containers and any MIGRATE_ON_START fallback.
MIGRATION_LOCK_ID = 0x4E59584D


def database_url() -> str:
    value = os.environ.get("DATABASE_URL")
    if not value:
        raise RuntimeError("DATABASE_URL is required for migrations")
    if value.startswith("postgres://"):
        return value.replace("postgres://", "postgresql+asyncpg://", 1)
    if value.startswith("postgresql://"):
        return value.replace("postgresql://", "postgresql+asyncpg://", 1)
    return value


config.set_main_option("sqlalchemy.url", database_url().replace("%", "%%"))
target_metadata = Base.metadata


def run_migrations_offline() -> None:
    context.configure(
        url=config.get_main_option("sqlalchemy.url"),
        target_metadata=target_metadata,
        literal_binds=True,
        dialect_opts={"paramstyle": "named"},
        compare_type=True,
    )
    with context.begin_transaction():
        context.run_migrations()


def do_run_migrations(connection) -> None:
    is_postgres = connection.dialect.name == "postgresql"
    if is_postgres:
        # A session-scoped advisory lock keeps pre-deploy containers and any MIGRATE_ON_START
        # fallback from racing. Commit immediately afterwards: the lock survives a commit, and
        # leaving this autobegun transaction open would make Alembic's DDL commit a no-op that the
        # connection close then rolls back, reporting a successful upgrade that changed nothing.
        connection.exec_driver_sql(f"SELECT pg_advisory_lock({MIGRATION_LOCK_ID})")
        connection.commit()
    try:
        context.configure(connection=connection, target_metadata=target_metadata, compare_type=True)
        with context.begin_transaction():
            context.run_migrations()
        connection.commit()
    finally:
        if is_postgres:
            connection.exec_driver_sql(f"SELECT pg_advisory_unlock({MIGRATION_LOCK_ID})")
            connection.commit()


async def run_migrations_online() -> None:
    url = config.get_main_option("sqlalchemy.url") or ""
    engine_options: dict[str, object] = {"poolclass": pool.NullPool}
    if url.startswith("postgresql+asyncpg://"):
        engine_options["connect_args"] = {"timeout": 15}

    connectable = async_engine_from_config(
        config.get_section(config.config_ini_section, {}),
        prefix="sqlalchemy.",
        **engine_options,
    )
    try:
        for attempt in range(1, MIGRATION_CONNECT_ATTEMPTS + 1):
            try:
                async with connectable.connect() as connection:
                    await connection.run_sync(do_run_migrations)
                break
            except TRANSIENT_DB_ERRORS as exc:
                if attempt >= MIGRATION_CONNECT_ATTEMPTS:
                    logger.warning(
                        "Migration database connection failed after %d attempts (%s)",
                        attempt,
                        type(exc).__name__,
                    )
                    raise
                delay = MIGRATION_CONNECT_BACKOFF_SECONDS[attempt - 1]
                logger.warning(
                    "Migration database connection attempt %d/%d failed (%s); retrying in %ds",
                    attempt,
                    MIGRATION_CONNECT_ATTEMPTS,
                    type(exc).__name__,
                    delay,
                )
                await asyncio.sleep(delay)
    finally:
        await connectable.dispose()


if context.is_offline_mode():
    run_migrations_offline()
else:
    asyncio.run(run_migrations_online())
