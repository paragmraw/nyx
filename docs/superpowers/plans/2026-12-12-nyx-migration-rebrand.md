# Nyx Migration and Rebrand Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Move the complete Daycraft repository to `H:\Experiments\nyx`, preserve history and pending work, apply a complete Nyx/`com.nyx` rebrand, install the supplied logo, and validate Android and backend code.

**Architecture:** Use a backed-up, same-volume whole-directory move so Git objects, the index, staged cloud work, unstaged edits, and ignored local configuration survive. Apply coordinated source/package/resource renames, regenerate rather than edit derived output, and run repository, Android, backend, visual, and independent-review gates.

**Tech Stack:** Kotlin, Android Compose, Hilt, Room, WorkManager, Glance, Gradle KTS, FastAPI, SQLAlchemy, Alembic, pytest, GitHub Actions, Railway configuration, PNG launcher assets.

**Spec:** `docs/superpowers/specs/2026-12-12-nyx-migration-rebrand-design.md`

## Global Constraints

- Final project root: `H:\Experiments\nyx`; product `Nyx`; slug `nyx`; application ID and source root `com.nyx`.
- Preserve existing module coordinates and all current user work. Do not reset, clean, checkout, stash, or overwrite pre-existing changes.
- Do not commit or push. Do not deploy, rename hosting resources, register OAuth clients, or modify live infrastructure.
- Existing Meridian installations are not upgraded or data-migrated; `com.nyx` is a separate app.
- Use `C:\Users\parag\Downloads\nyx.png` as the logo source. Isolate the input and image-processing scripts outside the repository.
- Do not edit generated `build/`, `.gradle/`, `.kotlin/`, `.idea/`, or `.remember/` content as source.
- Keep brand-neutral public API routes/fields, Room relationships, sync entity types, and Alembic revision `0001_initial` unchanged.
- Require zero authored-source Daycraft/Daycroft/Meridian/`com.example` remnants, except the historical design/plan documents and Git history. Keep the working old API origin only in ignored local configuration until a real Nyx origin exists.
- Preserve the original staged-versus-unstaged state in the migration backup. Subsequent rename edits may create additional unstaged/untracked changes; do not stage them merely to simplify review.

## Review Focus

- **Pre-existing pending work:** a working-tree-only copy would lose staged blobs and history; Task 1 pins exact Git/diff comparisons.
- **Atomic package/component rename:** a missed manifest, widget XML, Hilt/Room, or test reference can compile incorrectly or fail at runtime; Tasks 2 and 7 pin scans, tests, clean generation, and APK inspection.
- **Fresh-app identity boundary:** renamed storage/system identifiers must be consistent because no old sandbox is reused; Task 3 pins exact Nyx values and backup exclusions.
- **Launcher safe zones and monochrome output:** resizing the supplied square artwork without padding can clip it; Task 4 pins aspect ratio, safe-zone padding, all densities, and visual inspection.
- **External service contracts:** invented Nyx URLs/OAuth credentials or blind JWT changes can break sync; Task 5 pins configuration-driven origins, explicit token claims, unchanged routes, and documented external follow-ups.

---

### Task 1: Back Up and Move the Repository

**Files:**
- Source: `H:\Experiments\daycraft`
- Destination: `H:\Experiments\nyx`
- Create backup: `H:\Experiments\daycraft-pre-nyx-backup`
- Preserve empty destination: `H:\Experiments\nyx-empty-pre-migration`

**Interfaces:**
- Consumes: current source/destination Git state and the approved design.
- Produces: complete project at `H:\Experiments\nyx`, with `origin=https://github.com/paragmraw/nyx.git`, unchanged HEAD/index/worktree content, and two rollback directories.

- [ ] **Step 1: Capture the immediate pre-migration state**

Run read-only Git status, HEAD, history count, index, staged diff, unstaged diff, and ignored-file summaries in both repositories. Confirm the cloud/backend staged work and `gradle.properties` edit remain present. Expect the two new `docs/superpowers/` documents from planning in addition to the recon baseline; investigate any other drift.

- [ ] **Step 2: Create and verify the full backup**

