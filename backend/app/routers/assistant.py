"""HTTP endpoints for the Nyx AI Control Plane and Planning Assistant."""

from __future__ import annotations

import logging

from fastapi import APIRouter, Depends, HTTPException, Request, Response, status
from sqlalchemy import func, select
from sqlalchemy.ext.asyncio import AsyncSession

from app.dependencies import Principal, get_current_principal, get_session
from app.models import (
    AssistantMemory,
    AssistantMessage,
    AssistantProposal,
    AssistantSession,
    utc_now,
)
from app.schemas import (
    ApproveProposalResponse,
    AssistantControlAction,
    AssistantMemoryResponse,
    AssistantMessageResponse,
    AssistantProposalResponse,
    AssistantSessionDetail,
    AssistantSessionSummary,
    AssistantStatusResponse,
    CreateSessionRequest,
    SendMessageRequest,
    SendMessageResponse,
    UpdateProposalRequest,
    UpsertMemoryRequest,
)
from app.services.nyx_ai_agent import (
    ProposalConflictError,
    build_workspace_context,
    commit_proposal_to_sync_entities,
    normalize_parent_links,
    run_nyx_ai_agent_loop,
    upsert_user_memory,
)
from app.services.ollama_client import OllamaConfigurationError, OllamaUpstreamError

router = APIRouter(prefix="/v1/assistant", tags=["assistant"])
logger = logging.getLogger("nyx.assistant")

_DEFAULT_SESSION_TITLE = "New session"
_HISTORY_LIMIT = 20


def _derive_session_title(content: str) -> str:
    first_line = next((line.strip() for line in content.splitlines() if line.strip()), "")
    if not first_line:
        return _DEFAULT_SESSION_TITLE
    return first_line[:80]


async def _get_owned_session(
    session: AsyncSession,
    session_id: str,
    user_id: str,
) -> AssistantSession:
    row = await session.get(AssistantSession, session_id)
    if row is None or row.user_id != user_id:
        raise HTTPException(status_code=status.HTTP_404_NOT_FOUND, detail="session_not_found")
    return row


@router.get("/status", response_model=AssistantStatusResponse)
async def get_status(
    request: Request,
    _principal: Principal = Depends(get_current_principal),
) -> AssistantStatusResponse:
    ollama = request.app.state.ollama_client
    return AssistantStatusResponse(
        configured=bool(ollama.is_configured),
        default_model=ollama.default_model,
        base_url=ollama.base_url,
    )


@router.get("/sessions", response_model=list[AssistantSessionSummary])
async def list_sessions(
    principal: Principal = Depends(get_current_principal),
    session: AsyncSession = Depends(get_session),
) -> list[AssistantSessionSummary]:
    async with session.begin():
        pending_subq = (
            select(
                AssistantProposal.session_id,
                func.count(AssistantProposal.id).label("pending_count"),
            )
            .where(
                AssistantProposal.user_id == principal.user_id,
                AssistantProposal.status == "pending_review",
            )
            .group_by(AssistantProposal.session_id)
            .subquery()
        )
        result = await session.execute(
            select(
                AssistantSession,
                func.coalesce(pending_subq.c.pending_count, 0),
            )
            .outerjoin(pending_subq, pending_subq.c.session_id == AssistantSession.id)
            .where(AssistantSession.user_id == principal.user_id)
            .order_by(AssistantSession.updated_at.desc(), AssistantSession.created_at.desc())
        )
        rows = result.all()

    return [
        AssistantSessionSummary(
            id=chat_session.id,
            title=chat_session.title,
            created_at=chat_session.created_at,
            updated_at=chat_session.updated_at,
            pending_proposal_count=int(pending_count),
        )
        for chat_session, pending_count in rows
    ]


