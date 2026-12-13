from sqlalchemy.ext.asyncio import (
    AsyncEngine,
    AsyncSession,
    async_sessionmaker,
    create_async_engine,
)
from sqlalchemy.orm import DeclarativeBase
from sqlalchemy.pool import NullPool

from app.config import Settings


class Base(DeclarativeBase):
    pass


class Database:
    def __init__(self, settings: Settings) -> None:
        self.url = settings.database_url
        engine_options: dict[str, object] = {}
        if settings.database_url.startswith("sqlite") or settings.database_pool_mode == "null":
            # NullPool makes test clients with different event loops safe and avoids
            # idle PostgreSQL connections that prevent Railway serverless sleep.
            engine_options["poolclass"] = NullPool
        else:
            engine_options.update(
                pool_pre_ping=True,
                pool_size=settings.database_pool_size,
                max_overflow=settings.database_max_overflow,
                pool_timeout=settings.database_pool_timeout_seconds,
            )
        if settings.database_url.startswith("postgresql+asyncpg://"):
            # Fail health probes and requests quickly instead of hanging for asyncpg's
            # 60-second default while a replica is unhealthy.
            engine_options["connect_args"] = {"timeout": 5, "command_timeout": 30}
        self.engine: AsyncEngine = create_async_engine(settings.database_url, **engine_options)
        self.sessions = async_sessionmaker(
            self.engine,
            class_=AsyncSession,
            expire_on_commit=False,
        )

    @property
    def asyncpg_dsn(self) -> str:
        """Plain DSN for asyncpg-only paths such as LISTEN/NOTIFY."""
        return self.url.replace("postgresql+asyncpg://", "postgresql://", 1)

    async def dispose(self) -> None:
        await self.engine.dispose()
