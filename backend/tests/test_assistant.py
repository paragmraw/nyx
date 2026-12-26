import importlib.util
import json
from datetime import datetime, timezone
from pathlib import Path
from typing import Any

import httpx
import pytest
from httpx import AsyncClient

from app.services.hermes_agent import parse_hermes_response
from app.services.ollama_client import (
    OllamaChatTurn,
    OllamaClient,
    OllamaConfigurationError,
    OllamaUpstreamError,
    build_chat_url,
)
from tests.conftest import bearer, login, push

EXPECTED_TASK_COLUMNS = {
    "id",
    "listId",
    "sectionId",
    "parentTaskId",
    "title",
    "markdownBody",
    "isNote",
    "priority",
    "status",
    "isPinned",
    "startMillis",
    "dueMillis",
    "durationMinutes",
    "isAllDay",
    "completedAtMillis",
    "recurrenceRule",
    "estimatedPomodoros",
    "actualPomodoros",
    "assigneeId",
    "assigneeName",
    "sortOrder",
    "createdAtMillis",
    "updatedAtMillis",
    "isDeleted",
    "deletedAtMillis",
}


class FakeOllamaClient:
    def __init__(
        self,
        reply: str | None = None,
        *,
        turns: list[OllamaChatTurn] | None = None,
        error: Exception | None = None,
        configured: bool = True,
        default_model: str = "deepseek-v4.1-flash",
        base_url: str = "https://ollama.com/api",
    ) -> None:
        self.reply = reply or '{"reply": "Ready to help.", "proposal": null}'
        self._turns = list(turns) if turns is not None else None
        self.error = error
        self.is_configured = configured
        self.default_model = default_model
        self.base_url = base_url
        self.calls: list[dict[str, Any]] = []

    async def chat_with_tools(
        self,
        messages: list[dict[str, Any]],
        *,
        tools: list[dict[str, Any]] | None = None,
        api_key: str | None = None,
        model: str | None = None,
        base_url: str | None = None,
    ) -> OllamaChatTurn:
        self.calls.append(
            {
                "messages": list(messages),
                "tools": tools,
                "api_key": api_key,
                "model": model,
                "base_url": base_url,
            }
        )
        if self.error is not None:
            raise self.error
        if self._turns is not None:
            if self._turns:
                return self._turns.pop(0)
            return OllamaChatTurn(content=self.reply, tool_calls=[])
        return OllamaChatTurn(content=self.reply, tool_calls=[])

    async def chat(
        self,
        messages: list[dict[str, Any]],
        *,
        api_key: str | None = None,
        model: str | None = None,
        base_url: str | None = None,
    ) -> str:
        turn = await self.chat_with_tools(
            messages, api_key=api_key, model=model, base_url=base_url
        )
        return turn.content

    async def close(self) -> None:
        return None


def _think_and_fenced_proposal() -> str:
    payload = {
        "reply": "Here is a crisp launch plan staged for your review.",
        "proposal": {
            "title": "Launch Checklist",
            "summary": "Core launch milestone with two subtasks and an optional extra.",
            "items": [
                {
                    "tempId": "p1",
                    "parentTempId": None,
                    "title": "Ship v1 release",
                    "notes": "Coordinate release checks.",
                    "priority": "HIGH",
                    "dueDateIso": "2026-12-31",
                    "estimatedPomodoros": 3,
                    "listName": "Work",
                    "tags": ["launch"],
                },
                {
                    "tempId": "p2",
                    "parentTempId": "p1",
                    "title": "Run smoke tests",
                    "notes": "Verify critical user flows.",
                    "priority": "MEDIUM",
                    "dueDateIso": "2026-12-30",
                    "estimatedPomodoros": 1,
                    "listName": "Work",
                    "tags": ["qa"],
                },
                {
                    "tempId": "p3",
                    "parentTempId": "p1",
                    "title": "Write optional tweet thread",
                    "notes": "Skip if short on time.",
                    "priority": "LOW",
                    "dueDateIso": None,
                    "estimatedPomodoros": 1,
                    "listName": None,
                    "tags": [],
                },
            ],
        },
    }
    return (
        "<think>\nLet's organize the release work carefully with parent/child tasks.\n</think>\n"
        f"```json\n{json.dumps(payload)}\n```"
    )