Copy the whole Daycraft directory with `robocopy /E /COPY:DAT /DCOPY:DAT /R:1 /W:1 /XJ`, without `/MIR` or `/PURGE`. Treat robocopy exit codes 0–7 as copy success, then compare source/backup HEAD, `rev-list --count HEAD`, `git ls-files -s`, `git diff --binary`, `git diff --cached --binary`, status, and ignored local files. Hash both diff streams with `git hash-object --stdin`; all corresponding hashes must match.

- [ ] **Step 3: Perform the same-volume directory move**

Rename `nyx` to `nyx-empty-pre-migration`, then `daycraft` to `nyx`. Do not delete anything or terminate user processes. If Windows locks prevent either rename, stop and resolve the lock safely.

- [ ] **Step 4: Retarget and verify Git before rebranding**

Set origin to `https://github.com/paragmraw/nyx.git`. Remove stale Daycraft `origin/main` and `origin/HEAD` remote-tracking refs rather than treating them as Nyx state. Run `git ls-remote origin`; if it reports any commits, stop for an explicit history-integration decision. If empty, fetch/prune only to normalize refs. Run `git fsck --full`, status, history/index/diff comparisons, and ignored-file checks.

Expected: HEAD `b3ea099d88b8b4dc7b512979e5b3dcb3ae5d8646`, nine commits, all staged cloud/backend files and unstaged/local changes preserved, no push performed.

### Task 2: Migrate Android Packages, Namespaces, and Branded Symbols

**Files:**
- Modify: `settings.gradle.kts`, `app/build.gradle.kts`, all module `build.gradle.kts` files containing namespaces
- Modify/move: every authored `app/`, `core/`, and `feature/` Kotlin source/test file under `com/example`
- Modify: `app/src/main/AndroidManifest.xml`, `app/src/main/res/values/themes.xml`, all `feature/widgets/src/main/res/xml/widget_info_*.xml`, `core/network/consumer-rules.pro`, `core/sync/consumer-rules.pro`
- Rename branded Kotlin files, including `MeridianApplication.kt`, `MeridianAppShell.kt`, `MeridianAppViewModel.kt`, `MeridianRoutes.kt`, `MeridianNavigation.kt`, `DaycraftNotificationChannels.kt`, `MeridianDatabase.kt`, `MeridianTypeConverters.kt`, `DaycraftRealtimeClient.kt`, `MeridianColors.kt`, `MeridianTheme.kt`, `MeridianTypography.kt`, `MeridianComponents.kt`, and `DaycraftEnginesTest.kt`
- Test: `app/src/test/java/com/nyx/NyxRobolectricTest.kt`, `app/src/androidTest/java/com/nyx/NyxInstrumentedTest.kt`, `core/domain/src/test/java/com/nyx/core/domain/NyxEnginesTest.kt`
- Tooling outside repo: `H:\Experiments\.nyx-migration-tools\scripts\rebrand_android.py`

**Interfaces:**
- Produces: package root `com.nyx`; application `NyxApplication`; database `NyxDatabase`; theme `NyxTheme`; shell/view model `NyxAppShell`/`NyxAppViewModel`; realtime client `NyxRealtimeClient`; corresponding Nyx design-system declarations and filenames.
- Preserves: Gradle module names, feature behavior, generic route object names, DTO field names, Room entity relationships, and public API paths.

- [ ] **Step 1: Write failing identity assertions**

In the existing app Robolectric test, rename the app-name test to `app name string resource is Nyx` and assert `assertEquals("Nyx", context.getString(R.string.app_name))`. This catches a missed launcher/UI resource rename; APK badging verifies the application ID separately rather than adding a constant-only change-detector test.

Run `:app:testDebugUnitTest --tests "*ExampleRobolectricTest*"`; expect the existing Daycraft assertion to fail.

- [ ] **Step 2: Apply the coordinated text identity map**

Use a reviewed script invoked with `python -I` and explicit repository-path arguments. Apply ordered replacements to authored Android/Gradle/XML/ProGuard text: `com.aistudio.meridian.vktrnx` → `com.nyx`, `com.example.daycraft` → `com.nyx`, then `com.example` → `com.nyx`; PascalCase Daycraft/Daycroft/Meridian → Nyx; and `Theme.MyApplication` → `Theme.Nyx`. Leave lowercase/uppercase persisted and system values for Task 3's test cycle. Do not process generated/ignored directories or migration documents.

- [ ] **Step 3: Move package directories and rename files/classes**

