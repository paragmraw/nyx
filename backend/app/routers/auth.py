import logging
from datetime import datetime, timezone
from typing import Any

from fastapi import APIRouter, Depends, HTTPException, Request, Response, status
from sqlalchemy import select, update
from sqlalchemy.ext.asyncio import AsyncSession

from app.config import Settings
from app.dependencies import Principal, get_current_principal, get_session, unauthorized
from app.models import RefreshToken, RefreshTokenFamily, User
from app.schemas import (
    GoogleAuthRequest,
    LogoutRequest,
    RefreshRequest,
    TokenResponse,
    UserResponse,
)
from app.security import (
    AuthTokenError,
    create_access_token,
    create_refresh_token,
    decode_token,
    hash_refresh_token,
    hashes_match,
    verify_google_id_token,
)

router = APIRouter(prefix="/v1/auth", tags=["authentication"])
logger = logging.getLogger("daycraft.auth")


def utc_now() -> datetime:
    return datetime.now(timezone.utc)


def aware(value: datetime) -> datetime:
    return value.replace(tzinfo=timezone.utc) if value.tzinfo is None else value


def user_response(user: User) -> UserResponse:
    return UserResponse(
        id=user.id,
        email=user.email,
        display_name=user.display_name or "",
        avatar_url=user.avatar_url,
    )


async def issue_tokens(
    session: AsyncSession,
    user: User,
    settings: Settings,
    *,
    family_id: str | None = None,
) -> TokenResponse:
    if family_id is None:
        family = RefreshTokenFamily(user_id=user.id)
        session.add(family)
        await session.flush()
        family_id = family.id
    issued = create_refresh_token(user.id, family_id, settings)
    session.add(
        RefreshToken(
            id=issued.token_id,
            family_id=family_id,
            user_id=user.id,
            token_hash=hash_refresh_token(issued.raw),
            expires_at=issued.expires_at,
        )
    )
    await session.flush()
    return TokenResponse(
        access_token=create_access_token(user.id, settings),
        refresh_token=issued.raw,
        expires_in=settings.access_token_minutes * 60,
        user=user_response(user),
    )


def optional_string(claims: dict[str, Any], key: str, maximum: int) -> str | None:
    value = claims.get(key)
    return value if isinstance(value, str) and len(value) <= maximum else None


@router.post("/google", response_model=TokenResponse)
async def google_auth(
    body: GoogleAuthRequest,
    request: Request,
    session: AsyncSession = Depends(get_session),
) -> TokenResponse:
    settings: Settings = request.app.state.settings
    if not settings.google_client_id_list:
        # Configuration errors are not reported as bad user credentials.
        raise HTTPException(status_code=503, detail="google_auth_not_configured")
    try:
        claims = await verify_google_id_token(body.id_token, settings)
    except AuthTokenError as exc:
        logger.info("Google authentication rejected", extra={"event": "google_auth_rejected"})
        raise HTTPException(status_code=401, detail="invalid_google_token") from exc

    async with session.begin():
        result = await session.execute(select(User).where(User.google_sub == claims["sub"]))
        user = result.scalar_one_or_none()
        if user is None:
            user = User(
                google_sub=claims["sub"],
                email=claims["email"].strip().lower(),
                display_name=optional_string(claims, "name", 255),
                avatar_url=optional_string(claims, "picture", 2048),
            )
            session.add(user)
            await session.flush()
        else:
            user.email = claims["email"].strip().lower()
            user.display_name = optional_string(claims, "name", 255)
            user.avatar_url = optional_string(claims, "picture", 2048)
        response = await issue_tokens(session, user, settings)
    logger.info(
        "Google authentication succeeded",
        extra={"event": "google_auth_succeeded", "user_id": user.id},
    )
    return response


