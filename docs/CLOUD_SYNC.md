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

The existing Railway service, identified by the unchanged project/service IDs in the deployment workflow, deploys the `backend/` directory with its Dockerfile. The `Postgres` service supplies `DATABASE_URL` through a Railway reference. Container startup runs `python -m alembic upgrade head` before Uvicorn starts, and `railway.json` checks `/health`. This works for uploaded Docker services where Railway does not apply a separate pre-deploy command.

Required service variables:

- `DATABASE_URL=${{Postgres.DATABASE_URL}}`
- `JWT_SECRET`: random at least 32 bytes, stored only as a Railway variable.
- `GOOGLE_CLIENT_IDS`: comma-separated OAuth client IDs accepted by the backend.
- `ENVIRONMENT=production`, `JWT_ALGORITHM=HS256`, `ACCESS_TOKEN_MINUTES=30`, `REFRESH_TOKEN_DAYS=30`.

Run one API replica. The WebSocket hub is process-local; horizontal scaling requires shared pub/sub such as Redis. PostgreSQL state and version locking remain safe across replicas, but realtime notifications would otherwise be process-local.

PostgreSQL point-in-time recovery is currently **disabled** and no recovery bucket is wired. Evaluate Railway PITR pricing/prerequisites and enable it separately if independent cloud recovery is required; sync itself is not a backup guarantee.

## CI/CD

No live Nyx production origin is published in this repository. Configure the deployed origin externally; its health endpoint is `/health`.

`.github/workflows/android-ci.yml` runs domain/network/sync/app unit tests and assembles a debug APK on pull requests and `main` pushes. Its uploaded artifact is named `nyx-debug-apk`.

`.github/workflows/backend-ci-cd.yml` tests backend changes on Python 3.12. On `main`, the production job installs Railway CLI and runs `railway up ./backend --path-as-root`; migrations and health checks are then handled by Railway. Pull requests never deploy.

Repository configuration for `paragmraw/nyx` (the empty Nyx GitHub repository at migration start):

- Secret `RAILWAY_TOKEN`: Railway project token scoped to the existing project and production environment. Create it in Railway **Project → Settings → Tokens**, then add it to GitHub Actions secrets.
- Variable `NYX_API_ORIGIN`: set this to the deployed Nyx API origin. There is no old-origin or other compiled-in fallback; the post-deployment health check is skipped while this variable is empty.
- Optional GitHub Environment `production` protection rules can require approval before deployment.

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

- Backend after the Nyx rebrand: 27 tests pass with strict pytest configuration; authentication, Nyx JWT claims, refresh rotation/reuse, sync pagination/conflicts, user isolation, body limits, logging identity, OpenAPI identity, and WebSockets are covered.
- Database compatibility: PostgreSQL tables and Alembic `0001_initial` remain unchanged. No production migration or deployment was run for this rebrand.
- Android: the preceding migration tasks validated domain, network, sync, and app unit tests. `:app:assembleDebug` succeeds after the cloud-origin change; `API_BASE_URL` remains configuration-only with no compiled-in fallback.
- Automation: workflow YAML, metadata JSON, protected CI paths, and the OpenAPI before/after diff are checked in the Task 5 migration report.

## Required external setup

1. In Google Cloud Console, configure OAuth consent, create a Web OAuth client, and create a new Android OAuth client for package `com.nyx` using the debug SHA-1 above. Add release/Play SHA-1 values for those builds.
2. Set the existing Railway service variable `GOOGLE_CLIENT_IDS` to the Web OAuth client ID. Set local `GOOGLE_WEB_CLIENT_ID` to the same value. No OAuth client secret belongs in Android.
3. Create a production-scoped Railway project token and add it as GitHub Actions secret `RAILWAY_TOKEN` in `paragmraw/nyx`, then configure the `NYX_API_ORIGIN` repository variable.
4. Commit and push these changes to `main`; backend deployment cannot run in GitHub until that secret exists.
5. Install the APK on two devices, sign in, and test offline edits, conflict behavior, process restart, sign-out on one device, and realtime propagation.
6. Optionally enable PostgreSQL PITR after reviewing its cost and bucket requirements.
