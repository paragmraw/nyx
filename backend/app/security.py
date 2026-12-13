import asyncio
import base64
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

# scrypt parameters. 2**14 with r=8 needs 16 MiB and tens of milliseconds per verification,
# which is the right shape for a password endpoint: expensive for an attacker, imperceptible
# for a single interactive login. The work factors are stored inside every hash, so they can
# be raised later without invalidating existing rows (see `needs_rehash`).
SCRYPT_N = 2**14
SCRYPT_R = 8
SCRYPT_P = 1
SCRYPT_DKLEN = 32
SCRYPT_MAXMEM = 64 * 1024 * 1024
SCRYPT_SCHEME = "scrypt"
SALT_BYTES = 16

MIN_PASSWORD_LENGTH = 8
MAX_PASSWORD_LENGTH = 128

# A recovery code is the only "forgotten password" path this service offers: there is no email
# provider to send a reset link through. 10 random bytes encode to 16 base32 characters (80 bits),
# which cannot be guessed by brute force and is short enough to write down.
RECOVERY_CODE_BYTES = 10
RECOVERY_CODE_GROUP = 4


class AuthTokenError(ValueError):
    pass


class PasswordPolicyError(ValueError):
    """Raised when a password cannot be hashed; request schemas normally reject it first."""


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


def _derive(
    password: str,
    salt: bytes,
    n: int,
    r: int,
    p: int,
    length: int,
) -> bytes:
    return hashlib.scrypt(
        password.encode("utf-8"),
        salt=salt,
        n=n,
        r=r,
        p=p,
        dklen=length,
        maxmem=SCRYPT_MAXMEM,
    )


def validate_password(password: str) -> None:
    if not MIN_PASSWORD_LENGTH <= len(password) <= MAX_PASSWORD_LENGTH:
        raise PasswordPolicyError(
            f"Password must be {MIN_PASSWORD_LENGTH}-{MAX_PASSWORD_LENGTH} characters."
        )


def hash_password(
    password: str,
    *,
    n: int = SCRYPT_N,
    r: int = SCRYPT_R,
    p: int = SCRYPT_P,
) -> str:
    """Returns a self-describing `scrypt$n$r$p$salt$hash` string with a per-user salt."""
    validate_password(password)
    salt = secrets.token_bytes(SALT_BYTES)
    derived = _derive(password, salt, n, r, p, SCRYPT_DKLEN)
    return "$".join(
        (
            SCRYPT_SCHEME,
            str(n),
            str(r),
            str(p),
            base64.b64encode(salt).decode("ascii"),
            base64.b64encode(derived).decode("ascii"),
        )
    )


def verify_password(password: str, encoded: str | None) -> bool:
    """Constant-time comparison against a stored hash. Never raises on malformed input."""
    if not encoded or len(password) > MAX_PASSWORD_LENGTH:
        return False
    parts = encoded.split("$")
    if len(parts) != 6 or parts[0] != SCRYPT_SCHEME:
        return False
    try:
        n, r, p = int(parts[1]), int(parts[2]), int(parts[3])
        salt = base64.b64decode(parts[4], validate=True)
        expected = base64.b64decode(parts[5], validate=True)
    except (ValueError, TypeError):
        return False
    if not expected or n < 2 or r < 1 or p < 1:
        return False
    try:
        derived = _derive(password, salt, n, r, p, len(expected))
    except (ValueError, MemoryError):
        # Absurd stored parameters must fail closed instead of exhausting the worker.
        return False
    return hmac.compare_digest(derived, expected)


def needs_rehash(encoded: str | None) -> bool:
    """True when a stored hash predates the current work factors."""
    if not encoded:
        return True
    parts = encoded.split("$")
    if len(parts) != 6 or parts[0] != SCRYPT_SCHEME:
        return True
    return (parts[1], parts[2], parts[3]) != (str(SCRYPT_N), str(SCRYPT_R), str(SCRYPT_P))


async def hash_password_async(password: str) -> str:
    """Runs the 16 MiB scrypt derivation off the event loop."""
    return await asyncio.to_thread(hash_password, password)


async def verify_password_async(password: str, encoded: str | None) -> bool:
    return await asyncio.to_thread(verify_password, password, encoded)


def generate_recovery_code() -> str:
    """Returns a 16-character, hyphen-grouped, base32 recovery code such as `K7QM-3ZP4-...`."""
    raw = base64.b32encode(secrets.token_bytes(RECOVERY_CODE_BYTES)).decode("ascii").rstrip("=")
    return "-".join(
        raw[index : index + RECOVERY_CODE_GROUP]
        for index in range(0, len(raw), RECOVERY_CODE_GROUP)
    )


def normalize_recovery_code(value: str) -> str:
    """Accepts what a person retypes: any case, with or without the grouping hyphens."""
    return "".join(character for character in value.upper() if character.isalnum())



# Verified against when a username does not exist, so a failed login costs the same scrypt work
# as a real one and response timing does not reveal which usernames are registered.
DUMMY_PASSWORD_HASH = hash_password("nyx-username-enumeration-guard")


async def verify_dummy_password_async(password: str) -> None:
    await asyncio.to_thread(verify_password, password, DUMMY_PASSWORD_HASH)