@router.post("/refresh", response_model=TokenResponse)
async def refresh_auth(
    body: RefreshRequest,
    request: Request,
    session: AsyncSession = Depends(get_session),
) -> TokenResponse:
    settings: Settings = request.app.state.settings
    try:
        claims = decode_token(body.refresh_token, "refresh", settings)
    except AuthTokenError as exc:
        raise HTTPException(status_code=401, detail="invalid_refresh_token") from exc

    now = utc_now()
    failure: str | None = None
    token_response: TokenResponse | None = None
    user_id: str | None = None
    async with session.begin():
        result = await session.execute(
            select(RefreshToken).where(RefreshToken.id == claims["jti"]).with_for_update()
        )
        token = result.scalar_one_or_none()
        family: RefreshTokenFamily | None = None
        if token is not None:
            family_result = await session.execute(
                select(RefreshTokenFamily)
                .where(RefreshTokenFamily.id == token.family_id)
                .with_for_update()
            )
            family = family_result.scalar_one_or_none()

        if token is None or family is None:
            failure = "unknown_token"
        else:
            user_id = token.user_id
            invalid_identity = (
                token.user_id != claims["sub"]
                or family.id != claims["family_id"]
                or family.user_id != claims["sub"]
                or not hashes_match(token.token_hash, hash_refresh_token(body.refresh_token))
            )
            reused = (
                family.revoked_at is not None
                or token.rotated_at is not None
                or token.revoked_at is not None
            )
            expired = aware(token.expires_at) <= now
            if invalid_identity or reused or expired:
                failure = "token_reuse" if reused else "invalid_token"
                family.revoked_at = family.revoked_at or now
                token.revoked_at = token.revoked_at or now
            else:
                token.rotated_at = now
                user = await session.get(User, token.user_id)
                if user is None:
                    family.revoked_at = now
                    failure = "unknown_user"
                else:
                    token_response = await issue_tokens(
                        session,
                        user,
                        settings,
                        family_id=family.id,
                    )

    if failure is not None or token_response is None:
        logger.info(
            "Refresh token rejected",
            extra={"event": "refresh_rejected", "reason": failure or "unknown"},
        )
        raise HTTPException(status_code=401, detail="invalid_refresh_token")
    logger.info(
        "Refresh token rotated",
        extra={"event": "refresh_rotated", "user_id": user_id},
    )
    return token_response


@router.post("/logout", status_code=status.HTTP_204_NO_CONTENT)
async def logout(
    request: Request,
    body: LogoutRequest | None = None,
    principal: Principal = Depends(get_current_principal),
    session: AsyncSession = Depends(get_session),
) -> Response:
    settings: Settings = request.app.state.settings
    now = utc_now()
    if body is None:
        # Native clients may log out with access auth alone: revoke every session for
        # that user, without accepting a user identifier from the request.
        async with session.begin():
            result = await session.execute(
                select(RefreshTokenFamily)
                .where(RefreshTokenFamily.user_id == principal.user_id)
                .with_for_update()
            )
            for family in result.scalars():
                family.revoked_at = family.revoked_at or now
            await session.execute(
                update(RefreshToken)
                .where(
                    RefreshToken.user_id == principal.user_id,
                    RefreshToken.revoked_at.is_(None),
                )
                .values(revoked_at=now)
            )
        logger.info(
            "All refresh families revoked by logout",
            extra={"event": "logout_all", "user_id": principal.user_id},
        )
        return Response(status_code=status.HTTP_204_NO_CONTENT)

    try:
        claims = decode_token(
            body.refresh_token,
            "refresh",
            settings,
            verify_expiration=False,
        )
    except AuthTokenError as exc:
        raise HTTPException(status_code=401, detail="invalid_refresh_token") from exc

    async with session.begin():
        result = await session.execute(
            select(RefreshToken).where(RefreshToken.id == claims["jti"]).with_for_update()
        )
        token = result.scalar_one_or_none()
        if (
            token is None
            or token.user_id != principal.user_id
            or claims["sub"] != principal.user_id
            or claims["family_id"] != token.family_id
            or not hashes_match(token.token_hash, hash_refresh_token(body.refresh_token))
        ):
            raise unauthorized("invalid_refresh_token")
        family = await session.get(RefreshTokenFamily, token.family_id, with_for_update=True)
        if family is None or family.user_id != principal.user_id:
            raise unauthorized("invalid_refresh_token")
        token.revoked_at = token.revoked_at or now
        family.revoked_at = family.revoked_at or now
    logger.info(
        "Refresh family revoked by logout",
        extra={"event": "logout", "user_id": principal.user_id},
    )
    return Response(status_code=status.HTTP_204_NO_CONTENT)
