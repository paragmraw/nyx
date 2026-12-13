import json

import pytest

from app import realtime as realtime_module
from app.realtime import LocalBroker, PostgresBroker

pytestmark = pytest.mark.asyncio


class FakeHub:
    def __init__(self) -> None:
        self.messages: list[tuple[str, dict]] = []

    async def publish_local(self, user_id: str, message: dict) -> None:
        self.messages.append((user_id, message))


class FakeConnection:
    def __init__(self) -> None:
        self.added = 0
        self.removed = 0
        self.closed = False

    async def add_listener(self, channel: str, callback) -> None:
        self.added += 1

    async def remove_listener(self, channel: str, callback) -> None:
        self.removed += 1

    async def close(self) -> None:
        self.closed = True


class FakeSession:
    def __init__(self) -> None:
        self.params: dict | None = None
        self.committed = False

    async def __aenter__(self):
        return self

    async def __aexit__(self, exc_type, exc, traceback):
        return False

    async def execute(self, statement, params=None) -> None:
        self.params = params

    async def commit(self) -> None:
        self.committed = True


class FakeSessions:
    def __init__(self) -> None:
        self.session = FakeSession()

    def __call__(self) -> FakeSession:
        return self.session


async def test_local_broker_publishes_to_this_process() -> None:
    hub = FakeHub()
    broker = LocalBroker(hub)

    await broker.publish("user-1", {"type": "sync", "cursor": 1})

    assert hub.messages == [("user-1", {"type": "sync", "cursor": 1})]


async def test_postgres_broker_holds_one_listener_until_last_socket(monkeypatch) -> None:
    connection = FakeConnection()

    async def connect(dsn: str, timeout: int):
        return connection

    monkeypatch.setattr(realtime_module.asyncpg, "connect", connect)
    delivered: list[tuple[str, dict]] = []

    async def on_message(user_id: str, message: dict) -> None:
        delivered.append((user_id, message))

    broker = PostgresBroker(
        "postgresql://example",
        "nyx_realtime",
        on_message,
        FakeSessions(),
    )

    await broker.subscribe("user-1")
    await broker.subscribe("user-1")
    assert connection.added == 1

    await broker.unsubscribe("user-1")
    assert connection.closed is False
    await broker.unsubscribe("user-1")
    assert connection.removed == 1
    assert connection.closed is True

    await broker.publish("user-1", {"type": "sync", "cursor": 2})
    session = broker._sessions.session
    assert session.committed is True
    assert session.params["channel"] == "nyx_realtime"
    assert json.loads(session.params["payload"]) == {
        "userId": "user-1",
        "message": {"type": "sync", "cursor": 2},
    }
