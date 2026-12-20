# Phase 5 — Controller App Implementation Plan (`C1`–`C11`)

**Status:** PLAN ONLY — awaiting approval. No implementation code written, no `features.json` flags flipped, no commit/push.  
**Authoritative source:** [final-plan.md](file:///c:/Users/ZNS/Music/Live_Tracker/docs/final-plan.md) (binding; overrides any conflicting text in `docs/features/C*.md`, `features.json`, or audit notes).  
**Per-feature specs:** `docs/features/C1-controller-ui-ux.md` through `docs/features/C11-trail.md`.  
**Enrollment contract:** [phase-4-tracker-plan.md §2.7](file:///c:/Users/ZNS/Music/Live_Tracker/docs/phase-4-tracker-plan.md#L116-L119) (owner-only read/approve/reject for headless trackers).  
**Baseline:** `HEAD` at `ed940ba` (`Phase 4d: media capture & self-update (B13, B15)`), working tree clean.  
**Attached device:** `1A031FDEE00329` (`Pixel_6_Pro`, `product:raven`).

---

## 1. Binding Rules & Decisions (Never Break)

1. **Stock Android only — NO root anywhere.** Controller code must never invoke `su`, root APIs, or privileged system hacks.
2. **Google Sign-In only; exactly two roles (`owner` and `user`).** Credential Manager only; zero email/password login, zero `admin` role, zero role checks from `user_metadata`. Roles are enforced in Postgres RLS (`profiles.role`) and triggers.
3. **PIN in the controller; all settings inside User Details.** Argon2id or PBKDF2-HMAC-SHA256 (600k iterations) + salt + Android Keystore pepper + progressive lockout. 3-dot drawer → Users → User Details holds **all** settings.
4. **No fleet-data prefetch before PIN.** Before PIN/biometric unlock, only non-PII warmup runs (MapLibre engine, blank tiles, JWT refresh). All fleet queries, Realtime subscriptions, and Room fleet reads are gated behind unlock. `FLAG_SECURE` masks Recents on the lock screen.
5. **STUN-only WebRTC (free) — max 2 concurrent video viewers at 480p / 4 audio-only.** Zero paid TURN/SFU. Encrypted periodic JPEG snapshot fallback when double-symmetric CGNAT blocks video (8–25% of mobile sessions).
6. **Heartbeat & wake policy.** 30 s heartbeat only while tracker is `AWAKE_LIVE`; 15–30 min WorkManager check-ins while asleep. Zero 60 s sleep heartbeat.
7. **Lease-backed wake.** Opening a tracker in the controller acquires a renewable 60 s viewer lease (`viewer_leases`, server `now()` only, 20 s renew / 60 s TTL / 10 s debounced `onStop` release). Closing all controllers lets the tracker auto-sleep.
8. **Totally free.** Zero paid tiers, zero commercial SDKs, zero billed API keys. MapLibre Native (`android-sdk-opengl` `13.8.0` locked) + OpenFreeMap/VersaTiles.
9. **30-day retention, no permanent archive.** `pg_partman` daily partitions dropped after 30 days; controller Room past-day trail cache reduces egress.
10. **Architecture constraints (enforced by Konsist `ArchitectureRulesTest`):**
    - Only `SupabaseClientFactory.kt` in `:core:data-supabase` calls `createSupabaseClient(...)`.
    - Pure Kotlin `:core:common` and `:core:domain` never import `android.*`, `androidx.*`, `io.github.jan.supabase.*`, `dagger.hilt.*`, or `jakarta.inject.*`.
    - `feature/*` depends on `:core:*` only and never imports another `feature/*` or `app-*`.
    - Hilt allowed in Controller UI / `app-controller` only (never in `:core:data-supabase`, `:core:data-local`, or `:app-tracker`).
    - No `EncryptedSharedPreferences`; no empty `catch` blocks; no hardcoded Maven versions in module `build.gradle.kts` files.
    - **Carried 3f follow-up (`PROGRESS.md` L42):** update `ArchitectureRulesTest.kt` in `5a` to extract a feature module's slug from `file.path` and allow `com.livetracker.feature.<ownSlug>.` while forbidding all other `feature.*` / `tracker.*` / `controller.*` imports.

---

## 2. Known Blockers & Manual Owner Items (Do Not Invent or Hardcode)

| # | Item | Current Status | Required Handling in Phase 5 |
|---|---|---|---|
| 1 | **FCM live delivery** | **BLOCKED (secrets/config missing):** `fcm_webhook_secret` is not set in Supabase Vault; `FCM_WEBHOOK_SECRET`, `FIREBASE_PROJECT_ID`, and `FIREBASE_SERVICE_ACCOUNT_JSON` are not set on `dispatch-fcm`; `google-services.json` is not in the repo. | Implement token registration/handling against the existing repository/RPC interfaces. Do **not** invent, stub, or commit secrets or `google-services.json`. Record live FCM push delivery as blocked until the owner provisions those values. |
| 2 | **WebRTC Maven coordinate** | **BLOCKED (unpinned):** no WebRTC Maven coordinate is pinned in `gradle/libs.versions.toml`; tracker side (`app-tracker/src/main/kotlin/com/livetracker/tracker/bg/media/SharedMediaCapturer.kt`) sits behind `SharedMediaBackend` with no live binding. | Before pinning any artifact, verify a free Android WebRTC artifact with **16 KB ELF alignment**. Do **not** invent a version or silently substitute a library. If alignment cannot be verified, implement controller media UI/session orchestration behind an interface and report live WebRTC video as blocked. |
| 3 | **First-owner bootstrap** | **PENDING manual owner action:** happens after the first Google Sign-In. | Implement Google Sign-In via Credential Manager + role-gated UI reading `profiles.role`. Owner promotes the first account manually in Supabase SQL Editor (`UPDATE public.profiles SET role = 'owner' WHERE id = '<your-auth-uid>';`). |
| 4 | **`ephemeral-transfers` cleanup** | **Deferred to `C6` (`PROGRESS.md` L202):** no Storage API cleanup Edge Function deletes objects older than 1 hour yet. | Include in `5c` (`C6`) scope as a clearly tracked backend dependency; verify before closing `C6`. |
| 5 | **Supabase Free keep-alive** | **PENDING manual owner action:** `cron-job.org` 6 h ping on `GET /rest/v1/keep_alive?select=id&limit=1` (`sb_publishable_` key only). | Outside controller app code; note in verification checklist only. |

---

## 3. Existing Phase 0–4 Code Reused (Exact Paths)

All Phase 5 sub-phases reuse these verified files — **do not rebuild**:

| Capability | Existing File / Class |
|---|---|
| Result / error / clock / dispatchers / JSON escape | `core/common/src/main/kotlin/com/livetracker/core/common/` (`AppResult.kt`, `AppError.kt`, `Clock.kt`, `DispatcherProvider.kt`, `BuildInfo.kt`, `JsonEscape.kt`) |
| Domain models | `core/domain/src/main/kotlin/com/livetracker/core/domain/model/` (`DeviceState.kt`, `Device.kt`, `UserProfile.kt`, `ViewerLease.kt`, `LocationPoint.kt`, `DeviceCommand.kt`, `Enrollment.kt`, `MediaSession.kt`, `DeviceHealthSnapshot.kt`, `Geofence.kt`, `AppRelease.kt`, `CameraCache.kt`, `TrackerPermissionPosture.kt`) |
| Domain validators & policies | `core/domain/src/main/kotlin/com/livetracker/core/domain/validation/` (`GeofenceValidator.kt`, `LocationPointValidator.kt`, `WakeCeilingPolicy.kt`), `core/domain/src/main/kotlin/com/livetracker/core/domain/policy/` (`BootRecoveryPolicy.kt`, `FcmWakePolicy.kt`, `HeartbeatPolicy.kt`, `OemPosturePolicy.kt`) |
| Shared release verifier (B15 + C8) | `core/domain/src/main/kotlin/com/livetracker/core/domain/update/ReleaseVerifier.kt` |
| Location deduplicator | `core/domain/src/main/kotlin/com/livetracker/core/domain/location/LocationDeduplicator.kt` |
| Domain repository interfaces (12) | `core/domain/src/main/kotlin/com/livetracker/core/domain/repository/` (`AuthSessionRepository.kt`, `CameraCacheRepository.kt`, `CommandRepository.kt`, `DeviceRepository.kt`, `EnrollmentRepository.kt`, `HealthSnapshotRepository.kt`, `LeaseRepository.kt`, `LocationOutboxRepository.kt`, `LocationSyncRepository.kt`, `MediaSessionRepository.kt`, `RealtimeBroadcastRepository.kt`, `TokenStore.kt`) |
| Single `SupabaseClient` & config | `core/data-supabase/src/main/kotlin/com/livetracker/core/datasupabase/` (`SupabaseClientFactory.kt`, `SupabaseConfig.kt`, `SafeSupabaseCall.kt`) |
| Auth & session manager | `core/data-supabase/src/main/kotlin/com/livetracker/core/datasupabase/auth/` (`AuthSessionManager.kt`, `DataStoreSessionManager.kt`) |
| Private Broadcast (`fleet:live:<device_id>`) | `core/data-supabase/src/main/kotlin/com/livetracker/core/datasupabase/realtime/PrivateBroadcastClient.kt` |
| Supabase repositories (8) | `core/data-supabase/src/main/kotlin/com/livetracker/core/datasupabase/repository/` (`SupabaseCommandRepository.kt`, `SupabaseDeviceRepository.kt`, `SupabaseEnrollmentRepository.kt`, `SupabaseEphemeralTransferClient.kt`, `SupabaseHealthSnapshotRepository.kt`, `SupabaseLeaseRepository.kt`, `SupabaseLocationSyncRepository.kt`, `SupabaseMediaSessionRepository.kt`) |
| Encrypted session & preview stores | `core/data-local/src/main/kotlin/com/livetracker/core/datalocal/` (`datastore/EncryptedSessionStore.kt`, `datastore/TinkAeadSerializer.kt`, `crypto/TinkAeadProvider.kt`, `crypto/EncryptedPreviewStore.kt`) |
| Room WAL DB & camera cache | `core/data-local/src/main/kotlin/com/livetracker/core/datalocal/` (`db/TraceDatabase.kt`, `db/dao/CameraCacheDao.kt`, `repository/RoomCameraCacheRepository.kt`, entities `CameraCapabilitiesCacheEntity.kt`, `CameraPrefsCacheEntity.kt`, `CameraSessionMetaCacheEntity.kt`) |
| Design system (Okabe-Ito tokens + D4 components) | `core/design-system/src/main/kotlin/com/livetracker/core/designsystem/` (`theme/TraceTokens.kt`, `theme/TraceTheme.kt`, `component/DeviceStateDot.kt`, `component/TransportSignalBadge.kt`, `component/SyncingChip.kt`, `component/LoadingEscalationBanner.kt`, `component/NamedLoadingSkeleton.kt`, `component/PostPinLoadingView.kt`) |
| Tracker media backend & update contract (read-only reference) | `app-tracker/src/main/kotlin/com/livetracker/tracker/bg/media/` (`SharedMediaCapturer.kt`, `MediaTeardownCoordinator.kt`, `SnapshotFallbackUploader.kt`), `app-tracker/src/main/kotlin/com/livetracker/tracker/bg/update/TrackerUpdateManager.kt` |

*(No `TrailPointCacheEntity` / `TrailCacheDao` exists yet — intentionally deferred to `C11` in sub-phase `5e`.)*

---

## 4. Sub-Phase Dependency Order & Justification

```text
5a (Auth, Roles, Startup & PIN Gate: C7, C2)
   └──► 5b (Persistent Map UI, Lease Watchdog & Live Location: C1, C3, C4)
           └──► 5c (Media Viewing & File Transfer: C5, C6)
                   └──► 5d (Diagnostics & Controller/Tracker Update: C9, C8)
                           └──► 5e (Geofence & Trail Cache/Scrubber: C10, C11)
```

- **5a first** because `C7` (Google Sign-In via Credential Manager, `owner`/`user` role gating, PIN hashing + lockout) and `C2` (pre-PIN non-PII warmup, `FLAG_SECURE`, post-unlock gate) guard every single screen, query, Realtime channel, and Room read.
- **5b second** because `C1` (persistent full-screen MapLibre canvas + Okabe-Ito dots + drawer/User Details settings home) is the host shell for the entire app; `C3` (60 s viewer lease lifecycle) wakes trackers when opened; `C4` (smooth marker interpolation + debounced `restartIce`) feeds live data into `C1`'s map.
- **5c third** because `C5` (camera/audio viewing behind WebRTC interface + D5 encrypted snapshot fallback) depends on `C4` (`EglBase`/CGNAT fallback) and `C1` (device details mic/camera buttons); `C6` (3-tier file browse/transfer + Drive relay) depends on `C7` (role gating) and `C1` (files button).
- **5d fourth** because `C9` (owner-only diagnostics matrix, 5 probes, installations inventory + remote revoke, media sessions + Owner Join, enrollment window/approval UI per Phase 4 §2.7) depends on `C7` + `C5`; `C8` (controller self-update + driving tracker updates) reuses `ReleaseVerifier.kt` from `B15`.
- **5e last** because `C10` (≥3-vertex geofence + ray-casting + ack watermark) and `C11` (Room past-day trail cache, Douglas-Peucker simplification, crossings/common roads, 60 fps scrubber, gap preservation) layer onto the completed map canvas (`C1`) and live/location pipeline (`C4`).

---

## 5. Sub-Phase Details

### Sub-Phase 5a — Auth, Roles, Startup & PIN Gate (`C7`, `C2`)

- **Features:** `C7` (Google Sign-In, roles, PIN hashing/lockout, permission-gated UI), `C2` (pre-PIN non-PII warmup, unlock gate, `FLAG_SECURE`).
- **Reuse (exact paths):**
  - `:core:data-supabase/SupabaseClientFactory.kt` (`isBackgroundProcess = false`), `SupabaseConfig.kt`, `SafeSupabaseCall.kt`
  - `:core:data-supabase/auth/AuthSessionManager.kt`, `DataStoreSessionManager.kt`
  - `:core:data-local/datastore/EncryptedSessionStore.kt`, `TinkAeadSerializer.kt`, `crypto/TinkAeadProvider.kt`
  - `:core:design-system/component/PostPinLoadingView.kt`, `LoadingEscalationBanner.kt`, `theme/TraceTheme.kt`, `theme/TraceTokens.kt`
  - `:core:domain/model/UserProfile.kt`, `:core:domain/repository/AuthSessionRepository.kt`, `TokenStore.kt`
- **Modules / files:**
  - `app-controller/build.gradle.kts` (MODIFY — apply `trace.android.compose`, `trace.hilt`; wire catalog deps only)
  - `app-controller/src/main/AndroidManifest.xml` (MODIFY — controller activity, `backup_rules.xml` & `data_extraction_rules.xml` excluding Tink DataStore)
  - `app-controller/src/main/kotlin/com/livetracker/controller/ControllerApplication.kt` (NEW — `@HiltAndroidApp`, non-PII warmup only)
  - `app-controller/src/main/kotlin/com/livetracker/controller/di/ControllerModule.kt` (NEW — Hilt bindings over existing manual-DI `:core:data-supabase` and `:core:data-local` classes)
  - `core/domain/src/main/kotlin/com/livetracker/core/domain/security/PinPolicy.kt` (NEW — pure Kotlin progressive lockout + attempt counter rules)
  - `core/domain/src/test/kotlin/com/livetracker/core/domain/security/PinPolicyTest.kt` (NEW)
  - `core/domain/src/test/kotlin/com/livetracker/core/domain/architecture/ArchitectureRulesTest.kt` (MODIFY — carried 3f follow-up: allow `com.livetracker.feature.<ownSlug>.` only)
  - `feature/auth/` (NEW — Credential Manager Google Sign-In, role-gated state, PIN setup/verify/biometric gate, PBKDF2-HMAC-SHA256 600k + salt + Keystore pepper via `TinkAeadProvider`)
  - `app-controller/src/main/kotlin/com/livetracker/controller/MainActivity.kt` (NEW — `FLAG_SECURE` on lock screen, routes `SignedOut → Locked (warmup only) → PostPinLoadingView → MapShell`)
- **Catalog deps to add in `gradle/libs.versions.toml` (during implementation only):** `androidx.credentials` + Google ID (`googleid`), `androidx.biometric`, `androidx.hilt:hilt-navigation-compose` (verify exact free versions before pinning).
- **Acceptance criteria:**
  - Google Sign-In via Credential Manager only; zero email/password UI; zero `admin` role; role read from `profiles.role`, never `user_metadata` (`C7`).
  - PIN uses PBKDF2-HMAC-SHA256 (600k iterations) + salt + Keystore pepper; 5 wrong PINs trigger progressive lockout (`C7`).
  - Pre-PIN warmup performs non-PII ops only (MapLibre engine, blank tiles, JWT refresh); zero fleet queries, Realtime subscriptions, or Room fleet reads before unlock (`C2`).
  - `FLAG_SECURE` masks Recents on the lock screen (`C2`).
  - Owner-only controls absent (zero empty space) when signed in as `user` (`C7`).
- **Verification:**
  - Unit tests: `PinPolicyTest`, `ArchitectureRulesTest` (with `ownSlug` fix), existing `AuthSessionManagerTest`.
  - Gate: `./scripts/verify-phase.sh` (Git Bash).
  - Device checks (`Pixel_6_Pro` `1A031FDEE00329`): cold launch → verify Recents thumbnail masked on lock screen (`FLAG_SECURE`), zero fleet reads before unlock, 5 wrong PINs trigger lockout; Google Sign-In works (owner promotion via SQL Editor remains a documented manual step).

---

### Sub-Phase 5b — Persistent Map UI, Lease Watchdog & Live Location (`C1`, `C3`, `C4`)

- **Features:** `C1` (MapLibre full-screen map, state dots, transport badges, location-off banner/marker, 3-dot drawer → Users → User Details), `C3` (viewer lease client lifecycle), `C4` (smooth marker interpolation, debounced `restartIce`).
- **Reuse (exact paths):**
  - `:core:design-system/component/` (`DeviceStateDot.kt`, `TransportSignalBadge.kt`, `SyncingChip.kt`, `LoadingEscalationBanner.kt`, `NamedLoadingSkeleton.kt`, `PostPinLoadingView.kt`)
  - `:core:design-system/theme/` (`TraceTokens.kt`, `TraceTheme.kt`)
  - `:core:data-supabase/repository/` (`SupabaseDeviceRepository.kt`, `SupabaseLeaseRepository.kt`, `SupabaseHealthSnapshotRepository.kt`, `SupabaseCommandRepository.kt`)
  - `:core:data-supabase/realtime/PrivateBroadcastClient.kt`
  - `:core:domain/model/` (`Device.kt`, `DeviceState.kt`, `ViewerLease.kt`, `LocationPoint.kt`, `DeviceHealthSnapshot.kt`, `DeviceCommand.kt`)
  - `:core:domain/validation/WakeCeilingPolicy.kt`
  - `gradle/libs.versions.toml` pinned `maplibre-android-opengl` (`13.8.0`)
- **Modules / files:**
  - `core/domain/src/main/kotlin/com/livetracker/core/domain/lease/LeaseSessionController.kt` (NEW — pure Kotlin 20 s renew / 60 s TTL / 10 s debounced `onStop` release state logic; server `now()` only)
  - `core/domain/src/main/kotlin/com/livetracker/core/domain/location/MarkerInterpolator.kt` (NEW — pure Kotlin interpolation between ticks with gap guard)
  - `core/domain/src/main/kotlin/com/livetracker/core/domain/media/IceRestartDebouncer.kt` (NEW — pure Kotlin 2–5 s debounce + typed error taxonomy)
  - `core/domain/src/test/.../` (`LeaseSessionControllerTest.kt`, `MarkerInterpolatorTest.kt`, `IceRestartDebouncerTest.kt`)
  - `feature/map/` (NEW — persistent full-screen immersive MapLibre canvas, OpenFreeMap/VersaTiles style, zero bottom nav on map, floating navigation, Okabe-Ito color+shape dots, transport+5-level signal badge, location-off cross icon + marker + banner, 5 s resume `SyncingChip` grace before any `OFFLINE_UNKNOWN`, device details sheet with mic/camera/files buttons, 3-dot drawer → Users → User Details holding **all** settings)
  - `:core:navigation/` (MODIFY — routes between Auth/PIN, Map shell, Device Details, Users/User Details, and slots for `5c`–`5e`)
- **Acceptance criteria:**
  - One persistent full-screen immersive MapLibre map (no bottom nav); zero API key/billing (`C1`).
  - All 4 `DeviceHealthState` values (`ONLINE_LIVE`, `IDLE_HEALTHY`, `DEGRADED`, `OFFLINE_UNKNOWN`) render distinctly; healthy idle never shows `OFFLINE_UNKNOWN`; resume hydrates Room/cache first with ≤5 s `SyncingChip` (`C1`).
  - All settings live inside 3-dot drawer → Users → User Details (`C1`).
  - Opening a tracker acquires/renews 60 s lease every 20 s; `onStop` releases after 10 s debounce; server `now()` only (`C3`).
  - Smooth animated marker interpolation between ticks; `restartIce` debounced 2–5 s (`C4`).
- **Verification:**
  - Unit tests: `LeaseSessionControllerTest`, `MarkerInterpolatorTest`, `IceRestartDebouncerTest`.
  - Gate: `./scripts/verify-phase.sh`.
  - Device checks (`Pixel_6_Pro` `1A031FDEE00329`): map renders OpenFreeMap/VersaTiles full-screen immersive with no bottom nav; all 4 state dots distinct; opening/closing a tracker acquires & releases `viewer_leases` row cleanly; location-off tracker renders cross icon + marker + banner.

---

### Sub-Phase 5c — Media Viewing & File Transfer (`C5`, `C6`)

- **Features:** `C5` (camera/audio viewing, STUN-only WebRTC behind interface, max 2 video @480p / 4 audio, encrypted JPEG snapshot fallback, D5 cached first frame), `C6` (recent-first paginated file browse, UIDT 64 KB `.part` + SHA-256 atomic commit, 3-tier transport incl. `≤45 MB` ephemeral Supabase Storage + `>45 MB` Drive relay, send-to-device, remote delete).
- **Reuse (exact paths):**
  - `:core:data-supabase/repository/SupabaseMediaSessionRepository.kt`, `SupabaseEphemeralTransferClient.kt`, `SupabaseCommandRepository.kt`, `SupabaseLeaseRepository.kt`
  - `:core:data-local/crypto/EncryptedPreviewStore.kt`, `TinkAeadProvider.kt`
  - `:core:data-local/repository/RoomCameraCacheRepository.kt`, `db/dao/CameraCacheDao.kt`
  - `:core:domain/model/MediaSession.kt`, `CameraCache.kt`
- **Modules / files:**
  - `feature/media/` (NEW — Camera/Audio screen showing `EncryptedPreviewStore` last frame immediately while live negotiates; `EglBase` holder interface; WebRTC viewer bound behind `ControllerMediaBackend` interface until a 16 KB-aligned WebRTC coordinate is verified & pinned; 2-video / 4-audio cap handling; encrypted JPEG snapshot fallback state banner on CGNAT failure; D2-aligned explicit teardown on close)
  - `feature/files/` (NEW — role-gated recent-first paginated MediaStore viewer [50/page, `DATE_MODIFIED DESC` off main thread], UIDT transfer worker with 64 KB streaming `.part` + SHA-256 atomic commit, 3-tier transport selector [LAN HTTP Range → WebRTC DataChannel → `≤45 MB` ephemeral Supabase Storage / `>45 MB` Google Drive resumable upload relay with client-side AES-256-GCM], send-to-device, remote delete)
  - `core/domain/src/main/kotlin/com/livetracker/core/domain/files/FileTransferPolicy.kt` (NEW — pure Kotlin 3-tier transport selection, `45_000_000` B decimal cutoff, 50/page pagination, SHA-256 verify)
  - `core/domain/src/test/.../` (`FileTransferPolicyTest.kt`, `MediaViewerStateTest.kt`)
  - `supabase/functions/cleanup-ephemeral-transfers/` (NEW — deferred Storage API cleanup Edge Function deleting `ephemeral-transfers` objects older than 1 hour, per `PROGRESS.md` L202)
- **Blockers tracked here:** WebRTC Maven coordinate (§2 #2 — **do not invent**); `google-services.json`/FCM secrets if push wake is needed (§2 #1).
- **Acceptance criteria:**
  - Cached last snapshot renders first while live negotiates (`C5` / D5).
  - 3rd video viewer / 5th audio viewer shows typed cap error; CGNAT failure transitions clearly to encrypted JPEG snapshot fallback (`C5`).
  - Zero paid TURN/SFU (`C5`).
  - Recent-first 50/page file list off main thread; 64 KB `.part` + SHA-256 atomic commit; 3-tier transport obeys `45_000_000` B cutoff; tracker never sees a Google login in Drive relay (`C6`).
- **Verification:**
  - Unit tests: `FileTransferPolicyTest`, `MediaViewerStateTest`.
  - Gate: `./scripts/verify-phase.sh`.
  - Device checks (`Pixel_6_Pro` `1A031FDEE00329`): cached snapshot loads before live; file browse pagination smooth off main thread; `≤45 MB` ephemeral upload/download verifies SHA-256. Live WebRTC 2-viewer check recorded as **BLOCKED** if no 16 KB-aligned WebRTC coordinate is verified.

---

### Sub-Phase 5d — Diagnostics & Update System (`C9`, `C8`)

- **Features:** `C9` (owner-only diagnostics matrix, 5 typed-error probes, installations inventory + remote revoke, media sessions + Owner Join, **enrollment window & request approval UI** per Phase 4 §2.7), `C8` (controller self-update + driving tracker updates from GitHub Releases signed manifest).
- **Reuse (exact paths):**
  - `:core:domain/update/ReleaseVerifier.kt` (shared with `B15`)
  - `:core:domain/model/` (`AppRelease.kt`, `DeviceHealthSnapshot.kt`, `TrackerPermissionPosture.kt`, `Enrollment.kt`, `MediaSession.kt`)
  - `:core:domain/policy/` (`OemPosturePolicy.kt`, `HeartbeatPolicy.kt`, `BootRecoveryPolicy.kt`, `FcmWakePolicy.kt`)
  - `:core:data-supabase/repository/` (`SupabaseHealthSnapshotRepository.kt`, `SupabaseEnrollmentRepository.kt`, `SupabaseMediaSessionRepository.kt`, `SupabaseDeviceRepository.kt`, `SupabaseCommandRepository.kt`)
- **Modules / files:**
  - `core/domain/src/main/kotlin/com/livetracker/core/domain/diagnostics/ProbeResult.kt` (NEW — typed error model for the 5 probe buttons; never blank, never bare codes)
  - `core/domain/src/test/.../ProbeResultTest.kt` (NEW)
  - `feature/diagnostics/` (NEW — **owner-only** screen, unreachable as `user`: per-device health matrix incl. 8-permission checklist from `B7` forensics, OS/OEM posture, FCM/auth/outbox, `MemoryLimiter:AnonSwap` & `wasForceStopped`; 5 probe buttons; controller installations inventory + remote revoke; active/saved media sessions + Owner Join [max 2 video @480p]; headless tracker enrollment window open/close + pending request approve/reject/rebind UI per Phase 4 §2.7)
  - `feature/updates/` (NEW — reads `app_releases`, downloads APK from free GitHub Releases, verifies SHA-256 + signing cert via `ReleaseVerifier.kt`, triggers controller self-update or sends update command to tracker and tracks `device_update_status`; stock 3-tier install only — no root `pm install` in controller)
- **Acceptance criteria:**
  - Non-owner (`user`) cannot see or navigate to Diagnostics (`C9`).
  - All 5 probe buttons return human-readable typed results/errors — never blank, never bare codes (`C9`).
  - Owner can open/close 10-min enrollment windows and approve (with optional `p_rebind_device_id`) or reject pending tracker requests (`C9` + Phase 4 §2.7).
  - Tampered APK (bad SHA-256 or wrong signing cert) rejected before install; controller updates itself and drives tracker update (`C8`).
- **Verification:**
  - Unit tests: `ProbeResultTest`, existing `ReleaseVerifierTest`, `TrackerPermissionPostureTest`, `OemPosturePolicyTest`.
  - Gate: `./scripts/verify-phase.sh`.
  - Device checks (`Pixel_6_Pro` `1A031FDEE00329`): owner sees health matrix + 8-permission checklist + enrollment panel; `user` role has zero diagnostics entry point; tampered APK rejected cleanly.

---

### Sub-Phase 5e — Geofence & Trail (`C10`, `C11`)

- **Features:** `C10` (≥3-vertex geofence, bounding-circle `GeofencingClient` + ray-casting + accuracy hysteresis + dwell debounce, real `crossed_at`, ack watermark with silent baseline on open), `C11` (Room past-day trail cache, Okabe-Ito palette + shapes/dashes, on-device crossings & common roads, Douglas-Peucker zoom-adaptive simplification, 60 fps scrubber, gaps never interpolated).
- **Reuse (exact paths):**
  - `:core:domain/validation/GeofenceValidator.kt`
  - `:core:domain/model/Geofence.kt`, `LocationPoint.kt`
  - `:core:design-system/theme/TraceTokens.kt` (Okabe-Ito palette)
  - `:core:data-local/db/TraceDatabase.kt` (bump schema version with migration for trail cache table)
  - `:core:data-supabase/repository/SupabaseLocationSyncRepository.kt`
- **Modules / files:**
  - `core/domain/src/main/kotlin/com/livetracker/core/domain/geofence/` (NEW — `RayCastingEvaluator.kt`, `GeofenceAckPolicy.kt`: exact ray-casting, accuracy hysteresis, dwell debounce, ack watermark silent-baseline rule)
  - `core/domain/src/main/kotlin/com/livetracker/core/domain/trail/` (NEW — `DouglasPeuckerSimplifier.kt`, `TrailCrossingDetector.kt` [spatial ≤25 m, spatio-temporal ≤35 m / ≤5 min], `CommonRoadGridAnalyzer.kt` [30 m directional grid], `TrailGapSegmenter.kt` [gaps never interpolated])
  - `core/domain/src/test/.../` (`RayCastingEvaluatorTest.kt`, `GeofenceAckPolicyTest.kt`, `DouglasPeuckerSimplifierTest.kt`, `TrailCrossingDetectorTest.kt`, `TrailGapSegmenterTest.kt`)
  - `core/data-local/src/main/kotlin/com/livetracker/core/datalocal/db/` (MODIFY — add `TrailPointCacheEntity.kt` + `TrailCacheDao.kt` + `RoomTrailCacheRepository.kt` + Room migration `1 → 2` with exported schema)
  - `feature/geofence/` (NEW — zero FGS, ≥3-vertex editor enforced in UI + `GeofenceValidator` + Postgres CHECK, alarm list/ack watermark UI)
  - `feature/trail/` (NEW — MapLibre trail overlay using Okabe-Ito + shapes/dashes, zoom-adaptive Douglas-Peucker, crossings/common-roads toggles, 60 fps timeline scrubber, gaps rendered visibly as gaps)
- **Acceptance criteria:**
  - Zero FGS for geofences; 2-point fence cannot be saved in UI, domain, or DB (`C10`).
  - Controller open sets silent baseline; alarms fire only for fresh crossings past ack watermark with real `crossed_at`; reopening produces zero repeat alarms (`C10`).
  - Past-day trails served from Room cache; gaps never interpolated; crossings (≤25 m / ≤35 m & ≤5 min) and 30 m directional-grid common roads compute on-device; 60 fps scrubber smooth; >30-day data absent (`C11`).
- **Verification:**
  - Unit tests: `RayCastingEvaluatorTest`, `GeofenceAckPolicyTest`, `DouglasPeuckerSimplifierTest`, `TrailCrossingDetectorTest`, `TrailGapSegmenterTest`, existing `GeofenceValidatorTest`.
  - Gate: `./scripts/verify-phase.sh`.
  - Device checks (`Pixel_6_Pro` `1A031FDEE00329`): 2-point fence blocked; single crossing alarm with real time and no repeat on reopen; day trail scrub smooth at 60 fps with gaps shown as gaps.

---

## 6. Gate Criteria & `features.json` Rule

- **Per sub-phase gate:** run `./scripts/verify-phase.sh` via Git Bash (`C:\Program Files\Git\bin\bash.exe`) and paste actual output. Do **not** claim `GATE GREEN` unless the script actually printed it.
  - If Windows paging-file exhaustion (`errno=1455` / `malloc failed`) crashes the script, run gate stages individually with `--no-daemon --max-workers=1` and report exact stage results.
- **Fresh verifier required:** a separate read-only verifier (`prompts/03-verify.md`) must report **PASS** before any commit or flipping any feature flag.
- **Do NOT flip any `features.json` `"passes"` flag** during planning or before real-device verification + fresh verifier PASS.
- **Do NOT commit or push** until explicitly instructed after verification.
