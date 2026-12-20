# PROGRESS.md — running log (newest at top)

## 2026-12-20 — Phase 4 §2 OPEN question RESOLVED (plan only, NOT committed yet)

- **Resolved:** `docs/phase-4-tracker-plan.md` §2 rewritten from **OPEN** to **RESOLVED** — headless tracker first-launch fleet binding uses existing Phase 2 Anonymous Auth + enrollment RPCs (`202612200002_core_identity_devices_enrollment.sql` + `202612200008_verifier_hardening_fixes.sql`), with zero new tables/RPCs, zero pairing flow/QR/login/UI, and no global CAPTCHA on `signInAnonymously`. The §2 design gate blocking `B1` is **now lifted**.
- **Covered in §2:** exact RPC contract (all 6 RPCs + `0008` hardening), `UNENROLLED → PENDING → ENROLLED / REJECTED / EXPIRED / REVOKED` state machine, step-by-step `:bg` first-launch sequence, strict pre-approval silence + retry/backoff matrix, approve/reject/expiry/reinstall (`p_rebind_device_id`) outcomes, 30 sign-ins/h/IP rate-limit handling, Phase 5 controller contract, and **PROPOSED** wording update for `docs/final-plan.md` L18 (not edited).
- **Files changed:** `docs/phase-4-tracker-plan.md`, `PROGRESS.md` (plan/docs only — no implementation code, no `features.json` flips, no commit/push).
- **Gate:** `./scripts/verify-phase.sh` → **`GATE GREEN`** (`connectedDebugAndroidTest` SKIPPED — no device/emulator attached).

## 2026-12-20 — Phase 3f (Konsist + smoke CHECK 7 + gate tasks) complete — **Phase 3 COMPLETE** (NOT committed yet)

