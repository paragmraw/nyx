# Nyx cloud sync

Nyx is offline-first: Room is the local source of truth and cloud sync is optional. When signed in, the FastAPI service on Railway synchronizes opaque JSON row envelopes into PostgreSQL. Google Sign-In establishes the account, short-lived access JWTs authorize API/WebSocket calls, and rotating refresh tokens restore sessions.

## Components

- `backend/`: FastAPI, async SQLAlchemy, Alembic, PostgreSQL JSONB storage, WebSocket invalidation, Docker/Railway configuration.
- `core:network`: CredentialManager Google sign-in, encrypted session storage, Ktor HTTP/WebSocket clients, single-flight token refresh.
- `core:sync`: account-scoped Room change detection, cursor/version bookkeeping, conflict resolution, WorkManager scheduling, foreground realtime lifecycle.
- `app/`: Settings > Cloud sign-in/out, Sync now, status and conflict count.

## Sync protocol

1. The app hashes supported local rows and compares them with the last acknowledged payload for the signed-in account. This detects edits even when older repository code does not update `SyncMetadata`.
2. Pending changes are pushed in atomic batches of at most 100. A row carries its last acknowledged server `baseVersion`.
3. The server increments a per-account cursor while holding a row lock. An existing row is updated only when its version matches; otherwise the current server row is returned as a conflict.
4. The client pulls every page after its durable cursor, applies parents before children, and applies deletions in reverse dependency order. Room invalidation refreshes open screens; alarms and bound widgets are reconciled after remote writes.
5. Last-write-wins uses `updatedAtMillis`. A newer local change is retried with the server's current version. If the server wins a dirty task conflict, the losing local task payload is retained in the private conflict table and surfaced as a conflict count in Settings.
6. WebSockets carry only `{type, cursor, originClientId}`. They trigger a normal authenticated pull and never carry entity content. Foreground WebSockets plus a connected 15-minute WorkManager job avoid a permanent foreground service.

The first sign-in pushes local data before pulling. Signing out revokes only the current device's refresh-token family and does not delete local data or sign out other devices. Cursor/hash state is scoped to the account ID. For safety, an installation is bound to its first cloud account: a different Google account cannot merge the same Room database. Sign back into the original account, or export a backup and clear app data before intentionally switching accounts.

Nyx access and refresh JWTs use issuer `nyx` and audience `nyx-api`, with `HS256` signing unchanged. Tokens carrying the previous issuer or audience are rejected after the backend cutover. Existing users must sign in again; refresh-token rotation and reuse protection are otherwise unchanged.

## Data coverage

Synced: folders, lists, sections, tags, tasks and tag cross-references, checklist items, reminders, comments, templates, custom filters, Eisenhower views/quadrants, habits/logs, focus sessions, and countdowns.

Deliberately not synced:

- FTS indexes (rebuilt/maintained locally by SQLite).
- Attachments and countdown cover image URIs (device-local content; binary cloud storage is not implemented).
- Widget configurations (`appWidgetId` belongs to a specific launcher/device).
- External calendar caches/account configuration.
- App-lock PIN and biometric preferences.
- Google ID/access/refresh tokens and the device sync identity.
- General DataStore user preferences (currently remain device-local).

Cloud session SharedPreferences are excluded from Auto Backup and device transfer. The backend logs no access tokens, refresh tokens, Google ID tokens, or entity payloads.

## Android configuration

Set these values in an untracked `local.properties` file, or use same-named Gradle properties/environment variables:

```properties
# Replace this placeholder with the deployed Nyx API origin. There is no compiled-in default.
API_BASE_URL=https://your-nyx-api-host.example
GOOGLE_WEB_CLIENT_ID=your-web-client-id.apps.googleusercontent.com
```

