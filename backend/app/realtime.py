"""Realtime sync invalidation that can fan out across API replicas.

The local broker keeps the original process-local behavior for single-replica
deployments. The PostgreSQL broker uses LISTEN/NOTIFY so a push handled by one
replica reaches clients connected to any replica. Its LISTEN connection is opened
lazily on the first local socket and closed when the last one disconnects, which
lets a serverless service actually become idle.
"""

from __future__ import annotations

import asyncio
import json
import logging
from collections import defaultdict
from collections.abc import Awaitable, Callable
from typing import Any, Protocol

import asyncpg
from fastapi import WebSocket
from sqlalchemy import text

logger = logging.getLogger("nyx.realtime")

MessageCallback = Callable[[str, dict[str, Any]], Awaitable[None]]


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

    async def publish_local(self, user_id: str, message: dict[str, Any]) -> None:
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

    async def close_all(self, code: int = 1001, reason: str = "server_shutting_down") -> None:
        async with self._lock:
            sockets = [socket for group in self._connections.values() for socket in group]
            self._connections.clear()
        for socket in sockets:
            try:
                await socket.close(code=code, reason=reason)
            except Exception:
                pass


class RealtimeBroker(Protocol):
    async def start(self) -> None: ...

    async def stop(self) -> None: ...

    async def subscribe(self, user_id: str) -> None: ...

    async def unsubscribe(self, user_id: str) -> None: ...

    async def publish(self, user_id: str, message: dict[str, Any]) -> None: ...


class LocalBroker:
    """Single-replica broker: publish straight to sockets in this process."""

    def __init__(self, hub: ConnectionHub) -> None:
        self._hub = hub

    async def start(self) -> None:
        return None

    async def stop(self) -> None:
        return None

    async def subscribe(self, user_id: str) -> None:
        return None

    async def unsubscribe(self, user_id: str) -> None:
        return None

    async def publish(self, user_id: str, message: dict[str, Any]) -> None:
        await self._hub.publish_local(user_id, message)


class PostgresBroker:
    """Cross-replica broker backed by PostgreSQL LISTEN/NOTIFY."""

    # pg_notify payloads are limited to 8000 bytes; leave room for JSON overhead.
    MAX_PAYLOAD_BYTES = 7_500

    def __init__(
        self,
        dsn: str,
        channel: str,
        on_message: MessageCallback,
        sessions,
    ) -> None:
        self._dsn = dsn
        self._channel = channel
        self._on_message = on_message
        self._sessions = sessions
        self._connection: asyncpg.Connection | None = None
        self._users: dict[str, int] = {}
        self._lock = asyncio.Lock()
        self._callback = self._handle_notification
        self._supervisor: asyncio.Task[None] | None = None
        self._dispatch_tasks: set[asyncio.Task[None]] = set()

    async def start(self) -> None:
        return None

    async def stop(self) -> None:
        async with self._lock:
            await self._close_listener()
        for task in list(self._dispatch_tasks):
            task.cancel()
        if self._dispatch_tasks:
            await asyncio.gather(*self._dispatch_tasks, return_exceptions=True)
        self._dispatch_tasks.clear()

    async def subscribe(self, user_id: str) -> None:
        async with self._lock:
            count = self._users.get(user_id, 0) + 1
            self._users[user_id] = count
            if count == 1:
                await self._ensure_listener()

    async def unsubscribe(self, user_id: str) -> None:
        async with self._lock:
            count = self._users.get(user_id, 0) - 1
            if count > 0:
                self._users[user_id] = count
                return
            self._users.pop(user_id, None)
            if not self._users:
                await self._close_listener()

    async def publish(self, user_id: str, message: dict[str, Any]) -> None:
        payload = json.dumps(
            {"userId": user_id, "message": message},
            separators=(",", ":"),
        )
        if len(payload.encode("utf-8")) > self.MAX_PAYLOAD_BYTES:
            logger.warning("Realtime payload too large", extra={"event": "realtime_payload_too_large"})
            return
        async with self._sessions() as session:
            await session.execute(
                text("SELECT pg_notify(:channel, :payload)"),
                {"channel": self._channel, "payload": payload},
            )
            await session.commit()

    async def _ensure_listener(self) -> None:
        if self._connection is None:
            await self._open_listener()
        if self._supervisor is None or self._supervisor.done():
            self._supervisor = asyncio.create_task(
                self._supervise(), name="nyx-realtime-supervisor"
            )

    async def _open_listener(self) -> None:
        connection = await asyncpg.connect(self._dsn, timeout=10)
        try:
            await connection.add_listener(self._channel, self._callback)
        except Exception:
            await connection.close()
            raise
        self._connection = connection

    async def _supervise(self) -> None:
        """Reconnect LISTEN if PostgreSQL restarts while clients are connected."""
        backoff = 1.0
        try:
            while True:
                await asyncio.sleep(5.0)
                async with self._lock:
                    if not self._users:
                        return
                    needs_reconnect = (
                        self._connection is None or self._connection.is_closed()
                    )
                    if not needs_reconnect:
                        backoff = 1.0
                        continue
                    try:
                        await self._open_listener()
                        backoff = 1.0
                        logger.info(
                            "Realtime listener reconnected",
                            extra={"event": "realtime_reconnected"},
                        )
                        continue
                    except Exception:
                        logger.exception(
                            "Realtime listener reconnect failed",
                            extra={"event": "realtime_reconnect_failed"},
                        )
                await asyncio.sleep(backoff)
                backoff = min(backoff * 2, 60.0)
        except asyncio.CancelledError:
            raise

    async def _close_listener(self) -> None:
        supervisor = self._supervisor
        self._supervisor = None
        if supervisor is not None:
            supervisor.cancel()
            try:
                await supervisor
            except asyncio.CancelledError:
                pass
        connection = self._connection
        self._connection = None
        if connection is None:
            return
        try:
            await connection.remove_listener(self._channel, self._callback)
        except Exception:
            pass
        await connection.close()

    def _handle_notification(
        self,
        _connection: asyncpg.Connection,
        _pid: int,
        _channel: str,
        payload: str,
    ) -> None:
        try:
            decoded = json.loads(payload)
            user_id = decoded["userId"]
            message = decoded["message"]
            if not isinstance(user_id, str) or not isinstance(message, dict):
                return
        except (KeyError, TypeError, ValueError):
            return
        task = asyncio.create_task(self._on_message(user_id, message))
        self._dispatch_tasks.add(task)
        task.add_done_callback(self._dispatch_done)

    def _dispatch_done(self, task: asyncio.Task[None]) -> None:
        self._dispatch_tasks.discard(task)
        if task.cancelled():
            return
        error = task.exception()
        if error is not None:
            logger.error(
                "Realtime dispatch failed",
                extra={"event": "realtime_dispatch_failed"},
                exc_info=error,
            )


