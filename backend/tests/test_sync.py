import pytest
from httpx import AsyncClient

from tests.conftest import bearer, change, login, push


@pytest.mark.asyncio
@pytest.mark.parametrize("initial_base_version", [0, 1])
async def test_push_and_pull_round_trip_json_payload(
    client: AsyncClient,
    initial_base_version: int,
) -> None:
    tokens = await login(client)
    payload = {
        "id": "task-1",
        "title": "Write tests",
        "done": False,
        "priority": 2,
        "metadata": {"source": "android", "labels": ["offline", "sync"]},
        "optional": None,
    }
    response = await push(
        client,
        tokens,
        [change("task-1", base_version=initial_base_version, payload=payload)],
    )
    assert response.status_code == 200, response.text
    body = response.json()
    assert body["nextCursor"] == 1
    assert body["results"][0]["status"] == "applied"
    assert body["results"][0]["version"] == 1
    assert body["results"][0]["change"]["payload"] == payload
    assert "entity_type" not in body["results"][0]["change"]

    pulled = await client.get("/v1/sync/pull?cursor=0&limit=100", headers=bearer(tokens))
    assert pulled.status_code == 200
    assert pulled.json() == {
        "changes": [
            {
                "entityType": "tasks",
                "entityId": "task-1",
                "version": 1,
                "updatedAtMillis": 1_700_000_000_000,
                "deleted": False,
                "payload": payload,
            }
        ],
        "nextCursor": 1,
        "hasMore": False,
    }


@pytest.mark.asyncio
async def test_conflict_returns_current_row_without_overwriting(
    client: AsyncClient,
) -> None:
    tokens = await login(client)
    assert (await push(client, tokens, [change("task-1", payload={"title": "server"})])).status_code == 200

    conflict = await push(
        client,
        tokens,
        [change("task-1", base_version=0, payload={"title": "stale-client"})],
    )
    assert conflict.status_code == 200
    result = conflict.json()["results"][0]
    assert result["status"] == "conflict"
    assert result["version"] == 1
    assert result["change"]["payload"] == {"title": "server"}
    assert conflict.json()["nextCursor"] == 1

    pulled = await client.get("/v1/sync/pull?cursor=0", headers=bearer(tokens))
    assert pulled.json()["changes"][0]["payload"] == {"title": "server"}


@pytest.mark.asyncio
async def test_absent_row_rejects_other_base_versions_without_insert(
    client: AsyncClient,
) -> None:
    tokens = await login(client)
    response = await push(client, tokens, [change("task-1", base_version=2)])
    assert response.status_code == 200
    assert response.json() == {
        "results": [
            {
                "entityType": "tasks",
                "entityId": "task-1",
                "status": "conflict",
                "version": 0,
                "change": None,
            }
        ],
        "nextCursor": 0,
    }
    pulled = await client.get("/v1/sync/pull", headers=bearer(tokens))
    assert pulled.json()["changes"] == []


@pytest.mark.asyncio
async def test_soft_delete_is_a_new_sync_version(client: AsyncClient) -> None:
    tokens = await login(client)
    await push(client, tokens, [change("task-1")])
    deleted = await push(
        client,
        tokens,
        [change("task-1", base_version=1, deleted=True, payload={"id": "task-1"})],
    )
    assert deleted.status_code == 200
    assert deleted.json()["results"][0]["change"]["deleted"] is True
    assert deleted.json()["nextCursor"] == 2

    pulled = await client.get("/v1/sync/pull?cursor=1", headers=bearer(tokens))
    assert pulled.json()["changes"] == [
        {
            "entityType": "tasks",
            "entityId": "task-1",
            "version": 2,
            "updatedAtMillis": 1_700_000_000_000,
            "deleted": True,
            "payload": {"id": "task-1"},
        }
    ]


