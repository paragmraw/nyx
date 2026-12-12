import pytest
from fastapi.testclient import TestClient
from httpx import AsyncClient
from starlette.websockets import WebSocketDisconnect

from tests.conftest import bearer, change, login, push


@pytest.mark.asyncio
async def test_websocket_authentication_heartbeat_and_user_isolated_invalidation(
    client: AsyncClient,
    app,
) -> None:
    first = await login(client, "first-user")
    second = await login(client, "second-user")

    with TestClient(app) as test_client:
        with pytest.raises(WebSocketDisconnect) as unauthorized:
            with test_client.websocket_connect("/v1/ws"):
                pass
        assert unauthorized.value.code == 1008

        with pytest.raises(WebSocketDisconnect) as invalid:
            with test_client.websocket_connect(
                "/v1/ws", headers={"Authorization": "Bearer invalid"}
            ):
                pass
        assert invalid.value.code == 1008

        with test_client.websocket_connect(
            "/v1/ws", headers=bearer(first)
        ) as first_socket, test_client.websocket_connect(
            "/v1/ws", headers=bearer(second)
        ) as second_socket:
            first_socket.send_text("ping")
            assert first_socket.receive_json() == {"type": "pong"}
            second_socket.send_json({"type": "ping"})
            assert second_socket.receive_json() == {"type": "pong"}

            await push(client, first, [change("first-task")], client_id="first-device")
            first_message = first_socket.receive_json()
            assert first_message == {
                "type": "sync",
                "cursor": 1,
                "originClientId": "first-device",
            }
            assert "payload" not in first_message

            # If the first user's invalidation leaked, this would be the wrong queued event.
            await push(client, second, [change("second-task")], client_id="second-device")
            assert second_socket.receive_json() == {
                "type": "sync",
                "cursor": 1,
                "originClientId": "second-device",
            }


@pytest.mark.asyncio
async def test_websocket_supports_query_token_but_prefers_header(
    client: AsyncClient,
    app,
) -> None:
    tokens = await login(client)
    with TestClient(app) as test_client:
        with test_client.websocket_connect(
            f"/v1/ws?access_token={tokens['accessToken']}"
        ) as socket:
            socket.send_text("ping")
            assert socket.receive_json() == {"type": "pong"}

        # An invalid preferred header must not fall back to a valid query token.
        with pytest.raises(WebSocketDisconnect):
            with test_client.websocket_connect(
                f"/v1/ws?access_token={tokens['accessToken']}",
                headers={"Authorization": "Bearer invalid"},
            ):
                pass