@pytest.mark.asyncio
async def test_assistant_endpoints_require_auth(client: AsyncClient) -> None:
    checks = [
        ("GET", "/v1/assistant/status", None),
        ("GET", "/v1/assistant/sessions", None),
        ("POST", "/v1/assistant/sessions", {"title": "Plan"}),
        ("GET", "/v1/assistant/sessions/s1", None),
        ("DELETE", "/v1/assistant/sessions/s1", None),
        ("POST", "/v1/assistant/sessions/s1/messages", {"content": "Hi"}),
        ("PATCH", "/v1/assistant/proposals/p1", {"items": []}),
        ("POST", "/v1/assistant/proposals/p1/approve", None),
        ("POST", "/v1/assistant/proposals/p1/reject", None),
    ]
    for method, url, body in checks:
        response = await client.request(method, url, json=body)
        assert response.status_code == 401, f"{method} {url} returned {response.status_code}"


@pytest.mark.asyncio
async def test_session_crud_and_cross_user_isolation(app, client: AsyncClient) -> None:
    app.state.ollama_client = FakeOllamaClient(reply=_think_and_fenced_proposal())
    alice = await login(client, "alice-hermes")
    bob = await login(client, "bob-hermes")

    status_resp = await client.get("/v1/assistant/status", headers=bearer(alice))
    assert status_resp.status_code == 200
    assert status_resp.json() == {
        "configured": True,
        "defaultModel": "deepseek-v4.1-flash",
        "baseUrl": "https://ollama.com/api",
    }

    created = await client.post(
        "/v1/assistant/sessions",
        headers=bearer(alice),
        json={"title": "Q4 Launch"},
    )
    assert created.status_code == 201, created.text
    session_id = created.json()["id"]

    msg_resp = await client.post(
        f"/v1/assistant/sessions/{session_id}/messages",
        headers=bearer(alice),
        json={"content": "Plan our Q4 launch", "mode": "break_down_project"},
    )
    assert msg_resp.status_code == 200, msg_resp.text
    proposal_id = msg_resp.json()["proposal"]["id"]

    alice_sessions = await client.get("/v1/assistant/sessions", headers=bearer(alice))
    assert alice_sessions.status_code == 200
    assert len(alice_sessions.json()) == 1
    assert alice_sessions.json()[0]["pendingProposalCount"] == 1

    # Bob cannot see or mutate Alice's session or proposal.
    bob_sessions = await client.get("/v1/assistant/sessions", headers=bearer(bob))
    assert bob_sessions.status_code == 200
    assert bob_sessions.json() == []

    assert (
        await client.get(f"/v1/assistant/sessions/{session_id}", headers=bearer(bob))
    ).status_code == 404
    assert (
        await client.delete(f"/v1/assistant/sessions/{session_id}", headers=bearer(bob))
    ).status_code == 404
    assert (
        await client.post(
            f"/v1/assistant/sessions/{session_id}/messages",
            headers=bearer(bob),
            json={"content": "Hijack"},
        )
    ).status_code == 404
    assert (
        await client.patch(
            f"/v1/assistant/proposals/{proposal_id}",
            headers=bearer(bob),
            json={"items": []},
        )
    ).status_code == 404
    assert (
        await client.post(
            f"/v1/assistant/proposals/{proposal_id}/approve",
            headers=bearer(bob),
        )
    ).status_code == 404
    assert (
        await client.post(
            f"/v1/assistant/proposals/{proposal_id}/reject",
            headers=bearer(bob),
        )
    ).status_code == 404

    detail = await client.get(f"/v1/assistant/sessions/{session_id}", headers=bearer(alice))
    assert detail.status_code == 200
    assert len(detail.json()["messages"]) == 2
    assert len(detail.json()["proposals"]) == 1

    deleted = await client.delete(f"/v1/assistant/sessions/{session_id}", headers=bearer(alice))
    assert deleted.status_code == 204
    assert (
        await client.get(f"/v1/assistant/sessions/{session_id}", headers=bearer(alice))
    ).status_code == 404


