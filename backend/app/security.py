import asyncio
import hashlib
import hmac
import time
import uuid
from dataclasses import dataclass
from datetime import datetime, timedelta, timezone
from typing import Any, Literal

import jwt
from google.auth.exceptions import GoogleAuthError
from google.auth.transport import requests as google_requests
from google.oauth2 import id_token as google_id_token
from jwt.exceptions import PyJWTError

from app.config import Settings

JWT_ISSUER = "daycraft"
JWT_AUDIENCE = "daycraft-api"
GOOGLE_ISSUERS = frozenset({"accounts.google.com", "https://accounts.google.com"})


class AuthTokenError(ValueError):
    pass


@dataclass(frozen=True)
class IssuedRefreshToken:
    raw: str
    token_id: str
    family_id: str
    expires_at: datetime


def create_access_token(user_id: str, settings: Settings) -> str:
    now = datetime.now(timezone.utc)
    claims = {
        "sub": user_id,
        "jti": str(uuid.uuid4()),
        "iat": now,
        "exp": now + timedelta(minutes=settings.access_token_minutes),
        "iss": JWT_ISSUER,
        "aud": JWT_AUDIENCE,
        "token_type": "access",
    }
    return jwt.encode(
        claims,
        settings.jwt_secret.get_secret_value(),
        algorithm=settings.jwt_algorithm,
    )


def create_refresh_token(
    user_id: str,
    family_id: str,
    settings: Settings,
) -> IssuedRefreshToken:
    now = datetime.now(timezone.utc)
    expires_at = now + timedelta(days=settings.refresh_token_days)
    token_id = str(uuid.uuid4())
    claims = {
        "sub": user_id,
        "jti": token_id,
        "family_id": family_id,
        "iat": now,
        "exp": expires_at,
        "iss": JWT_ISSUER,
        "aud": JWT_AUDIENCE,
        "token_type": "refresh",
    }
    raw = jwt.encode(
        claims,
        settings.jwt_secret.get_secret_value(),
        algorithm=settings.jwt_algorithm,
    )
    return IssuedRefreshToken(raw, token_id, family_id, expires_at)


def decode_token(
    raw: str,
    expected_type: Literal["access", "refresh"],
    settings: Settings,
    *,
    verify_expiration: bool = True,
) -> dict[str, Any]:
    try:
        claims = jwt.decode(
            raw,
            settings.jwt_secret.get_secret_value(),
            algorithms=[settings.jwt_algorithm],
            audience=JWT_AUDIENCE,
            issuer=JWT_ISSUER,
            options={
                "require": ["sub", "jti", "iat", "exp", "token_type"],
                "verify_exp": verify_expiration,
            },
        )
    except PyJWTError as exc:
        raise AuthTokenError("invalid token") from exc
    if claims.get("token_type") != expected_type or not isinstance(claims.get("sub"), str):
        raise AuthTokenError("invalid token type")
    if expected_type == "refresh" and not isinstance(claims.get("family_id"), str):
        raise AuthTokenError("invalid refresh token")
    return claims


def hash_refresh_token(raw: str) -> str:
    return hashlib.sha256(raw.encode("utf-8")).hexdigest()


def hashes_match(left: str, right: str) -> bool:
    return hmac.compare_digest(left.encode("ascii"), right.encode("ascii"))


def _validate_google_claims(claims: dict[str, Any], client_ids: list[str]) -> None:
    issuer = claims.get("iss")
    expiry = claims.get("exp")
    audience = claims.get("aud")
    subject = claims.get("sub")
    audiences = [audience] if isinstance(audience, str) else audience
    if issuer not in GOOGLE_ISSUERS:
        raise AuthTokenError("invalid Google issuer")
    if not isinstance(expiry, (int, float)) or expiry <= time.time():
        raise AuthTokenError("expired Google token")
    if not isinstance(audiences, list) or not any(item in client_ids for item in audiences):
        raise AuthTokenError("Google client ID mismatch")
    if not isinstance(subject, str) or not subject or len(subject) > 255:
        raise AuthTokenError("invalid Google subject")
    email = claims.get("email")
    if not isinstance(email, str) or not email.strip() or len(email) > 320:
        raise AuthTokenError("Google account email is required")


async def verify_google_id_token(raw: str, settings: Settings) -> dict[str, Any]:
    client_ids = settings.google_client_id_list
    if not client_ids:
        raise AuthTokenError("Google authentication is not configured")

    def verify() -> dict[str, Any]:
        return google_id_token.verify_oauth2_token(
            raw,
            google_requests.Request(),
            audience=client_ids,
        )

    try:
        claims = await asyncio.to_thread(verify)
        _validate_google_claims(claims, client_ids)
        return claims
    except AuthTokenError:
        raise
    except (ValueError, TypeError, PyJWTError, GoogleAuthError) as exc:
        raise AuthTokenError("invalid Google token") from exc
