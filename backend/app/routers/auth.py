import logging
import secrets
import time
from collections import deque
from datetime import datetime, timedelta, timezone

from fastapi import APIRouter, Body, Depends, Header, HTTPException, Request, Response, status
from fastapi.security import HTTPAuthorizationCredentials
from sqlalchemy import case, func, select, text, update
from sqlalchemy.exc import IntegrityError
from sqlalchemy.ext.asyncio import AsyncSession
from webauthn import (
    generate_authentication_options,
    generate_registration_options,
    options_to_json,
    verify_authentication_response,
    verify_registration_response,
)
from webauthn.helpers import (
    base64url_to_bytes,
    bytes_to_base64url,
    parse_authentication_credential_json,
    parse_registration_credential_json,
)
from webauthn.helpers.exceptions import WebAuthnException
from webauthn.helpers.structs import (
    AttestationConveyancePreference,
    AuthenticatorSelectionCriteria,
    AuthenticatorTransport,
    CredentialDeviceType,
    PublicKeyCredentialDescriptor,
    ResidentKeyRequirement,
    UserVerificationRequirement,
)

from app.config import Settings
from app.dependencies import (
    Principal,
    bearer_scheme,
    get_current_principal,
    get_session,
    unauthorized,
)
from app.models import (
    DevicePairingRequest,
    PasskeyCredential,
    RefreshToken,
    RefreshTokenFamily,
    User,
    WebAuthnChallenge,
    uuid_string,
)
from app.rate_limit import client_ip, enforce_rate_limit
from app.schemas import (
    LinkedDeviceResponse,
    LogoutRequest,
    PairingApproveResponse,
    PairingCreateRequest,
    PairingCreateResponse,
    PairingLookupRequest,
    PairingLookupResponse,
    PairingStatusResponse,
    PasskeyAuthenticateOptionsRequest,
    PasskeyAuthenticateVerifyRequest,
    PasskeyBeginRequest,
    PasskeyBeginResponse,
    PasskeyCredentialResponse,
    PasskeyOptionsResponse,
    PasskeyRegisterOptionsRequest,
    PasskeyRegisterVerifyRequest,
    PasskeyRegistrationResponse,
    RefreshRequest,
    TokenResponse,
    UserResponse,
)
from app.security import (
    AuthTokenError,
    create_access_token,
    create_refresh_token,
    decode_token,
    format_pairing_short_code,
    generate_pairing_secret,
    generate_pairing_short_code,
    hash_refresh_token,
    hash_sha256_hex,
    hashes_match,
    normalize_pairing_short_code,
)

router = APIRouter(prefix="/v1/auth", tags=["authentication"])
logger = logging.getLogger("nyx.auth")

PAIRING_USER_MAX_FAILED_ATTEMPTS = 10
PAIRING_ROW_MAX_FAILED_ATTEMPTS = 5
PAIRING_SHORT_CODE_MAX_RETRIES = 5
POSTGRES_REGISTRATION_LOCK_KEY = 749201

# Per-IP budgets for the anonymous auth surface. Counters are database-backed so they survive
# deploys and are shared by every replica (see app.rate_limit).
AUTH_RATE_LIMIT_WINDOW_SECONDS = 60
PASSKEY_OPTIONS_RATE_LIMIT = 30
PASSKEY_VERIFY_RATE_LIMIT = 30
PAIRING_CREATE_RATE_LIMIT = 10
REFRESH_RATE_LIMIT = 60
# Ceiling on concurrently pending pairing requests, so an anonymous flood cannot grow the table.
MAX_PENDING_PAIRING_REQUESTS = 200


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


def _clean_device_label(value: str | None, default: str = "Android device") -> str:
    if value is None:
        return default
    stripped = value.strip()
    return stripped[:128] if stripped else default


def _parse_transports(raw: list[str] | None) -> list[AuthenticatorTransport] | None:
    if not raw:
        return None
    parsed: list[AuthenticatorTransport] = []
    for item in raw:
        try:
            parsed.append(AuthenticatorTransport(item))
        except ValueError:
            continue
    return parsed or None


async def get_optional_principal(
    request: Request,
    credentials: HTTPAuthorizationCredentials | None = Depends(bearer_scheme),
) -> Principal | None:
    if credentials is None:
        return None
    if credentials.scheme.lower() != "bearer":
        raise unauthorized("missing_access_token")
    settings: Settings = request.app.state.settings
    try:
        claims = decode_token(credentials.credentials, "access", settings)
    except AuthTokenError as exc:
        raise unauthorized() from exc
    async with request.app.state.database.sessions() as session:
        user = await session.get(User, claims["sub"])
    if user is None:
        raise unauthorized()
    return Principal(user_id=user.id)


def _get_pairing_attempts_map(request: Request) -> dict[str, deque[float]]:
    attempts_map = getattr(request.app.state, "pairing_attempts", None)
    if attempts_map is None:
        attempts_map = {}
        request.app.state.pairing_attempts = attempts_map
    return attempts_map


def _prune_attempts(
    attempts_map: dict[str, deque[float]],
    user_id: str,
    window_seconds: int,
    now_mono: float,
) -> deque[float]:
    cutoff = now_mono - float(window_seconds)
    if len(attempts_map) > 100:
        stale_keys = [
            uid
            for uid, entries in attempts_map.items()
            if not entries or entries[-1] <= cutoff
        ]
        for uid in stale_keys:
            del attempts_map[uid]
    entries = attempts_map.get(user_id)
    if entries is None:
        entries = deque()
        attempts_map[user_id] = entries
    while entries and entries[0] <= cutoff:
        entries.popleft()
    return entries