`API_BASE_URL` is configuration-only and contains the public origin; the client appends `/v1/...`. If it is blank, cloud sync remains disabled. `GOOGLE_WEB_CLIENT_ID` is an OAuth client identifier, not a client secret. In Google Cloud Console, configure both a Web OAuth client (used as `serverClientId` and backend audience) and an Android OAuth client for package `com.nyx` and each signing certificate used on devices. OAuth consent and CredentialManager require a correctly configured Google Cloud project.

For the new `com.nyx` Android OAuth client, register the current local debug signing SHA-1 `46:3E:94:8E:C3:73:FE:31:36:4F:A3:45:5E:C7:22:FC:62:C5:B5:06`. Add release/Play signing fingerprints separately for production builds. OAuth clients created for the previous application ID do not cover `com.nyx`.

## Railway

The Railway project `nyx` (environment `production`) has two services:

- `nyx`: the FastAPI backend, built from `backend/Dockerfile`.
- `Postgres`: the managed PostgreSQL database and its 5 GB volume.

The repository is the source of truth for both services. `.railway/railway.ts` declares the GitHub source, root directory `backend`, Dockerfile build, healthcheck, pre-deploy migration, replica count, serverless setting, and the Postgres database/volume. The service was renamed from `daycraft` to `nyx` in place, so its ID, data, variables, and public domain were preserved. The existing generated service domain stays in `.railway/railway.ts` because omitting it would detach the live endpoint; it is a public value. The full origin used by CI and the Android `API_BASE_URL` is stored in the GitHub secret `NYX_API_ORIGIN`, and the Railway project/environment/service IDs are stored as GitHub secrets rather than committed.

Railway's native GitHub integration deploys `main` automatically; no GitHub `RAILWAY_TOKEN` secret is used. Pull requests only run tests. Infrastructure changes are reviewed and applied locally with:

```powershell
railway config plan --detailed-exit-code
railway config apply
```

`railway.json` Config-as-Code was removed because Railway deprecated it (unread after 2027-01-01). `.github/workflows/railway-check.yml` only typechecks `.railway/railway.ts`; it never talks to Railway and needs no token.

Required service variables are preserved from the live project:

- `DATABASE_URL`: Railway reference to `Postgres.DATABASE_URL`.
- `JWT_SECRET`: random at least 32 bytes, stored only as a Railway variable.
- `GOOGLE_CLIENT_IDS`: comma-separated OAuth client IDs accepted by the backend.
- `ENVIRONMENT=production`, `JWT_ALGORITHM=HS256`, `ACCESS_TOKEN_MINUTES=30`, `REFRESH_TOKEN_DAYS=30`.

Serverless and multi-replica settings:

- `sleepApplication: true` lets Railway stop the API after idle traffic.
- `DATABASE_POOL_MODE=null` prevents idle PostgreSQL pool connections from keeping a sleeping container awake. Use `pooled` for an always-on deployment.
- `REALTIME_MODE=postgres` fans WebSocket invalidations out over PostgreSQL `LISTEN/NOTIFY`. The listener opens when the first local socket connects and closes when the last one disconnects, so it does not keep an idle serverless service awake. With `REALTIME_MODE=local`, run one replica; realtime notifications are otherwise confined to the replica that handled the push.
- **Replica Limits** are set in `.railway/railway.ts` through `deploy.limitOverride.containers`: `cpu: 1` and `memoryBytes: 1073741824` (1 vCPU / 1 GiB) per replica. This is Railway's per-replica ceiling, not horizontal autoscaling; the service keeps one replica and vertically uses up to that cap. Raise both values if the sync workload needs more headroom. The cap bounds cost; if it is set too low, Railway restarts/crashes the replica instead of letting it exceed the limit.
- `preDeployCommand` runs `python -m alembic upgrade head` once per deployment. Alembic also takes a PostgreSQL advisory lock, so concurrent `MIGRATE_ON_START=1` fallback starts cannot race.

PostgreSQL point-in-time recovery is currently **disabled** and no recovery bucket is wired. Evaluate Railway PITR pricing/prerequisites and enable it separately if independent cloud recovery is required; sync itself is not a backup guarantee.

## CI/CD

