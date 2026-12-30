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

   Set `DATABASE_URL` and a random `JWT_SECRET`. Accounts are created passwordlessly via passkeys (`POST /v1/auth/passkeys/register/options` + `/verify`) or linked via QR/short code (`POST /v1/auth/pairing/create`); no external identity provider needs to be configured. Do not use a real secret in source control.

4. Run migrations and the development server:

   ```powershell
   alembic upgrade head
   uvicorn app.main:app --reload --port 8000
   ```

Tests use a temporary async SQLite database through the same SQLAlchemy models/routes, including JSON payload round trips. They never enable a production authentication bypass: WebAuthn ceremonies, token rotation, and pairing checks are verified through the real `app.routers.auth` and `app.security` code in every test.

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
| `ENVIRONMENT` | No | Use `production` in production. Enables HSTS and PostgreSQL validation. |
| `LOG_LEVEL` | No | `INFO`. Application logs are JSON and omit credentials/entity payloads. |
| `MAX_REQUEST_BYTES` | No | `1048576`; applies to HTTP request bodies, including chunked bodies. |
| `DATABASE_POOL_MODE` | No | `pooled`; use `null` for Railway serverless so idle pool connections do not keep the container awake. |
| `DATABASE_POOL_SIZE` | No | `5`; pooled mode only. |
| `DATABASE_MAX_OVERFLOW` | No | `10`; pooled mode only. |
| `DATABASE_POOL_TIMEOUT_SECONDS` | No | `30`; pooled mode only. |
| `REALTIME_MODE` | No | `local` (one replica); `postgres` fans invalidations out with `LISTEN/NOTIFY` so any replica can notify any socket; `off` closes WebSockets with 1013. |
| `REALTIME_CHANNEL` | No | `nyx_realtime`; must be a PostgreSQL identifier. |
| `WEBAUTHN_RP_ID` | No | `nyx.parag.tech`; WebAuthn Relying Party ID. |
| `WEBAUTHN_RP_NAME` | No | `Nyx`; WebAuthn Relying Party display name. |
| `WEBAUTHN_ALLOWED_ORIGINS` | No | Comma-separated extra WebAuthn origins (in addition to `https://<WEBAUTHN_RP_ID>` and derived `android:apk-key-hash:...` origins). |
| `ASSETLINKS_PACKAGE_NAME` | No | `tech.parag.nyx`; Android `package_name` served in `/.well-known/assetlinks.json`. |
| `ASSETLINKS_SHA256_FINGERPRINTS` | No | Comma-separated uppercase colon-hex SHA-256 signing certificate fingerprints (defaults to workspace debug and upload keys). |
| `APK_DOWNLOAD_URL` | No | `https://github.com/paragmraw/nyx/releases/latest/download/nyx-release.apk`; HTTPS redirect target for `GET`/`HEAD /download` (empty string disables with `503`). |
| `APP_UPDATE_CHANNEL` | No | `main`; channel name reported by `GET /v1/app/latest`. |
| `APP_RELEASE_MANIFEST_URL` | No | `https://github.com/paragmraw/nyx/releases/download/rolling-main/version.json`; manifest read by `GET /v1/app/latest` (empty string disables the fetch, leaving `versionCode` 0). |
| `APP_RELEASE_CACHE_SECONDS` | No | `300` (30..86400); how long a fetched manifest is reused before refetching. |
| `WEBAUTHN_CHALLENGE_TTL_SECONDS` | No | `300` (30..900); TTL for WebAuthn registration/authentication challenges. |
| `PAIRING_TTL_SECONDS` | No | `150` (60..300); TTL for QR/code device linking requests. |
| `MAX_USERS` | No | `3` (0..100, `0` = unlimited); maximum number of registered user accounts. |

Access and refresh JWTs use issuer `nyx` and audience `nyx-api`; the signing algorithm remains `HS256`. Tokens issued with the previous issuer or audience are rejected after the backend cutover, so existing users must authenticate again. Refresh-token rotation and reuse revocation are unchanged.