def _check_pairing_rate_limit(request: Request, user_id: str, window_seconds: int) -> None:
    attempts_map = _get_pairing_attempts_map(request)
    entries = _prune_attempts(attempts_map, user_id, window_seconds, time.monotonic())
    if len(entries) >= PAIRING_USER_MAX_FAILED_ATTEMPTS:
        raise HTTPException(
            status_code=status.HTTP_429_TOO_MANY_REQUESTS,
            detail="too_many_pairing_attempts",
        )


def _record_pairing_failure(request: Request, user_id: str, window_seconds: int) -> None:
    attempts_map = _get_pairing_attempts_map(request)
    now_mono = time.monotonic()
    entries = _prune_attempts(attempts_map, user_id, window_seconds, now_mono)
    entries.append(now_mono)


async def issue_tokens(
    session: AsyncSession,
    user: User,
    settings: Settings,
    *,
    family_id: str | None = None,
    device_label: str | None = None,
) -> TokenResponse:
    now = utc_now()
    if family_id is None:
        family = RefreshTokenFamily(
            user_id=user.id,
            device_label=_clean_device_label(device_label) if device_label else None,
            last_used_at=now,
        )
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


@router.post("/passkeys/begin", response_model=PasskeyBeginResponse)
async def passkey_begin(
    body: PasskeyBeginRequest,
    request: Request,
    session: AsyncSession = Depends(get_session),
) -> PasskeyBeginResponse:
    """Unified passwordless entry point.

    - If username is omitted/blank: returns discoverable authentication options.
    - If username exists: returns authentication options scoped to that user's passkeys
      (even if max_users is already reached), or 409 account_has_no_passkeys if empty.
    - If username does not exist: checks max_users and returns registration options.
    """
    settings: Settings = request.app.state.settings
    await enforce_rate_limit(
        request,
        bucket="passkey_begin",
        limit=PASSKEY_OPTIONS_RATE_LIMIT,
        window_seconds=AUTH_RATE_LIMIT_WINDOW_SECONDS,
    )
    now = utc_now()
    expires_at = now + timedelta(seconds=settings.webauthn_challenge_ttl_seconds)
    device_label = _clean_device_label(body.device_label)
    challenge_bytes = secrets.token_bytes(32)
    challenge_b64 = bytes_to_base64url(challenge_bytes)
    challenge_id = uuid_string()

    if body.username is None:
        async with session.begin():
            session.add(
                WebAuthnChallenge(
                    id=challenge_id,
                    challenge=challenge_b64,
                    flow="authentication",
                    user_id=None,
                    expires_at=expires_at,
                )
            )
        options = generate_authentication_options(
            rp_id=settings.webauthn_rp_id,
            challenge=challenge_bytes,
            timeout=settings.webauthn_challenge_ttl_seconds * 1000,
            allow_credentials=None,
            user_verification=UserVerificationRequirement.REQUIRED,
        )
        return PasskeyBeginResponse(
            flow="authenticate",
            challenge_id=challenge_id,
            options_json=options_to_json(options),
            expires_in=settings.webauthn_challenge_ttl_seconds,
        )

    username = body.username.strip().lower()
    display_name = body.username.strip() or username

    async with session.begin():
        user = (
            await session.execute(select(User).where(User.username == username))
        ).scalar_one_or_none()
        if user is not None:
            creds = list(
                (
                    await session.execute(
                        select(PasskeyCredential).where(PasskeyCredential.user_id == user.id)
                    )
                ).scalars()
            )
            if not creds:
                raise HTTPException(status_code=409, detail="account_has_no_passkeys")
            allow_credentials = [
                PublicKeyCredentialDescriptor(
                    id=base64url_to_bytes(cred.credential_id),
                    transports=_parse_transports(cred.transports),
                )
                for cred in creds
            ]
            session.add(
                WebAuthnChallenge(
                    id=challenge_id,
                    challenge=challenge_b64,
                    flow="authentication",
                    user_id=user.id,
                    expires_at=expires_at,
                )
            )
            flow = "authenticate"
        else:
            if settings.max_users > 0:
                user_count = await session.scalar(select(func.count()).select_from(User))
                if (user_count or 0) >= settings.max_users:
                    raise HTTPException(status_code=403, detail="registration_closed")
            session.add(
                WebAuthnChallenge(
                    id=challenge_id,
                    challenge=challenge_b64,
                    flow="registration",
                    user_id=None,
                    pending_username=username,
                    pending_display_name=display_name,
                    device_label=device_label,
                    expires_at=expires_at,
                )
            )
            allow_credentials = []
            flow = "register"

    if flow == "authenticate":
        options = generate_authentication_options(
            rp_id=settings.webauthn_rp_id,
            challenge=challenge_bytes,
            timeout=settings.webauthn_challenge_ttl_seconds * 1000,
            allow_credentials=allow_credentials,
            user_verification=UserVerificationRequirement.REQUIRED,
        )
    else:
        options = generate_registration_options(
            rp_id=settings.webauthn_rp_id,
            rp_name=settings.webauthn_rp_name,
            user_name=username,
            user_id=challenge_id.encode("utf-8"),
            user_display_name=display_name,
            challenge=challenge_bytes,
            timeout=settings.webauthn_challenge_ttl_seconds * 1000,
            attestation=AttestationConveyancePreference.NONE,
            authenticator_selection=AuthenticatorSelectionCriteria(
                resident_key=ResidentKeyRequirement.REQUIRED,
                user_verification=UserVerificationRequirement.REQUIRED,
            ),
        )
    return PasskeyBeginResponse(
        flow=flow,
        challenge_id=challenge_id,
        options_json=options_to_json(options),
        expires_in=settings.webauthn_challenge_ttl_seconds,
    )


