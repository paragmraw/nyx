import logging
from datetime import datetime, timezone

from fastapi import APIRouter, Depends, HTTPException, Request, Response, status
from sqlalchemy import select, update
from sqlalchemy.exc import IntegrityError
from sqlalchemy.ext.asyncio import AsyncSession

from app.config import Settings
from app.dependencies import Principal, get_current_principal, get_session, unauthorized
from app.models import RefreshToken, RefreshTokenFamily, User
from app.schemas import (
    ChangePasswordRequest,
    CredentialResponse,
    LoginRequest,
    LogoutRequest,
    RecoverRequest,
    RecoveryCodeResponse,
    RefreshRequest,
    RegisterRequest,
    TokenResponse,
    UserResponse,
)
from app.security import (
    AuthTokenError,
    create_access_token,
    create_refresh_token,
    decode_token,
    generate_recovery_code,
    hash_password_async,
    hash_refresh_token,
    hashes_match,
    needs_rehash,
    normalize_recovery_code,
    verify_dummy_password_async,
    verify_password_async,
)

router = APIRouter(prefix="/v1/auth", tags=["authentication"])
logger = logging.getLogger("nyx.auth")


def utc_now() -> datetime:
    return datetime.now(timezone.utc)


def aware(value: datetime) -> datetime:
    return value.replace(tzinfo=timezone.utc) if value.tzinfo is None else value


