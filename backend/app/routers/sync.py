import logging

from fastapi import APIRouter, Depends, HTTPException, Query, Request
from sqlalchemy import select
from sqlalchemy.ext.asyncio import AsyncSession

from app.dependencies import Principal, get_current_principal, get_session
from app.models import SyncEntity, User
from app.schemas import (
    PullResponse,
    PushRequest,
    PushResponse,
    PushResult,
    RemoteChange,
    MAX_INT64,
)

router = APIRouter(prefix="/v1/sync", tags=["sync"])
logger = logging.getLogger("daycraft.sync")


def remote_change(row: SyncEntity) -> RemoteChange:
    return RemoteChange(
        entity_type=row.entity_type,
        entity_id=row.entity_id,
        version=row.version,
        updated_at_millis=row.updated_at_millis,
        deleted=row.deleted,
        payload=row.payload,
    )


@router.get("/pull", response_model=PullResponse)
async def pull(
    cursor: int = Query(default=0, ge=0, le=MAX_INT64),
    limit: int = Query(default=100, ge=1, le=200),
    principal: Principal = Depends(get_current_principal),
    session: AsyncSession = Depends(get_session),
) -> PullResponse:
    async with session.begin():
        user = await session.get(User, principal.user_id)
        if user is None:
            raise HTTPException(status_code=401, detail="invalid_access_token")
        if cursor > user.cursor:
            raise HTTPException(status_code=400, detail="cursor_ahead_of_server")
        snapshot_cursor = user.cursor
        result = await session.execute(
            select(SyncEntity)
            .where(
                SyncEntity.user_id == principal.user_id,
                SyncEntity.version > cursor,
                SyncEntity.version <= snapshot_cursor,
            )
            .order_by(SyncEntity.version.asc())
            .limit(limit + 1)
        )
        rows = list(result.scalars().all())

    has_more = len(rows) > limit
    page = rows[:limit]
    next_cursor = page[-1].version if page else cursor
    return PullResponse(
        changes=[remote_change(row) for row in page],
        next_cursor=next_cursor,
        has_more=has_more,
    )


@router.post("/push", response_model=PushResponse)
async def push(
    body: PushRequest,
    request: Request,
    principal: Principal = Depends(get_current_principal),
    session: AsyncSession = Depends(get_session),
) -> PushResponse:
    results: list[PushResult] = []
    applied_count = 0
    conflict_count = 0
    async with session.begin():
        # The per-user row lock serializes cursor allocation across API transactions.
        result = await session.execute(
            select(User).where(User.id == principal.user_id).with_for_update()
        )
        user = result.scalar_one_or_none()
        if user is None:
            raise HTTPException(status_code=401, detail="invalid_access_token")

        for change in body.changes:
            existing_result = await session.execute(
                select(SyncEntity)
                .where(
                    SyncEntity.user_id == principal.user_id,
                    SyncEntity.entity_type == change.entity_type,
                    SyncEntity.entity_id == change.entity_id,
                )
                .with_for_update()
            )
            row = existing_result.scalar_one_or_none()
            accepted = (
                change.base_version in (0, 1)
                if row is None
                else change.base_version == row.version
            )
            if not accepted:
                # A conflict is read-only and always returns the current server state.
                if row is None:
                    # The only non-accepted insert is a base version other than 0 or 1.
                    results.append(
                        PushResult(
                            entity_type=change.entity_type,
                            entity_id=change.entity_id,
                            status="conflict",
                            version=0,
                            change=None,
                        )
                    )
                else:
                    results.append(
                        PushResult(
                            entity_type=change.entity_type,
                            entity_id=change.entity_id,
                            status="conflict",
                            version=row.version,
                            change=remote_change(row),
                        )
                    )
                conflict_count += 1
                continue

            user.cursor += 1
            if row is None:
                row = SyncEntity(
                    user_id=principal.user_id,
                    entity_type=change.entity_type,
                    entity_id=change.entity_id,
                    version=user.cursor,
                    updated_at_millis=change.updated_at_millis,
                    deleted=change.deleted,
                    payload=change.payload,
                )
                session.add(row)
            else:
                row.version = user.cursor
                row.updated_at_millis = change.updated_at_millis
                row.deleted = change.deleted
                row.payload = change.payload
            await session.flush()
            remote = remote_change(row)
            results.append(
                PushResult(
                    entity_type=change.entity_type,
                    entity_id=change.entity_id,
                    status="applied",
                    version=row.version,
                    change=remote,
                )
            )
            applied_count += 1
        next_cursor = user.cursor

    if body.changes:
        await request.app.state.hub.publish(
            principal.user_id,
            {
                "type": "sync",
                "cursor": next_cursor,
                "originClientId": body.client_id,
            },
        )
    logger.info(
        "Sync push committed",
        extra={
            "event": "sync_push",
            "user_id": principal.user_id,
            "client_id": body.client_id,
            "applied": applied_count,
            "conflicts": conflict_count,
            "cursor": next_cursor,
        },
    )
    return PushResponse(results=results, next_cursor=next_cursor)