@router.post("/passkeys/register/options", response_model=PasskeyOptionsResponse)
async def passkey_register_options(
    body: PasskeyRegisterOptionsRequest,
    request: Request,
    principal: Principal | None = Depends(get_optional_principal),
    session: AsyncSession = Depends(get_session),
) -> PasskeyOptionsResponse:
    settings: Settings = request.app.state.settings
    await enforce_rate_limit(
        request,
        bucket="passkey_register_options",
        limit=PASSKEY_OPTIONS_RATE_LIMIT,
        window_seconds=AUTH_RATE_LIMIT_WINDOW_SECONDS,
    )
    now = utc_now()
    expires_at = now + timedelta(seconds=settings.webauthn_challenge_ttl_seconds)
    device_label = _clean_device_label(body.device_label)
    challenge_bytes = secrets.token_bytes(32)
    challenge_b64 = bytes_to_base64url(challenge_bytes)
    challenge_id = uuid_string()

    exclude_credentials: list[PublicKeyCredentialDescriptor] | None = None

    if principal is None:
        if body.username is None:
            raise HTTPException(
                status_code=status.HTTP_422_UNPROCESSABLE_ENTITY,
                detail="username_required",
            )
        username = body.username.strip().lower()
        display_name = (body.display_name or body.username).strip() or username
        user_handle = challenge_id.encode("utf-8")

        async with session.begin():
            if settings.max_users > 0:
                user_count = await session.scalar(select(func.count()).select_from(User))
                if (user_count or 0) >= settings.max_users:
                    raise HTTPException(status_code=403, detail="registration_closed")
            existing = await session.execute(select(User.id).where(User.username == username))
            if existing.scalar_one_or_none() is not None:
                raise HTTPException(status_code=409, detail="username_taken")
            session.add(
                WebAuthnChallenge(
                    id=challenge_id,
                    challenge=challenge_b64,
                    flow="registration",
                    user_id=None,
                    pending_username=username,
                    pending_display_name=display_name,
                    device_label=device_label,
                    expires_at=expires_at,
                )
            )
    else:
        async with session.begin():
            user = await session.get(User, principal.user_id)
            if user is None:
                raise unauthorized("invalid_access_token")
            creds = list(
                (
                    await session.execute(
                        select(PasskeyCredential).where(PasskeyCredential.user_id == user.id)
                    )
                ).scalars()
            )
            descriptors = [
                PublicKeyCredentialDescriptor(
                    id=base64url_to_bytes(cred.credential_id),
                    transports=_parse_transports(cred.transports),
                )
                for cred in creds
            ]
            exclude_credentials = descriptors or None
            username = user.username or user.id
            display_name = user.display_name or username
            user_handle = user.id.encode("utf-8")
            session.add(
                WebAuthnChallenge(
                    id=challenge_id,
                    challenge=challenge_b64,
                    flow="registration",
                    user_id=user.id,
                    device_label=device_label,
                    expires_at=expires_at,
                )
            )

    options = generate_registration_options(
        rp_id=settings.webauthn_rp_id,
        rp_name=settings.webauthn_rp_name,
        user_name=username,
        user_id=user_handle,
        user_display_name=display_name,
        challenge=challenge_bytes,
        timeout=settings.webauthn_challenge_ttl_seconds * 1000,
        attestation=AttestationConveyancePreference.NONE,
        authenticator_selection=AuthenticatorSelectionCriteria(
            resident_key=ResidentKeyRequirement.REQUIRED,
            user_verification=UserVerificationRequirement.REQUIRED,
        ),
        exclude_credentials=exclude_credentials,
    )
    return PasskeyOptionsResponse(
        challenge_id=challenge_id,
        options_json=options_to_json(options),
        expires_in=settings.webauthn_challenge_ttl_seconds,
    )


