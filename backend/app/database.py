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
        engine_options: dict[str, object] = {"pool_pre_ping": True}
        if settings.database_url.startswith("sqlite"):
            # NullPool also makes test clients with different event loops safe.
            engine_options["poolclass"] = NullPool
        else:
            engine_options.update(pool_size=5, max_overflow=10, pool_timeout=30)
        self.engine: AsyncEngine = create_async_engine(settings.database_url, **engine_options)
        self.sessions = async_sessionmaker(
            self.engine,
            class_=AsyncSession,
            expire_on_commit=False,
        )

    async def dispose(self) -> None:
        await self.engine.dispose()
