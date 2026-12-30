import asyncio
import contextlib
import logging
from contextlib import asynccontextmanager

from fastapi import FastAPI, Request
from fastapi.responses import JSONResponse
from sqlalchemy import text
from sqlalchemy.exc import OperationalError

try:
    from asyncpg import InterfaceError as AsyncpgInterfaceError
    from asyncpg import PostgresConnectionError as AsyncpgPostgresConnectionError
except ImportError:  # pragma: no cover - optional in SQLite-only environments
    AsyncpgInterfaceError = None
    AsyncpgPostgresConnectionError = None

from app.config import Settings
from app.database import Database
from app.logging_config import configure_logging
from app.maintenance import prune_ephemeral_auth_rows
from app.middleware import (
    RequestBodyLimitExceeded,
    SecurityAndBodyLimitMiddleware,
    body_limit_exception_handler,
)
from app.realtime import ConnectionHub, RealtimeRouter
from app.remote_config import load_app_config
from app.routers import app_release, assistant, auth, calendars, download, sync, well_known, ws
from app.schemas import HealthResponse
from app.services.app_release import AppReleaseCache, fetch_manifest
from app.services.ollama_client import OllamaClient

logger = logging.getLogger("nyx.health")
db_logger = logging.getLogger("nyx.database")

_database_unavailable_exceptions: list[type[Exception]] = [
    TimeoutError,
    OSError,
    OperationalError,
]
if AsyncpgPostgresConnectionError is not None:
    _database_unavailable_exceptions.append(AsyncpgPostgresConnectionError)
if AsyncpgInterfaceError is not None:
    _database_unavailable_exceptions.append(AsyncpgInterfaceError)
DATABASE_UNAVAILABLE_EXCEPTIONS: tuple[type[Exception], ...] = tuple(
    _database_unavailable_exceptions
)


async def database_unavailable_exception_handler(
    request: Request,
    exc: BaseException,
) -> JSONResponse:
    del request
    db_logger.warning(
        "Database unavailable during request (%s)",
        type(exc).__name__,
        extra={"event": "database_unavailable"},
    )
    return JSONResponse(status_code=503, content={"detail": "database_unavailable"})


PRUNE_INTERVAL_SECONDS = 600


async def _prune_ephemeral_auth_rows_loop(
    database: Database, interval_seconds: int = PRUNE_INTERVAL_SECONDS
) -> None:
    """Expired pairing rows, challenges, refresh tokens and rate-limit counters used to live forever."""
    while True:
        try:
            await prune_ephemeral_auth_rows(database)
        except asyncio.CancelledError:
            raise
        except Exception:
            logger.warning("Ephemeral auth prune failed", extra={"event": "auth_prune_failed"})
        await asyncio.sleep(interval_seconds)


def create_app(settings: Settings | None = None) -> FastAPI:
    settings = settings or Settings()
    configure_logging(settings.log_level)

    @asynccontextmanager
    async def lifespan(app: FastAPI):
        await app.state.realtime.start()
        prune_task = asyncio.create_task(_prune_ephemeral_auth_rows_loop(app.state.database))
        try:
            yield
        finally:
            prune_task.cancel()
            with contextlib.suppress(asyncio.CancelledError):
                await prune_task
            await app.state.ollama_client.close()
            await app.state.realtime.stop()
            await app.state.database.dispose()

    app = FastAPI(
        title="Nyx API",
        version="1.0.0",
        lifespan=lifespan,
    )
    app.state.settings = settings
    app.state.database = Database(settings)
    app.state.hub = ConnectionHub()
    app.state.realtime = RealtimeRouter(settings, app.state.hub, app.state.database)
    app.state.pairing_attempts = {}
    # In-app updater: the cached rollout manifest plus a swappable fetcher so tests never reach
    # GitHub, and the committed remote config served at /v1/app/config.
    app.state.app_release_cache = AppReleaseCache()
    app.state.app_release_fetcher = fetch_manifest
    app.state.app_config = load_app_config()
    app.state.ollama_client = OllamaClient(
        base_url=settings.ollama_base_url,
        default_model=settings.ollama_model,
        api_key=settings.ollama_api_key,
        timeout_seconds=settings.ollama_timeout_seconds,
    )
    app.add_middleware(
        SecurityAndBodyLimitMiddleware,
        max_body_bytes=settings.max_request_bytes,
        production=settings.environment == "production",
    )
    app.add_exception_handler(RequestBodyLimitExceeded, body_limit_exception_handler)
    for exc_type in DATABASE_UNAVAILABLE_EXCEPTIONS:
        app.add_exception_handler(exc_type, database_unavailable_exception_handler)
    app.include_router(well_known.router)
    app.include_router(download.router)
    app.include_router(app_release.router)
    app.include_router(auth.router)
    app.include_router(sync.router)
    app.include_router(calendars.router)
    app.include_router(assistant.router)
    app.include_router(ws.router)

    @app.get("/health/live", tags=["health"])
    async def live() -> dict[str, str]:
        # Railway's deploy healthcheck uses this DB-free liveness path so a brief
        # database outage does not fail an otherwise healthy rollout.
        return {"status": "ok"}

    @app.get("/health", response_model=HealthResponse, tags=["health"])
    async def health(request: Request) -> JSONResponse:
        try:
            async with request.app.state.database.sessions() as session:
                await session.execute(text("SELECT 1"))
            content = HealthResponse(status="ok", database="ready")
            status_code = 200
        except Exception:
            # Keep driver, host, and connection details out of the public response.
            logger.warning("Database readiness failed", extra={"event": "health_degraded"})
            content = HealthResponse(status="degraded", database="unavailable")
            status_code = 503
        return JSONResponse(status_code=status_code, content=content.model_dump())

    return app


app = create_app()