Move every `com/example` source/test directory to `com/nyx` using filesystem moves rather than staging Git changes. Rename branded files to their Nyx equivalents and generic `Example*` test classes/files to `NyxRobolectricTest`, `NyxInstrumentedTest`, and `NyxUnitTest`. Ensure declarations and all call sites agree, including `provideNyxDatabase`, `LocalNyxColors`, `nyxLightColorScheme`, `nyxDarkColorScheme`, and Nyx component names.

- [ ] **Step 4: Verify manifests, widgets, and static identity coverage**

Assert all 13 namespaces and `applicationId` are correct, every manifest class resolves under `com.nyx`, all 17 widget receivers and all 17 `android:configure` attributes use `com.nyx.feature.widgets.WidgetConfigActivity`, both shrinker files use `com.nyx`, and `rootProject.name = "Nyx"`. Search authored Android files for old brands/`com.example`; expect no matches.

- [ ] **Step 5: Compile and run focused tests**

Run:

```powershell
.\gradlew.bat --stacktrace :core:domain:test :app:testDebugUnitTest
```

Expected: all tests pass; generated Hilt/Room/navigation code uses Nyx packages. Do not claim runtime widget/device validation from this JVM gate.

### Task 3: Pin Fresh-App Persistence, OS, Serialization, and Export Identifiers

**Files:**
- Modify: `core/database/src/main/java/com/nyx/core/database/NyxDatabase.kt`, preferences/repository files, `core/network/.../SessionStore.kt`, `core/sync/.../SyncIdentityStore.kt`, `SyncScheduler.kt`, `store/RoomSyncStore.kt`
- Modify: app system/UI sources, focus service, widget support/configuration/update sources
- Modify: `app/src/main/res/xml/backup_rules.xml`, `data_extraction_rules.xml`
- Test: `core/domain/src/test/java/com/nyx/core/domain/NyxEnginesTest.kt`, `app/src/test/java/com/nyx/NyxRobolectricTest.kt`, `core/sync/src/test/java/com/nyx/core/sync/store/RoomSyncStoreTest.kt`

**Interfaces:**
- Consumes: Task 2 Nyx packages and class names.
- Produces: Nyx-named fresh-install database, preferences, session/sync identity, sync tables, notification/action/work identifiers, enum/preset values, exports, and matching backup exclusions.

- [ ] **Step 1: Add failing domain identity tests**

Add serialization behavior tests asserting that default preferences round-trip with the literal `"accentPalette":"AMBER_NYX"` and a default `CountdownItem` serializes with the literal `"themePreset":"nyx_dawn"`. Also assert `AccentPalette.AMBER_NYX.displayName == "Nyx Amber"` through the settings-facing model. These catch wire/default/display regressions rather than merely comparing a constant to itself.

Run `:core:domain:test`; confirm the tests fail before the identity values are corrected, then implement and rerun.

- [ ] **Step 2: Add failing storage/system contract assertions**

Add behavior tests: open `NyxDatabase` on disk and assert the real `nyx_productivity.db` file is created; call `NyxNotificationChannels.ensureCreated` and assert Android's `NotificationManager` exposes the four Nyx channel IDs; exercise `RoomSyncStore` and query `sqlite_master` for `_nyx_sync_state`, `_nyx_sync_entities`, and `_nyx_sync_conflicts`. Verify datastore/session/sync/lock names, work names, extras, and action strings through their real consumers where existing tests permit, and through exact static/configuration checks otherwise rather than adding constant-only change-detector tests.

- [ ] **Step 3: Correct all producers, consumers, and backup rules**

Apply the remaining case-aware map to authored Android sources: DAYCRAFT/daycraft → NYX/nyx, DAYCROFT/daycroft → NYX/nyx, and MERIDIAN/meridian → NYX/nyx. Make every producer and consumer use the same Nyx identifiers. Remove `.xml` from the logical `nyx_secure_session` SharedPreferences name; exclude physical `nyx_secure_session.xml` and `nyx_lock.xml` in both backup/data-extraction configurations. Set exports to `nyx_backup.json`, `nyx_tasks.csv`, `nyx_schedule.ics`, and use Nyx iCalendar `PRODID`/UID suffix. Preserve brand-neutral JSON/DTO fields and Room table relationships.

- [ ] **Step 4: Run the focused tests and inspect exact XML paths**

