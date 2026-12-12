# Nyx repository migration and rebrand design

## Intent

Move the complete Daycraft project at `H:\Experiments\daycraft` to `H:\Experiments\nyx`, preserve its Git history and in-progress cloud-sync work, and rebrand Daycraft/Meridian as Nyx throughout the Android app, backend, tests, CI/CD, resources, metadata, and documentation.

Nyx will be a new Android application identity with application ID `com.nyx`. This is a clean product rename, not an in-place upgrade of the existing Meridian package.

## Decisions

- **Repository:** preserve Daycraft's nine-commit history, index, staged cloud/backend changes, unstaged `gradle.properties` change, and ignored local configuration. Retarget `origin` to the existing Nyx repository. Do not push automatically.
- **Product identity:** display name `Nyx`, lowercase slug `nyx`, uppercase emphasis `NYX`.
- **Android identity:** application ID and root source namespace `com.nyx`; module namespaces use `com.nyx.core.*` and `com.nyx.feature.*`.
- **Installed data:** the new application ID creates a separate app sandbox. Existing Daycraft/Meridian installations and their private data are not upgraded, overwritten, uninstalled, or automatically migrated.
- **Visual identity:** use the user-provided `C:\Users\parag\Downloads\nyx.png` as the source for the new Nyx launcher artwork, including adaptive, monochrome, round, and legacy density-specific launcher assets. No broader UI redesign.
- **Backend protocol:** rename the product metadata and JWT issuer/audience to Nyx. Existing Daycraft-issued tokens will be rejected after deployment, requiring sign-in again; this is acceptable for the new-app cutover.
- **External configuration:** do not invent live Nyx Railway/OAuth resources. Preserve the working API origin in ignored local configuration, make authored source configuration-driven, and document the external setup required for production.

## Goals

1. Leave the complete project at `H:\Experiments\nyx` with its prior history and pending work intact.
2. Use Nyx consistently in source packages, declarations, filenames, user-visible copy, launcher artwork, backend metadata, logs, tokens, CI artifacts, tests, and docs.
3. Keep existing features and module boundaries unchanged.
4. Keep brand-neutral public API routes, JSON field names, sync entity types, Room entity/table relationships, and Alembic revision history stable.
5. Remove Daycraft/Daycroft/Meridian/`com.example` from authored project source and filenames, except historical migration documentation and Git history.
6. Regenerate all derived Android outputs and validate the migrated app and backend from the Nyx path.
7. Preserve rollback backups and local secrets without staging or committing them.

## Non-goals and anti-goals

- No feature redesign, dependency upgrade, database schema redesign, or general refactoring beyond the rename and directly necessary tests/configuration.
- No automatic transfer of old app-private Room, DataStore, SharedPreferences, WorkManager, Glance, alarm, widget, or session data into the new Android sandbox.
- No claim that the partial JSON export is a complete old-app migration mechanism.
- No commit, push, GitHub repository rename, Railway deployment, OAuth registration, or live-service cutover without separate authorization and configuration.
- No editing generated `build/`, `.gradle/`, `.kotlin/`, or IDE output as source.
- No fictional Nyx production URL, OAuth client ID, signing key, database credential, or service ID.
- No deletion of the source backup or original empty Nyx shell after validation without separate approval.

## Approaches considered

### A. Preserve history with a same-volume directory move — selected

Back up Daycraft, rename the empty Nyx shell aside, rename Daycraft to Nyx, and retarget the remote. This preserves commits, staged blobs/index state, unstaged edits, ignored local settings, and signing material exactly. It requires careful handling of inherited remote-tracking refs and Windows file locks.

### B. Copy files into Nyx with fresh history — rejected

This is simpler but loses the nine-commit lineage and collapses the staged cloud/backend work into an undifferentiated initial tree.

### C. Mirror Daycraft into Nyx while leaving Daycraft active — rejected as the final migration

This is useful as a backup/rehearsal but does not accomplish the requested move and leaves two active project roots.

### Upgrade-compatible visual-only rename — rejected

Keeping `com.aistudio.meridian.vktrnx` would preserve installed data and OAuth registrations but leave Meridian in the Android binary/store identity. The selected new `com.nyx` identity is a deliberate clean break.

## Repository migration design

1. Re-read both repositories immediately before migration. Investigate drift from the recon baseline: Daycraft HEAD `b3ea099d88b8b4dc7b512979e5b3dcb3ae5d8646`, nine commits, 78 staged paths, and one unstaged `gradle.properties` modification; Nyx has an unborn `main` and no local project files.
2. Create a full sibling backup `H:\Experiments\daycraft-pre-nyx-backup`, including `.git`, the index, ignored local configuration, and signing material. Use copy semantics without mirror/purge. Validate HEAD, history count, index entries, binary staged/unstaged diff hashes, and status against the source.
3. Rename the current empty Nyx directory to `H:\Experiments\nyx-empty-pre-migration`, then rename Daycraft to `H:\Experiments\nyx`. Both are same-volume sibling renames. If locks prevent a safe rename, stop rather than deleting or forcing processes closed.
4. Preserve Nyx's credential-free origin URL `https://github.com/paragmraw/nyx.git` in the moved repository. Remove or refresh stale Daycraft remote-tracking refs before treating them as Nyx state. Inspect `git ls-remote origin` before any fetch, merge, reset, or push. If Nyx contains unrelated remote commits, stop and report instead of combining or overwriting histories.
5. Verify `HEAD`, history, index, staged and unstaged diffs, ignored-file behavior, and `git fsck --full` at the new path. Confirm `local.properties`, `.env`, keystores, generated output, `.idea`, `.remember`, and caches remain ignored.
6. Retain both rollback directories through final verification. Rollback is a rename/configuration restoration from the untouched backups, not recursive deletion.

