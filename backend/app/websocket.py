import asyncio
import logging
from collections import defaultdict
from typing import Any

from fastapi import WebSocket

logger = logging.getLogger("daycraft.websocket")


class ConnectionHub:
    """Process-local, user-isolated WebSocket invalidation hub."""

    def __init__(self) -> None:
        self._connections: dict[str, set[WebSocket]] = defaultdict(set)
        self._lock = asyncio.Lock()

    async def connect(self, user_id: str, socket: WebSocket) -> None:
        async with self._lock:
            self._connections[user_id].add(socket)

    async def disconnect(self, user_id: str, socket: WebSocket) -> None:
        async with self._lock:
            sockets = self._connections.get(user_id)
            if sockets is None:
                return
            sockets.discard(socket)
            if not sockets:
                self._connections.pop(user_id, None)

    async def publish(self, user_id: str, message: dict[str, Any]) -> None:
        async with self._lock:
            sockets = list(self._connections.get(user_id, ()))
        stale: list[WebSocket] = []
        for socket in sockets:
            try:
                await socket.send_json(message)
            except Exception:
                # A stale socket must never roll back or fail a committed sync push.
                stale.append(socket)
                logger.info(
                    "Removing stale WebSocket",
                    extra={"event": "websocket_stale", "user_id": user_id},
                )
        for socket in stale:
            await self.disconnect(user_id, socket)