- **Konsist architecture tests (`0.18.1` — already pinned in `gradle/libs.versions.toml`, no bump; Spotless dropped in favor of `ktlint-gradle` only):**
  - Wired `testImplementation(libs.konsist)` in `core/domain/build.gradle.kts`.
  - Added `core/domain/src/test/kotlin/com/livetracker/core/domain/architecture/ArchitectureRulesTest.kt` (9/9 passed):
    1. Pure Kotlin `:core:common` & `:core:domain` never import `android.*`, `androidx.*`, `io.github.jan.supabase.*`, or `dagger.hilt.*`.
    2. Only `SupabaseClientFactory.kt` in `:core:data-supabase` calls `createSupabaseClient(`.
    3. `feature/*` never imports another `feature/*` or `app-*`.
    4. `feature/*/build.gradle.kts` depends on `:core:*` only.
    5. `:core:data-supabase` and `:core:data-local` remain Hilt-free (imports + build files).
    6. `:app-tracker` has no `:core:design-system`, `:feature:*`, or `compose` dependency.
    7. No hardcoded library versions in module `build.gradle.kts` files (catalog only).
    8. No empty `catch` blocks in production code (AGENTS.md Rule #7).
    9. No deprecated `EncryptedSharedPreferences` usage in production code (imports + non-comment code).
- **Carried cleanup items from 3a+3b verifier:**
  - `supabase/tests/rls_smoke.sql` CHECK 7 hardened: backdates `lease_expires_at` (`now() + interval '5 seconds'`) to assert `renew_media_session` **strictly extends** `lease_expires_at`, and isolates `trg_ms_guard_update`'s `coalesce(new.ended_at, now())` branch on a separate session without calling `end_media_session`.
    - Live run against `trace` (`zuwvofltmhrbakpvovgv`): **`ALL_RLS_SMOKE_CHECKS_PASSED`**, residual check: `test_auth_users = 0`, `test_devices = 0`, `test_media_sessions = 0`.
  - `scripts/verify-phase.sh` line 15 updated from `./gradlew testDebugUnitTest` → `./gradlew :core:common:test :core:domain:test testDebugUnitTest`.
- **Verification (re-run after 3f verifier findings #2–#4 fixed):** `./scripts/verify-phase.sh` → **`verify-phase.sh: GATE GREEN`** (`connectedDebugAndroidTest` SKIPPED — no device/emulator attached; Konsist `ArchitectureRulesTest`: 9/9 passed). Verbatim tail from `task-45.log`:
  ```text
  BUILD SUCCESSFUL in 7s
  57 actionable tasks: 3 executed, 50 from cache, 4 up-to-date
  Consider enabling configuration cache to speed up this build: https://docs.gradle.org/9.9.4/userguide/configuration_cache_enabling.html
  No device/emulator attached — instrumented tests SKIPPED and recorded as blocked.
  Record the block in PROGRESS.md with device/emulator details; do not silently skip.
  verify-phase.sh: GATE GREEN
  ```
- **3f verifier findings fixed (2026-12-20):**
  - Finding #2: added `"jakarta.inject."` to `hiltImportPrefixes` in `ArchitectureRulesTest.kt`.
  - Finding #3: broadened hardcoded-version regex to cover `debugImplementation`, `coreLibraryDesugaring`, `kapt`, `platform`/`enforcedPlatform`, and any `*Implementation(` call with a 3-segment Maven coordinate.
  - Finding #4: replaced regex comment-stripping in `EncryptedSharedPreferences` rule with string-literal-aware `stripKotlinComments(...)` decomposed into `skipLineComment`, `skipBlockComment`, `copyRawString`, and `copyQuotedString` (handles `"..."`, `"""..."""`, and nested `/* ... */`; clears Detekt `CyclomaticComplexMethod`). `file.imports` check unchanged.
- **Known limitation (3f verifier finding #1, NOT fixed now):**
  - Phase 5 follow-up: extract the current feature's slug from `file.path` and allow `com.livetracker.feature.<ownSlug>.` while forbidding all other `feature.*`/`tracker.*`/`controller.*` imports.
- **Phase 3 status:** **COMPLETE** (`3a`–`3f` all done; uncommitted). **What remains:** Phase 4 (Tracker) — NOT started.

## 2026-12-20 — Phase 3e (`:core:design-system`) complete (NOT committed yet)

- **SDK & Tracker hygiene unblocks:**
  - Verified `android-37.2` installed under `%LOCALAPPDATA%\Android\Sdk\platforms`.
  - Set `COMPILE_SDK_MINOR = 2` in `build-logic/convention/src/main/kotlin/AndroidConfig.kt` and wired `compileSdkMinor` in `AndroidApplicationConventionPlugin.kt` + `AndroidLibraryConventionPlugin.kt` (`TARGET_SDK = 36`, `MIN_SDK = 34`, `compose-bom = "2026.12.00"` untouched).
  - Removed `implementation(project(":feature:placeholder"))` from `app-tracker/build.gradle.kts` so `:app-tracker` no longer transitively depends on `:core:design-system`. (`app-controller` and `:feature:placeholder` untouched.)
- **`:core:design-system` implemented (zero feature screens, zero hardcoded health colors):**
  - Added BOM-managed `compose-ui`, `compose-foundation`, `compose-material3`, `compose-ui-tooling-preview` to `gradle/libs.versions.toml` (no version bumped) and applied `trace.android.compose` + `api(project(":core:domain"))` in `core/design-system/build.gradle.kts`.
  - Added `.editorconfig` with `ktlint_function_naming_ignore_when_annotated_with = Composable` for Compose PascalCase conventions.
  - Theme: `TraceTokens.kt` (Okabe-Ito `#009E73` `ONLINE_LIVE`, `#56B4E9` `Syncing`, `#0072B2` `IDLE_HEALTHY`, `#E69F00` `DEGRADED`, `#D55E00` `OFFLINE_UNKNOWN`, 48dp min touch target, spacing/radii, WCAG 2.1 luminance/contrast helper), `TraceTheme.kt`.
  - **`#0072B2` `IDLE_HEALTHY` stroke + verified WCAG 2.1 non-text contrast:** `1.5.dp` light stroke `#F0F4F8` on dark surfaces / dark map tiles (`#0072B2` vs `#FFFFFF` = **5.19:1**, vs `#F8FAFC` = **4.96:1**, vs `#1C1B1F` = **3.30:1**, vs `#0B1117` = **3.66:1**; `#F0F4F8` stroke vs `#1C1B1F` = **15.50:1**, vs `#0B1117` = **17.17:1**; `#0072B2` fill vs `#F0F4F8` stroke = **4.69:1** — all ≥3:1).
  - Components: `DeviceStateDot.kt` (distinct shape per state + pulsing ring), `TransportSignalBadge.kt`, `SyncingChip.kt`, `LoadingEscalationBanner.kt` (D4 ladder + 5 s resume grace, zero false `OFFLINE_UNKNOWN`), `NamedLoadingSkeleton.kt`, `PostPinLoadingView.kt` (`"Restoring session…"` → `"Loading devices…"`, no pre-PIN fleet state implied).
  - Unit tests: `LoadingEscalationPolicyTest` (6/6 passed), `DeviceStateAndContrastTest` (3/3 passed).
- **Verification (re-run after verifier fixes):** `./scripts/verify-phase.sh` → **`verify-phase.sh: GATE GREEN`** (`connectedDebugAndroidTest` SKIPPED — no device/emulator attached). Verbatim tail from `task-60.log`:
  ```text
  BUILD SUCCESSFUL in 5s
  57 actionable tasks: 3 executed, 50 from cache, 4 up-to-date
  Consider enabling configuration cache to speed up this build: https://docs.gradle.org/9.9.4/userguide/configuration_cache_enabling.html
  No device/emulator attached — instrumented tests SKIPPED and recorded as blocked.
  Record the block in PROGRESS.md with device/emulator details; do not silently skip.
  verify-phase.sh: GATE GREEN
  ```
- **Verifier findings fixed (pre-commit cleanup):**
  - Deleted untracked `hs_err_pid12532.log` and `replay_pid12532.log` from repo root; added `hs_err_pid*.log` and `replay_pid*.log` to `.gitignore`.
  - Added the 3 missing `>= 3.0` contrast assertions in `DeviceStateAndContrastTest.kt` (`#0072B2` vs `#F8FAFC`, `#1C1B1F`, `#0B1117`).
  - Updated `#0072B2` vs `#F0F4F8` rounding `4.68:1` → `4.69:1` in `PROGRESS.md` and `docs/phase-3-shared-core-plan.md`.
  - Marked older `PROGRESS.md` `3e NOT started` line as `*(historical — 3e subsequently completed above)*`.
- **Remaining in Phase 3:** `3f` (Konsist architecture tests only — Spotless dropped). Not committed; `3f` NOT started.

## 2026-12-20 — Phase 3c verifier fixes + Phase 3d (`:core:data-local`) complete (NOT committed yet)

- **3c verifier fixes applied (4 non-blocking findings):**
  1. Split `SupabaseDeviceRepository` out of `SupabaseHealthSnapshotRepository.kt` into its own file `core/data-supabase/src/main/kotlin/com/livetracker/core/datasupabase/repository/SupabaseDeviceRepository.kt` (now **8 repository/client classes across 8 files**, listed explicitly in `docs/phase-3-shared-core-plan.md` §1 `3c`).
  2. `MediaSession` (`:core:domain`): made `deviceId`, `sessionType`, `startedAtIso`, `lastSeenAtIso` nullable; `SupabaseMediaSessionRepository` no longer substitutes `""`, `MediaSessionType.VIDEO`, or `leaseExpires` when RPC omits those fields.
  3. `EnrollmentWindow` (`:core:domain`): made `openedBy` nullable; `SupabaseEnrollmentRepository` returns `null` when `open_enrollment_window` omits `opened_by`.
  4. Removed silent `runCatching { ... }.getOrNull()` in `DataStoreSessionManager` (now logs `SerializationException` / `IllegalArgumentException` with context) and `SupabaseHealthSnapshotRepository` (now logs AND returns `AppResult.Failure(AppError.Validation("forensicsJson", ...))`).
- **3d (`:core:data-local`) implemented (zero Hilt, zero `EncryptedSharedPreferences`):**
  - Catalog additions (`gradle/libs.versions.toml`): `room-runtime`, `room-ktx`, `room-compiler` (KSP), `room-testing`, `datastore` (`1.2.1`). **KSP `2.3.15` + Room `2.8.5` + Kotlin `2.5.0` compiled cleanly** (no version bumps needed).
  - Updated `CameraCache.kt` (`:core:domain`) to Gemini-corrected pinned types (`trackerVersionCode: Long`, `maxHwEncoderInstances: Int?`, `updatedAtEpochMillis: Long`, `syncedAtEpochMillis: Long`, `flash: Boolean`, `startedAtEpochMillis: Long`, `endedAtEpochMillis: Long?`).
  - Room WAL database: `TraceDatabase` (`version = 1`, `exportSchema = true`, `JournalMode.WRITE_AHEAD_LOGGING`), `TraceDatabaseFactory`.
  - Entities & DAOs: `LocationOutboxEntity` / `LocationOutboxDao`, `CameraCapabilitiesCacheEntity` (+ typed `CameraLensDescriptorDto`, `CameraPermissionFlagsDto`), `CameraPrefsCacheEntity`, `CameraSessionMetaCacheEntity` / `CameraCacheDao`. **NO `TrailPointCacheEntity` / `TrailCacheDao` (deferred to `C11` Phase 5).**
  - Crypto & DataStore: `TinkAeadProvider` (Android Keystore + `KeyTemplates.get("AES256_GCM")`), `EncryptedPreviewStore` (`camera_cache/<device_id>/last_preview.enc`, 5-frame LRU, 120 KB cap, 7-day prune, Tink AEAD), `TinkAeadSerializer`, `EncryptedSessionStore` (implements `TokenStore` with `ReplaceFileCorruptionHandler`).
  - Repositories & template: `RoomLocationOutboxRepository`, `RoomCameraCacheRepository`, `src/main/res/xml/trace_backup_rules_hint.xml`.
  - Unit tests: `TinkAeadSerializerTest`, `LocationOutboxModelTest`, `CameraCachePolicyTest`.
- **Verification:** `./scripts/verify-phase.sh` → **`verify-phase.sh: GATE GREEN`** (`connectedDebugAndroidTest` SKIPPED — no device/emulator attached). Verbatim tail from `task-158.log`:
  ```text
  BUILD SUCCESSFUL in 11s
  52 actionable tasks: 17 executed, 31 from cache, 4 up-to-date
  Consider enabling configuration cache to speed up this build: https://docs.gradle.org/9.9.4/userguide/configuration_cache_enabling.html
  No device/emulator attached — instrumented tests SKIPPED and recorded as blocked.
  Record the block in PROGRESS.md with device/emulator details; do not silently skip.
  verify-phase.sh: GATE GREEN
  ```
- **Remaining in Phase 3:** `3e` (`:core:design-system`), `3f` (Konsist only). Not committed; `3e` NOT started. *(historical — `3e` subsequently completed above)*

## 2026-12-20 — Phase 3c (`:core:data-supabase`) complete (NOT committed yet)

- Applied all 5 plan corrections to [docs/phase-3-shared-core-plan.md](file:///c:/Users/ZNS/Music/Live_Tracker/docs/phase-3-shared-core-plan.md):
  1. `3d` `CameraCache` entities updated (`updated_at` + `synced_at`, exact typed columns incl. nullable `max_hw_encoder_instances: Int?`).
  2. §5 item #2 updated to confirm `TrailPointCacheEntity`/`TrailCacheDao` deferred to `C11` (Phase 5).
  3. L90 `HealthSnapshot.kt` → `DeviceHealthSnapshot.kt`.
  4. L367 removed stale Spotless conditional note.
  5. `3e` note added: `#0072B2` (`IDLE_HEALTHY`) needs a thin light/surface stroke on dark map tiles / dark mode (≥3:1 non-text contrast).
- Catalog (`gradle/libs.versions.toml` + root `build.gradle.kts`):
  - Added `kotlin-serialization` plugin (`version.ref = "kotlin"`), `supabase-kt 3.9.0` BOM + `auth-kt`, `postgrest-kt`, `realtime-kt`, `storage-kt`, `functions-kt`, `kotlinx-serialization-json = "1.13.0"`, and `kotlinx-coroutines-test` (`1.10.2` — kept `coroutines = "1.10.2"` without bumping).
- Implemented `:core:data-supabase` (zero Hilt, manual DI ready):
  - `SupabaseConfig` (rejects blank URL/key, non-`https://`, and `sb_secret_` prefix).
  - `SupabaseClientFactory` (THE ONE `createSupabaseClient(...)`; Ktor `OkHttp`; `encodeDefaults = true`; `enableLifecycleCallbacks = !config.isBackgroundProcess`).
  - `SafeSupabaseCall` (maps `401`/`403`/`429`, `IOException`/`HttpRequestException`, Phase 2 `{ ok: false, error_code }`; rethrows `CancellationException`).
  - `auth/DataStoreSessionManager` (adapts `TokenStore`; implements `supabase-kt 3.9.0` `loadSession()` + `loadSessionOrNull()`).
  - `auth/AuthSessionManager` (mutex-serialized refresh at ≥80% JWT age; offline failure → `PAUSED_OFFLINE`, never calls `signOut()`).
  - `realtime/PrivateBroadcastClient` (`fleet:live:<device_id>`, `isPrivate = true`, zero `postgres_changes`).
  - 7 DTO files + 7 repository/client implementations (`SupabaseLeaseRepository`, `SupabaseLocationSyncRepository`, `SupabaseCommandRepository`, `SupabaseEnrollmentRepository`, `SupabaseMediaSessionRepository`, `SupabaseHealthSnapshotRepository`, `SupabaseDeviceRepository`, `SupabaseEphemeralTransferClient` with `45_000_000` B decimal cap).
  - 4 unit tests: `SupabaseConfigTest`, `SafeSupabaseCallTest`, `AuthSessionManagerTest`, `DtoSerializationTest`.
- **Verification:** `./scripts/verify-phase.sh` → **`verify-phase.sh: GATE GREEN`** (`connectedDebugAndroidTest` SKIPPED — no device/emulator attached).
- **Remaining in Phase 3:** `3d` (`:core:data-local`), `3e` (`:core:design-system`), `3f` (Konsist only). Not committed; `3d` NOT started. *(historical — `3d` subsequently completed above)*

## 2026-12-20 — Phase 3a (cleanup) + 3b (`:core:common` + `:core:domain`) complete (NOT committed yet)

- **3a Cleanup:**
  - Updated [docs/database-schema.md](file:///c:/Users/ZNS/Music/Live_Tracker/docs/database-schema.md) to mark `+ 0008` on `user_device_permissions`, `device_commands`, `media_sessions`, `enrollment_windows`, and `enrollment_requests`.
  - Updated [docs/phase-2-backend-plan.md](file:///c:/Users/ZNS/Music/Live_Tracker/docs/phase-2-backend-plan.md) L3 (committed as `8ef4ea1`) and L43 (removed `updated_at` from `device_update_status` tracker grant note).
  - Updated [docs/phase-3-shared-core-plan.md](file:///c:/Users/ZNS/Music/Live_Tracker/docs/phase-3-shared-core-plan.md): applied all §4 decisions, noted `TrailPointCacheEntity`/`TrailCacheDao` deferred from `3d` to `C11` (Phase 5), and **dropped Spotless** in favor of `ktlint-gradle` (`15.0.1`) only (deviation from `constitution.md` §5; `ktlint-gradle` serves the formatter role).
  - Extended `supabase/tests/rls_smoke.sql` with CHECK 7 (verifier finding #4: `media_sessions` trigger auto-stamp + terminal lock + `renew_media_session`) and CHECK 8 (verifier finding #9: enrollment `REJECTED` re-request blocked with `REQUEST_REJECTED_THIS_WINDOW` + revoked device re-enrollment returns `DEVICE_REVOKED`). Re-ran against `zuwvofltmhrbakpvovgv`: **`ALL_RLS_SMOKE_CHECKS_PASSED`**, 0 residual rows.
  - **Stale `features.json` text notes (do NOT edit `"passes"`):**
    - **`B4`:** `"Visible notification on every wake"` is **superseded** — binding decision (§8 #1) is tracker FCM **DATA-ONLY**, zero notifications on tracker.
    - **`D3`:** `"6 h GitHub Actions keep-alive ping"` is **superseded** — keep-alive uses **`cron-job.org`** 6h ping on `GET /rest/v1/keep_alive?select=id&limit=1` (`sb_publishable_` key only).
- **3b Pure Kotlin JVM modules (`:core:common` + `:core:domain`):**
  - Added `kotlinx-coroutines-core` (`1.10.2`) to `gradle/libs.versions.toml` and wired `:core:common` / `:core:domain` unit test deps (`junit`).
  - Created `:core:common`: `AppResult`, `AppError`, `Clock`, `DispatcherProvider`, `BuildInfo` + `AppResultTest`.
  - Created `:core:domain`: 12 model files (`DeviceState`, `Device`, `UserProfile`, `ViewerLease`, `LocationPoint`, `DeviceCommand`, `Enrollment`, `MediaSession`, `HealthSnapshot`, `Geofence`, `AppRelease`, `CameraCache`), 12 repository interfaces, 3 validators/policies (`GeofenceValidator`, `LocationPointValidator`, `WakeCeilingPolicy`), and 4 unit test suites.
  - **Correction check (`MediaSession.kt`):** Verified live Migration 4 (`202612200004_location_geofences_media_updates.sql:332,369`) AND `gemini-phase2-verification.md` §1.13 — `SNAPSHOT` **is** in the frozen `session_type CHECK ('VIDEO','AUDIO','SNAPSHOT')`, so `MediaSessionType` keeps `VIDEO, AUDIO, SNAPSHOT`.
  - **Verification:** `:core:common:test :core:domain:test` passed (`BUILD SUCCESSFUL in 19s`); `./scripts/verify-phase.sh` → **`verify-phase.sh: GATE GREEN`** (`connectedDebugAndroidTest` SKIPPED — no device/emulator attached).
- **Remaining in Phase 3:** `3c` (`:core:data-supabase`), `3d` (`:core:data-local`), `3e` (`:core:design-system`), `3f` (Konsist only). Not committed; `3c` NOT started.

## 2026-12-20 — Phase 2b Migrations 2–8 + Edge Functions deployed (committed as `8ef4ea1`)

- Updated frozen docs (`docs/database-schema.md`, `docs/api-contracts.md`,
  `docs/phase-2-backend-plan.md`) to match `docs/gemini-phase2-verification.md`
  §1–§8 (18 tables, enrollment design, RPC contracts, B4 correction note:
  tracker FCM is DATA-ONLY; `features.json` untouched).
- Pre-checks verified live on `trace` (`zuwvofltmhrbakpvovgv`, `ap-southeast-1`,
  Postgres `17.12.0.010`):
  - `supabase_vault` `0.3.2`: create/read/delete verified.
  - `postgres` role: `has_table_privilege(..., 'auth.users', 'DELETE') = true`.
  - `extensions.run_maintenance_proc()`: executed cleanly; 15 child partitions
    created on `public.location_points`.
- Pushed forward-only migrations (Migration 1 `dd54f8f` untouched):
  - `202612200002_core_identity_devices_enrollment.sql` (profiles, devices w/
    separate `state_seq`/`command_seq`, `user_device_permissions`,
    `controller_installations`, `enrollment_windows`, `enrollment_requests`,
    3 `private.*` helpers, 6 enrollment RPCs).
  - `202612200003_leases_commands_push.sql` (`viewer_leases` FKs/CHECKs/indexes,
    `acquire_or_renew_lease`, `release_lease`, `device_commands` +
    `issue_device_command`, `device_push_tokens` + token/posture RPCs,
    `device_health_snapshots` w/ `forensics jsonb`).
  - `202612200004_location_geofences_media_updates.sql` (`location_points`
    partitioned, `sync_location_batch`, `geofences`, `geofence_device_state`,
    `geofence_events`, `media_sessions`, `app_releases`, `device_update_status`,
    `controller_installations.target_release_id`, `ephemeral-transfers` bucket
    `45_000_000` B, `service_role`-only `get_ephemeral_bucket_bytes()`).
  - `202612200005_rls_policies_indexes.sql` (least-privilege grants, one RLS
    policy per op, `devices.last_*` trigger, owner-only RPCs; **33/33** public
    tables with `relrowsecurity = true`).
  - `202612200006_pg_cron_webhooks.sql` (3 active `pg_cron` jobs: 30s silent
    reaper, daily prune, daily partition maintenance; Vault-authenticated `pg_net`
    triggers on `device_commands` & `geofence_events` INSERT).
  - `202612200007_fix_geofence_events_tracker_select.sql` (fix caught by
    `rls_smoke.sql`: tracker `SELECT` own `geofence_events` for
    `INSERT ... ON CONFLICT DO NOTHING`).
  - `202612200008_verifier_hardening_fixes.sql` (fixes from fresh read-only
    verifier: `sync_location_batch` JSON `null`/`Infinity` guards, full terminal
    `device_commands` immutability, `media_sessions` trigger +
    `renew_media_session`, `user_device_permissions.created_at` lock,
    enrollment `REJECTED`/revoked guards + lock ordering).
- Deployed & redeployed Edge Functions on `zuwvofltmhrbakpvovgv`:
  - `dispatch-fcm` (`--no-verify-jwt`, data-only to trackers, omits
    `collapse_key` on `geofence_events`, errors-only logging; returns `401` on
    unauthenticated call).
  - `create-ephemeral-transfer-url` (JWT on, `45_000_000` B decimal cap,
    numeric `exp` assertion: `download` `600s` / `upload` Supabase fixed
    `7200s`; returns `401` on unauthenticated call).
- Verification:
  - `supabase/tests/rls_smoke.sql`: **`ALL_RLS_SMOKE_CHECKS_PASSED`** (clean
    rollback: 0 residual rows).
  - `verify-phase.sh` Gradle gate: **`GATE GREEN`** (`connectedDebugAndroidTest`
    SKIPPED — no device/emulator attached).
  - `cron.job_run_details`: 30s reaper (`jobid = 1`) verified `succeeded`.
- **PENDING manual Owner actions (never invent values in repo):**
  1. **First-owner bootstrap (PENDING):** after first Google sign-in, manually
     promote Owner via SQL Editor (`UPDATE public.profiles SET role = 'owner'
     WHERE id = '<your-auth-uid>';`).
  2. Insert `fcm_webhook_secret` into Supabase Vault and configure matching
     `FCM_WEBHOOK_SECRET`, `FIREBASE_PROJECT_ID`, and
     `FIREBASE_SERVICE_ACCOUNT_JSON` secrets on `dispatch-fcm`.
  3. Configure `cron-job.org` 6h ping on
     `GET /rest/v1/keep_alive?select=id&limit=1` (`sb_publishable_` key only).
  4. Deferred to C6: Storage API cleanup Edge Function deleting
     `ephemeral-transfers` objects older than 1 hour.
- Committed as `8ef4ea1`. Phase 3 started (`3a` + `3b` done above).

## 2026-12-20 — Phase 2a Migration 1 applied & verified (committed as `dd54f8f`)

- Linked repo to NEW Supabase Free project `trace`:
  - Project ref: `zuwvofltmhrbakpvovgv`
  - Region: `ap-southeast-1` (Singapore)
  - Postgres: `17.12.0.010` (`ACTIVE_HEALTHY`)
  - Existing project `track` (`oitocynxumzpbwmtzkfu`, `ap-northeast-1`) untouched.
- Applied 3 fixes to `docs/phase-2-backend-plan.md` (bearer CHECK lines checked,
  `device_update_status.status` CHECK added, `cron-job.org` replaces
  `.github/workflows/keep-alive.yml`).
- Created & applied `supabase/migrations/202612200001_extensions_and_private_helpers.sql`
  via `supabase db push --linked --yes` (Migrations 2–6 NOT written):
  - `viewer_leases`: 9 exact audit columns + `PRIMARY KEY (controller_id, device_id, lease_type)` + RLS enabled.
  - `keep_alive`: 1 row (`id = 1`), `SELECT (id)` granted to `anon`/`authenticated` only, RLS enabled.
  - Auto-RLS trigger `trg_auto_enable_rls`: verified on scratch table `_rls_trigger_smoke` (`relrowsecurity = true`), then dropped.
  - Extensions: `pg_cron` `1.6.4` (`pg_catalog`), `pg_net` `0.20.4` (`extensions`), `pg_partman` `5.3.1` (`extensions`); PostGIS NOT installed.
  - `private` schema: `anon_usage = false`, `auth_usage = false`.
- Committed as `dd54f8f`. Migrations 2–8 subsequently verified & applied in `8ef4ea1`.

## 2026-12-20 — Phase 2 Backend (plan mode, awaiting plan approval)

- Saved authoritative Gemini audit PDF Part 2 extract verbatim to
  `docs/audit-part2-schema-source.md` (zero paraphrasing, zero added columns).
- Synced `docs/database-schema.md` and `docs/api-contracts.md` strictly to audit
  facts; missing column lists and unspecified RPC/payload shapes marked
  `OPEN QUESTION`.
- Wrote `docs/phase-2-backend-plan.md` covering migrations 0001–0006, 15
  clearly labeled `PROPOSED — NOT audit` column lists, RLS matrix, `pg_cron`
  jobs, 2 Edge Functions (`dispatch-fcm`, `create-ephemeral-transfer-url`),
  verification plan, risks (Free-tier extensions + 1 GB/month Logs Ingest cap),
  and open questions (incl. Free-tier 2-project limit).
- No migration SQL written yet; no Supabase changes made. Next step: user
  approves `docs/phase-2-backend-plan.md` and resolves open questions.

## 2026-12-20 — Phase 1 Foundation (committed as `d9d6270`)

- Implemented Phase 1 empty monorepo skeleton per `docs/phase-1-foundation-plan.md`:
  - `build-logic/` included build with 5 convention plugins (`trace.android.application`,
    `trace.android.library`, `trace.jvm.library`, `trace.android.compose`, `trace.hilt`).
  - `app-tracker` (`com.livetracker.tracker`) + `app-controller` (`com.livetracker.controller`)
    with `minSdk = 34`, `targetSdk = 36`, `compileSdk = 37`, and `arm64-v8a` ABI split.
  - Core modules: `:core:common`, `:core:domain` (pure Kotlin JVM), `:core:data-supabase`,
    `:core:data-local`, `:core:design-system`, `:core:navigation` (Android libraries).
  - Single placeholder feature module: `:feature:placeholder` (depends on `:core:*` only).
  - `gradle.properties` with `-XX:+UseParallelGC`.
  - Gradle `9.9.4` wrapper bootstrapped from `services.gradle.org`.
  - `detekt` + `ktlint` wired via `build-logic/` and enabled in `scripts/verify-phase.sh`.
    Spotless + Konsist deferred to Phase 3; `verification-metadata.xml` deferred to Phase 7.
  - `connectedDebugAndroidTest`: SKIPPED (no device/emulator attached; empty Phase 1 skeleton).
- Resolved catalog versions in `gradle/libs.versions.toml` (catalog-only — no library deps
  wired into Phase 1 empty modules):
  - `gradle = "9.9.4"`, `agp = "9.5.0"`, `kotlin = "2.5.0"`, `ksp = "2.3.15"`
  - `supabase-kt = "3.9.0"`, `room = "2.8.5"`, `datastore = "1.2.1"`
  - `compose-bom = "2026.12.00"`, `hilt = "2.61"`, `ktor = "3.6.3"`, `tink = "1.24.0"`
  - `maplibre = "13.8.0"` (locked `android-sdk-opengl` variant)
  - `junit = "4.13.2"`, `detekt = "2.0.0-alpha.8"` (`dev.detekt`, Kotlin 2.5.0 compatible),
    `ktlint-gradle = "15.0.1"`, `konsist = "0.18.1"` (latest stable pre-1.0)
- Build order per `docs/constitution.md` §8: Phase 1 Foundation → Phase 2 Backend →
  Phase 3 Shared core → Phase 4 Tracker → Phase 5 Controller.

## 2026-12-20 — Phase 0 pack prepared (committed as `785ea9e`, docs + skeleton only)

- Phase 0 starter pack built from `final-plan.md` (approved 2026-12-20 00:46)
  + build-workflow research (Spec-Kit structure + GSD fresh-context +
  Anthropic harness, hand-rolled for Antigravity).
- Pack contents: AGENTS.md, GEMINI.md, docs/ (constitution, PRD with FR-1…,
  technical design, architecture + reuse registry, SQL-first schema,
  API contracts, UI/UX), docs/adr/ (6 ADRs), docs/features/ (31 specs:
  B1–B15, C1–C11, D1–D5), features.json (31 features, all `"passes": false`),
  prompts/ (00–06), skeleton Gradle files, init.sh, scripts/verify-phase.sh.
- Plan status: D4/D5 diff arrived 2026-12-20 ~10:09 and is merged into
  `final-plan.md`, `docs/features/D4-loading-screens.md`, and
  `docs/features/D5-camera-cache.md`. Building: 0% feature code (Phase 1
  foundation only).
- Phase 0 open questions (deferred to Phase 2): exact table/column names beyond
  `viewer_leases` and `app_releases` (take from Gemini audit PDF Part 2);
  exact realtime payload shapes; the 4 FCM collapse-key names; headless
  tracker → fleet binding mechanics beyond the locked enrollment design.
- Historical note: Phase 1 was subsequently verified and committed as `d9d6270`.
