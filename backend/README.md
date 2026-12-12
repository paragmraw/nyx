# Nyx backend

FastAPI authentication and offline-first multi-device sync for Nyx. Production uses Python 3.12, async SQLAlchemy 2, asyncpg, and PostgreSQL. Room column maps are stored as opaque JSONB objects; the backend does not define per-entity REST schemas.

## Local setup

1. Install Python 3.12 and PostgreSQL 15+ and create a local database/user.
2. From this `backend/` directory:

   ```powershell
   py -3.12 -m venv .venv
   .\.venv\Scripts\Activate.ps1
   python -m pip install --upgrade pip
   pip install -r requirements-dev.txt
   Copy-Item .env.example .env
   ```

3. Replace `JWT_SECRET` in `.env` with a generated secret (at least 32 UTF-8 bytes):

   ```powershell
   python -c "import secrets; print(secrets.token_urlsafe(48))"
   ```

   Set `DATABASE_URL` and at least one Google Web/Android OAuth client ID in `GOOGLE_CLIENT_IDS` (comma-separated). Do not use a real secret in source control.

4. Run migrations and the development server:

   ```powershell
   alembic upgrade head
   uvicorn app.main:app --reload --port 8000
   ```

Tests use a temporary async SQLite database through the same SQLAlchemy models/routes, including JSON payload round trips. They never enable a production authentication bypass: locally signed test Google JWTs are checked by a mocked `google.oauth2.id_token.verify_oauth2_token` implementation.

```powershell
pytest
```

## Configuration

| Variable | Required | Default / behavior |
| --- | --- | --- |
| `DATABASE_URL` | Yes | `postgres://` and `postgresql://` are converted to `postgresql+asyncpg://`; production rejects non-PostgreSQL URLs. |
| `JWT_SECRET` | Yes | Minimum 32 UTF-8 bytes. Use a random secret and store it in the platform's secret settings. |
| `JWT_ALGORITHM` | No | `HS256` only. |
| `ACCESS_TOKEN_MINUTES` | No | `30`. |
| `REFRESH_TOKEN_DAYS` | No | `30`. |
| `GOOGLE_CLIENT_IDS` | For Google login | Comma-separated allowed OAuth client IDs. Login returns 503 if unconfigured and 401 on verification/audience failure. |
| `ENVIRONMENT` | No | Use `production` in production. Enables HSTS and PostgreSQL validation. |
| `LOG_LEVEL` | No | `INFO`. Application logs are JSON and omit credentials/entity payloads. |
| `MAX_REQUEST_BYTES` | No | `1048576`; applies to HTTP request bodies, including chunked bodies. |

Access and refresh JWTs use issuer `nyx` and audience `nyx-api`; the signing algorithm remains `HS256`. Tokens issued with the previous issuer or audience are rejected after the backend cutover, so existing users must authenticate again. Refresh-token rotation and reuse revocation are unchanged.

No CORS middleware or wildcard origins are enabled. The Docker container runs `python -m alembic upgrade head` before starting Uvicorn, so a failed migration prevents startup; `railway.json` checks `/health`. The container runs as a non-root user and expands Railway's `PORT` in its shell-form command.

## HTTP API

All request and response JSON field names are lower camel case. Validation failures use FastAPI's standard 422 response. Authenticated failures return 401 with `WWW-Authenticate: Bearer`.

- `GET /health` is public. Success: `{"status":"ok","database":"ready"}`. Database failure: HTTP 503 with `{"status":"degraded","database":"unavailable"}`; internals are not exposed.
- `POST /v1/auth/google`, body `{"idToken":"..."}`. Verifies Google's signature, issuer, expiry, and audience. Response: `{"accessToken":"...","refreshToken":"...","tokenType":"bearer","expiresIn":1800,"user":{"id":"uuid","email":"...","displayName":"","avatarUrl":null}}`.
- `POST /v1/auth/refresh`, body `{"refreshToken":"..."}`; returns the same token response. Only SHA-256 refresh-token hashes are stored. Rotation marks the old token used. Reuse revokes its whole family, including the latest token.
- `POST /v1/auth/logout` requires an access-JWT Bearer header and returns 204. With body `{"refreshToken":"..."}`, that token must belong to the access-token user and only its family is revoked; this is the native Android behavior so other devices stay signed in. With no body, every refresh-token family for the authenticated user is revoked.
- `GET /v1/sync/pull?cursor=0&limit=100` requires access auth. `cursor` is nonnegative; `limit` is 1..200. Response: `{"changes":[RemoteChange],"nextCursor":0,"hasMore":false}`. `RemoteChange` is `{"entityType":"tasks","entityId":"...","version":1,"updatedAtMillis":0,"deleted":false,"payload":{}}`. Versions are allocated from a locked per-user cursor. Results are ordered by version and capped at the cursor snapshot taken for the request.
- `POST /v1/sync/push` requires access auth. Body: `{"clientId":"device-id","changes":[{"entityType":"tasks","entityId":"id","baseVersion":0,"updatedAtMillis":0,"deleted":false,"payload":{}}]}`. Maximum 100 changes and 64 KiB UTF-8 JSON per payload. Response: `{"results":[{"entityType":"tasks","entityId":"id","status":"applied","version":1,"change":RemoteChange}],"nextCursor":1}`. A conflict returns the current server row and does not overwrite it. A conflict for an absent row (`baseVersion` other than 0/1) uses `version:0` and `change:null`. Each batch is one transaction; a per-user `SELECT FOR UPDATE` prevents version collisions.

Allowed `entityType` values: `folders`, `task_lists`, `task_sections`, `tags`, `tasks`, `task_tag_cross_ref`, `checklist_items`, `task_reminders`, `task_comments`, `task_templates`, `custom_filters`, `eisenhower_matrix_views`, `matrix_quadrant_configs`, `habits`, `habit_logs`, `focus_sessions`, `countdowns`. Entity IDs/client IDs are capped at 128 characters; entity types at 64.

## WebSocket invalidation

`GET /v1/ws` (WebSocket upgrade) requires `Authorization: Bearer <accessToken>`. Query parameter `access_token` is supported only for clients (notably browsers) that cannot set WebSocket headers; prefer headers because URLs may be logged. Authentication failure closes with policy-violation code 1008. Native protocol ping/pong is handled by Uvicorn; application clients may also send `ping` or `{"type":"ping"}` for `{"type":"pong"}`.

A committed nonempty push sends only `{"type":"sync","cursor":123,"originClientId":"device-id"}` to that user's sockets. Entity payloads are never sent over WebSocket. The hub is process-local: run **one API replica** unless it is replaced with a shared pub/sub layer such as Redis. All database state remains safe across replicas, but invalidation would otherwise be local to the replica receiving a push.