@router.post(
    "/passkeys/register/verify",
    response_model=PasskeyRegistrationResponse,
    status_code=status.HTTP_201_CREATED,
)
async def passkey_register_verify(
    body: PasskeyRegisterVerifyRequest,
    request: Request,
    principal: Principal | None = Depends(get_optional_principal),
    session: AsyncSession = Depends(get_session),
) -> PasskeyRegistrationResponse:
    settings: Settings = request.app.state.settings
    await enforce_rate_limit(
        request,
        bucket="passkey_verify",
        limit=PASSKEY_VERIFY_RATE_LIMIT,
        window_seconds=AUTH_RATE_LIMIT_WINDOW_SECONDS,
    )
    now = utc_now()

    # Transaction 1: Lock, validate, and burn the challenge BEFORE cryptographic verification.
    async with session.begin():
        challenge_row = (
            await session.execute(
                select(WebAuthnChallenge)
                .where(WebAuthnChallenge.id == body.challenge_id)
                .with_for_update()
            )
        ).scalar_one_or_none()
        if challenge_row is None or challenge_row.flow != "registration":
            raise HTTPException(status_code=400, detail="invalid_challenge")
        if challenge_row.user_id is not None:
            if principal is None:
                raise unauthorized("missing_access_token")
            if principal.user_id != challenge_row.user_id:
                raise HTTPException(status_code=403, detail="challenge_user_mismatch")
        elif principal is not None:
            raise HTTPException(status_code=403, detail="challenge_user_mismatch")
        if challenge_row.used_at is not None:
            raise HTTPException(status_code=409, detail="challenge_already_used")
        if aware(challenge_row.expires_at) <= now:
            raise HTTPException(status_code=410, detail="challenge_expired")
        burn_result = await session.execute(
            update(WebAuthnChallenge)
            .where(
                WebAuthnChallenge.id == challenge_row.id,
                WebAuthnChallenge.used_at.is_(None),
            )
            .values(used_at=now)
        )
        if burn_result.rowcount != 1:
            raise HTTPException(status_code=409, detail="challenge_already_used")

    # Cryptographic verification runs outside any database transaction.
    try:
        parsed_credential = parse_registration_credential_json(body.credential_json)
        verified = verify_registration_response(
            credential=parsed_credential,
            expected_challenge=base64url_to_bytes(challenge_row.challenge),
            expected_rp_id=settings.webauthn_rp_id,
            expected_origin=settings.expected_webauthn_origins(),
            require_user_verification=True,
        )
    except (WebAuthnException, ValueError, TypeError, KeyError) as exc:
        logger.info("Passkey registration verification failed", extra={"event": "passkey_reg_rejected"})
        raise HTTPException(status_code=400, detail="invalid_passkey_registration") from exc

    transports = [transport.value for transport in (parsed_credential.response.transports or [])]
    device_label = _clean_device_label(body.device_label or challenge_row.device_label)
    credential_id_b64 = bytes_to_base64url(verified.credential_id)
    public_key_b64 = bytes_to_base64url(verified.credential_public_key)
    backup_eligible = verified.credential_device_type == CredentialDeviceType.MULTI_DEVICE
    backup_state = bool(verified.credential_backed_up)
    aaguid = str(verified.aaguid) if verified.aaguid else None

    # Transaction 2: Persist account (if new), passkey credential, and refresh family + tokens.
    try:
        async with session.begin():
            if challenge_row.user_id is None:
                if request.app.state.database.url.startswith("postgresql"):
                    await session.execute(
                        text("SELECT pg_advisory_xact_lock(:key)"),
                        {"key": POSTGRES_REGISTRATION_LOCK_KEY},
                    )
                if settings.max_users > 0:
                    user_count = await session.scalar(select(func.count()).select_from(User))
                    if (user_count or 0) >= settings.max_users:
                        raise HTTPException(status_code=403, detail="registration_closed")
                existing_user = await session.execute(
                    select(User.id).where(User.username == challenge_row.pending_username)
                )
                if existing_user.scalar_one_or_none() is not None:
                    raise HTTPException(status_code=409, detail="username_taken")
                user = User(
                    id=challenge_row.id,
                    username=challenge_row.pending_username,
                    display_name=(
                        challenge_row.pending_display_name
                        or challenge_row.pending_username
                        or "Nyx User"
                    ),
                )
                session.add(user)
                await session.flush()
            else:
                user = await session.get(User, challenge_row.user_id)
                if user is None:
                    raise unauthorized("invalid_access_token")

            passkey = PasskeyCredential(
                user_id=user.id,
                credential_id=credential_id_b64,
                public_key=public_key_b64,
                sign_count=verified.sign_count,
                device_label=device_label,
                transports=transports,
                aaguid=aaguid,
                backup_eligible=backup_eligible,
                backup_state=backup_state,
                last_used_at=now,
            )
            session.add(passkey)
            await session.flush()

            family = RefreshTokenFamily(
                user_id=user.id,
                device_label=device_label,
                last_used_at=now,
            )
            session.add(family)
            await session.flush()
            tokens = await issue_tokens(session, user, settings, family_id=family.id)
    except IntegrityError as exc:
        async with session.begin():
            existing_cred = await session.execute(
                select(PasskeyCredential.id).where(
                    PasskeyCredential.credential_id == credential_id_b64
                )
            )
            if existing_cred.scalar_one_or_none() is not None:
                raise HTTPException(status_code=409, detail="credential_already_registered") from exc
        raise HTTPException(status_code=409, detail="username_taken") from exc

    logger.info(
        "Passkey registered",
        extra={"event": "passkey_registered", "user_id": user.id},
    )
    return PasskeyRegistrationResponse(
        **tokens.model_dump(),
        passkey=PasskeyCredentialResponse.model_validate(passkey),
    )


@router.post("/passkeys/authenticate/options", response_model=PasskeyOptionsResponse)
async def passkey_authenticate_options(
    body: PasskeyAuthenticateOptionsRequest,
    request: Request,
    session: AsyncSession = Depends(get_session),
) -> PasskeyOptionsResponse:
    settings: Settings = request.app.state.settings
    await enforce_rate_limit(
        request,
        bucket="passkey_auth_options",
        limit=PASSKEY_OPTIONS_RATE_LIMIT,
        window_seconds=AUTH_RATE_LIMIT_WINDOW_SECONDS,
    )
    now = utc_now()
    expires_at = now + timedelta(seconds=settings.webauthn_challenge_ttl_seconds)
    challenge_bytes = secrets.token_bytes(32)
    challenge_b64 = bytes_to_base64url(challenge_bytes)
    challenge_id = uuid_string()

    allow_credentials: list[PublicKeyCredentialDescriptor] = []
    target_user_id: str | None = None

    async with session.begin():
        if body.username is not None and body.username.strip():
            uname = body.username.strip().lower()
            user = (
                await session.execute(select(User).where(User.username == uname))
            ).scalar_one_or_none()
            if user is not None:
                target_user_id = user.id
                creds = list(
                    (
                        await session.execute(
                            select(PasskeyCredential).where(PasskeyCredential.user_id == user.id)
                        )
                    ).scalars()
                )
                allow_credentials = [
                    PublicKeyCredentialDescriptor(
                        id=base64url_to_bytes(cred.credential_id),
                        transports=_parse_transports(cred.transports),
                    )
                    for cred in creds
                ]
        session.add(
            WebAuthnChallenge(
                id=challenge_id,
                challenge=challenge_b64,
                flow="authentication",
                user_id=target_user_id,
                expires_at=expires_at,
            )
        )

    options = generate_authentication_options(
        rp_id=settings.webauthn_rp_id,
        challenge=challenge_bytes,
        timeout=settings.webauthn_challenge_ttl_seconds * 1000,
        allow_credentials=allow_credentials or None,
        user_verification=UserVerificationRequirement.REQUIRED,
    )
    return PasskeyOptionsResponse(
        challenge_id=challenge_id,
        options_json=options_to_json(options),
        expires_in=settings.webauthn_challenge_ttl_seconds,
    )