@pytest.mark.asyncio
async def test_stage_edit_approve_commit_and_double_approve_conflict(
    app, client: AsyncClient
) -> None:
    app.state.ollama_client = FakeOllamaClient(reply=_think_and_fenced_proposal())
    published: list[tuple[str, dict[str, Any]]] = []

    def capture_publish(user_id: str, message: dict[str, Any]) -> None:
        published.append((user_id, message))

    app.state.realtime.publish_soon = capture_publish

    tokens = await login(client, "planner-user")

    # Seed a "Work" list so listName resolves to its real ID.
    list_push = await push(
        client,
        tokens,
        [
            {
                "entityType": "task_lists",
                "entityId": "list-work-1",
                "baseVersion": 0,
                "updatedAtMillis": 1_700_000_000_000,
                "deleted": False,
                "payload": {"id": "list-work-1", "name": "Work", "isDeleted": 0},
            }
        ],
    )
    assert list_push.status_code == 200, list_push.text
    initial_cursor = list_push.json()["nextCursor"]

    session_resp = await client.post("/v1/assistant/sessions", headers=bearer(tokens), json={})
    assert session_resp.status_code == 201
    session_id = session_resp.json()["id"]

    msg_resp = await client.post(
        f"/v1/assistant/sessions/{session_id}/messages",
        headers=bearer(tokens),
        json={
            "content": "Break down shipping v1",
            "mode": "break_down_project",
            "workspaceContext": {
                "activeTasks": [{"id": "t-1", "title": "Existing task"}],
                "lists": [{"id": "list-work-1", "name": "Work"}],
                "habits": [{"id": "h-1", "name": "Deep work"}],
                "recentFocusMinutes": 90,
            },
        },
    )
    assert msg_resp.status_code == 200, msg_resp.text
    body = msg_resp.json()
    assert "<think>" not in body["assistantMessage"]["content"]
    assert body["assistantMessage"]["content"] == (
        "Here is a crisp launch plan staged for your review."
    )
    proposal = body["proposal"]
    assert proposal is not None
    assert proposal["status"] == "pending_review"
    assert len(proposal["items"]) == 3

    # Verify auto-title update on first message.
    detail = await client.get(f"/v1/assistant/sessions/{session_id}", headers=bearer(tokens))
    assert detail.json()["title"] == "Break down shipping v1"

    # Nothing committed to sync_entities before approval.
    pre_pull = await client.get(
        f"/v1/sync/pull?cursor={initial_cursor}", headers=bearer(tokens)
    )
    assert pre_pull.status_code == 200
    assert pre_pull.json()["changes"] == []

    # Edit title, priority, and deselect p3.
    edited_items = proposal["items"]
    edited_items[0]["title"] = "Ship v1.0 release"
    edited_items[1]["priority"] = "HIGH"
    edited_items[2]["selected"] = False

    # Duplicate tempIds rejected.
    dup_resp = await client.patch(
        f"/v1/assistant/proposals/{proposal['id']}",
        headers=bearer(tokens),
        json={"items": [edited_items[0], edited_items[0]]},
    )
    assert dup_resp.status_code == 422

    patch_resp = await client.patch(
        f"/v1/assistant/proposals/{proposal['id']}",
        headers=bearer(tokens),
        json={
            "title": "Edited Launch Plan",
            "summary": "Trimmed to core tasks.",
            "items": edited_items,
        },
    )
    assert patch_resp.status_code == 200, patch_resp.text
    assert patch_resp.json()["title"] == "Edited Launch Plan"
    assert patch_resp.json()["items"][2]["selected"] is False

    # Approve proposal.
    approve_resp = await client.post(
        f"/v1/assistant/proposals/{proposal['id']}/approve",
        headers=bearer(tokens),
    )
    assert approve_resp.status_code == 200, approve_resp.text
    approved = approve_resp.json()
    assert approved["proposal"]["status"] == "committed"
    assert approved["proposal"]["committedAt"] is not None
    assert len(approved["committedTaskIds"]) == 2
    assert approved["nextCursor"] == initial_cursor + 2

    # Realtime notification triggered with originClientId = "hermes-assistant".
    hermes_events = [msg for _, msg in published if msg.get("originClientId") == "hermes-assistant"]
    assert hermes_events == [
        {
            "type": "sync",
            "cursor": initial_cursor + 2,
            "originClientId": "hermes-assistant",
        }
    ]

    # Pull committed tasks and verify exact SyncTables.kt columns & hierarchy.
    pull_resp = await client.get(
        f"/v1/sync/pull?cursor={initial_cursor}", headers=bearer(tokens)
    )
    assert pull_resp.status_code == 200
    changes = pull_resp.json()["changes"]
    assert len(changes) == 2

    parent_change, child_change = changes
    assert parent_change["entityType"] == "tasks"
    assert child_change["entityType"] == "tasks"
    assert set(parent_change["payload"].keys()) == EXPECTED_TASK_COLUMNS
    assert set(child_change["payload"].keys()) == EXPECTED_TASK_COLUMNS

    parent_payload = parent_change["payload"]
    child_payload = child_change["payload"]
    assert parent_payload["title"] == "Ship v1.0 release"
    assert parent_payload["listId"] == "list-work-1"
    assert parent_payload["parentTaskId"] is None
    assert parent_payload["priority"] == "HIGH"
    assert parent_payload["status"] == "ACTIVE"
    assert parent_payload["isNote"] == 0
    assert parent_payload["isPinned"] == 0
    assert parent_payload["isAllDay"] == 1
    assert parent_payload["isDeleted"] == 0
    assert parent_payload["estimatedPomodoros"] == 3
    expected_due = int(datetime(2026, 12, 31, tzinfo=timezone.utc).timestamp() * 1000)
    assert parent_payload["dueMillis"] == expected_due

    assert child_payload["title"] == "Run smoke tests"
    assert child_payload["priority"] == "HIGH"
    assert child_payload["parentTaskId"] == parent_payload["id"]
    assert child_payload["listId"] == "list-work-1"

    # Double approve & post-commit mutations return 409.
    assert (
        await client.post(
            f"/v1/assistant/proposals/{proposal['id']}/approve",
            headers=bearer(tokens),
        )
    ).status_code == 409
    assert (
        await client.post(
            f"/v1/assistant/proposals/{proposal['id']}/reject",
            headers=bearer(tokens),
        )
    ).status_code == 409
    assert (
        await client.patch(
            f"/v1/assistant/proposals/{proposal['id']}",
            headers=bearer(tokens),
            json={"items": edited_items},
        )
    ).status_code == 409