No live Nyx production origin is published in this repository. Configure the deployed origin externally; its health endpoint is `/health`.

`.github/workflows/android-ci.yml` runs domain/network/sync/app unit tests and assembles a debug APK on pull requests and `main` pushes that touch Android sources. Its uploaded artifact is named `nyx-debug-apk`.

`.github/workflows/backend-ci-cd.yml` tests backend changes on Python 3.12. On `main` it waits for the native Railway deployment and verifies `$NYX_API_ORIGIN/health`; it does not deploy and needs no Railway deploy token. The optional health check reads the `NYX_API_ORIGIN` secret. Pull requests never deploy.

`.github/workflows/railway-check.yml` typechecks the IaC file on `.railway/**` changes without contacting Railway.

Repository configuration for `paragmraw/nyx`:

- Secret `NYX_API_ORIGIN`: set this to the deployed Nyx API origin. There is no compiled-in fallback; the post-deployment health check is skipped while this secret is empty.
- Optional GitHub Environment `production` protection rules can require approval for the backend workflow.
- No `RAILWAY_TOKEN` GitHub secret is required. Railway's GitHub App connection handles deployments; replica limits are applied through the IaC file, not through a token.

No Android signing secrets or Google OAuth client secret are required by these CI jobs.

## Operational checks

```powershell
# Backend tests
cd backend
python -m pytest

# Android verification from repository root
./gradlew :core:domain:test :core:network:testDebugUnitTest :core:sync:testDebugUnitTest :app:testDebugUnitTest :app:assembleDebug

# Deployed Nyx API after setting NYX_API_ORIGIN locally
curl.exe "$env:NYX_API_ORIGIN/health"
```

Google sign-in, two-device conflict resolution, process-restart session restoration, offline edits, and WebSocket reconnection still require real OAuth configuration and physical/emulator verification. Local unit tests use fake transport and Room/Robolectric and do not prove those external integrations.

## Verification completed

- Backend after the Nyx rebrand: 31 tests pass with strict pytest configuration; authentication, Nyx JWT claims, refresh rotation/reuse, sync pagination/conflicts, user isolation, body limits, logging identity, OpenAPI identity, WebSockets, health/live, and the multi-replica LISTEN/NOTIFY broker are covered.
- Database compatibility: PostgreSQL tables and Alembic `0001_initial` remain unchanged. Railway runs `alembic upgrade head` in the pre-deploy step under a PostgreSQL advisory lock.
- Android: the preceding migration tasks validated domain, network, sync, and app unit tests. `:app:assembleDebug` succeeds after the cloud-origin change; `API_BASE_URL` remains configuration-only with no compiled-in fallback.
- Automation: workflow YAML, metadata JSON, protected CI paths, and the OpenAPI before/after diff are checked in the Task 5 migration report.

## Required external setup

1. In Google Cloud Console, configure OAuth consent, create a Web OAuth client, and create a new Android OAuth client for package `com.nyx` using the debug SHA-1 above. Add release/Play SHA-1 values for those builds.
2. Set the existing Railway service variable `GOOGLE_CLIENT_IDS` to the Web OAuth client ID. Set local `GOOGLE_WEB_CLIENT_ID` to the same value. No OAuth client secret belongs in Android.
3. Confirm the Railway GitHub App can access `paragmraw/nyx`, then review and apply `.railway/railway.ts` locally with `railway config plan` / `railway config apply`. Set the GitHub repository secret `NYX_API_ORIGIN`; no `RAILWAY_TOKEN` deploy secret is needed.
4. Commit and push these changes to `main`; Railway's native GitHub integration deploys `backend/` automatically. The first deploy runs the pre-deploy migration and checks the DB-free `/health/live`; CI verifies `/health` readiness.
5. Install the APK on two devices, sign in, and test offline edits, conflict behavior, process restart, sign-out on one device, and realtime propagation.
6. Optionally enable PostgreSQL PITR after reviewing its cost and bucket requirements.