@router.post("/passkeys/authenticate/verify", response_model=TokenResponse)
async def passkey_authenticate_verify(
    body: PasskeyAuthenticateVerifyRequest,
    request: Request,
    session: AsyncSession = Depends(get_session),
) -> TokenResponse:
    settings: Settings = request.app.state.settings
    await enforce_rate_limit(
        request,
        bucket="passkey_verify",
        limit=PASSKEY_VERIFY_RATE_LIMIT,
        window_seconds=AUTH_RATE_LIMIT_WINDOW_SECONDS,
    )
    now = utc_now()

    # Transaction 1: Lock, validate, and burn the challenge BEFORE cryptographic verification.
    async with session.begin():
        challenge_row = (
            await session.execute(
                select(WebAuthnChallenge)
                .where(WebAuthnChallenge.id == body.challenge_id)
                .with_for_update()
            )
        ).scalar_one_or_none()
        if challenge_row is None or challenge_row.flow != "authentication":
            raise HTTPException(status_code=400, detail="invalid_challenge")
        if challenge_row.used_at is not None:
            raise HTTPException(status_code=409, detail="challenge_already_used")
        if aware(challenge_row.expires_at) <= now:
            raise HTTPException(status_code=410, detail="challenge_expired")
        burn_result = await session.execute(
            update(WebAuthnChallenge)
            .where(
                WebAuthnChallenge.id == challenge_row.id,
                WebAuthnChallenge.used_at.is_(None),
            )
            .values(used_at=now)
        )
        if burn_result.rowcount != 1:
            raise HTTPException(status_code=409, detail="challenge_already_used")

    try:
        parsed_credential = parse_authentication_credential_json(body.credential_json)
    except (WebAuthnException, ValueError, TypeError, KeyError) as exc:
        logger.info("Passkey assertion malformed", extra={"event": "passkey_auth_rejected"})
        raise HTTPException(status_code=401, detail="invalid_passkey") from exc

    cred_id_b64 = parsed_credential.id
    async with session.begin():
        cred = (
            await session.execute(
                select(PasskeyCredential).where(PasskeyCredential.credential_id == cred_id_b64)
            )
        ).scalar_one_or_none()

    if cred is None or (challenge_row.user_id is not None and cred.user_id != challenge_row.user_id):
        logger.info("Passkey credential unknown", extra={"event": "passkey_auth_rejected"})
        raise HTTPException(status_code=401, detail="invalid_passkey")

    # Cryptographic verification runs outside any database transaction.
    try:
        verified = verify_authentication_response(
            credential=parsed_credential,
            expected_challenge=base64url_to_bytes(challenge_row.challenge),
            expected_rp_id=settings.webauthn_rp_id,
            expected_origin=settings.expected_webauthn_origins(),
            credential_public_key=base64url_to_bytes(cred.public_key),
            credential_current_sign_count=cred.sign_count,
            require_user_verification=True,
        )
    except (WebAuthnException, ValueError, TypeError, KeyError) as exc:
        logger.info("Passkey assertion rejected", extra={"event": "passkey_auth_rejected"})
        raise HTTPException(status_code=401, detail="invalid_passkey") from exc

    device_label = _clean_device_label(body.device_label)
    backup_eligible = verified.credential_device_type == CredentialDeviceType.MULTI_DEVICE
    backup_state = bool(verified.credential_backed_up)

    # Transaction 2: Atomically update PasskeyCredential sign_count and issue tokens.
    async with session.begin():
        sign_count_guard = (
            PasskeyCredential.sign_count == 0
            if verified.new_sign_count == 0
            else PasskeyCredential.sign_count < verified.new_sign_count
        )
        update_result = await session.execute(
            update(PasskeyCredential)
            .where(
                PasskeyCredential.id == cred.id,
                sign_count_guard,
            )
            .values(
                sign_count=verified.new_sign_count,
                last_used_at=now,
                backup_eligible=backup_eligible,
                backup_state=backup_state,
            )
        )
        if update_result.rowcount != 1:
            raise HTTPException(status_code=401, detail="invalid_passkey")

        user = await session.get(User, cred.user_id)
        if user is None:
            raise HTTPException(status_code=401, detail="invalid_passkey")

        family = RefreshTokenFamily(
            user_id=user.id,
            device_label=device_label,
            last_used_at=now,
        )
        session.add(family)
        await session.flush()
        tokens = await issue_tokens(session, user, settings, family_id=family.id)
        user_id = user.id

    logger.info("Passkey authenticated", extra={"event": "passkey_authenticated", "user_id": user_id})
    return tokens


@router.get("/passkeys", response_model=list[PasskeyCredentialResponse])
async def list_passkeys(
    principal: Principal = Depends(get_current_principal),
    session: AsyncSession = Depends(get_session),
) -> list[PasskeyCredentialResponse]:
    async with session.begin():
        rows = list(
            (
                await session.execute(
                    select(PasskeyCredential)
                    .where(PasskeyCredential.user_id == principal.user_id)
                    .order_by(PasskeyCredential.created_at.desc())
                )
            ).scalars()
        )
    return [PasskeyCredentialResponse.model_validate(row) for row in rows]