No CORS middleware or wildcard origins are enabled. Railway runs `preDeployCommand` (`python -m alembic upgrade head`) once per deployment before the new container serves traffic; Alembic takes a PostgreSQL advisory lock, so a `MIGRATE_ON_START=1` fallback cannot race across replicas. The container runs as a non-root user and expands Railway's `PORT` in its shell-form command. Railway's deploy healthcheck is `/health/live` (DB-free); `/health` remains the readiness probe used by CI.

## HTTP API

All request and response JSON field names are lower camel case. Validation failures use FastAPI's standard 422 response. Authenticated failures return 401 with `WWW-Authenticate: Bearer`.

- `GET /health/live` is public and does not touch the database. It returns `{"status":"ok"}` and is Railway's deploy healthcheck.
- `GET /health` is public readiness. Success: `{"status":"ok","database":"ready"}`. Database failure: HTTP 503 with `{"status":"degraded","database":"unavailable"}`; internals are not exposed.
- `GET /.well-known/assetlinks.json` is public and returns Digital Asset Links entries for `ASSETLINKS_PACKAGE_NAME` and `ASSETLINKS_SHA256_FINGERPRINTS` (`delegate_permission/common.handle_all_urls` and `delegate_permission/common.get_login_creds`).
- `GET /download` and `HEAD /download` are public and return a `302` redirect (with `Cache-Control: no-store`) to `APK_DOWNLOAD_URL` for the latest signed Android release APK, or `503` when `APK_DOWNLOAD_URL` is blank.
- `GET /v1/app/latest` is public and DB-free. It returns the cached rollout manifest (`channel`, `versionCode`, `versionName`, `downloadUrl`, `sha256`, `sizeBytes`, `commit`, `builtAt`) with `Cache-Control: public, max-age=60`. When `APP_RELEASE_MANIFEST_URL` is blank or unreachable it falls back to `APK_DOWNLOAD_URL` with `versionCode: 0`, which the client reads as "no update information" rather than as a downgrade. A previously fetched manifest is kept and served when a later refetch fails.
- `GET /v1/app/config` is public and DB-free. It serves the committed `app/app_config.json` (`configVersion`, `flags`, `values`). Editing that file and pushing to `main` is the whole release process for these values: Railway redeploys and clients pick the new config up on their next refresh, with no APK involved.
- `POST /v1/auth/passkeys/register/options` starts passkey registration. Unauthenticated calls require `username` (3-32 chars `[A-Za-z0-9._-]`) and enforce `MAX_USERS` (`403 registration_closed`) and username uniqueness (`409 username_taken`). Authenticated calls add a passkey to the signed-in account and populate `excludeCredentials`.
- `POST /v1/auth/passkeys/register/verify` consumes the single-use `WebAuthnChallenge`, verifies the WebAuthn attestation response (`py_webauthn`) with user verification required, persists `PasskeyCredential`, and returns `201` with a token pair + `passkey`.
- `POST /v1/auth/passkeys/authenticate/options` starts passkey sign-in (optional `username`; unknown usernames return empty `allowCredentials` to avoid enumeration).
- `POST /v1/auth/passkeys/authenticate/verify` consumes the single-use challenge, verifies the WebAuthn assertion and `sign_count` rules (`0 -> 0` allowed; monotonic increase required once `> 0`), creates a new `RefreshTokenFamily`, and returns `200` with a token pair.
- `GET /v1/auth/passkeys` and `DELETE /v1/auth/passkeys/{passkeyId}` (authenticated) list and remove registered passkeys.
- `GET /v1/auth/devices` and `DELETE /v1/auth/devices/{familyId}` (authenticated) list and revoke active `RefreshTokenFamily` sessions.
- `POST /v1/auth/pairing/create` (public) creates a short-lived QR/code linking request (`pairingId`, `shortCode`, `qrPayload`, `pollToken`, `expiresAt`, `expiresIn`).
- `POST /v1/auth/pairing/lookup` and `POST /v1/auth/pairing/approve` (authenticated) look up and approve a pending pairing request by `pairingId`+`qrToken` or `shortCode` (rate-limited with `429` on repeated failures), issuing an independent `RefreshTokenFamily` for the new device.
- `GET /v1/auth/pairing/{pairingId}/status` and `POST /v1/auth/pairing/{pairingId}/cancel` (public, authenticated by `X-Pairing-Poll-Token`) poll for single-use token issuance upon approval or cancel a pending request.
- `POST /v1/auth/refresh`, body `{"refreshToken":"..."}`; returns the same token response. Only SHA-256 refresh-token hashes are stored. Rotation marks the old token used and stamps `lastUsedAt`. Reuse revokes its whole family, including the latest token.
- `POST /v1/auth/logout` requires an access-JWT Bearer header and returns 204. With body `{"refreshToken":"..."}`, that token must belong to the access-token user and only its family is revoked; this is the native Android behavior so other devices stay signed in. With no body, every refresh-token family for the authenticated user is revoked.
- Legacy password routes (`/v1/auth/register`, `/v1/auth/login`, `/v1/auth/recover`, `/v1/auth/password`, `/v1/auth/recovery-code`) are removed and return `404`.
- `GET /v1/sync/pull?cursor=0&limit=100` requires access auth. `cursor` is nonnegative; `limit` is 1..200. Response: `{"changes":[RemoteChange],"nextCursor":0,"hasMore":false}`. `RemoteChange` is `{"entityType":"tasks","entityId":"...","version":1,"updatedAtMillis":0,"deleted":false,"payload":{}}`. Versions are allocated from a locked per-user cursor. Results are ordered by version and capped at the cursor snapshot taken for the request.
- `POST /v1/sync/push` requires access auth. Body: `{"clientId":"device-id","changes":[{"entityType":"tasks","entityId":"id","baseVersion":0,"updatedAtMillis":0,"deleted":false,"payload":{}}]}`. Maximum 100 changes and 64 KiB UTF-8 JSON per payload. Response: `{"results":[{"entityType":"tasks","entityId":"id","status":"applied","version":1,"change":RemoteChange}],"nextCursor":1}`. A conflict returns the current server row and does not overwrite it. A conflict for an absent row (`baseVersion` other than 0/1) uses `version:0` and `change:null`. Each batch is one transaction; a per-user `SELECT FOR UPDATE` prevents version collisions.

