import hashlib
import hmac
import secrets
import uuid
from dataclasses import dataclass
from datetime import datetime, timedelta, timezone
from typing import Any, Literal

import jwt
from jwt.exceptions import PyJWTError

from app.config import Settings

JWT_ISSUER = "nyx"
JWT_AUDIENCE = "nyx-api"

# Unambiguous uppercase alphabet (excludes 0, 1, I, O) for human-transcribed device pairing codes.
PAIRING_CODE_ALPHABET = "23456789ABCDEFGHJKLMNPQRSTUVWXYZ"
PAIRING_CODE_LENGTH = 8
PAIRING_CODE_GROUP = 4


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


def hash_sha256_hex(raw: str) -> str:
    return hashlib.sha256(raw.encode("utf-8")).hexdigest()


def hash_refresh_token(raw: str) -> str:
    return hash_sha256_hex(raw)


def hashes_match(left: str, right: str) -> bool:
    return hmac.compare_digest(left.encode("ascii"), right.encode("ascii"))


def generate_pairing_short_code() -> str:
    return "".join(secrets.choice(PAIRING_CODE_ALPHABET) for _ in range(PAIRING_CODE_LENGTH))


def normalize_pairing_short_code(value: str) -> str:
    return "".join(character for character in value.upper() if character.isalnum())


def format_pairing_short_code(raw: str) -> str:
    clean = normalize_pairing_short_code(raw)
    if len(clean) == PAIRING_CODE_LENGTH:
        return f"{clean[:PAIRING_CODE_GROUP]}-{clean[PAIRING_CODE_GROUP:]}"
    return clean


def generate_pairing_secret(num_bytes: int = 24) -> str:
    return secrets.token_urlsafe(num_bytes)