@pytest.mark.asyncio
async def test_reject_proposal_leaves_sync_entities_untouched(app, client: AsyncClient) -> None:
    app.state.ollama_client = FakeOllamaClient(reply=_think_and_fenced_proposal())
    tokens = await login(client, "reject-user")

    session_id = (
        await client.post("/v1/assistant/sessions", headers=bearer(tokens), json={})
    ).json()["id"]
    proposal_id = (
        await client.post(
            f"/v1/assistant/sessions/{session_id}/messages",
            headers=bearer(tokens),
            json={"content": "Make a plan", "mode": "plan_day"},
        )
    ).json()["proposal"]["id"]

    reject_resp = await client.post(
        f"/v1/assistant/proposals/{proposal_id}/reject",
        headers=bearer(tokens),
    )
    assert reject_resp.status_code == 200
    assert reject_resp.json()["status"] == "rejected"

    pull_resp = await client.get("/v1/sync/pull?cursor=0", headers=bearer(tokens))
    assert pull_resp.status_code == 200
    assert pull_resp.json()["changes"] == []

    # Cannot approve or reject again.
    assert (
        await client.post(
            f"/v1/assistant/proposals/{proposal_id}/approve",
            headers=bearer(tokens),
        )
    ).status_code == 409
    assert (
        await client.post(
            f"/v1/assistant/proposals/{proposal_id}/reject",
            headers=bearer(tokens),
        )
    ).status_code == 409


@pytest.mark.asyncio
async def test_client_ollama_headers_ignored_and_missing_server_key_error_safe(
    app, client: AsyncClient
) -> None:
    fake = FakeOllamaClient(configured=False)
    app.state.ollama_client = fake
    tokens = await login(client, "server-managed-user")

    status_resp = await client.get("/v1/assistant/status", headers=bearer(tokens))
    assert status_resp.status_code == 200
    assert status_resp.json()["configured"] is False

    session_id = (
        await client.post("/v1/assistant/sessions", headers=bearer(tokens), json={})
    ).json()["id"]

    # Client-supplied X-Ollama-* headers must be ignored (configuration is backend-managed).
    resp = await client.post(
        f"/v1/assistant/sessions/{session_id}/messages",
        headers={
            **bearer(tokens),
            "X-Ollama-Api-Key": "client-override-ignored",
            "X-Ollama-Model": "client-model-ignored",
            "X-Ollama-Base-Url": "http://evil.example",
        },
        json={"content": "Hello", "mode": "chat"},
    )
    assert resp.status_code == 200, resp.text
    assert len(fake.calls) == 1
    assert fake.calls[0]["api_key"] is None
    assert fake.calls[0]["model"] is None
    assert fake.calls[0]["base_url"] is None

    # Missing server key returns 503 with clear message and no secret leakage.
    app.state.ollama_client = OllamaClient(
        base_url="https://ollama.com/api",
        default_model="deepseek-v4.1-flash",
        api_key=None,
    )
    missing_resp = await client.post(
        f"/v1/assistant/sessions/{session_id}/messages",
        headers=bearer(tokens),
        json={"content": "Will fail", "mode": "chat"},
    )
    assert missing_resp.status_code == 503
    assert "api key" in missing_resp.json()["detail"].lower()