## Android source and build rebrand

- Set `rootProject.name = "Nyx"`; retain `:app`, `:core:*`, and `:feature:*` module coordinates.
- Set `applicationId = "com.nyx"` and app namespace `com.nyx`. Update all 13 Android namespace declarations and all 110 authored Kotlin files across main/test/androidTest source sets.
- Move physical `com/example/...` trees to `com/nyx/...`, update package/import/FQCN references, generated `R`/`BuildConfig` imports, Hilt/Room/KSP inputs, navigation serializers, test packages, and both consumer ProGuard files.
- Rename branded declarations and filenames consistently, including:
  - `MeridianApplication` → `NyxApplication`
  - `MeridianAppShell` / `MeridianAppViewModel` → `NyxAppShell` / `NyxAppViewModel`
  - `MeridianRoutes.kt` / `MeridianNavigation.kt` → `NyxRoutes.kt` / `NyxNavigation.kt`
  - `DaycraftNotificationChannels` → `NyxNotificationChannels`
  - `MeridianDatabase` / `MeridianTypeConverters` → `NyxDatabase` / `NyxTypeConverters`
  - `DaycraftBackupSnapshot` → `NyxBackupSnapshot`
  - `DaycraftRealtimeClient` → `NyxRealtimeClient`
  - Meridian-prefixed theme/color/typography/component declarations → Nyx equivalents
  - branded tests such as `DaycraftEnginesTest` → `NyxEnginesTest`
- Update every manifest component, service, receiver, application class, theme reference, and all 17 widget receiver/configuration FQCNs. Keep `${applicationId}` placeholders where used.
- Rename `Theme.MyApplication` to `Theme.Nyx` and update all references.
- Clean and regenerate Hilt components/factories, Room implementations, serializers, navigation serializers, WorkManager/HiltWorker factories, `R`, and `BuildConfig`. Never hand-edit generated copies.
- Keep generic signing property names and the existing ignored debug key. Do not generate a replacement local key. Release signing remains externally supplied.

## Fresh-app persistence and OS identifiers

Because `com.nyx` is a new app identity, rename internal persistent/system identifiers together rather than carrying legacy branding forward:

- Room file `nyx_productivity.db`; DataStore `nyx_user_preferences`.
- SharedPreferences `nyx_secure_session`, `nyx_sync_identity`, and `nyx_lock`.
- Sync tables `_nyx_sync_state`, `_nyx_sync_entities`, and `_nyx_sync_conflicts`.
- Notification channels `nyx_reminders`, `nyx_alarms`, `nyx_focus`, and `nyx_briefings`.
- Intent extras `nyx_route`, `nyx_action`, and `nyx_task_id`; action strings rooted at `com.nyx`.
- Unique work names `nyx_daily_briefing`, `nyx_cloud_periodic_sync`, and `nyx_cloud_sync_now`.
- Serialized accent `AMBER_NYX`, visible label `Nyx Amber`, and countdown preset `nyx_dawn`.
- New export filenames `nyx_backup.json`, `nyx_tasks.csv`, and `nyx_schedule.ics`; Nyx iCalendar `PRODID` and UID suffix.

Do not change brand-neutral Room table/column/entity relationships, JSON backup field names, API DTO field names, sync entity types, or status values. Update producers and consumers atomically. Fresh-install tests are authoritative for this new package; no legacy upgrade guarantee is implied.

Correct the secure-session preference name so Android's automatic `.xml` suffix does not produce a double extension. Align cloud-backup and device-transfer exclusions with the actual Nyx secure-session and lock files, and test those exact paths.

## User-visible brand and assets

- Change launcher/app/widget labels, settings, assistant, lock/biometric prompts, alarms, notifications, focus status, sharing/clipboard labels, export status, generated summaries/plans, static widget previews, comments, and accessibility copy to Nyx.
- Rename `daycraft_launcher_logo*` resources to `nyx_launcher_logo*` and update adaptive/monochrome XML.
- Inspect the user-provided `nyx.png`, preserve its aspect ratio, and derive suitably padded adaptive/foreground, round, monochrome, and mdpi-through-xxxhdpi legacy launcher assets from it. Keep the source image outside Git unless intentionally copied into a project asset-source directory; inspect the resulting images rather than validating only filenames.
- Update `metadata.json` name and description to Nyx and accurately describe optional cloud sync; remove the obsolete claim that all data always stays on-device.

