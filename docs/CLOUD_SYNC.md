# Nyx cloud sync

Nyx is offline-first: Room is the local source of truth and cloud sync is optional. When signed in, the FastAPI service on Railway synchronizes opaque JSON row envelopes into PostgreSQL. A username and password establish the account, short-lived access JWTs authorize API/WebSocket calls, and rotating refresh tokens restore sessions.

## Components

- `backend/`: FastAPI, async SQLAlchemy, Alembic, PostgreSQL JSONB storage, WebSocket invalidation, Docker/Railway configuration.
- `core:network`: username/password authentication, encrypted session storage, Ktor HTTP/WebSocket clients, single-flight token refresh.
- `core:sync`: account-scoped Room change detection, cursor/version bookkeeping, conflict resolution, WorkManager scheduling, foreground realtime lifecycle.
- `app/`: Settings > Cloud sign-in/out, Sync now, status and conflict count.

## Sync protocol

1. The app hashes supported local rows and compares them with the last acknowledged payload for the signed-in account. This detects edits even when older repository code does not update `SyncMetadata`.
2. Pending changes are pushed in atomic batches of at most 100. A row carries its last acknowledged server `baseVersion`.
3. The server increments a per-account cursor while holding a row lock. An existing row is updated only when its version matches; otherwise the current server row is returned as a conflict.
4. The client pulls every page after its durable cursor, applies parents before children, and applies deletions in reverse dependency order. Room invalidation refreshes open screens; alarms and bound widgets are reconciled after remote writes.
5. Last-write-wins uses `updatedAtMillis`. A newer local change is retried with the server's current version. If the server wins a dirty task conflict, the losing local task payload is retained in the private conflict table and surfaced as a conflict count in Settings.
6. WebSockets carry only `{type, cursor, originClientId}`. They trigger a normal authenticated pull and never carry entity content. Foreground WebSockets plus a connected 15-minute WorkManager job avoid a permanent foreground service.

The first sign-in pushes local data before pulling. Signing out revokes only the current device's refresh-token family and does not delete local data or sign out other devices. Cursor/hash state is scoped to the account ID. For safety, an installation is bound to its first cloud account: a different Nyx account cannot merge the same Room database. Sign back into the original account, or export a backup and clear app data before intentionally switching accounts.

Nyx access and refresh JWTs use issuer `nyx` and audience `nyx-api`, with `HS256` signing unchanged. Tokens carrying the previous issuer or audience are rejected after the backend cutover. Existing users must sign in again; refresh-token rotation and reuse protection are otherwise unchanged.

## Data coverage

Synced: folders, lists, sections, tags, tasks and tag cross-references, checklist items, reminders, comments, templates, custom filters, Eisenhower views/quadrants, habits/logs, focus sessions, and countdowns.

Deliberately not synced:

- FTS indexes (rebuilt/maintained locally by SQLite).
- Attachments and countdown cover image URIs (device-local content; binary cloud storage is not implemented).
- Widget configurations (`appWidgetId` belongs to a specific launcher/device).
- External calendar caches/account configuration.
- App-lock PIN and biometric preferences.
- Cloud access/refresh tokens and the device sync identity.
- General DataStore user preferences (currently remain device-local).

Cloud session SharedPreferences are excluded from Auto Backup and device transfer. The backend logs no access tokens, refresh tokens, passwords, password hashes, or entity payloads.

## Android configuration

Set this value in an untracked `local.properties` file, or use a same-named Gradle property/environment variable:

```properties
# The deployed Nyx API origin. There is no compiled-in default.
API_BASE_URL=https://nyx.parag.tech
```

`API_BASE_URL` is configuration-only and contains the public origin; the client appends `/v1/...`. If it is blank, cloud sync remains disabled and Settings shows a setup message. Username/password sign-in needs no other client configuration and no third-party identity provider: no OAuth client, consent screen, signing-certificate registration, or API key is involved. The app never stores the password; only the issued access/refresh tokens are written to the encrypted session store.

## Account rules