@pytest.mark.asyncio
async def test_pagination_is_ordered_stable_and_has_no_duplicates(
    client: AsyncClient,
) -> None:
    tokens = await login(client)
    await push(client, tokens, [change(f"task-{index}") for index in range(1, 6)])

    first = await client.get("/v1/sync/pull?cursor=0&limit=2", headers=bearer(tokens))
    assert first.status_code == 200
    assert [row["entityId"] for row in first.json()["changes"]] == ["task-1", "task-2"]
    assert first.json()["nextCursor"] == 2
    assert first.json()["hasMore"] is True

    # A new commit between pages cannot reorder versions already returned.
    await push(client, tokens, [change("task-6")])
    seen = [row["entityId"] for row in first.json()["changes"]]
    cursor = first.json()["nextCursor"]
    while True:
        page = await client.get(
            f"/v1/sync/pull?cursor={cursor}&limit=2",
            headers=bearer(tokens),
        )
        body = page.json()
        seen.extend(row["entityId"] for row in body["changes"])
        cursor = body["nextCursor"]
        if not body["hasMore"]:
            break
    assert seen == [f"task-{index}" for index in range(1, 7)]
    assert len(seen) == len(set(seen))
    assert cursor == 6

    repeated = await client.get("/v1/sync/pull?cursor=0&limit=2", headers=bearer(tokens))
    assert repeated.json() == first.json()


@pytest.mark.asyncio
async def test_per_user_cursors_and_rows_are_isolated(client: AsyncClient) -> None:
    first = await login(client, "first-user")
    second = await login(client, "second-user")
    await push(client, first, [change("shared-id", payload={"owner": "first"})])

    second_pull = await client.get("/v1/sync/pull?cursor=0", headers=bearer(second))
    assert second_pull.json() == {"changes": [], "nextCursor": 0, "hasMore": False}

    second_push = await push(
        client,
        second,
        [change("shared-id", payload={"owner": "second"})],
    )
    assert second_push.status_code == 200
    assert second_push.json()["nextCursor"] == 1

    first_pull = await client.get("/v1/sync/pull?cursor=0", headers=bearer(first))
    other_pull = await client.get("/v1/sync/pull?cursor=0", headers=bearer(second))
    assert first_pull.json()["changes"][0]["payload"] == {"owner": "first"}
    assert other_pull.json()["changes"][0]["payload"] == {"owner": "second"}
    assert first_pull.json()["changes"][0]["version"] == 1
    assert other_pull.json()["changes"][0]["version"] == 1


@pytest.mark.asyncio
async def test_cursor_limit_batch_entity_and_payload_validation(
    client: AsyncClient,
) -> None:
    tokens = await login(client)
    assert (await client.get("/v1/sync/pull?cursor=-1", headers=bearer(tokens))).status_code == 422
    assert (await client.get("/v1/sync/pull?limit=0", headers=bearer(tokens))).status_code == 422
    assert (await client.get("/v1/sync/pull?limit=201", headers=bearer(tokens))).status_code == 422
    assert (await client.get("/v1/sync/pull?cursor=1", headers=bearer(tokens))).status_code == 400

    assert (await push(client, tokens, [change(str(index)) for index in range(101)])).status_code == 422
    invalid_entity = change("task-1")
    invalid_entity["entityType"] = "arbitrary_table"
    assert (await push(client, tokens, [invalid_entity])).status_code == 422
    assert (await push(client, tokens, [change("x" * 129)])).status_code == 422
    assert (
        await push(client, tokens, [change("task-1", payload={"text": "x" * 65_537})])
    ).status_code == 422


@pytest.mark.asyncio
async def test_empty_batch_does_not_advance_cursor(client: AsyncClient) -> None:
    tokens = await login(client)
    response = await push(client, tokens, [])
    assert response.status_code == 200
    assert response.json() == {"results": [], "nextCursor": 0}


@pytest.mark.asyncio
async def test_request_body_limit_is_enforced(client: AsyncClient, app) -> None:
    tokens = await login(client)
    response = await client.post(
        "/v1/sync/push",
        headers={**bearer(tokens), "Content-Type": "application/json"},
        content=b" " * (app.state.settings.max_request_bytes + 1),
    )
    assert response.status_code == 413
    assert response.json() == {"detail": "request_body_too_large"}

    async def chunked_body():
        for _ in range(app.state.settings.max_request_bytes // 65_536 + 1):
            yield b"x" * 65_536

    chunked = await client.post(
        "/v1/sync/push",
        headers={**bearer(tokens), "Content-Type": "application/json"},
        content=chunked_body(),
    )
    assert chunked.status_code == 413, chunked.text
    assert chunked.json() == {"detail": "request_body_too_large"}