Allowed `entityType` values: `folders`, `task_lists`, `task_sections`, `tags`, `tasks`, `task_tag_cross_ref`, `checklist_items`, `task_reminders`, `task_comments`, `task_templates`, `custom_filters`, `eisenhower_matrix_views`, `matrix_quadrant_configs`, `habits`, `habit_logs`, `focus_sessions`, `countdowns`. Entity IDs/client IDs are capped at 128 characters; entity types at 64.

## WebSocket invalidation

`GET /v1/ws` (WebSocket upgrade) requires `Authorization: Bearer <accessToken>`. Query parameter `access_token` is supported only for clients (notably browsers) that cannot set WebSocket headers; prefer headers because URLs may be logged. Authentication failure closes with policy-violation code 1008. Native protocol ping/pong is handled by Uvicorn; application clients may also send `ping` or `{"type":"ping"}` for `{"type":"pong"}`.

A committed nonempty push sends only `{"type":"sync","cursor":123,"originClientId":"device-id"}` to that user's sockets. Entity payloads are never sent over WebSocket. With `REALTIME_MODE=local`, the hub is process-local: run **one API replica**. With `REALTIME_MODE=postgres`, pushes are broadcast with PostgreSQL `LISTEN/NOTIFY`, so any replica can deliver an invalidation to a socket connected to any other replica. The listener connection opens lazily when the first local socket connects and closes when the last one disconnects, which keeps serverless scale-to-zero viable. All database state remains safe across replicas.

## Railway

The project is defined in `.railway/railway.ts` at the repository root and deployed natively from GitHub (`paragmraw/nyx`, branch `main`, root directory `backend`, Dockerfile). Railway needs no GitHub deploy token. Review and apply infrastructure changes locally with:

```powershell
railway config plan --detailed-exit-code
railway config apply
```

The API service is `nyx`; PostgreSQL is the `Postgres` service. The IaC enables serverless (`sleepApplication: true`) on `nyx` while keeping `Postgres` awake (`sleepApplication: false`) because Railway private-network TCP does not wake sleeping databases. It sets `DATABASE_POOL_MODE=null`, `REALTIME_MODE=postgres`, and a one-replica baseline with no `limitOverride` cap so vertical scaling can use the full plan limit. `.github/workflows/railway-check.yml` only typechecks the IaC file and never contacts Railway.