@pytest.mark.asyncio
async def test_agentic_tool_loop_memory_persistence_and_proposal_staging(
    app, client: AsyncClient
) -> None:
    tokens = await login(client, "agent-user")
    other_tokens = await login(client, "other-agent-user")

    # Seed one active task for tool inspection.
    await push(
        client,
        tokens,
        [
            {
                "entityType": "tasks",
                "entityId": "task-existing-1",
                "baseVersion": 0,
                "updatedAtMillis": 1_700_000_000_000,
                "deleted": False,
                "payload": {
                    "id": "task-existing-1",
                    "title": "Finish Q4 roadmap",
                    "priority": "HIGH",
                    "status": "ACTIVE",
                },
            }
        ],
    )

    fake = FakeOllamaClient(
        turns=[
            OllamaChatTurn(
                content="",
                tool_calls=[
                    {
                        "function": {
                            "name": "list_active_tasks",
                            "arguments": {"priority": "HIGH"},
                        }
                    },
                    {
                        "function": {
                            "name": "save_user_memory",
                            "arguments": {
                                "key": "deep_work_window",
                                "content": "User prefers deep work between 9am and 11:30am.",
                                "category": "preference",
                            },
                        }
                    },
                    {
                        "function": {
                            "name": "stage_task_proposal",
                            "arguments": {
                                "title": "Tomorrow Deep Work",
                                "summary": "Focused block around Q4 roadmap.",
                                "items": [
                                    {
                                        "tempId": "p1",
                                        "parentTempId": None,
                                        "title": "Outline Q4 roadmap risks",
                                        "priority": "HIGH",
                                        "estimatedPomodoros": 2,
                                    }
                                ],
                            },
                        }
                    },
                ],
            ),
            OllamaChatTurn(
                content="<think>Tools finished.</think>I remembered your morning deep work block and staged a focused plan for review.",
                tool_calls=[],
            ),
        ]
    )
    app.state.ollama_client = fake

    s1 = (
        await client.post("/v1/assistant/sessions", headers=bearer(tokens), json={})
    ).json()["id"]
    msg_resp = await client.post(
        f"/v1/assistant/sessions/{s1}/messages",
        headers=bearer(tokens),
        json={"content": "Plan my morning deep work", "mode": "plan_day"},
    )
    assert msg_resp.status_code == 200, msg_resp.text
    body = msg_resp.json()
    assert "<think>" not in body["assistantMessage"]["content"]
    assert "remembered your morning" in body["assistantMessage"]["content"].lower()
    assert body["proposal"] is not None
    assert body["proposal"]["status"] == "pending_review"
    assert body["proposal"]["title"] == "Tomorrow Deep Work"

    # Confirm tools ran and returned real workspace data to the second LLM turn.
    tool_msgs = [m for m in fake.calls[1]["messages"] if m.get("role") == "tool"]
    assert any("Finish Q4 roadmap" in m["content"] for m in tool_msgs)
    assert any("saved" in m["content"] for m in tool_msgs)
    assert any("staged_for_review" in m["content"] for m in tool_msgs)

    # Confirm proposal is NOT committed to sync_entities yet (only our seeded task exists).
    pull_resp = await client.get("/v1/sync/pull?cursor=0", headers=bearer(tokens))
    assert len(pull_resp.json()["changes"]) == 1

    # Confirm memory persists into a brand-new session's system prompt.
    fake2 = FakeOllamaClient(reply='{"reply": "Got it!", "proposal": null}')
    app.state.ollama_client = fake2
    s2 = (
        await client.post("/v1/assistant/sessions", headers=bearer(tokens), json={})
    ).json()["id"]
    await client.post(
        f"/v1/assistant/sessions/{s2}/messages",
        headers=bearer(tokens),
        json={"content": "When should I schedule hard work?", "mode": "chat"},
    )
    sys_prompt = fake2.calls[0]["messages"][0]["content"]
    assert "deep_work_window" in sys_prompt
    assert "9am and 11:30am" in sys_prompt

    # Memory list & cross-user isolation.
    mem_resp = await client.get("/v1/assistant/memories", headers=bearer(tokens))
    assert mem_resp.status_code == 200
    memories = mem_resp.json()
    assert len(memories) == 1
    mem_id = memories[0]["id"]
    assert memories[0]["key"] == "deep_work_window"
    assert memories[0]["category"] == "preference"

    assert (
        await client.get("/v1/assistant/memories", headers=bearer(other_tokens))
    ).json() == []
    assert (
        await client.delete(f"/v1/assistant/memories/{mem_id}", headers=bearer(other_tokens))
    ).status_code == 404
    assert (
        await client.delete(f"/v1/assistant/memories/{mem_id}", headers=bearer(tokens))
    ).status_code == 204
    assert (
        await client.get("/v1/assistant/memories", headers=bearer(tokens))
    ).json() == []


