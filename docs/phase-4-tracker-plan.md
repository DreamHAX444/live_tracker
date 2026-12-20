# Phase 4 — Tracker App Implementation Plan (`B1`–`B15`)

**Status:** PLAN ONLY — awaiting approval. No implementation code written, no `features.json` flags flipped, no commit/push.  
**Authoritative source:** [final-plan.md](file:///c:/Users/ZNS/Music/Live_Tracker/docs/final-plan.md) (binding; overrides any conflicting text in `docs/features/B*.md`, `features.json`, or Gemini's audit PDF).  
**Per-feature specs:** `docs/features/B1-wake-up-bg.md` through `B15-update-system-tracker.md`.  
**Baseline:** `HEAD` at `57e194e` (`Phase 3f: Konsist architecture tests + CHECK 7 hardening; Phase 3 complete`). `./init.sh && ./scripts/verify-phase.sh` → **`GATE GREEN`** (`connectedDebugAndroidTest` skipped — no device/emulator attached).

---

## 1. Binding Decisions & Conflict Resolutions

These decisions from [final-plan.md](file:///c:/Users/ZNS/Music/Live_Tracker/docs/final-plan.md) are **binding** and are not re-decided here:

1. **No 60 s sleep heartbeat.** Sleep uses FLP hardware batching + WorkManager check-ins every 15–30 min. A 30 s heartbeat runs **only** while `AWAKE_LIVE`.
2. **Lease-backed wake.** Opening a controller on a tracker acquires a renewable 60 s viewer lease (`viewer_leases`); when all controllers close, the tracker auto-sleeps. Owner may hold a 15-min Keep Awake hold. Tracker enforces an independent 15-min local hard wake-ceiling (`WakeCeilingPolicy`).
3. **Headless tracker — NO account system, NO pairing, NO UI.** Once installed and permissions are granted, the tracker connects immediately and starts working. Zero login screen, zero pairing code, zero setup wizard UI, zero navigation graph. Only the controller has accounts (Google Sign-In via Credential Manager; exactly two roles: `owner` and `user`).
4. **ZERO notifications on the tracker.** Silent FGS, `POST_NOTIFICATIONS` **not** granted/requested.
   - **Superseded spec text (resolved in favor of `final-plan.md`):**
     - `B4-fcm-wake.md` / `features.json` B4 ("Visible notification on every wake") → **superseded**: `dispatch-fcm` sends **data-only** FCM HTTP v1 messages to trackers; zero notification posted.
     - `B5-oem-whitelist.md` ("Survival Wizard" UI) → **headless note**: tracker has no UI; B5 delivers a programmatic OEM-posture detector + documentation checklist (surfaces device identity/OS/version metadata via `update_device_posture`, and OEM checklist flags via `device_health_snapshots.forensics` `jsonb`, to `C9` diagnostics).
     - `B14-location-detect-on.md` ("Stock phones: high-priority notification → tap → system Location dialog") → **superseded on zero-notification constraint**: silent location-on works on rooted Pixel 6 Pro (`su -c cmd location set-location-enabled true`) or Device Owner. On stock unrooted phones, the tracker reports `location_enabled = false` to the controller (which displays banner + cross icon + map marker) without posting a tracker notification.
5. **STUN-only WebRTC (free).** No paid TURN/SFU. Max 2 concurrent video viewers (`480p`) / 4 audio-only. Encrypted JPEG snapshot fallback on symmetric CGNAT **only** when `wiu_bg_capable == true` (D5).
6. **Totally free.** Zero paid tiers, zero commercial SDKs, zero API keys requiring billing.
7. **Architecture constraints (enforced by Konsist `ArchitectureRulesTest`):**
   - `:app-tracker` has **zero** `:core:design-system`, `:feature:*`, Compose, or Hilt dependencies.
   - Manual DI only in `:bg`.
   - Only `SupabaseClientFactory.kt` in `:core:data-supabase` calls `createSupabaseClient(...)`.
   - Pure Kotlin `:core:common` and `:core:domain` never import `android.*`, `androidx.*`, `io.github.jan.supabase.*`, `dagger.hilt.*`, or `jakarta.inject.*`.
   - No `EncryptedSharedPreferences`; no empty `catch` blocks; no hardcoded Maven versions in module `build.gradle.kts` files.

---

## 2. OPEN Design Question (Must Be Resolved Before B1 Implementation)

> **OPEN — Headless tracker → owner's fleet binding on first launch.**  
> `final-plan.md` locks: tracker has **no account system, no pairing flow, and no UI**. Existing Phase 2 backend (`202612200002_core_identity_devices_enrollment.sql`) implements anonymous-auth enrollment RPCs (`open_enrollment_window`, `request_device_enrollment`, `approve_enrollment_request`).  
> **Unresolved question:** How does a freshly installed headless tracker bind itself to the owner's fleet on first launch (e.g., auto-registration via anonymous auth + owner claims it from the controller Users page) without violating the "no pairing flow" decision or exposing an open auto-claim endpoint?  
> **Decision gate:** Must be resolved and (if RPCs/RLS change) updated in `docs/api-contracts.md` / `supabase/migrations/` **before implementing B1**. This plan does **not** invent a binding mechanism.

---

## 3. Plan Addition (NEW): Install-Time Permission Checklist

**Recorded as a new requirement (not in original Phase 0 specs):**

- **B7 heartbeat** must carry the full permission-flag set for the tracker's **8 required permissions** so that **C9 diagnostics (Phase 5)** can display a per-device install-time permission checklist in the controller after install.
- **Included (exactly 8 flags):**
  1. `accurate_location_granted` (`ACCESS_FINE_LOCATION`)
  2. `bg_location_granted` (`ACCESS_BACKGROUND_LOCATION`) — already a dedicated column on `device_health_snapshots` and `devices`
  3. `camera_granted` (`CAMERA`)
  4. `mic_granted` (`RECORD_AUDIO`)
  5. `battery_opt_exempt` (`PowerManager.isIgnoringBatteryOptimizations`)
  6. `exact_alarm_granted` (`AlarmManager.canScheduleExactAlarms`)
  7. `install_packages_granted` (`PackageManager.canRequestPackageInstalls`)
  8. `all_files_access_granted` (`Environment.isExternalStorageManager`)
- **Explicitly EXCLUDED (must never be requested or added to the manifest):**
  - `POST_NOTIFICATIONS` (zero notifications on tracker)
  - SMS (`READ_SMS` / `SEND_SMS` / `RECEIVE_SMS`)
  - Contacts (`READ_CONTACTS` / `WRITE_CONTACTS`)
  - Call log (`READ_CALL_LOG` / `WRITE_CALL_LOG`)
  - Bluetooth (`BLUETOOTH*`)
  - Body sensors (`BODY_SENSORS*`)
- **Schema note (decision needed before B7 implementation):**
  - Option A (zero migration): keep `bg_location_granted` in its dedicated column and send all 8 flags inside `device_health_snapshots.forensics` (`jsonb`) under a typed key (e.g., `permissions`).
  - Option B (forward migration): add dedicated boolean columns on `device_health_snapshots` / `devices` (mirroring `bg_location_granted`) before `C9` reads them.
  - Default recommendation for Phase 4 planning: Option A (avoids mutating frozen Phase 2 schema until `C9` spec confirms column layout).

---

## 4. Existing Phase 3 Code Reused (Exact Paths)

All Phase 4 sub-phases reuse these already-built, verified pieces — **do not rebuild**:

| Capability | Existing file / class |
|---|---|
| Result / error / clock / dispatchers | `:core:common` (`AppResult`, `AppError`, `Clock`, `DispatcherProvider`, `BuildInfo`) |
| Domain models | `:core:domain/model/` (`DeviceState.kt`, `Device.kt`, `ViewerLease.kt`, `LocationPoint.kt`, `DeviceCommand.kt`, `DeviceHealthSnapshot.kt`, `AppRelease.kt`, `CameraCache.kt`, `Enrollment.kt`, `MediaSession.kt`) |
| Wake ceiling validator | `:core:domain/validation/WakeCeilingPolicy.kt` |
| Location validator | `:core:domain/validation/LocationPointValidator.kt` |
| Single `SupabaseClient` | `:core:data-supabase/SupabaseClientFactory.kt`, `SupabaseConfig.kt`, `SafeSupabaseCall.kt` |
| Auth & token refresh | `:core:data-supabase/auth/AuthSessionManager.kt`, `DataStoreSessionManager.kt` |
| Private Broadcast (`fleet:live:<device_id>`) | `:core:data-supabase/realtime/PrivateBroadcastClient.kt` |
| Supabase repositories | `SupabaseLeaseRepository`, `SupabaseLocationSyncRepository`, `SupabaseCommandRepository`, `SupabaseEnrollmentRepository`, `SupabaseMediaSessionRepository`, `SupabaseHealthSnapshotRepository`, `SupabaseDeviceRepository`, `SupabaseEphemeralTransferClient` |
| Encrypted session storage | `:core:data-local/datastore/EncryptedSessionStore.kt`, `TinkAeadSerializer.kt`, `crypto/TinkAeadProvider.kt` |
| Room WAL + Outbox | `:core:data-local/db/TraceDatabase.kt`, `TraceDatabaseFactory`, `dao/LocationOutboxDao.kt`, `repository/RoomLocationOutboxRepository.kt` |
| Backup exclusion template | `:core:data-local/src/main/res/xml/trace_backup_rules_hint.xml` |

---

## 5. Sub-Phase Dependency Order & Justification

```text
4a (Foundation: B8, B1, B6, B9)
   └──► 4b (Location, Live Send & Outbox: B12, B3, B2, B14)
           └──► 4c (Wake, Telemetry, Boot & Kill Survival: B7, B4, B10, B5, B11)
                   └──► 4d (Media Capture & Self-Update: B13, B15)
```

- **4a first** because `B8` (auth refresh in `:bg`) and `B1` (`:bg` process + manual DI graph) underpin every receiver, worker, and network call; `B6` (3-state machine + monotonic `state_seq`) governs `B3`, `B4`, `B7`, `B9`, and `B13`; `B9` (`PermissionChecker` + FGS gating) must exist before starting any location FGS (`B3`) or boot receiver (`B10`).
- **4b second** because `B12` (transactional outbox sync) must exist before `B2` enqueues deduped points; `B3` (3-tier FLP) produces fixes for `B2` (adaptive Private Broadcast + spatio-temporal dedupe); `B14` reuses `B9`'s `PermissionChecker` for location-off detection and root/DO recovery.
- **4c third** because `B7` (heartbeat + NEW 8-permission checklist) aggregates `B6` (`state_seq`), `B12` (outbox depth), and `B14` (location state); `B4` (FCM HTTP v1 data-only wake + 15-min WorkManager fallback) depends on `B1`, `B6`, `B8`; `B10` (boot/update/force-stop) depends on `B1`, `B9`; `B5` (OEM posture) and `B11` (10-vector survival matrix) validate the integrated `:bg` lifecycle.
- **4d last** because `B13` (Camera2 fan-out, max 2 video / 4 audio, STUN-only WebRTC, D2 teardown) depends on `B6` (`MEDIA_ACTIVE`), `B9` (`PermissionChecker` + Android 17 audio hardening), and `B1`; `B15` (signed GitHub Releases self-update, 3-tier install) is standalone in `:bg` (no `4b`/`4c` blocker — depends only on `4a`'s `B1`/`B8`, so it could start before `4d` if desired) and integrates with Controller `C8` in Phase 5.

**Catalog dependencies to add during implementation (in `gradle/libs.versions.toml` only — NOT edited now):**
- `4b`: `play-services-location` (FLP), `androidx.work:work-runtime-ktx`
- `4c`: `firebase-messaging` (FCM HTTP v1 client token/receiver)
- `4d`: WebRTC Android library (free, STUN-only; verify 16 KB ELF alignment before pinning)

---

## 6. Sub-Phase Details

### Sub-Phase 4a — Foundation (`B8`, `B1`, `B6`, `B9`)

- **Features:** `B8` (token refresh in `:bg`), `B1` (wake-up & `:bg` process), `B6` (3-state machine), `B9` (FGS types & `PermissionChecker`).
- **Modules / files:**
  - `core/domain/src/main/kotlin/com/livetracker/core/domain/statemachine/TrackerStateMachine.kt` (NEW — pure Kotlin, 3 states `SLEEP_STANDBY` / `AWAKE_LIVE` / `MEDIA_ACTIVE`, monotonic `state_seq` fencing, `WakeCeilingPolicy` integration)
  - `core/domain/src/test/.../TrackerStateMachineTest.kt` (NEW)
  - `app-tracker/src/main/AndroidManifest.xml` (MODIFY — declare `:bg` process on all services/receivers, **zero** `POST_NOTIFICATIONS`, **zero** excluded permissions, `backup_rules.xml` & `data_extraction_rules.xml` excluding Tink DataStore + Room camera cache)
  - `app-tracker/src/main/res/xml/backup_rules.xml`, `data_extraction_rules.xml` (NEW — mirror `:core:data-local`'s `trace_backup_rules_hint.xml`)
  - `app-tracker/src/main/kotlin/com/livetracker/tracker/TrackerApplication.kt` (NEW — branches on process name; no UI init in `:bg`)
  - `app-tracker/src/main/kotlin/com/livetracker/tracker/bg/BgGraph.kt` (NEW — manual DI wiring `SupabaseClientFactory.create(SupabaseConfig(..., isBackgroundProcess = true), sessionStore)`, `EncryptedSessionStore`, `AuthSessionManager`, `TraceDatabaseFactory`, `TrackerStateMachine`)
  - `app-tracker/src/main/kotlin/com/livetracker/tracker/bg/PermissionChecker.kt` (NEW — evaluates all 8 required permissions + `LocationManagerCompat.isLocationEnabled()`; zero notification permission check)
  - `app-tracker/src/main/kotlin/com/livetracker/tracker/bg/FgsController.kt` (NEW — zero FGS in `SLEEP_STANDBY`; starts location FGS **only** in `AWAKE_LIVE` after `PermissionChecker` passes; enforces API 34/35 `BOOT_COMPLETED` FGS bans and Android 17 audio hardening)
- **Acceptance criteria:**
  - `enableLifecycleCallbacks = false` in `:bg` only; Mutex-serialized refresh at ≥80% JWT age (~48 min); offline refresh failure pauses sync, never signs out (`B8`).
  - Tink DataStore excluded from both `backup_rules.xml` and `data_extraction_rules.xml` (`B8`).
  - All background receivers/services bound to `:bg`; `Application.onCreate` branches on process name; no UI init in `:bg` (`B1`).
  - Headless tracker posts zero notifications (`B1`).
  - `TrackerStateMachine` exposes only `SLEEP_STANDBY` / `AWAKE_LIVE` / `MEDIA_ACTIVE`, rejects and logs out-of-order `state_seq`, enforces 15-min local hard wake-ceiling, contains zero 60 s sleep heartbeat (`B6`).
  - Zero FGS listed in `SLEEP_STANDBY`; exactly one location FGS in `AWAKE_LIVE` after `PermissionChecker` passes (`B9`).
- **Verification:**
  - Unit tests: `TrackerStateMachineTest`, existing `AuthSessionManagerTest`, `SupabaseConfigTest`, `WakeCeilingPolicyTest`, `ArchitectureRulesTest` (Konsist verifies zero Hilt/Compose/design-system in `:app-tracker`).
  - Gate: `./scripts/verify-phase.sh`.
  - Device checks (Pixel 6 Pro): kill UI process → verify `:bg` stays alive with zero UI init; `adb shell dumpsys activity services com.livetracker.tracker` verifies zero FGS in sleep and 1 location FGS in awake; verify zero notifications posted.

---

### Sub-Phase 4b — Location, Live Send & Outbox (`B12`, `B3`, `B2`, `B14`)

- **Features:** `B12` (outbox & sync), `B3` (3-tier FLP location engine), `B2` (live-send rule & dedupe), `B14` (location detect + silent location-on).
- **Modules / files:**
  - `core/domain/src/main/kotlin/com/livetracker/core/domain/location/LocationDeduplicator.kt` (NEW — pure Kotlin spatio-temporal dedupe: ≥20 m / ≥15° / ≥15 min before outbox)
  - `core/domain/src/test/.../LocationDeduplicatorTest.kt` (NEW)
  - `app-tracker/src/main/kotlin/com/livetracker/tracker/bg/location/FlpLocationEngine.kt` (NEW — **the single** FLP wrapper in the repo: Sleep Standby balanced/10 min sample/30–60 min batch via `PendingIntent`, Awake Live high-accuracy/3 s or 15 s, One-Shot Probe)
  - `app-tracker/src/main/kotlin/com/livetracker/tracker/bg/location/LiveLocationBroadcaster.kt` (NEW — reuses `PrivateBroadcastClient` on `fleet:live:<device_id>`, `persist = false`, adaptive 3 s / 15 s / 60 s)
  - `app-tracker/src/main/kotlin/com/livetracker/tracker/bg/location/OutboxSyncWorker.kt` (NEW — WorkManager worker draining `RoomLocationOutboxRepository` in 50-row batches via `SupabaseLocationSyncRepository.syncBatch`, `ON CONFLICT (device_id, recorded_at, seq) DO NOTHING`)
  - `app-tracker/src/main/kotlin/com/livetracker/tracker/bg/location/LocationAvailabilityMonitor.kt` (NEW — reuses `PermissionChecker` (B9) + `LocationManagerCompat.isLocationEnabled()` + FLP `LocationAvailability`; silent `su -c cmd location set-location-enabled true` ONLY on rooted Pixel 6 Pro or Device Owner; reports `location_enabled = false` on stock phones with **zero** tracker notification)
- **Acceptance criteria:**
  - All location points pass `LocationDeduplicator` (≥20 m / ≥15° / ≥15 min) **before** `RoomLocationOutboxRepository` (`B2`).
  - Live send uses `PrivateBroadcastClient` (`fleet:live:<device_id>`, `persist = false`) with zero pairing dependency (`B2`).
  - FLP tier switches strictly follow `TrackerStateMachine` (`B3`).
  - Offline → move → online: 50-row idempotent batches deliver every point once, in order (`B12`).
  - Standing still 15 min produces zero duplicate uploads (`B2`).
  - Silent location-on executes only on root/Device Owner; stock phones never attempt silent toggle or post a tracker notification (`B14`).
- **Verification:**
  - Unit tests: `LocationDeduplicatorTest`, `LocationPointValidatorTest`, `LocationOutboxModelTest`.
  - Gate: `./scripts/verify-phase.sh`.
  - Device checks (Pixel 6 Pro): airplane mode → move → reconnect → verify Supabase `location_points` has exact ordered rows with zero dupes; toggle Location off → verify `location_enabled = false` reported and root silent-on restores it.

---

### Sub-Phase 4c — Wake, Telemetry, Boot Recovery & Kill-Path Survival (`B7`, `B4`, `B10`, `B5`, `B11`)

- **Features:** `B7` (heartbeat telemetry + **NEW 8-permission checklist**), `B4` (FCM HTTP v1 data-only wake), `B10` (boot & force-stop recovery), `B5` (OEM whitelist/posture metadata), `B11` (10-vector kill-path survival matrix).
- **Modules / files:**
  - `core/domain/src/main/kotlin/com/livetracker/core/domain/model/TrackerPermissionPosture.kt` (NEW — typed 8-flag permission checklist model matching §3; **no** notification/SMS/contacts/call-log/BT/body-sensor fields)
  - `app-tracker/src/main/kotlin/com/livetracker/tracker/bg/telemetry/HeartbeatScheduler.kt` (NEW — 30 s loop **only** in `AWAKE_LIVE`; 15–30 min WorkManager check-in in `SLEEP_STANDBY`; zero 60 s sleep heartbeat; builds `DeviceHealthSnapshot` via `SupabaseHealthSnapshotRepository` with bearer, signal 0–4 + dBm, battery, charging, `location_enabled`, `bg_location_granted`, `state_seq`, `fcm_deprioritized`, outbox depth from `RoomLocationOutboxRepository`, and full 8-flag `TrackerPermissionPosture` in `forensics` JSON (subject to §3 Option A/B schema decision before B7 starts))
  - `app-tracker/src/main/kotlin/com/livetracker/tracker/bg/fcm/TraceFirebaseMessagingService.kt` (NEW — `:bg` process, **data-only** FCM HTTP v1 handler, zero notification posted, logs `priority` vs `originalPriority` downgrades, 4 collapse keys `wake`/`media`/`probe`/`cmd`, monthly token refresh via `register_device_push_token`, 15-min WorkManager fallback check-in)
  - `app-tracker/src/main/kotlin/com/livetracker/tracker/bg/boot/BootRecoveryReceiver.kt` (NEW — `:bg` process, `LOCKED_BOOT_COMPLETED` using DE markers only + `BOOT_COMPLETED` + `MY_PACKAGE_REPLACED`, distinguishes reboot vs force-stop via `wasForceStopped()`, idempotent re-registration, **never** starts banned FGS from boot)
  - `app-tracker/src/main/kotlin/com/livetracker/tracker/bg/oem/OemPostureDetector.kt` (NEW — manufacturer-aware posture metadata for Infinix/XOS [Phone Master, Battery Lab, Freezer, Sleep Mode Optimization; XHide/Freezer out of scope], Xiaomi [autostart + No restrictions + recents lock + OTA-reset alert], Samsung [Never Sleeping Apps, ~3 d / ~16 d sleep]; sends device identity/OS/version metadata via `update_device_posture` and OEM checklist flags via `device_health_snapshots.forensics` `jsonb` — headless, no wizard UI)
  - `app-tracker/src/main/kotlin/com/livetracker/tracker/bg/forensics/ExitReasonCollector.kt` (NEW — collects `ApplicationExitInfo` incl. `MemoryLimiter:AnonSwap`, LMK, force-stop flag for `B11` / `C9`)
  - `scripts/drills/tracker-survival-drills.sh` (NEW — scripted ADB drills for Doze, force-stop, Restricted bucket, Data Saver, network handoff, FGS check)
- **Acceptance criteria:**
  - Heartbeat runs at 30 s **only** in `AWAKE_LIVE` and 15–30 min in `SLEEP_STANDBY`; carries all 8 permission flags (`B7` + new checklist requirement).
  - FCM wake is HTTP v1 data-only with zero notifications, logs priority downgrades, handles 4 collapse keys, refreshes token monthly, and falls back to 15-min WorkManager (`B4`).
  - Reboot reconnects without user action; `MY_PACKAGE_REPLACED` re-registers cleanly; `wasForceStopped()` recorded in forensics; zero banned FGS launched from boot (`B10`).
  - 10-vector survival matrix documented and exercised via ADB drills; overnight soak confirms no forever-awake tracker (`B11`).
  - OEM posture covers Infinix/XOS, Xiaomi, Samsung without UI (`B5`).
- **Verification:**
  - Unit tests: `TrackerPermissionPostureTest` (asserts exactly 8 flags and zero excluded permissions), `HeartbeatPolicyTest`, `OemPostureDetectorTest`, `BootRecoveryPolicyTest`.
  - Gate: `./scripts/verify-phase.sh`.
  - Device checks (Pixel 6 Pro): `scripts/drills/tracker-survival-drills.sh` (Doze idle, reboot, `am force-stop`, `adb shell am set-standby-bucket`, airplane handoff); verify `device_health_snapshots` row arrives with all 8 permission flags and server-stamped `received_at`.

---

### Sub-Phase 4d — Media Capture & Self-Update (`B13`, `B15`)

- **Features:** `B13` (Camera2 fan-out, STUN-only WebRTC, D2 teardown), `B15` (signed GitHub Releases self-update).
- **Modules / files:**
  - `app-tracker/src/main/kotlin/com/livetracker/tracker/bg/media/SharedMediaCapturer.kt` (NEW — single shared Camera2 `VideoTrack` / `AudioTrack` fanned out to per-viewer `PeerConnection`s; caps at **2 video @480p / 4 audio**, returns typed error `MEDIA_VIDEO_LIMIT_REACHED` / `MEDIA_AUDIO_LIMIT_REACHED` on excess; checks `wiu_bg_capable` before background capture or snapshot fallback)
  - `app-tracker/src/main/kotlin/com/livetracker/tracker/bg/media/MediaTeardownCoordinator.kt` (NEW — D2 `NonCancellable` sequential teardown: capturer → audio → tracks → `PeerConnection` → `EglBase` → `AudioManager` → `stopForeground`; reuses `SupabaseMediaSessionRepository` + `SupabaseLeaseRepository` 15 s media lease)
  - `app-tracker/src/main/kotlin/com/livetracker/tracker/bg/media/SnapshotFallbackUploader.kt` (NEW — encrypted AES-256-GCM JPEG ≤120 KB via `SupabaseEphemeralTransferClient` **only** when `wiu_bg_capable == true`)
  - `core/domain/src/main/kotlin/com/livetracker/core/domain/update/ReleaseVerifier.kt` (NEW — pure Kotlin SHA-256 + signing-cert digest verification logic, **shared with Phase 5 `C8`**)
  - `app-tracker/src/main/kotlin/com/livetracker/tracker/bg/update/TrackerUpdateManager.kt` (NEW — downloads APK from free GitHub Releases ≤2 GB, validates `app_releases` manifest + SHA-256 + signing cert via `ReleaseVerifier`, 3-tier install: silent self-update Android 12–17 / `STATUS_PENDING_USER_ACTION` fallback / rooted `pm install -r`, reports status to `device_update_status`)
- **Acceptance criteria:**
  - Single capture session shared across viewers; 3rd video / 5th audio viewer refused with typed error (`B13`).
  - `NonCancellable` sequential teardown executes cleanly on explicit close, 15 s lease expiry, or ICE timeout (`B13` / D2).
  - Snapshot fallback refuses background Camera2 capture when `wiu_bg_capable == false` (`B13` / D5).
  - Tampered APK (bad SHA-256 or wrong signing cert) is rejected before install; valid test release updates tracker and reports new `versionCode` (`B15`).
  - 16 KB ELF alignment check passes on any added native libraries (WebRTC).
- **Verification:**
  - Unit tests: `ReleaseVerifierTest` (valid vs tampered SHA-256/cert), `MediaFanoutCapTest` (2 video / 4 audio limits + `wiu_bg_capable` gate), `MediaTeardownOrderTest`.
  - Gate: `./scripts/verify-phase.sh` + 16 KB ELF check on APK native libs.
  - Device checks (Pixel 6 Pro): 2 concurrent video streams + 3rd refused; verify camera/mic privacy dot clears after teardown; test update with valid and tampered APK.

---

## 7. `features.json` Rule

- **Do NOT flip any `"passes": true`** during Phase 4 planning or standalone unit-test passes.
- Flipping `B1`–`B15` to `"passes": true` happens **only** after Phase 4/5 integration, real-device verification on Pixel 6 Pro, and a fresh read-only verifier (`prompts/03-verify.md`) PASS.
- Note: stale text in `features.json` for `B4` ("Visible notification on every wake") remains superseded by `final-plan.md` (§1 above).
