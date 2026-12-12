import app.main as main_module
from app.config import Settings
from app.main import app
from app.routers import auth as auth_module
from app.routers import sync as sync_module
from app.security import create_access_token, decode_token
from app import websocket as websocket_module
from tests.conftest import TEST_JWT_SECRET


def test_access_tokens_use_nyx_issuer_and_audience() -> None:
    settings = Settings(
        database_url="sqlite+aiosqlite:///:memory:",
        jwt_secret=TEST_JWT_SECRET,
    )

    claims = decode_token(create_access_token("user-id", settings), "access", settings)

    assert claims["iss"] == "nyx"
    assert claims["aud"] == "nyx-api"


def test_fastapi_and_openapi_titles_use_nyx() -> None:
    assert app.title == "Nyx API"
    assert app.openapi()["info"]["title"] == "Nyx API"


def test_application_loggers_use_nyx_namespace() -> None:
    assert (
        main_module.logger.name,
        auth_module.logger.name,
        sync_module.logger.name,
        websocket_module.logger.name,
    ) == (
        "nyx.health",
        "nyx.auth",
        "nyx.sync",
        "nyx.websocket",
    )