@router.delete("/passkeys/{passkey_id}", status_code=status.HTTP_204_NO_CONTENT)
async def delete_passkey(
    passkey_id: str,
    principal: Principal = Depends(get_current_principal),
    session: AsyncSession = Depends(get_session),
) -> Response:
    async with session.begin():
        row = (
            await session.execute(
                select(PasskeyCredential)
                .where(
                    PasskeyCredential.id == passkey_id,
                    PasskeyCredential.user_id == principal.user_id,
                )
                .with_for_update()
            )
        ).scalar_one_or_none()
        if row is None:
            raise HTTPException(status_code=404, detail="passkey_not_found")
        await session.delete(row)
    return Response(status_code=status.HTTP_204_NO_CONTENT)


@router.get("/devices", response_model=list[LinkedDeviceResponse])
async def list_devices(
    principal: Principal = Depends(get_current_principal),
    session: AsyncSession = Depends(get_session),
) -> list[LinkedDeviceResponse]:
    async with session.begin():
        rows = list(
            (
                await session.execute(
                    select(RefreshTokenFamily)
                    .where(
                        RefreshTokenFamily.user_id == principal.user_id,
                        RefreshTokenFamily.revoked_at.is_(None),
                    )
                    .order_by(RefreshTokenFamily.created_at.desc())
                )
            ).scalars()
        )
    return [
        LinkedDeviceResponse(
            id=row.id,
            device_label=row.device_label or "Android device",
            created_at=row.created_at,
            last_used_at=row.last_used_at,
        )
        for row in rows
    ]


@router.delete("/devices/{family_id}", status_code=status.HTTP_204_NO_CONTENT)
async def revoke_device(
    family_id: str,
    principal: Principal = Depends(get_current_principal),
    session: AsyncSession = Depends(get_session),
) -> Response:
    now = utc_now()
    async with session.begin():
        family = (
            await session.execute(
                select(RefreshTokenFamily)
                .where(
                    RefreshTokenFamily.id == family_id,
                    RefreshTokenFamily.user_id == principal.user_id,
                    RefreshTokenFamily.revoked_at.is_(None),
                )
                .with_for_update()
            )
        ).scalar_one_or_none()
        if family is None:
            raise HTTPException(status_code=404, detail="device_not_found")
        family.revoked_at = now
        await session.execute(
            update(RefreshToken)
            .where(
                RefreshToken.family_id == family.id,
                RefreshToken.revoked_at.is_(None),
            )
            .values(revoked_at=now)
        )
    return Response(status_code=status.HTTP_204_NO_CONTENT)


@router.post("/pairing/create", response_model=PairingCreateResponse, status_code=status.HTTP_201_CREATED)
async def create_pairing(
    request: Request,
    body: PairingCreateRequest = Body(default_factory=PairingCreateRequest),
    session: AsyncSession = Depends(get_session),
) -> PairingCreateResponse:
    settings: Settings = request.app.state.settings
    # /pairing/create is anonymous and mints a row on every call: without a per-IP budget (and a
    # ceiling on concurrent pending requests) an attacker could flood the table and mint unlimited
    # QR codes to phish with.
    await enforce_rate_limit(
        request,
        bucket="pairing_create",
        limit=PAIRING_CREATE_RATE_LIMIT,
        window_seconds=AUTH_RATE_LIMIT_WINDOW_SECONDS,
    )
    now = utc_now()
    expires_at = now + timedelta(seconds=settings.pairing_ttl_seconds)
    device_label = _clean_device_label(body.device_label)
    pairing_id = uuid_string()
    qr_token = generate_pairing_secret(24)
    poll_token = generate_pairing_secret(32)
    qr_token_hash = hash_sha256_hex(qr_token)
    poll_token_hash = hash_sha256_hex(poll_token)

    short_code_clean: str | None = None
    async with session.begin():
        pending_count = (
            await session.execute(
                select(func.count())
                .select_from(DevicePairingRequest)
                .where(
                    DevicePairingRequest.status == "pending",
                    DevicePairingRequest.expires_at > now,
                )
            )
        ).scalar_one()
        if pending_count >= MAX_PENDING_PAIRING_REQUESTS:
            raise HTTPException(status_code=503, detail="pairing_busy")
        for _ in range(PAIRING_SHORT_CODE_MAX_RETRIES):
            candidate = generate_pairing_short_code()
            collision = (
                await session.execute(
                    select(DevicePairingRequest.id).where(
                        DevicePairingRequest.short_code == candidate,
                        DevicePairingRequest.status == "pending",
                        DevicePairingRequest.expires_at > now,
                    )
                )
            ).scalar_one_or_none()
            if collision is None:
                short_code_clean = candidate
                break
        if short_code_clean is None:
            raise HTTPException(status_code=503, detail="pairing_code_unavailable")

        session.add(
            DevicePairingRequest(
                id=pairing_id,
                short_code=short_code_clean,
                qr_token_hash=qr_token_hash,
                poll_token_hash=poll_token_hash,
                device_label=device_label,
                requester_ip=client_ip(request),
                status="pending",
                expires_at=expires_at,
            )
        )

    formatted_code = format_pairing_short_code(short_code_clean)
    qr_payload = f"nyx://pair?v=1&id={pairing_id}&token={qr_token}&code={short_code_clean}"
    return PairingCreateResponse(
        pairing_id=pairing_id,
        short_code=formatted_code,
        qr_payload=qr_payload,
        poll_token=poll_token,
        expires_at=expires_at,
        expires_in=settings.pairing_ttl_seconds,
    )


