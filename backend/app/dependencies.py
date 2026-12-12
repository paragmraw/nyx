from dataclasses import dataclass
from typing import AsyncIterator

from fastapi import Depends, HTTPException, Request, status
from fastapi.security import HTTPAuthorizationCredentials, HTTPBearer
from sqlalchemy.ext.asyncio import AsyncSession

from app.models import User
from app.security import AuthTokenError, decode_token

bearer_scheme = HTTPBearer(auto_error=False)


@dataclass(frozen=True)
class Principal:
    user_id: str


def unauthorized(detail: str = "invalid_access_token") -> HTTPException:
    return HTTPException(
        status_code=status.HTTP_401_UNAUTHORIZED,
        detail=detail,
        headers={"WWW-Authenticate": "Bearer"},
    )


async def get_session(request: Request) -> AsyncIterator[AsyncSession]:
    async with request.app.state.database.sessions() as session:
        yield session


async def get_current_principal(
    request: Request,
    credentials: HTTPAuthorizationCredentials | None = Depends(bearer_scheme),
) -> Principal:
    if credentials is None or credentials.scheme.lower() != "bearer":
        raise unauthorized("missing_access_token")
    settings = request.app.state.settings
    try:
        claims = decode_token(credentials.credentials, "access", settings)
    except AuthTokenError as exc:
        raise unauthorized() from exc
    async with request.app.state.database.sessions() as session:
        user = await session.get(User, claims["sub"])
    if user is None:
        raise unauthorized()
    return Principal(user_id=user.id)