@pytest.mark.asyncio
async def test_ollama_client_url_headers_and_secret_safety() -> None:
    assert build_chat_url("https://ollama.com/api") == "https://ollama.com/api/chat"
    assert build_chat_url("https://ollama.com/api/") == "https://ollama.com/api/chat"
    assert build_chat_url("http://localhost:11434") == "http://localhost:11434/api/chat"
    assert build_chat_url("http://localhost:11434/") == "http://localhost:11434/api/chat"

    captured: list[httpx.Request] = []

    def handler(request: httpx.Request) -> httpx.Response:
        captured.append(request)
        return httpx.Response(200, json={"message": {"content": "ok"}})

    secret = "sk-super-secret-value-12345"
    ollama = OllamaClient(
        base_url="https://ollama.com/api",
        api_key=secret,
        transport=httpx.MockTransport(handler),
    )
    assert secret not in repr(ollama)

    reply = await ollama.chat([{"role": "user", "content": "hi"}])
    assert reply == "ok"
    assert str(captured[0].url) == "https://ollama.com/api/chat"
    assert captured[0].headers["authorization"] == f"Bearer {secret}"

    # Upstream error must not leak API key.
    def error_handler(_request: httpx.Request) -> httpx.Response:
        return httpx.Response(401, text=f"bad token {secret}")

    failing = OllamaClient(
        base_url="https://ollama.com/api",
        api_key=secret,
        transport=httpx.MockTransport(error_handler),
    )
    with pytest.raises(OllamaUpstreamError) as exc_info:
        await failing.chat([{"role": "user", "content": "hi"}])
    assert secret not in str(exc_info.value)

    # Cloud host without key raises configuration error.
    unconfigured = OllamaClient(base_url="https://ollama.com/api", api_key=None)
    with pytest.raises(OllamaConfigurationError):
        await unconfigured.chat([{"role": "user", "content": "hi"}])


def test_parse_hermes_response_handles_cycles_dangling_and_fallback() -> None:
    cyclic_raw = json.dumps(
        {
            "reply": "Plan ready.",
            "proposal": {
                "title": "Cyclic",
                "summary": "Check cycle handling.",
                "items": [
                    {"tempId": "a", "parentTempId": "b", "title": "Task A", "priority": "urgent"},
                    {"tempId": "b", "parentTempId": "a", "title": "Task B", "priority": "low"},
                    {"tempId": "c", "parentTempId": "missing", "title": "Task C"},
                ],
            },
        }
    )
    reply, proposal = parse_hermes_response(cyclic_raw)
    assert reply == "Plan ready."
    assert proposal is not None
    by_id = {item["temp_id"]: item for item in proposal.items}
    # Cycle broken cleanly without leaving a loop: a's back-edge is cleared, leaving b -> a valid.
    assert by_id["a"]["parent_temp_id"] is None
    assert by_id["b"]["parent_temp_id"] == "a"
    assert by_id["c"]["parent_temp_id"] is None
    assert by_id["a"]["priority"] == "NONE"
    assert by_id["b"]["priority"] == "LOW"

    plain_reply, plain_proposal = parse_hermes_response(
        "<think>Hmm...</think>\nJust focus on your top task today."
    )
    assert plain_reply == "Just focus on your top task today."
    assert plain_proposal is None


def test_alembic_0004_migration_chain() -> None:
    versions_dir = Path(__file__).resolve().parent.parent / "alembic" / "versions"
    for filename, expected_rev, expected_down in (
        ("0004_assistant_tables.py", "0004_assistant_tables", "0003_recovery_codes"),
        ("0005_assistant_memories.py", "0005_assistant_memories", "0004_assistant_tables"),
    ):
        migration_path = versions_dir / filename
        spec = importlib.util.spec_from_file_location(expected_rev, migration_path)
        assert spec is not None and spec.loader is not None
        module = importlib.util.module_from_spec(spec)
        spec.loader.exec_module(module)
        assert module.revision == expected_rev
        assert module.down_revision == expected_down