class RealtimeRouter:
    """Owns the hub and selects the configured fan-out strategy."""

    def __init__(self, settings, hub: ConnectionHub, database) -> None:
        self.hub = hub
        self._settings = settings
        self._publish_tasks: set[asyncio.Task[None]] = set()
        if settings.realtime_mode == "postgres":
            self._broker: RealtimeBroker | None = PostgresBroker(
                database.asyncpg_dsn,
                settings.realtime_channel,
                hub.publish_local,
                database.sessions,
            )
        elif settings.realtime_mode == "local":
            self._broker = LocalBroker(hub)
        else:
            self._broker = None

    async def start(self) -> None:
        if self._broker is not None:
            await self._broker.start()

    async def stop(self) -> None:
        for task in list(self._publish_tasks):
            task.cancel()
        if self._publish_tasks:
            await asyncio.gather(*self._publish_tasks, return_exceptions=True)
        self._publish_tasks.clear()
        if self._broker is not None:
            try:
                await self._broker.stop()
            except Exception:
                logger.exception("Realtime broker shutdown failed", extra={"event": "realtime_stop_failed"})
        await self.hub.close_all()

    async def connect(self, user_id: str, socket: WebSocket) -> None:
        await self.hub.connect(user_id, socket)
        if self._broker is None:
            return
        try:
            await self._broker.subscribe(user_id)
        except Exception:
            # Realtime is an optimization; the socket still receives this replica's
            # own pushes and clients retain their WorkManager fallback.
            logger.exception(
                "Realtime subscription failed",
                extra={"event": "realtime_subscribe_failed", "user_id": user_id},
            )

    async def disconnect(self, user_id: str, socket: WebSocket) -> None:
        await self.hub.disconnect(user_id, socket)
        if self._broker is None:
            return
        try:
            await self._broker.unsubscribe(user_id)
        except Exception:
            logger.exception(
                "Realtime unsubscribe failed",
                extra={"event": "realtime_unsubscribe_failed", "user_id": user_id},
            )

    async def publish(self, user_id: str, message: dict[str, Any]) -> None:
        if self._broker is None:
            return
        try:
            await self._broker.publish(user_id, message)
        except Exception:
            logger.exception(
                "Realtime publish failed",
                extra={"event": "realtime_publish_failed", "user_id": user_id},
            )

    def publish_soon(self, user_id: str, message: dict[str, Any]) -> None:
        """Schedule invalidation after the committed push response path.

        The push is already committed; a slow broker must not delay the client's
        response or turn a successful sync into a timeout.
        """
        if self._broker is None:
            return
        task = asyncio.create_task(self.publish(user_id, message))
        self._publish_tasks.add(task)
        task.add_done_callback(self._publish_tasks.discard)