Run `:core:domain:test :core:sync:testDebugUnitTest :app:testDebugUnitTest`. Expect pass, including existing JSON/CSV/iCal round trips and sync-store tests. Parse both backup XML files and confirm exact Nyx sensitive-file exclusions; no old or double-extension secure-session name remains.

### Task 4: Install the Supplied Nyx Launcher Logo

**Files:**
- Input: `C:\Users\parag\Downloads\nyx.png`
- Isolated input copy: `H:\Experiments\.nyx-migration-tools\input\nyx.png`
- Script: `H:\Experiments\.nyx-migration-tools\scripts\generate_nyx_icons.py`
- Create/rename: `app/src/main/res/drawable/nyx_launcher_logo.png`, `nyx_launcher_logo_mono.png`
- Modify: `app/src/main/res/mipmap-anydpi-v26/ic_launcher.xml`, `ic_launcher_round.xml`
- Replace: `ic_launcher.png` and `ic_launcher_round.png` in all five `mipmap-{mdpi,hdpi,xhdpi,xxhdpi,xxxhdpi}` directories

**Interfaces:**
- Consumes: user-supplied 2048×2048 Nyx emblem.
- Produces: consistently named Nyx adaptive/monochrome/round/legacy launcher resources using the supplied artwork.

- [ ] **Step 1: Isolate and inspect the source image**

Copy only the specified PNG into the new empty input directory. Verify PNG decoding, dimensions, aspect ratio, color mode, and content bounds without executing anything from the download directory.

- [ ] **Step 2: Generate the icon family**

Use an isolated image-processing environment and `python -I` with explicit input/output paths. Preserve aspect ratio; center the emblem with adaptive safe-zone padding; produce a one-color monochrome alpha mask; generate square and round legacy icons at Android density sizes. Keep all scripts outside the repository and do not overwrite the supplied original.

- [ ] **Step 3: Wire resources and visually inspect**

Rename resource references to `@drawable/nyx_launcher_logo` and `@drawable/nyx_launcher_logo_mono`. Open representative generated foreground, monochrome, round, and largest/smallest legacy PNGs. Expect the supplied emblem, no old fox/sun pixels, no stretching/clipping, and legible monochrome output.

- [ ] **Step 4: Validate Android resource processing**

Run `:app:processDebugResources :app:assembleDebug`; expect success and no missing resource references. APK visual inspection is repeated in Task 7.

### Task 5: Rebrand Backend, CI/CD, Metadata, and Documentation

**Files:**
- Modify: `backend/pyproject.toml`, `backend/app/__init__.py`, `main.py`, `logging_config.py`, `routers/auth.py`, `routers/sync.py`, `websocket.py`, `security.py`, `.env.example`, `alembic.ini`, backend tests/README
- Modify: `.github/workflows/android-ci.yml`, `.github/workflows/backend-ci-cd.yml`, `app/build.gradle.kts`, `metadata.json`, `docs/CLOUD_SYNC.md`
- Modify only as needed: design/plan status notes without erasing historical old-brand terms

**Interfaces:**
- Produces: `nyx-backend`, `Nyx API`, `nyx.*` loggers, JWT issuer `nyx`, audience `nyx-api`, `nyx-debug-apk`, `railway-nyx-production`, `NYX_API_ORIGIN`, configuration-only `API_BASE_URL`, and accurate Nyx documentation.

- [ ] **Step 1: Write failing backend identity tests**

Add tests using existing fixtures/helpers and direct `Settings` construction:

```python
claims = decode_token(create_access_token("user-id", settings), "access", settings)
assert claims["iss"] == "nyx"
assert claims["aud"] == "nyx-api"
assert app.title == "Nyx API"
assert app.openapi()["info"]["title"] == "Nyx API"
```

Add logger assertions proving health/auth/sync/WebSocket names are `nyx.health`, `nyx.auth`, `nyx.sync`, and `nyx.websocket`. Run the selected tests and expect failure against Daycraft values.

- [ ] **Step 2: Apply backend and CI changes**

Rename distribution, descriptions, loggers, claims, test fixtures/database filenames, artifact/concurrency names, and documentation. Change `DAYCRAFT_API_ORIGIN` to `NYX_API_ORIGIN`; remove old-origin fallback strings from authored source. Preserve Railway IDs, route/field contracts, token rotation, and Alembic history.