async def _find_and_validate_pairing(
    session: AsyncSession,
    body: PairingLookupRequest,
    request: Request,
    principal: Principal,
    settings: Settings,
    now: datetime,
) -> tuple[DevicePairingRequest | None, HTTPException | None]:
    if body.pairing_id is not None:
        stmt = (
            select(DevicePairingRequest)
            .where(DevicePairingRequest.id == body.pairing_id)
            .with_for_update()
        )
    else:
        normalized_code = normalize_pairing_short_code(body.short_code or "")
        stmt = (
            select(DevicePairingRequest)
            .where(DevicePairingRequest.short_code == normalized_code)
            .order_by(
                case((DevicePairingRequest.status == "pending", 0), else_=1),
                DevicePairingRequest.created_at.desc(),
            )
            .limit(1)
            .with_for_update()
        )

    row = (await session.execute(stmt)).scalar_one_or_none()
    if row is None:
        _record_pairing_failure(request, principal.user_id, settings.pairing_ttl_seconds)
        return None, HTTPException(status_code=404, detail="pairing_not_found")

    if body.qr_token is not None:
        if not hashes_match(row.qr_token_hash, hash_sha256_hex(body.qr_token)):
            _record_pairing_failure(request, principal.user_id, settings.pairing_ttl_seconds)
            if row.status == "pending":
                new_status = case(
                    (
                        DevicePairingRequest.failed_lookup_attempts + 1
                        >= PAIRING_ROW_MAX_FAILED_ATTEMPTS,
                        "cancelled",
                    ),
                    else_=DevicePairingRequest.status,
                )
                await session.execute(
                    update(DevicePairingRequest)
                    .where(
                        DevicePairingRequest.id == row.id,
                        DevicePairingRequest.status == "pending",
                    )
                    .values(
                        failed_lookup_attempts=DevicePairingRequest.failed_lookup_attempts + 1,
                        status=new_status,
                    )
                )
            return None, HTTPException(status_code=404, detail="pairing_not_found")

    if row.status == "expired" or (row.status == "pending" and aware(row.expires_at) <= now):
        if row.status == "pending":
            await session.execute(
                update(DevicePairingRequest)
                .where(
                    DevicePairingRequest.id == row.id,
                    DevicePairingRequest.status == "pending",
                )
                .values(status="expired")
            )
        return None, HTTPException(status_code=410, detail="pairing_expired")

    if row.status != "pending":
        return None, HTTPException(status_code=409, detail="pairing_already_used")

    return row, None


@router.post("/pairing/lookup", response_model=PairingLookupResponse)
async def lookup_pairing(
    body: PairingLookupRequest,
    request: Request,
    principal: Principal = Depends(get_current_principal),
    session: AsyncSession = Depends(get_session),
) -> PairingLookupResponse:
    settings: Settings = request.app.state.settings
    _check_pairing_rate_limit(request, principal.user_id, settings.pairing_ttl_seconds)
    now = utc_now()

    error_to_raise: HTTPException | None = None
    response_payload: PairingLookupResponse | None = None
    async with session.begin():
        row, error_to_raise = await _find_and_validate_pairing(
            session, body, request, principal, settings, now
        )
        if row is not None and error_to_raise is None:
            remaining = max(1, int((aware(row.expires_at) - now).total_seconds()))
            response_payload = PairingLookupResponse(
                pairing_id=row.id,
                device_label=row.device_label,
                short_code=format_pairing_short_code(row.short_code),
                requester_ip=row.requester_ip,
                expires_at=aware(row.expires_at),
                expires_in=remaining,
            )

    if error_to_raise is not None or response_payload is None:
        raise error_to_raise or HTTPException(status_code=404, detail="pairing_not_found")
    return response_payload


@router.post("/pairing/approve", response_model=PairingApproveResponse)
async def approve_pairing(
    body: PairingLookupRequest,
    request: Request,
    principal: Principal = Depends(get_current_principal),
    session: AsyncSession = Depends(get_session),
) -> PairingApproveResponse:
    settings: Settings = request.app.state.settings
    _check_pairing_rate_limit(request, principal.user_id, settings.pairing_ttl_seconds)
    now = utc_now()

    error_to_raise: HTTPException | None = None
    response_payload: PairingApproveResponse | None = None
    async with session.begin():
        row, error_to_raise = await _find_and_validate_pairing(
            session, body, request, principal, settings, now
        )
        if row is not None and error_to_raise is None:
            family = RefreshTokenFamily(
                user_id=principal.user_id,
                device_label=row.device_label,
                last_used_at=now,
            )
            session.add(family)
            await session.flush()
            approve_result = await session.execute(
                update(DevicePairingRequest)
                .where(
                    DevicePairingRequest.id == row.id,
                    DevicePairingRequest.status == "pending",
                )
                .values(
                    status="approved",
                    user_id=principal.user_id,
                    issued_family_id=family.id,
                    approved_at=now,
                )
            )
            if approve_result.rowcount != 1:
                raise HTTPException(status_code=409, detail="pairing_already_used")
            response_payload = PairingApproveResponse(
                pairing_id=row.id,
                status="approved",
                device_label=row.device_label,
                family_id=family.id,
            )

    if error_to_raise is not None or response_payload is None:
        raise error_to_raise or HTTPException(status_code=404, detail="pairing_not_found")
    logger.info(
        "Device pairing approved",
        extra={"event": "pairing_approved", "user_id": principal.user_id},
    )
    return response_payload