The backend applies these rules (`backend/app/schemas.py` and `backend/app/security.py`):

- Usernames are 3-32 characters of letters, digits, `.`, `_` and `-`. They are stored lowercased, so `Nyx` and `nyx` are the same account.
- Passwords are 8-128 characters and are hashed with `scrypt` (N=2^14, r=8, p=1) under a 16-byte per-account salt. The encoded hash records its own work factors, so raising them later upgrades each account on its next login instead of invalidating it.
- A wrong password and an unknown username both return 401 `invalid_credentials`; the client repeats that single message.
- Creating an account signs the device in immediately and triggers the first sync, which uploads local Room data.

### Password reset

There is no email provider, so a forgotten password is reset with a **recovery code**: 16 base32
characters in four groups (80 bits), issued at registration and shown exactly once.

- Only the code's `scrypt` hash is stored. The plaintext exists in one HTTP response and never again,
  so the dialog that shows it warns that it cannot be reopened.
- `POST /v1/auth/recover` accepts the username, the code and a new password. Case and the grouping
  hyphens are ignored, so a handwritten code can be retyped. A wrong code and an unknown username
  both return 401 `invalid_recovery_code`.
- A successful reset rotates the code, revokes **every** refresh family, and signs that device in.
  The used code is spent.
- `POST /v1/auth/recovery-code` (authenticated) issues a fresh code from Settings. Accounts created
  before recovery codes existed start without one and use this to get one.
- `POST /v1/auth/password` (authenticated) changes the password with the current one. It also revokes
  every family, so the app clears its session and asks for the new password on this device too.

## Release signing

`:app:assembleRelease` and `:app:bundleRelease` sign with `my-upload-key.jks` in the repository root,
or with whatever `KEYSTORE_PATH` points at. Credentials resolve from Gradle properties, the
environment, then `local.properties`, in that order:

```properties
KEYSTORE_PATH=H:/Experiments/nyx/my-upload-key.jks   # optional, this is the default
STORE_PASSWORD=changeit
KEY_PASSWORD=changeit
KEY_ALIAS=upload                                     # optional, this is the default
```

`*.jks` and `local.properties` are both gitignored, so no key material enters version control. Back
up `my-upload-key.jks` and both passwords together: losing them means generating a new upload key and
resetting it in Play Console for every published version.

When the keystore or either password is absent, the release packaging tasks fail with a message that
names the missing value; debug builds are unaffected. `.github/workflows/android-ci.yml` still
assembles only the debug APK and needs no signing secrets.

## Railway

The Railway project `nyx` (environment `production`) has two services:

- `nyx`: the FastAPI backend, built from `backend/Dockerfile`.
- `Postgres`: the managed PostgreSQL database and its 5 GB volume.

The repository is the source of truth for both services. `.railway/railway.ts` declares the GitHub source, root directory `backend`, Dockerfile build, healthcheck, pre-deploy migration, replica count, serverless setting, and the Postgres database/volume. The service was renamed from `daycraft` to `nyx` in place, so its ID, data, and variables were preserved. The public hostname is now the custom domain `https://nyx.parag.tech` (target port 8080); the old generated `daycraft-production…` hostname was deleted. The origin used by CI and the Android `API_BASE_URL` is stored in the GitHub secret `NYX_API_ORIGIN`, and the Railway project/environment/service IDs are stored as GitHub secrets rather than committed.

Railway's native GitHub integration deploys `main` automatically; no GitHub `RAILWAY_TOKEN` secret is used. Pull requests only run tests. Infrastructure changes are reviewed and applied locally with:

```powershell
railway config plan --detailed-exit-code
railway config apply
```

`railway.json` Config-as-Code was removed because Railway deprecated it (unread after 2027-01-01). `.github/workflows/railway-check.yml` only typechecks `.railway/railway.ts`; it never talks to Railway and needs no token.

Required service variables are preserved from the live project:

- `DATABASE_URL`: Railway reference to `Postgres.DATABASE_URL`.
- `JWT_SECRET`: random at least 32 bytes, stored only as a Railway variable.
- `ENVIRONMENT=production`, `JWT_ALGORITHM=HS256`, `ACCESS_TOKEN_MINUTES=30`, `REFRESH_TOKEN_DAYS=30`.

The former `GOOGLE_CLIENT_IDS` variable is no longer read and can be deleted from the service.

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

No Android signing secrets or third-party identity-provider credentials are required by these CI jobs.

## Operational checks

```powershell
# Backend tests
cd backend
python -m pytest

# Android verification from repository root
./gradlew :core:domain:test :core:network:testDebugUnitTest :core:sync:testDebugUnitTest :app:testDebugUnitTest :app:assembleDebug

# Release artifacts
./gradlew :app:assembleRelease :app:bundleRelease

# Deployed Nyx API after setting NYX_API_ORIGIN locally
curl.exe "$env:NYX_API_ORIGIN/health"
```

Username/password sign-in, two-device conflict resolution, process-restart session restoration, offline edits, and WebSocket reconnection still require a running backend and physical/emulator verification. Local unit tests use fake transport and Room/Robolectric and do not prove those external integrations.

## Verification completed

- Backend: 44 tests pass with strict pytest configuration. Registration (duplicate and case-insensitive usernames, invalid characters, short passwords), scrypt hashing, hash upgrade on login, generic 401s for unknown users, the removal of `/v1/auth/google` (404), refresh rotation/reuse, logout scoping, sync pagination/conflicts, user isolation, body limits, WebSockets, health/live, and the multi-replica LISTEN/NOTIFY broker are covered.
- Database: Alembic `0002_username_password_auth` adds `users.username` and `users.password_hash`, drops the Google columns, and is nullable so existing sync rows are preserved. `0003_recovery_codes` adds the nullable `users.recovery_code_hash`. Railway runs `alembic upgrade head` in the pre-deploy step under a PostgreSQL advisory lock.
- Android: the preceding migration tasks validated domain, network, sync, and app unit tests. `:app:assembleDebug` succeeds after the cloud-origin change; `API_BASE_URL` remains configuration-only with no compiled-in fallback.
- Android release: `:app:assembleRelease` and `:app:bundleRelease` produce a signed APK and AAB once the upload key and its two passwords are configured; `apksigner verify --print-certs` confirms the signing certificate matches the upload key.
- Automation: workflow YAML, metadata JSON, protected CI paths, and the OpenAPI before/after diff are checked in the Task 5 migration report.

## Required external setup

1. Sign up in Settings > Cloud & Offline Sync, then store the recovery code the app shows once. That code — not an email link — is the only way to reset a forgotten password; it can be re-issued from the same card at any time.
2. Back up `my-upload-key.jks` with `STORE_PASSWORD` and `KEY_PASSWORD`; they are gitignored and cannot be recovered.
3. Delete the obsolete Railway variable `GOOGLE_CLIENT_IDS` and remove any local `GOOGLE_WEB_CLIENT_ID` entry. No OAuth client, consent screen or Android signing-certificate registration is needed any more.
4. Confirm the Railway GitHub App can access `paragmraw/nyx`, then review and apply `.railway/railway.ts` locally with `railway config plan` / `railway config apply`. Set the GitHub repository secret `NYX_API_ORIGIN`; no `RAILWAY_TOKEN` deploy secret is needed.
5. Commit and push these changes to `main`; Railway's native GitHub integration deploys `backend/` automatically. The first deploy runs the pre-deploy migration and checks the DB-free `/health/live`; CI verifies `/health` readiness.
6. Install the APK on two devices, sign in with the same username/password, and test offline edits, conflict behavior, process restart, sign-out on one device, and realtime propagation.
7. Accounts created while Google sign-in existed cannot authenticate any more; their rows are kept with a NULL username. Delete them with `DELETE FROM users WHERE username IS NULL;` once their synced data is no longer needed, and clear app data on a device that was bound to such an account before signing up again.
7. Optionally enable PostgreSQL PITR after reviewing its cost and bucket requirements.