- [ ] **Step 3: Make Android cloud origin configuration-only and correct metadata**

Remove the hard-coded old-brand `API_BASE_URL` fallback from `app/build.gradle.kts`; continue reading local/Gradle/environment configuration. Retain the existing working origin only in ignored `local.properties`. Update Nyx metadata to describe offline-first behavior with optional cloud sync rather than claiming all data always remains on-device. Document new `com.nyx` OAuth package/SHA-1 and `NYX_API_ORIGIN` requirements.

- [ ] **Step 4: Run backend and configuration checks**

Run `python -m pytest --strict-config --strict-markers` from `backend` using an isolated Python 3.12 environment. Parse both workflow YAML files and `metadata.json`; assert CI paths remain `backend/**`, `app/build/outputs/apk/debug/app-debug.apk`, and `backend`, with only intended brand changes. Do not deploy or call production.

### Task 6: Independent Migration Review and Repair

**Files:**
- Review: complete migrated working tree and index at `H:\Experiments\nyx`
- Modify: only files with verified migration/rebrand defects

**Interfaces:**
- Consumes: Tasks 1–5 and the spec.
- Produces: reviewed, corrected migration with every finding verified against source.

- [ ] **Step 1: Run independent parallel reviews**

Use fresh reviewers for Android namespace/generated-code integrity, persistence/system/widget identity consistency, backend/CI/contracts, and migration/residual-brand completeness. Require concrete file/line evidence and adversarial verification of findings; ignore generated output except when checking regenerated identity.

- [ ] **Step 2: Repair confirmed defects with focused regression tests**

For each confirmed migration-introduced defect, add or update the smallest relevant test first, confirm failure where practical, fix it, and rerun the owning module tests. Do not broaden scope or change unrelated behavior.

- [ ] **Step 3: Re-run residual scans and focused suites**

Expect zero old-brand/`com.example` authored-source or filename matches outside historical design/plan docs, and all focused tests to pass.

### Task 7: Full Clean Verification and Validation

**Files:**
- Verify: entire `H:\Experiments\nyx` repository
- Generated evidence: clean Gradle reports, debug APK, backend pytest output, launcher image inspection

**Interfaces:**
- Consumes: repaired Tasks 1–6.
- Produces: final verification report with exact pass/fail/not-run status and external follow-ups.

- [ ] **Step 1: Run repository hygiene checks**

Run `git diff --check`, `git status --short --branch`, `git fsck --full`, tracked content/filename residual scans, and ignored-secret/generated-file checks. Confirm no commit/push occurred and rollback directories still exist.

- [ ] **Step 2: Run the full clean Android/JVM gate**

```powershell
.\gradlew.bat --stacktrace clean :core:domain:test :core:network:testDebugUnitTest :core:sync:testDebugUnitTest :app:testDebugUnitTest :app:assembleDebug :app:lintDebug
```

Expected: BUILD SUCCESSFUL and all tests/lint pass. If a check fails, diagnose and fix it; never report unrun or failed checks as passing.

- [ ] **Step 3: Inspect the generated app**

Inspect merged manifest/APK badging with available SDK tools. Verify application ID `com.nyx`, Nyx label/icons/theme, `NyxApplication`, all activities/services/receivers, 17 widget providers/configuration classes, startup authority, and dynamic-receiver permission. Inspect generated namespaces and final icon assets for stale old-brand output.

- [ ] **Step 4: Re-run the complete backend gate**

Run strict pytest from the isolated environment. Verify OpenAPI generation and unchanged API route/schema contracts apart from intended branding/token claims.

- [ ] **Step 5: Perform available device and release checks**

If an emulator/device is available, run `:app:connectedDebugAndroidTest`, install/launch the APK, exercise representative navigation/tasks/focus/habits/widgets/cloud-configuration flows, and inspect logs. Run `:app:assembleRelease` only when signing inputs are available. Clearly mark unavailable device/release/live OAuth/Railway/GitHub checks as not performed.

- [ ] **Step 6: Report completion and remaining external actions**

Report the Nyx path, backup paths, modified scope, tests/builds with evidence, APK path, logo integration, residual scan results, and required external OAuth/GitHub/Railway/distribution steps. Do not delete backups or claim live-service/on-device validation without evidence.
