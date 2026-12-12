from fastapi import HTTPException, Request
from fastapi.responses import JSONResponse
from starlette.datastructures import MutableHeaders
from starlette.types import ASGIApp, Message, Receive, Scope, Send


class RequestBodyLimitExceeded(HTTPException):
    def __init__(self) -> None:
        super().__init__(status_code=413, detail="request_body_too_large")


class SecurityAndBodyLimitMiddleware:
    def __init__(self, app: ASGIApp, *, max_body_bytes: int, production: bool) -> None:
        self.app = app
        self.max_body_bytes = max_body_bytes
        self.production = production

    async def __call__(self, scope: Scope, receive: Receive, send: Send) -> None:
        if scope["type"] != "http":
            await self.app(scope, receive, send)
            return

        async def secure_send(message: Message) -> None:
            if message["type"] == "http.response.start":
                headers = MutableHeaders(raw=message["headers"])
                headers["X-Content-Type-Options"] = "nosniff"
                headers["X-Frame-Options"] = "DENY"
                headers["Referrer-Policy"] = "no-referrer"
                headers["Cache-Control"] = "no-store"
                headers["Content-Security-Policy"] = "default-src 'none'; frame-ancestors 'none'"
                if self.production:
                    headers["Strict-Transport-Security"] = "max-age=31536000; includeSubDomains"
            await send(message)

        content_length = None
        for name, value in scope["headers"]:
            if name == b"content-length":
                try:
                    content_length = int(value)
                except ValueError:
                    response = JSONResponse({"detail": "invalid_content_length"}, status_code=400)
                    await response(scope, receive, secure_send)
                    return
                break
        if content_length is not None and content_length < 0:
            response = JSONResponse({"detail": "invalid_content_length"}, status_code=400)
            await response(scope, receive, secure_send)
            return
        if content_length is not None and content_length > self.max_body_bytes:
            response = JSONResponse({"detail": "request_body_too_large"}, status_code=413)
            await response(scope, receive, secure_send)
            return

        received = 0

        async def limited_receive() -> Message:
            nonlocal received
            message = await receive()
            if message["type"] == "http.request":
                received += len(message.get("body", b""))
                if received > self.max_body_bytes:
                    raise RequestBodyLimitExceeded
            return message

        await self.app(scope, limited_receive, secure_send)


async def body_limit_exception_handler(
    request: Request,
    exc: RequestBodyLimitExceeded,
) -> JSONResponse:
    del request, exc
    return JSONResponse({"detail": "request_body_too_large"}, status_code=413)