@router.post(
    "/sessions",
    response_model=AssistantSessionDetail,
    status_code=status.HTTP_201_CREATED,
)
async def create_session(
    body: CreateSessionRequest | None = None,
    principal: Principal = Depends(get_current_principal),
    session: AsyncSession = Depends(get_session),
) -> AssistantSessionDetail:
    raw_title = body.title.strip() if body and body.title else ""
    title = raw_title or _DEFAULT_SESSION_TITLE
    async with session.begin():
        chat_session = AssistantSession(user_id=principal.user_id, title=title)
        session.add(chat_session)
        await session.flush()
        detail = AssistantSessionDetail(
            id=chat_session.id,
            title=chat_session.title,
            created_at=chat_session.created_at,
            updated_at=chat_session.updated_at,
            messages=[],
            proposals=[],
        )
    return detail


@router.get("/sessions/{session_id}", response_model=AssistantSessionDetail)
async def get_session_detail(
    session_id: str,
    principal: Principal = Depends(get_current_principal),
    session: AsyncSession = Depends(get_session),
) -> AssistantSessionDetail:
    async with session.begin():
        chat_session = await _get_owned_session(session, session_id, principal.user_id)
        messages_result = await session.execute(
            select(AssistantMessage)
            .where(AssistantMessage.session_id == chat_session.id)
            .order_by(AssistantMessage.created_at.asc())
        )
        proposals_result = await session.execute(
            select(AssistantProposal)
            .where(
                AssistantProposal.session_id == chat_session.id,
                AssistantProposal.user_id == principal.user_id,
            )
            .order_by(AssistantProposal.created_at.asc())
        )
        messages = [
            AssistantMessageResponse.model_validate(msg)
            for msg in messages_result.scalars().all()
        ]
        proposals = [
            AssistantProposalResponse.model_validate(prop)
            for prop in proposals_result.scalars().all()
        ]
        return AssistantSessionDetail(
            id=chat_session.id,
            title=chat_session.title,
            created_at=chat_session.created_at,
            updated_at=chat_session.updated_at,
            messages=messages,
            proposals=proposals,
        )


@router.delete("/sessions/{session_id}", status_code=status.HTTP_204_NO_CONTENT)
async def delete_session(
    session_id: str,
    principal: Principal = Depends(get_current_principal),
    session: AsyncSession = Depends(get_session),
) -> Response:
    async with session.begin():
        chat_session = await _get_owned_session(session, session_id, principal.user_id)
        await session.delete(chat_session)
    return Response(status_code=status.HTTP_204_NO_CONTENT)


