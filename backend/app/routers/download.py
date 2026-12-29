from fastapi import APIRouter, Request
from fastapi.responses import JSONResponse, RedirectResponse, Response

router = APIRouter(tags=["download"])


@router.api_route("/download", methods=["GET", "HEAD"])
async def download_latest_apk(request: Request) -> Response:
    url: str = request.app.state.settings.apk_download_url
    if not url:
        return JSONResponse(status_code=503, content={"detail": "download_not_configured"})
    return RedirectResponse(url=url, status_code=302)
