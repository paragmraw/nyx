"""Remote app configuration served at ``GET /v1/app/config``.

The config lives in a committed JSON file, so editing it and pushing to main is the entire
release process for these values: Railway redeploys the backend and clients pick the new
config up on their next refresh — no APK involved.
"""

from __future__ import annotations

import json
import logging
from pathlib import Path

from pydantic import ValidationError

from app.schemas import AppConfigResponse

logger = logging.getLogger("nyx.remote_config")

CONFIG_PATH = Path(__file__).with_name("app_config.json")


def load_app_config(path: Path | None = None) -> AppConfigResponse:
    """Reads the committed config. A broken file degrades to defaults instead of crashing."""
    source = path or CONFIG_PATH
    try:
        return AppConfigResponse.model_validate(json.loads(source.read_text(encoding="utf-8")))
    except (OSError, ValueError, TypeError, ValidationError):
        logger.warning(
            "Remote app config unreadable; serving defaults",
            extra={"event": "app_config_unreadable"},
        )
        return AppConfigResponse()