@router.post("/sessions/{session_id}/messages", response_model=SendMessageResponse)
async def send_message(
    session_id: str,
    body: SendMessageRequest,
    request: Request,
    principal: Principal = Depends(get_current_principal),
    session: AsyncSession = Depends(get_session),
) -> SendMessageResponse:
    # Load session, history, and workspace context before running the agentic loop.
    async with session.begin():
        chat_session = await _get_owned_session(session, session_id, principal.user_id)
        history_result = await session.execute(
            select(AssistantMessage)
            .where(AssistantMessage.session_id == chat_session.id)
            .order_by(AssistantMessage.created_at.desc())
            .limit(_HISTORY_LIMIT)
        )
        recent_rows = list(reversed(history_result.scalars().all()))
        history = [(row.role, row.content) for row in recent_rows]
        was_empty = len(recent_rows) == 0
        context = await build_workspace_context(
            session,
            principal.user_id,
            client_snapshot=body.workspace_context,
        )

    ollama = request.app.state.ollama_client
    try:
        (
            reply_text,
            parsed_proposal,
            tools_used,
            queued_actions,
            artifacts,
        ) = await run_nyx_ai_agent_loop(
            session,
            ollama,
            user_id=principal.user_id,
            history=history,
            user_content=body.content,
            mode=body.mode,
            context=context,
        )
    except OllamaConfigurationError as exc:
        raise HTTPException(
            status_code=status.HTTP_503_SERVICE_UNAVAILABLE,
            detail=str(exc),
        ) from exc
    except OllamaUpstreamError as exc:
        raise HTTPException(
            status_code=status.HTTP_502_BAD_GATEWAY,
            detail=str(exc),
        ) from exc

    async with session.begin():
        chat_session = await _get_owned_session(session, session_id, principal.user_id)
        now_dt = utc_now()
        user_msg = AssistantMessage(
            session_id=chat_session.id,
            role="user",
            content=body.content,
            proposal_id=None,
            created_at=now_dt,
        )
        session.add(user_msg)

        proposal_row: AssistantProposal | None = None
        if parsed_proposal is not None:
            proposal_row = AssistantProposal(
                session_id=chat_session.id,
                user_id=principal.user_id,
                title=parsed_proposal.title,
                summary=parsed_proposal.summary,
                status="pending_review",
                items=parsed_proposal.items,
                committed_entity_ids=[],
                created_at=now_dt,
                updated_at=now_dt,
            )
            session.add(proposal_row)
            await session.flush()

        assistant_msg = AssistantMessage(
            session_id=chat_session.id,
            role="assistant",
            content=reply_text,
            proposal_id=proposal_row.id if proposal_row is not None else None,
            artifacts=artifacts,
            created_at=utc_now(),
        )
        session.add(assistant_msg)

        if was_empty and chat_session.title == _DEFAULT_SESSION_TITLE:
            chat_session.title = _derive_session_title(body.content)
        chat_session.updated_at = assistant_msg.created_at
        await session.flush()

        response = SendMessageResponse(
            user_message=AssistantMessageResponse.model_validate(user_msg),
            assistant_message=AssistantMessageResponse.model_validate(assistant_msg),
            proposal=(
                AssistantProposalResponse.model_validate(proposal_row)
                if proposal_row is not None
                else None
            ),
            actions=[AssistantControlAction.model_validate(a) for a in queued_actions],
            tools_used=tools_used,
        )

    logger.info(
        "Assistant message processed",
        extra={
            "event": "assistant_message",
            "user_id": principal.user_id,
            "session_id": session_id,
            "mode": body.mode,
            "has_proposal": parsed_proposal is not None,
            "action_count": len(queued_actions),
            "artifact_count": len(artifacts),
            "tools_used": tools_used,
        },
    )
    return response


@router.get("/memories", response_model=list[AssistantMemoryResponse])
async def list_memories(
    principal: Principal = Depends(get_current_principal),
    session: AsyncSession = Depends(get_session),
) -> list[AssistantMemoryResponse]:
    async with session.begin():
        result = await session.execute(
            select(AssistantMemory)
            .where(AssistantMemory.user_id == principal.user_id)
            .order_by(AssistantMemory.updated_at.desc())
        )
        return [
            AssistantMemoryResponse.model_validate(row)
            for row in result.scalars().all()
        ]


@router.post(
    "/memories",
    response_model=AssistantMemoryResponse,
    status_code=status.HTTP_201_CREATED,
)
async def upsert_memory(
    body: UpsertMemoryRequest,
    principal: Principal = Depends(get_current_principal),
    session: AsyncSession = Depends(get_session),
) -> AssistantMemoryResponse:
    try:
        async with session.begin():
            row, _action = await upsert_user_memory(
                session,
                principal.user_id,
                key=body.key,
                content=body.content,
                category=body.category,
            )
            return AssistantMemoryResponse.model_validate(row)
    except ValueError as exc:
        raise HTTPException(
            status_code=status.HTTP_422_UNPROCESSABLE_CONTENT,
            detail=str(exc),
        ) from exc


@router.delete("/memories/{memory_id}", status_code=status.HTTP_204_NO_CONTENT)
async def delete_memory(
    memory_id: str,
    principal: Principal = Depends(get_current_principal),
    session: AsyncSession = Depends(get_session),
) -> Response:
    async with session.begin():
        row = await session.get(AssistantMemory, memory_id)
        if row is None or row.user_id != principal.user_id:
            raise HTTPException(status_code=status.HTTP_404_NOT_FOUND, detail="memory_not_found")
        await session.delete(row)
    return Response(status_code=status.HTTP_204_NO_CONTENT)