@router.get("/pairing/{pairing_id}/status", response_model=PairingStatusResponse)
async def pairing_status(
    pairing_id: str,
    request: Request,
    poll_token: str | None = Header(default=None, alias="X-Pairing-Poll-Token"),
    session: AsyncSession = Depends(get_session),
) -> PairingStatusResponse:
    settings: Settings = request.app.state.settings
    if not poll_token:
        raise HTTPException(status_code=401, detail="invalid_poll_token")
    now = utc_now()

    error_to_raise: HTTPException | None = None
    response_payload: PairingStatusResponse | None = None
    async with session.begin():
        row = (
            await session.execute(
                select(DevicePairingRequest)
                .where(DevicePairingRequest.id == pairing_id)
                .with_for_update()
            )
        ).scalar_one_or_none()
        if row is None:
            error_to_raise = HTTPException(status_code=404, detail="pairing_not_found")
        elif not hashes_match(row.poll_token_hash, hash_sha256_hex(poll_token)):
            error_to_raise = HTTPException(status_code=401, detail="invalid_poll_token")
        elif row.status == "pending":
            if aware(row.expires_at) <= now:
                await session.execute(
                    update(DevicePairingRequest)
                    .where(
                        DevicePairingRequest.id == row.id,
                        DevicePairingRequest.status == "pending",
                    )
                    .values(status="expired")
                )
                error_to_raise = HTTPException(status_code=410, detail="pairing_expired")
            else:
                remaining = max(0, int((aware(row.expires_at) - now).total_seconds()))
                response_payload = PairingStatusResponse(status="pending", expires_in=remaining)
        elif row.status == "expired":
            error_to_raise = HTTPException(status_code=410, detail="pairing_expired")
        elif row.status == "cancelled":
            error_to_raise = HTTPException(status_code=410, detail="pairing_cancelled")
        elif row.status == "consumed":
            error_to_raise = HTTPException(status_code=410, detail="pairing_already_used")
        elif row.status == "approved":
            family: RefreshTokenFamily | None = None
            if row.issued_family_id is not None:
                family = (
                    await session.execute(
                        select(RefreshTokenFamily)
                        .where(RefreshTokenFamily.id == row.issued_family_id)
                        .with_for_update()
                    )
                ).scalar_one_or_none()
            user = await session.get(User, row.user_id) if row.user_id is not None else None
            if family is None or family.revoked_at is not None or user is None:
                await session.execute(
                    update(DevicePairingRequest)
                    .where(
                        DevicePairingRequest.id == row.id,
                        DevicePairingRequest.status == "approved",
                    )
                    .values(status="cancelled")
                )
                error_to_raise = HTTPException(status_code=410, detail="pairing_cancelled")
            else:
                consume_result = await session.execute(
                    update(DevicePairingRequest)
                    .where(
                        DevicePairingRequest.id == row.id,
                        DevicePairingRequest.status == "approved",
                    )
                    .values(status="consumed", consumed_at=now)
                )
                if consume_result.rowcount != 1:
                    error_to_raise = HTTPException(status_code=410, detail="pairing_already_used")
                else:
                    family.last_used_at = now
                    tokens = await issue_tokens(session, user, settings, family_id=family.id)
                    response_payload = PairingStatusResponse(
                        status="approved",
                        expires_in=0,
                        tokens=tokens,
                    )

    if error_to_raise is not None or response_payload is None:
        raise error_to_raise or HTTPException(status_code=404, detail="pairing_not_found")
    return response_payload


@router.post("/pairing/{pairing_id}/cancel", status_code=status.HTTP_204_NO_CONTENT)
async def cancel_pairing(
    pairing_id: str,
    poll_token: str | None = Header(default=None, alias="X-Pairing-Poll-Token"),
    session: AsyncSession = Depends(get_session),
) -> Response:
    if not poll_token:
        raise HTTPException(status_code=401, detail="invalid_poll_token")
    async with session.begin():
        row = (
            await session.execute(
                select(DevicePairingRequest)
                .where(DevicePairingRequest.id == pairing_id)
                .with_for_update()
            )
        ).scalar_one_or_none()
        if row is None:
            raise HTTPException(status_code=404, detail="pairing_not_found")
        if not hashes_match(row.poll_token_hash, hash_sha256_hex(poll_token)):
            raise HTTPException(status_code=401, detail="invalid_poll_token")
        if row.status == "pending":
            await session.execute(
                update(DevicePairingRequest)
                .where(
                    DevicePairingRequest.id == row.id,
                    DevicePairingRequest.status == "pending",
                )
                .values(status="cancelled")
            )
    return Response(status_code=status.HTTP_204_NO_CONTENT)


@router.post("/refresh", response_model=TokenResponse)
async def refresh_auth(
    body: RefreshRequest,
    request: Request,
    session: AsyncSession = Depends(get_session),
) -> TokenResponse:
    settings: Settings = request.app.state.settings
    await enforce_rate_limit(
        request,
        bucket="auth_refresh",
        limit=REFRESH_RATE_LIMIT,
        window_seconds=AUTH_RATE_LIMIT_WINDOW_SECONDS,
    )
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
                rotate_result = await session.execute(
                    update(RefreshToken)
                    .where(
                        RefreshToken.id == token.id,
                        RefreshToken.rotated_at.is_(None),
                        RefreshToken.revoked_at.is_(None),
                    )
                    .values(rotated_at=now)
                )
                family_check = await session.execute(
                    update(RefreshTokenFamily)
                    .where(
                        RefreshTokenFamily.id == family.id,
                        RefreshTokenFamily.revoked_at.is_(None),
                    )
                    .values(last_used_at=now)
                )
                if rotate_result.rowcount != 1 or family_check.rowcount != 1:
                    failure = "token_reuse"
                    await session.execute(
                        update(RefreshTokenFamily)
                        .where(
                            RefreshTokenFamily.id == family.id,
                            RefreshTokenFamily.revoked_at.is_(None),
                        )
                        .values(revoked_at=now)
                    )
                    await session.execute(
                        update(RefreshToken)
                        .where(
                            RefreshToken.family_id == family.id,
                            RefreshToken.revoked_at.is_(None),
                        )
                        .values(revoked_at=now)
                    )
                else:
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