## Backend and deployment rebrand

- Rename Python distribution `daycraft-backend` to `nyx-backend`; keep the brand-neutral import package `app`.
- Change FastAPI/OpenAPI title to `Nyx API`, package docstrings, README, test profiles, local/example database names, and logger hierarchy to `nyx`, `nyx.health`, `nyx.auth`, `nyx.sync`, and `nyx.websocket`.
- Change JWT issuer/audience to `nyx`/`nyx-api`; keep signing algorithm, secrets, claims, token rotation, Bearer fields, and routes unchanged. Document forced reauthentication for tokens issued by the old backend.
- Preserve `/health`, `/v1/auth/*`, `/v1/sync/*`, `/v1/ws`, JSON aliases, WebSocket parameters/messages, PostgreSQL tables, and Alembic revision `0001_initial`.
- Rename Android CI artifact to `nyx-debug-apk` and backend deployment concurrency group to `railway-nyx-production`. Keep module paths and `app-debug.apk` output path unchanged.
- Replace `DAYCRAFT_API_ORIGIN` with `NYX_API_ORIGIN` in workflow/docs. Do not retain a hard-coded old-brand production fallback in authored source. The deployment health gate uses the configured variable; external setup must create it before relying on deployment verification.
- Remove the Android source fallback containing the old Railway hostname. `API_BASE_URL` remains required for cloud functionality and is supplied through ignored `local.properties`, Gradle properties, environment, or CI configuration. The existing working origin remains only in untracked local configuration until a Nyx origin is provisioned.
- Keep existing Railway project/service IDs and production database credentials unchanged; renaming the hosted service/domain is an external operational task.

## Tests and verification design

### Repository and hygiene

- Compare pre/post HEAD, history count, index entries, staged/unstaged binary diff hashes, status, and ignored files before rebranding edits.
- Run `git diff --check`, `git status`, and `git fsck --full`.
- Scan tracked source and filenames case-insensitively for `daycraft`, `daycroft`, `meridian`, `com.example`, `com.aistudio.meridian`, and `MyApplication`. Require zero authored-source matches except deliberate historical migration/design documents. Scan generated output separately after clean builds.
- Confirm no local properties, secrets, signing material, databases, caches, `.remember`, IDE state, or generated APK/BuildConfig files are staged or committed.

### Android/JVM

From `H:\Experiments\nyx`, run clean CI-equivalent verification:

```powershell
.\gradlew.bat --stacktrace clean :core:domain:test :core:network:testDebugUnitTest :core:sync:testDebugUnitTest :app:testDebugUnitTest :app:assembleDebug :app:lintDebug
```

Add/update tests for Nyx labels, package/application ID, renamed storage and system identifiers, serialized enum/preset values, backup exclusion paths, backup round trips, sync store tables, and representative widget/intent behavior. Inspect the merged manifest and APK badging for `com.nyx`, Nyx label/icon/theme, all components and 17 widget providers/configuration classes, and application-ID-derived authority/permission values. Run `:app:assembleRelease` only if signing configuration is available, and report if it cannot be validated.

If a device/emulator is available, install the debug APK, launch it, exercise main navigation and representative tasks/focus/habits/widgets/cloud-configuration flows, inspect logs, and run `:app:connectedDebugAndroidTest`. If no device is available, report on-device validation as not performed rather than claiming it.

### Backend

Create/use an isolated Python 3.12 environment outside any untrusted downloaded content, install `requirements-dev.txt`, and run:

```powershell
python -m pytest --strict-config --strict-markers
```

Add/adjust assertions for `Nyx API`, `nyx.*` loggers, `nyx`/`nyx-api` token claims, unchanged public contracts, and Nyx test fixtures. Verify OpenAPI/docs generation without network deployment. Do not run production migrations or deploy.

### Final review

Run an independent code review of the complete migration diff, verify every finding, fix migration-introduced defects, and rerun affected checks. Produce a final residual-brand report, test/build results, artifact paths, rollback locations, and explicit external follow-ups for OAuth, GitHub variables, Railway naming/origin, signing, and any on-device checks not available locally.

## External follow-ups after local completion

1. Create Google Android OAuth clients for package `com.nyx` and every debug/release/Play SHA-1 fingerprint; configure the Web client/backend audience and test sign-in.
2. Set GitHub `NYX_API_ORIGIN` and required secrets; rename/review repository hosting settings if desired.
3. Provision or rename the Railway Nyx service/domain deliberately, keep the old origin alive during any real client cutover, update protected configuration, deploy, and verify health plus authenticated sync/WebSocket behavior.
4. Establish distribution/signing and store listings for the new application ID. Existing Meridian users need a separately designed data-transfer/distribution strategy if that becomes a requirement.

## Approval boundary

Implementation begins only after this design is approved. The approved design will be followed by a detailed file/task implementation plan, execution, independent review, and the verification matrix above.