@router.patch("/proposals/{proposal_id}", response_model=AssistantProposalResponse)
async def update_proposal(
    proposal_id: str,
    body: UpdateProposalRequest,
    principal: Principal = Depends(get_current_principal),
    session: AsyncSession = Depends(get_session),
) -> AssistantProposalResponse:
    temp_ids = [item.temp_id for item in body.items]
    if len(temp_ids) != len(set(temp_ids)):
        raise HTTPException(
            status_code=status.HTTP_422_UNPROCESSABLE_CONTENT,
            detail="Proposal items must have unique tempId values.",
        )

    async with session.begin():
        result = await session.execute(
            select(AssistantProposal)
            .where(
                AssistantProposal.id == proposal_id,
                AssistantProposal.user_id == principal.user_id,
            )
            .with_for_update()
        )
        proposal = result.scalar_one_or_none()
        if proposal is None:
            raise HTTPException(status_code=status.HTTP_404_NOT_FOUND, detail="proposal_not_found")
        if proposal.status != "pending_review":
            raise HTTPException(
                status_code=status.HTTP_409_CONFLICT,
                detail="proposal_not_pending",
            )

        if body.title is not None:
            proposal.title = body.title.strip()
        if body.summary is not None:
            proposal.summary = body.summary.strip()
        serialized_items = [item.model_dump() for item in body.items]
        proposal.items = normalize_parent_links(serialized_items)
        proposal.updated_at = utc_now()
        await session.flush()
        return AssistantProposalResponse.model_validate(proposal)


@router.post("/proposals/{proposal_id}/approve", response_model=ApproveProposalResponse)
async def approve_proposal(
    proposal_id: str,
    request: Request,
    principal: Principal = Depends(get_current_principal),
    session: AsyncSession = Depends(get_session),
) -> ApproveProposalResponse:
    try:
        async with session.begin():
            proposal, committed_ids, next_cursor = await commit_proposal_to_sync_entities(
                session,
                principal.user_id,
                proposal_id,
            )
            proposal_response = AssistantProposalResponse.model_validate(proposal)
    except LookupError as exc:
        raise HTTPException(
            status_code=status.HTTP_404_NOT_FOUND,
            detail="proposal_not_found",
        ) from exc
    except ProposalConflictError as exc:
        raise HTTPException(
            status_code=status.HTTP_409_CONFLICT,
            detail="proposal_not_pending",
        ) from exc

    if committed_ids:
        request.app.state.realtime.publish_soon(
            principal.user_id,
            {
                "type": "sync",
                "cursor": next_cursor,
                "originClientId": "nyx-ai-assistant",
            },
        )

    return ApproveProposalResponse(
        proposal=proposal_response,
        committed_task_ids=committed_ids,
        next_cursor=next_cursor,
    )


@router.post("/proposals/{proposal_id}/reject", response_model=AssistantProposalResponse)
async def reject_proposal(
    proposal_id: str,
    principal: Principal = Depends(get_current_principal),
    session: AsyncSession = Depends(get_session),
) -> AssistantProposalResponse:
    async with session.begin():
        result = await session.execute(
            select(AssistantProposal)
            .where(
                AssistantProposal.id == proposal_id,
                AssistantProposal.user_id == principal.user_id,
            )
            .with_for_update()
        )
        proposal = result.scalar_one_or_none()
        if proposal is None:
            raise HTTPException(status_code=status.HTTP_404_NOT_FOUND, detail="proposal_not_found")
        if proposal.status != "pending_review":
            raise HTTPException(
                status_code=status.HTTP_409_CONFLICT,
                detail="proposal_not_pending",
            )
        proposal.status = "rejected"
        proposal.updated_at = utc_now()
        await session.flush()
        response = AssistantProposalResponse.model_validate(proposal)

    logger.info(
        "Assistant proposal rejected",
        extra={
            "event": "assistant_proposal_rejected",
            "user_id": principal.user_id,
            "proposal_id": proposal_id,
        },
    )
    return response
