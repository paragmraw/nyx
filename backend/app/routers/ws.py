import json

from fastapi import APIRouter, WebSocket, WebSocketDisconnect

from app.models import User
from app.security import AuthTokenError, decode_token

router = APIRouter()


def bearer_token(socket: WebSocket) -> str | None:
    authorization = socket.headers.get("authorization")
    if authorization is not None:
        scheme, separator, value = authorization.partition(" ")
        if not separator or scheme.lower() != "bearer" or not value:
            return None
        return value
    # Browser WebSocket clients cannot set Authorization; native clients should use it.
    return socket.query_params.get("access_token")


@router.websocket("/v1/ws")
async def sync_websocket(socket: WebSocket) -> None:
    raw_token = bearer_token(socket)
    settings = socket.app.state.settings
    user_id: str | None = None
    if raw_token:
        try:
            claims = decode_token(raw_token, "access", settings)
            async with socket.app.state.database.sessions() as session:
                user = await session.get(User, claims["sub"])
            if user is not None:
                user_id = user.id
        except AuthTokenError:
            pass
    if user_id is None:
        await socket.close(code=1008, reason="Unauthorized")
        return
    if settings.realtime_mode == "off":
        # The client falls back to WorkManager polling instead of reconnecting forever.
        await socket.close(code=1013, reason="Realtime disabled")
        return

    await socket.accept()
    realtime = socket.app.state.realtime
    await realtime.connect(user_id, socket)
    try:
        while True:
            message = await socket.receive_text()
            if len(message) > 1024:
                await socket.close(code=1009, reason="Message too large")
                break
            if message == "ping":
                await socket.send_json({"type": "pong"})
                continue
            try:
                decoded = json.loads(message)
            except json.JSONDecodeError:
                continue
            if isinstance(decoded, dict) and decoded.get("type") == "ping":
                await socket.send_json({"type": "pong"})
    except WebSocketDisconnect:
        pass
    finally:
        await realtime.disconnect(user_id, socket)