def user_response(user: User) -> UserResponse:
    return UserResponse(
        id=user.id,
        username=user.username or "",
        display_name=user.display_name or "",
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


async def revoke_refresh_families(session: AsyncSession, user_id: str) -> None:
    """Revokes every refresh family of a user.

    Called whenever the password changes or is reset. A caller cannot name the family it belongs
    to (an access token carries no family claim), so all of them die and every device signs in
    again with the new password. That is the safe default for a credential change.
    """
    now = utc_now()
    families = list(
        (
            await session.execute(
                select(RefreshTokenFamily)
                .where(
                    RefreshTokenFamily.user_id == user_id,
                    RefreshTokenFamily.revoked_at.is_(None),
                )
                .with_for_update()
            )
        ).scalars()
    )
    if not families:
        return
    for family in families:
        family.revoked_at = now
    await session.execute(
        update(RefreshToken)
        .where(
            RefreshToken.family_id.in_([family.id for family in families]),
            RefreshToken.revoked_at.is_(None),
        )
        .values(revoked_at=now)
    )


@router.post("/register", response_model=CredentialResponse, status_code=status.HTTP_201_CREATED)
async def register(
    body: RegisterRequest,
    request: Request,
    session: AsyncSession = Depends(get_session),
) -> CredentialResponse:
    settings: Settings = request.app.state.settings
    username = body.username.strip().lower()
    recovery_code = generate_recovery_code()
    # Hash before opening the transaction: scrypt allocates 16 MiB and must not lengthen the
    # window in which a row lock is held for the username uniqueness check.
    password_hash = await hash_password_async(body.password)
    recovery_hash = await hash_password_async(normalize_recovery_code(recovery_code))
    try:
        async with session.begin():
            existing = await session.execute(select(User.id).where(User.username == username))
            if existing.scalar_one_or_none() is not None:
                raise HTTPException(status_code=409, detail="username_taken")
            user = User(
                username=username,
                password_hash=password_hash,
                recovery_code_hash=recovery_hash,
                display_name=body.username.strip(),
            )
            session.add(user)
            await session.flush()
            user_id = user.id
            tokens = await issue_tokens(session, user, settings)
    except IntegrityError as exc:
        # Two concurrent registrations can both pass the SELECT; the unique index settles it.
        raise HTTPException(status_code=409, detail="username_taken") from exc
    logger.info("Account registered", extra={"event": "register_succeeded", "user_id": user_id})
    return CredentialResponse(**tokens.model_dump(), recovery_code=recovery_code)


@router.post("/login", response_model=TokenResponse)
async def login(
    body: LoginRequest,
    request: Request,
    session: AsyncSession = Depends(get_session),
) -> TokenResponse:
    settings: Settings = request.app.state.settings
    username = body.username.strip().lower()
    async with session.begin():
        result = await session.execute(select(User).where(User.username == username))
        user = result.scalar_one_or_none()
        stored_hash = user.password_hash if user is not None else None

    # scrypt (16 MiB, tens of milliseconds) runs with no transaction open, so a burst of failed
    # logins cannot pin database connections. `user` stays usable: sessions do not expire on commit.
    if user is None or stored_hash is None:
        await verify_dummy_password_async(body.password)
    if user is None or not await verify_password_async(body.password, stored_hash):
        logger.info("Login rejected", extra={"event": "login_rejected"})
        raise HTTPException(status_code=401, detail="invalid_credentials")

    async with session.begin():
        if needs_rehash(stored_hash):
            # Stored work factors are below the current ones; upgrade them transparently.
            user.password_hash = await hash_password_async(body.password)
        user_id = user.id
        response = await issue_tokens(session, user, settings)
    logger.info("Login succeeded", extra={"event": "login_succeeded", "user_id": user_id})
    return response


@router.post("/recover", response_model=CredentialResponse)
async def recover_password(
    body: RecoverRequest,
    request: Request,
    session: AsyncSession = Depends(get_session),
) -> CredentialResponse:
    """Resets a forgotten password with the account's recovery code.

    There is no email provider, so the code printed at registration (and re-issuable from
    Settings) is the only proof of ownership. A successful recovery rotates the code, revokes
    every existing session, and signs this device in with the new password.
    """
    settings: Settings = request.app.state.settings
    username = body.username.strip().lower()
    async with session.begin():
        result = await session.execute(select(User).where(User.username == username))
        user = result.scalar_one_or_none()
        stored_code_hash = user.recovery_code_hash if user is not None else None

    submitted_code = normalize_recovery_code(body.recovery_code)
    if user is None or stored_code_hash is None:
        # Same work as a real verification, so timing does not reveal which usernames have codes.
        await verify_dummy_password_async(submitted_code)
    if user is None or not await verify_password_async(submitted_code, stored_code_hash):
        logger.info("Password recovery rejected", extra={"event": "recover_rejected"})
        raise HTTPException(status_code=401, detail="invalid_recovery_code")

    rotated_code = generate_recovery_code()
    password_hash = await hash_password_async(body.new_password)
    code_hash = await hash_password_async(normalize_recovery_code(rotated_code))
    async with session.begin():
        await revoke_refresh_families(session, user.id)
        user.password_hash = password_hash
        user.recovery_code_hash = code_hash
        user_id = user.id
        tokens = await issue_tokens(session, user, settings)
    logger.info("Password recovered", extra={"event": "recover_succeeded", "user_id": user_id})
    return CredentialResponse(**tokens.model_dump(), recovery_code=rotated_code)


@router.post("/password", status_code=status.HTTP_204_NO_CONTENT)
async def change_password(
    body: ChangePasswordRequest,
    principal: Principal = Depends(get_current_principal),
    session: AsyncSession = Depends(get_session),
) -> Response:
    """Changes the password of the signed-in account and signs every device out."""
    async with session.begin():
        user = await session.get(User, principal.user_id)
        stored_hash = user.password_hash if user is not None else None

    if user is None or stored_hash is None:
        await verify_dummy_password_async(body.current_password)
    if user is None or not await verify_password_async(body.current_password, stored_hash):
        logger.info("Password change rejected", extra={"event": "password_change_rejected"})
        raise HTTPException(status_code=401, detail="invalid_credentials")

    new_hash = await hash_password_async(body.new_password)
    async with session.begin():
        await revoke_refresh_families(session, user.id)
        user.password_hash = new_hash
        user_id = user.id
    logger.info("Password changed", extra={"event": "password_changed", "user_id": user_id})
    return Response(status_code=status.HTTP_204_NO_CONTENT)


@router.post("/recovery-code", response_model=RecoveryCodeResponse)
async def rotate_recovery_code(
    principal: Principal = Depends(get_current_principal),
    session: AsyncSession = Depends(get_session),
) -> RecoveryCodeResponse:
    """Issues a fresh recovery code, replacing any previous one.

    Accounts created before recovery codes existed start without one, so this is also how they
    gain the ability to reset a forgotten password.
    """
    code = generate_recovery_code()
    code_hash = await hash_password_async(normalize_recovery_code(code))
    async with session.begin():
        user = await session.get(User, principal.user_id)
        if user is None:
            raise unauthorized("invalid_access_token")
        user.recovery_code_hash = code_hash
        user_id = user.id
    logger.info("Recovery code issued", extra={"event": "recovery_code_issued", "user_id": user_id})
    return RecoveryCodeResponse(recovery_code=code)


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
