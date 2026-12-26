import logging
from contextlib import asynccontextmanager

from fastapi import FastAPI, Request
from fastapi.responses import JSONResponse
from sqlalchemy import text

from app.config import Settings
from app.database import Database
from app.logging_config import configure_logging
from app.middleware import (
    RequestBodyLimitExceeded,
    SecurityAndBodyLimitMiddleware,
    body_limit_exception_handler,
)
from app.realtime import ConnectionHub, RealtimeRouter
from app.routers import assistant, auth, calendars, sync, well_known, ws
from app.schemas import HealthResponse
from app.services.ollama_client import OllamaClient

logger = logging.getLogger("nyx.health")


def create_app(settings: Settings | None = None) -> FastAPI:
    settings = settings or Settings()
    configure_logging(settings.log_level)

    @asynccontextmanager
    async def lifespan(app: FastAPI):
        await app.state.realtime.start()
        try:
            yield
        finally:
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
    app.include_router(well_known.router)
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
