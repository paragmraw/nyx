from fastapi import APIRouter, Request
from fastapi.responses import JSONResponse

from app.config import Settings

router = APIRouter(tags=["well-known"])


@router.get("/.well-known/assetlinks.json")
async def assetlinks(request: Request) -> JSONResponse:
    settings: Settings = request.app.state.settings
    payload = [
        {
            "relation": [
                "delegate_permission/common.handle_all_urls",
                "delegate_permission/common.get_login_creds",
            ],
            "target": {
                "namespace": "android_app",
                "package_name": settings.assetlinks_package_name,
                "sha256_cert_fingerprints": settings.parsed_assetlinks_fingerprints(),
            },
        }
    ]
    return JSONResponse(content=payload, media_type="application/json")
