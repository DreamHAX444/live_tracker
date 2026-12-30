# Trace Camera + Mic — Phase 0: Baseline Snapshot, Step 0 Inventory & Draft Shared Contract

- **Date:** 2026-12-29 (Asia/Dhaka +06:00)
- **Mode:** READ-ONLY (no code changes, no build, no APK, no commit/push/cleanup)
- **Branch:** `main`
- **HEAD:** `501998fa79bb6c67857cd2373248d752627bc0dd` (short: `501998f`)
- **HEAD Message:** `Location-off siren Phases 0-3: detector, sound engine, foreground service, Profile toggle, Diagnostics test action`
- **HEAD Date:** `Wed Dec 23 13:11:52 2026 +0600`
- **Working tree:** Dirty since Dec 23 (preserved untouched — no commit/push/cleanup/reorg performed).

---

## 1. Locked Decisions (user-confirmed 2026-12-29 ~20:28)

1. **PIN:** Stays exactly as it is — NO PIN work at all; do not touch `feature/auth` code.
2. **Controls:** Full manual as specified (video quality, FPS, bitrate auto + manual, audio high/mid/low tiers, every supported resolution listed) with hard caps enforced as ceilings (bitrate default 600 kbps / max 1 Mbps at 480p; FPS default 15 / max 24; audio default 24–32 kbps Opus).
3. **Build order:** Controller UI first, then tracker simultaneously; shared contract first, parallel streams where non-overlapping.
4. **Enumeration:** Fetch-on-tap cache, hardened — keyed by device + tracker version + hardware fingerprint + permission hash, TTL, invalidation on version/permission/reboot/reassignment, manual Refresh, stale never blocks.
5. **Sync:** Measured ITU-R BT.1359 (+45/−125 ms), audio master clock, drift meter + `SYNC DEGRADED` state.
6. **Ping placement:** Diagnostics per-device detail (primary) + live session ICE RTT chip (secondary).
7. **Minor:** Audio toggle defaults ON, snapshot on-device only, no second-viewer indicator.

---

## 2. Step 0 Inventory — Evidence Table

| # | Item | Status | Evidence / Path | Notes |
|---|---|---|---|---|
| 1 | `feature/auth` on disk (PIN gate intact, V2 status) | **found** | `feature/auth/src/main/kotlin/com/livetracker/feature/auth/`: `AuthGateState.kt`, `AuthScreensV2.kt` (29,592 B, untracked replacement for deleted `AuthScreens.kt`), `AuthViewModel.kt` (15,735 B, modified), `BiometricUnlockHelper.kt`, `ControllerPushTokenRegistrar.kt`, `GoogleCredentialSignIn.kt`, `PinCrypto.kt` (1,862 B), `PinLockManager.kt` (9,026 B), `PinStore.kt` (2,201 B). Tests: `AuthViewModelTest.kt`, `PinCryptoTest.kt`, `PinLockManagerTest.kt`. | PIN gate is intact: `PinStore` persists `PinRecordPayload` in Tink-AEAD-encrypted `trace_pin_gate.pb` (AD `trace_pin_gate_v1`, fail-closed); `PinCrypto` uses `PBKDF2WithHmacSHA256` (600,000 iter, 16 B salt, 32 B sealed pepper, constant-time `MessageDigest.isEqual`); `AuthGateState.requiresFlagSecure` covers `Initializing`, `PinSetup`, `Locked`, `PostPinLoading`; `PinLockManager.clearForLogout()` calls `cameraCacheRepository.purgeAll()` (also called on 10-fail wipe at L183). `AuthScreens.kt` is deleted in working tree; `AuthScreensV2.kt` (LastWrite `2026-12-23 13:18`) replaces it and is **untracked**. No modifications made. |
| 2 | `feature/media` + media code & D5 cache wiring | **found (partial wiring)** | `feature/media/src/main/kotlin/com/livetracker/feature/media/`: `ControllerMediaBackend.kt` (5,199 B), `MediaScreen.kt` (11,046 B), `MediaUiState.kt` (3,274 B), `MediaViewModel.kt` (22,490 B). Test: `MediaViewModelTest.kt`. Tracker: `app-tracker/src/main/kotlin/com/livetracker/tracker/bg/media/`: `SharedMediaCapturer.kt` (16,946 B), `SnapshotFallbackUploader.kt` (6,185 B), `MediaTeardownCoordinator.kt` (5,577 B). Tests: `MediaFanoutCapTest.kt`, `MediaTeardownOrderTest.kt`. Domain: `core/domain/src/main/kotlin/com/livetracker/core/domain/media/`: `IceRestartDebouncer.kt`, `MediaViewerPolicy.kt`. Data-local: `core/data-local/src/main/kotlin/com/livetracker/core/datalocal/db/dao/CameraCacheDao.kt`, `repository/RoomCameraCacheRepository.kt`, `crypto/EncryptedPreviewStore.kt`, entities `CameraCapabilitiesCacheEntity.kt`, `CameraPrefsCacheEntity.kt`, `CameraSessionMetaCacheEntity.kt`. DI: `app-controller/src/main/kotlin/com/livetracker/controller/di/ControllerModule.kt` L174–185, L219–226. | **Exists:** `EglBaseHolder`/`DefaultEglBaseHolder`, `AvSyncStats`, `DegradationPreference`, `VideoSenderParameters`, `runAvSyncMonitorLoop`/`pollAndSteerAvSyncOnce`, `SnapshotFallbackUploader`, `CameraCacheDao`, `RoomCameraCacheRepository`, `EncryptedPreviewStore` all exist. **NOT wired end-to-end:** (a) `StunOnlyWebRtcMediaBackend.isLiveWebRtcAvailable = false` (no real `PeerConnection` or SDP signaling); (b) `SharedMediaBackend` has **NO concrete implementation** in production code (only `FakeBackend` in `MediaFanoutCapTest.kt`); (c) `MediaViewModel.start()` reads `cameraCacheRepository.getCached(deviceId)` once on frame 1 (for `lastPreviewBytes`), but **never** calls `saveCapabilities(...)`, `savePrefs(...)`, `saveSessionMeta(...)`, or `savePreviewBytes(...)`, **never** runs the 5-min SWR hash check (`isSwrRefreshDue` is `internal` and only called in `CameraCachePolicyTest.kt`), and **never** runs soft/hard invalidation in the VM (`purgeAll()` is wired only from `PinLockManager`). (d) `SnapshotFallbackUploader` is not wired in `BgGraph.kt`. |
| 3 | Tracker-side Camera2 enumeration & D5 schema | **missing (enumeration) / partial (schema)** | Searched `app-tracker/src`, `feature`, `core` for `CameraManager`, `camera2`, `getCameraIdList`, `CameraCharacteristics` — **0 implementation hits** (only comments/error strings in `TrackerCommandConsumer.kt`, `SharedMediaCapturer.kt`, `SnapshotFallbackUploader.kt`). Schema: `core/data-local/src/main/kotlin/com/livetracker/core/datalocal/db/entity/CameraCapabilitiesCacheEntity.kt` L12–18. | **No Camera2 enumeration code exists** on tracker (covers 0 lenses today — no front/main/tele/ultrawide/other sensors). `CameraLensDescriptorDto` in D5 schema stores **only** `camera_id`, `lens_facing`, `flash`, and `supports_480p15` — it does **NOT** store full per-lens supported resolutions, FPS ranges, sensor orientation, or physical/logical lens metadata. Note also: `SharedMediaCapturer.kt` defaults currently set `MIN_VIDEO_BITRATE_BPS = 800_000`, `MAX_VIDEO_BITRATE_BPS = 1_200_000`, `DEFAULT_VIDEO_FPS = 24` — which exceed the locked decisions (default 600 kbps / max 1 Mbps at 480p; FPS default 15 / max 24). |
| 4 | Live enrolled device IDs & `2e0d3a0c-...` vs `5ce67566-...` mismatch | **unknown (partial record)** | `supabase/migrations/202612210003_remove_enrollment_auto_register.sql` L3 mentions `5ce67566-fab5-4f49-9ada-6c2d299c681b` ("Preserves all existing public.devices rows (incl. 5ce67566-fab5-4f49-9ada-6c2d299c681b) and device_push_tokens."). Repo search for `2e0d3a0c` returned **0 hits** across all `.md`, `.sql`, `.json`, `.txt`, `.kt`, `.ts`, `.xml` files. | Cannot verify live enrolled IDs for Pixel 6 Pro, Samsung A15, Redmi 11 Prime, or Infinix Smart 10 from the repo alone (Supabase MCP is pointed at the old project, not live `trace` `zuwvofltmhrbakpvovgv`). `2e0d3a0c-...` does **not** appear anywhere in the repo. User must run SQL on live `trace` (see §5) to confirm all 4 device UUIDs and resolve the mismatch. |
| 5 | Backend migrations & Edge Functions (`202612230001`, `list_active_media_sessions`, `cleanup-ephemeral-transfers`) | **found in repo / unknown on live** | `supabase/migrations/202612230001_tighten_issue_command_media_perms.sql` (4,536 B), `202612230003_unhide_tracker_command.sql` (5,218 B, untracked), `202612230004_revert_unhide_tracker_command.sql` (4,867 B, untracked — preserves `0001` per-payload `can_media_video` snapshot check at L77–80 and `can_media_audio`/`can_media_video` branch at L81–93), `supabase/migrations/202612210001_list_active_media_sessions.sql` (1,708 B), `supabase/functions/cleanup-ephemeral-transfers/index.ts` (4,988 B). | **Cannot query live `trace` (`zuwvofltmhrbakpvovgv`)** — MCP points to the old project. Per repo: `202612230001` tightens `issue_device_command` to per-payload permission checks (`audio`/`mic` → `can_media_audio`, `video`/`camera`/`snapshot` → `can_media_video`); `202612230004` (untracked) keeps that exact check. `202612210001` defines `public.list_active_media_sessions(uuid)` with comment "push to live Supabase project is a separate owner/deploy step." `cleanup-ephemeral-transfers` exists in repo with comment "Deployment to live Supabase project is an owner step." User must verify all 3 on live `trace` (SQL checks in §5). No migrations applied. |
| 6 | FCM delivery for media commands (`media_start` / `media_stop` / `snapshot`) | **unknown (code wired, live untested)** | `app-tracker/src/main/kotlin/com/livetracker/tracker/bg/fcm/TraceFirebaseMessagingService.kt` L123, L173–175 handles `CollapseKey.MEDIA` (starts `AwakeLocationForegroundService` if allowed, calls `consumer.consumePending(deviceId)` at L142). `TrackerCommandConsumer.kt` L177–199 returns `FAILED` / `MEDIA_WIU_BG_NOT_CAPABLE` for `MEDIA_START` and `SNAPSHOT`; runs `onMediaStop` (log-only stub in `BgGraph.kt` L278–282) and returns `COMPLETED` for `MEDIA_STOP`. | Wake FCM delivery was verified on 2026-12-21 per user prompt. There is **no record in the repo** (`PROGRESS.md`, `docs/`, `docs/handoff/`) of live testing `media_start`, `media_stop`, or `snapshot` end-to-end. On the tracker today, `MEDIA_START` and `SNAPSHOT` unconditionally fail with `MEDIA_WIU_BG_NOT_CAPABLE`. |
| 7 | Tracker FGS one-time attended setup (`camera\|location\|microphone`) | **missing / not performed** | `app-tracker/src/main/AndroidManifest.xml` L12–13 declares only `FOREGROUND_SERVICE` and `FOREGROUND_SERVICE_LOCATION` (no `FOREGROUND_SERVICE_CAMERA`, no `FOREGROUND_SERVICE_MICROPHONE`). L30 states "ZERO activities, ZERO launcher icon, ZERO notifications." Only `AwakeLocationForegroundService` (`foregroundServiceType="location"`) is declared (L65–69). `SetupActivity.kt` is deleted in working tree (`D`). | Manifest does **not** declare `FOREGROUND_SERVICE_CAMERA` or `FOREGROUND_SERVICE_MICROPHONE` or a `camera\|location\|microphone` FGS. No record of any one-time attended setup having been performed on any fleet phone. |
| 8 | Dec 29 work state (`DiagnosticsScreenV2`, `MapViewModel`, `WakeHoldStore`, `WakeCountdownController`, `ControllerSirenForegroundService`) | **found** | All 5 files exist with Dec 29 timestamps: `DiagnosticsScreenV2.kt` (49,234 B, `2026-12-29 17:24`), `MapViewModel.kt` (70,835 B, `2026-12-29 18:40`, has `Map<String, ...>` per-device caches e.g. `cachedPositions`, `cachedRawFixes`, `cachedAccuracyM`, `leaseControllers`), `WakeHoldStore.kt` (3,519 B, `2026-12-29 19:49`, multi-device `active_device_ids` set), `WakeCountdownController.kt` (15,797 B, `2026-12-29 19:50`), `ControllerSirenForegroundService.kt` (20,275 B, `2026-12-29 19:51`). | Quick file/symbol check only — no build executed in Phase 0. Note: `DiagnosticsScreenV2.kt` currently renders `5 DIAGNOSTIC PROBES` (`ProbeType.entries`) and has no live Ping/RTT field yet (target for Locked Decision #6). |

---

## 3. Baseline Snapshot (read-only)

### 3.1 `git log -1 --stat`

```text
commit 501998fa79bb6c67857cd2373248d752627bc0dd
Author: Zulkarnine Zia <sabik123344@gmail.com>
Date:   Wed Dec 23 13:11:52 2026 +0600

    Location-off siren Phases 0-3: detector, sound engine, foreground service, Profile toggle, Diagnostics test action

 app-controller/src/main/AndroidManifest.xml        |   9 +
 .../com/livetracker/controller/MainActivity.kt     |  21 +
 .../livetracker/controller/di/ControllerModule.kt  |  35 ++
 .../siren/ControllerSirenForegroundService.kt      | 393 +++++++++++++++++++
 .../controller/siren/ControllerSirenSoundEngine.kt | 301 +++++++++++++++
 .../controller/wake/WakeCountdownController.kt     |   3 +
 .../controller/wake/WakeHoldAlarmReceiver.kt       |   6 +
 .../src/main/res/raw/siren_location_off.wav        | Bin 0 -> 44144 bytes
 .../core/domain/policy/LocationOffSirenDetector.kt | 130 +++++++
 .../core/domain/policy/SirenSoundEngine.kt         |  66 ++++
 .../domain/policy/LocationOffSirenDetectorTest.kt  |  93 +++++
 .../core/domain/policy/SirenVolumePolicyTest.kt    |  35 ++
 .../feature/diagnostics/DiagnosticsScreen.kt       |  47 +++
 .../feature/map/ControllerSettingsStore.kt         |   3 +
 .../com/livetracker/feature/map/MapShellScreen.kt  |  62 +++
 .../com/livetracker/feature/map/MapUiState.kt      |   3 +
 .../com/livetracker/feature/map/MapViewModel.kt    | 128 +++++-
 .../livetracker/feature/map/UserSettingsArea.kt    |  34 ++
 .../feature/map/UserSettingsViewModel.kt           |   1 +
 .../feature/map/MapViewModelSirenTest.kt           | 428 +++++++++++++++++++++
 20 files changed, 1797 insertions(+), 1 deletion(-)
```

### 3.2 `git status -s -uall` (full)

```text
 M app-controller/src/main/AndroidManifest.xml
 M app-controller/src/main/kotlin/com/livetracker/controller/MainActivity.kt
 M app-controller/src/main/kotlin/com/livetracker/controller/di/ControllerModule.kt
 M app-controller/src/main/kotlin/com/livetracker/controller/siren/ControllerSirenForegroundService.kt
 M app-controller/src/main/kotlin/com/livetracker/controller/update/ControllerInstallResultReceiver.kt
 M app-controller/src/main/kotlin/com/livetracker/controller/wake/WakeCountdownController.kt
 M app-controller/src/main/kotlin/com/livetracker/controller/wake/WakeHoldAlarmReceiver.kt
 M app-controller/src/main/kotlin/com/livetracker/controller/wake/WakeHoldStore.kt
 M app-tracker/src/main/AndroidManifest.xml
 D app-tracker/src/main/kotlin/com/livetracker/tracker/SetupActivity.kt
 M app-tracker/src/main/kotlin/com/livetracker/tracker/bg/boot/BootRecoveryReceiver.kt
 M app-tracker/src/main/kotlin/com/livetracker/tracker/bg/location/LocationAutoEnabler.kt
 D app-tracker/src/main/kotlin/com/livetracker/tracker/bg/location/LocationEnablePromptActivity.kt
 M app-tracker/src/main/kotlin/com/livetracker/tracker/bg/location/LocationToggleAccessibilityService.kt
 M app-tracker/src/main/kotlin/com/livetracker/tracker/bg/telemetry/HeartbeatScheduler.kt
 M app-tracker/src/main/kotlin/com/livetracker/tracker/bg/update/TrackerInstallResultReceiver.kt
 M app-tracker/src/main/kotlin/com/livetracker/tracker/bg/update/TrackerUpdateManager.kt
 M app-tracker/src/main/res/xml/location_toggle_accessibility.xml
 M core/design-system/src/main/kotlin/com/livetracker/core/designsystem/component/LoadingEscalationBanner.kt
 M core/design-system/src/main/kotlin/com/livetracker/core/designsystem/component/NamedLoadingSkeleton.kt
 M core/design-system/src/main/kotlin/com/livetracker/core/designsystem/component/PostPinLoadingView.kt
 M core/design-system/src/main/kotlin/com/livetracker/core/designsystem/component/SyncingChip.kt
 D core/design-system/src/main/kotlin/com/livetracker/core/designsystem/component/UpdateRow.kt
 M core/domain/src/main/kotlin/com/livetracker/core/domain/diagnostics/ProbeResult.kt
 M core/domain/src/main/kotlin/com/livetracker/core/domain/policy/HeartbeatPolicy.kt
 M core/domain/src/main/kotlin/com/livetracker/core/domain/update/VersionComparison.kt
 M feature/auth/src/main/kotlin/com/livetracker/feature/auth/AuthGateState.kt
 D feature/auth/src/main/kotlin/com/livetracker/feature/auth/AuthScreens.kt
 M feature/auth/src/main/kotlin/com/livetracker/feature/auth/AuthViewModel.kt
 M feature/diagnostics/build.gradle.kts
 D feature/diagnostics/src/main/kotlin/com/livetracker/feature/diagnostics/DiagnosticsScreen.kt
 M feature/diagnostics/src/main/kotlin/com/livetracker/feature/diagnostics/DiagnosticsUiState.kt
 M feature/diagnostics/src/main/kotlin/com/livetracker/feature/diagnostics/DiagnosticsViewModel.kt
 M feature/diagnostics/src/test/kotlin/com/livetracker/feature/diagnostics/DiagnosticsViewModelTest.kt
 M feature/map/src/main/kotlin/com/livetracker/feature/map/AvatarLoader.kt
 M feature/map/src/main/kotlin/com/livetracker/feature/map/ControllerSettingsStore.kt
 M feature/map/src/main/kotlin/com/livetracker/feature/map/HomeDeviceCard.kt
 M feature/map/src/main/kotlin/com/livetracker/feature/map/HomeDeviceDetailsSheet.kt
 M feature/map/src/main/kotlin/com/livetracker/feature/map/HomeDeviceDialogs.kt
 M feature/map/src/main/kotlin/com/livetracker/feature/map/HomeDeviceSelectorPopup.kt
 M feature/map/src/main/kotlin/com/livetracker/feature/map/HomeTopArea.kt
 M feature/map/src/main/kotlin/com/livetracker/feature/map/MapLibreSurface.kt
 M feature/map/src/main/kotlin/com/livetracker/feature/map/MapShellScreen.kt
 M feature/map/src/main/kotlin/com/livetracker/feature/map/MapUiState.kt
 M feature/map/src/main/kotlin/com/livetracker/feature/map/MapViewModel.kt
 D feature/map/src/main/kotlin/com/livetracker/feature/map/SettingsThemeTokens.kt
 M feature/map/src/main/kotlin/com/livetracker/feature/map/SyncingIndicator.kt
 M feature/map/src/main/kotlin/com/livetracker/feature/map/UserSettingsArea.kt
 M feature/map/src/main/kotlin/com/livetracker/feature/map/UserSettingsViewModel.kt
 M feature/map/src/test/kotlin/com/livetracker/feature/map/MapViewModelTest.kt
 M feature/map/src/test/kotlin/com/livetracker/feature/map/UserSettingsTest.kt
 D feature/updates/src/main/kotlin/com/livetracker/feature/updates/UpdatesScreen.kt
?? "app-controller/google-services (1).json"
?? "app-controller/google-services (2).json"
?? app-controller/src/main/kotlin/com/livetracker/controller/update/AutoUpdateArmingInstallerRunner.kt
?? app-controller/src/main/kotlin/com/livetracker/controller/update/AutoUpdateGuardStore.kt
?? app-controller/src/main/kotlin/com/livetracker/controller/update/ControllerAutoUpdateAccessibilityService.kt
?? app-controller/src/main/res/values/strings.xml
?? app-controller/src/main/res/xml/auto_update_accessibility.xml
?? app-tracker/src/main/kotlin/com/livetracker/tracker/bg/update/AutoUpdateGuardStore.kt
?? core/common/src/main/kotlin/com/livetracker/core/common/TraceFormatters.kt
?? core/common/src/test/kotlin/com/livetracker/core/common/TraceFormattersTest.kt
?? core/design-system/src/main/kotlin/com/livetracker/core/designsystem/component/TraceScreenScaffold.kt
?? core/design-system/src/main/kotlin/com/livetracker/core/designsystem/component/UpdateRowV2.kt
?? core/design-system/src/main/kotlin/com/livetracker/core/designsystem/theme/SettingsThemeTokens.kt
?? core/domain/src/main/kotlin/com/livetracker/core/domain/update/InstallerAutoClick.kt
?? core/domain/src/test/kotlin/com/livetracker/core/domain/update/InstallerAutoClickTest.kt
?? core/domain/src/test/kotlin/com/livetracker/core/domain/update/VersionComparisonProbeFilterTest.kt
?? feature/auth/src/main/kotlin/com/livetracker/feature/auth/AuthScreensV2.kt
?? feature/diagnostics/src/main/kotlin/com/livetracker/feature/diagnostics/DiagnosticsScreenV2.kt
?? feature/updates/src/main/kotlin/com/livetracker/feature/updates/UpdatesScreenV2.kt
?? supabase/migrations/202612230003_unhide_tracker_command.sql
?? supabase/migrations/202612230004_revert_unhide_tracker_command.sql
```

*(Note: `camera-mic-baseline-phase0.md` is itself untracked and created by this Phase 0 run.)*

### 3.3 File Inventory (paths + byte sizes, excluding `build/`)

#### `feature/auth`
| Path | Bytes |
|---|---:|
| `feature\auth\build.gradle.kts` | 1350 |
| `feature\auth\hs_err_pid10436.log` | 68070 |
| `feature\auth\src\main\kotlin\com\livetracker\feature\auth\AuthGateState.kt` | 1608 |
| `feature\auth\src\main\kotlin\com\livetracker\feature\auth\AuthScreensV2.kt` | 29592 |
| `feature\auth\src\main\kotlin\com\livetracker\feature\auth\AuthViewModel.kt` | 15735 |
| `feature\auth\src\main\kotlin\com\livetracker\feature\auth\BiometricUnlockHelper.kt` | 1757 |
| `feature\auth\src\main\kotlin\com\livetracker\feature\auth\ControllerPushTokenRegistrar.kt` | 706 |
| `feature\auth\src\main\kotlin\com\livetracker\feature\auth\GoogleCredentialSignIn.kt` | 3944 |
| `feature\auth\src\main\kotlin\com\livetracker\feature\auth\PinCrypto.kt` | 1862 |
| `feature\auth\src\main\kotlin\com\livetracker\feature\auth\PinLockManager.kt` | 9026 |
| `feature\auth\src\main\kotlin\com\livetracker\feature\auth\PinStore.kt` | 2201 |
| `feature\auth\src\test\kotlin\com\livetracker\feature\auth\AuthViewModelTest.kt` | 5453 |
| `feature\auth\src\test\kotlin\com\livetracker\feature\auth\PinCryptoTest.kt` | 1288 |
| `feature\auth\src\test\kotlin\com\livetracker\feature\auth\PinLockManagerTest.kt` | 6392 |

#### `feature/media`
| Path | Bytes |
|---|---:|
| `feature\media\build.gradle.kts` | 939 |
| `feature\media\hs_err_pid15544.log` | 100406 |
| `feature\media\replay_pid15544.log` | 245466 |
| `feature\media\src\main\kotlin\com\livetracker\feature\media\ControllerMediaBackend.kt` | 5199 |
| `feature\media\src\main\kotlin\com\livetracker\feature\media\MediaScreen.kt` | 11046 |
| `feature\media\src\main\kotlin\com\livetracker\feature\media\MediaUiState.kt` | 3274 |
| `feature\media\src\main\kotlin\com\livetracker\feature\media\MediaViewModel.kt` | 22490 |
| `feature\media\src\test\kotlin\com\livetracker\feature\media\MediaViewModelTest.kt` | 21449 |

#### `feature/map`
| Path | Bytes |
|---|---:|
| `feature\map\build.gradle.kts` | 1208 |
| `feature\map\hs_err_pid6820.log` | 65327 |
| `feature\map\src\main\assets\fonts\NotoSansBengali-Bold.ttf` | 144828 |
| `feature\map\src\main\assets\fonts\NotoSansBengali-Regular.ttf` | 143072 |
| `feature\map\src\main\kotlin\com\livetracker\feature\map\AvatarLoader.kt` | 4842 |
| `feature\map\src\main\kotlin\com\livetracker\feature\map\ControllerIdProvider.kt` | 1079 |
| `feature\map\src\main\kotlin\com\livetracker\feature\map\ControllerSettingsStore.kt` | 4111 |
| `feature\map\src\main\kotlin\com\livetracker\feature\map\HomeDesignTokens.kt` | 1404 |
| `feature\map\src\main\kotlin\com\livetracker\feature\map\HomeDeviceCard.kt` | 54559 |
| `feature\map\src\main\kotlin\com\livetracker\feature\map\HomeDeviceDetailsSheet.kt` | 34343 |
| `feature\map\src\main\kotlin\com\livetracker\feature\map\HomeDeviceDialogs.kt` | 15307 |
| `feature\map\src\main\kotlin\com\livetracker\feature\map\HomeDeviceSelectorPopup.kt` | 14118 |
| `feature\map\src\main\kotlin\com\livetracker\feature\map\HomeIcons.kt` | 25953 |
| `feature\map\src\main\kotlin\com\livetracker\feature\map\HomeMotion.kt` | 8285 |
| `feature\map\src\main\kotlin\com\livetracker\feature\map\HomeTopArea.kt` | 13867 |
| `feature\map\src\main\kotlin\com\livetracker\feature\map\LiveMarkerTracker.kt` | 9008 |
| `feature\map\src\main\kotlin\com\livetracker\feature\map\MapLibreSurface.kt` | 25960 |
| `feature\map\src\main\kotlin\com\livetracker\feature\map\MapShellScreen.kt` | 37872 |
| `feature\map\src\main\kotlin\com\livetracker\feature\map\MapStyleFontPatcher.kt` | 10316 |
| `feature\map\src\main\kotlin\com\livetracker\feature\map\MapUiState.kt` | 13673 |
| `feature\map\src\main\kotlin\com\livetracker\feature\map\MapViewModel.kt` | 70835 |
| `feature\map\src\main\kotlin\com\livetracker\feature\map\SyncingIndicator.kt` | 10012 |
| `feature\map\src\main\kotlin\com\livetracker\feature\map\UserSettingsArea.kt` | 46243 |
| `feature\map\src\main\kotlin\com\livetracker\feature\map\UserSettingsViewModel.kt` | 28105 |
| `feature\map\src\main\kotlin\com\livetracker\feature\map\UsersSettingsScreens.kt` | 7419 |
| `feature\map\src\test\kotlin\com\livetracker\feature\map\LiveMarkerTrackerTest.kt` | 5105 |
| `feature\map\src\test\kotlin\com\livetracker\feature\map\MapStyleFontPatcherTest.kt` | 3654 |
| `feature\map\src\test\kotlin\com\livetracker\feature\map\MapUiStateSyncTest.kt` | 7282 |
| `feature\map\src\test\kotlin\com\livetracker\feature\map\MapViewModelSirenTest.kt` | 16496 |
| `feature\map\src\test\kotlin\com\livetracker\feature\map\MapViewModelTest.kt` | 27873 |
| `feature\map\src\test\kotlin\com\livetracker\feature\map\UserSettingsTest.kt` | 10146 |

#### `core/data-local`
| Path | Bytes |
|---|---:|
| `core\data-local\build.gradle.kts` | 669 |
| `core\data-local\schemas\com.livetracker.core.datalocal.db.TraceDatabase\1.json` | 8305 |
| `core\data-local\src\main\AndroidManifest.xml` | 52 |
| `core\data-local\src\main\kotlin\com\livetracker\core\datalocal\crypto\EncryptedPreviewStore.kt` | 4470 |
| `core\data-local\src\main\kotlin\com\livetracker\core\datalocal\crypto\TinkAeadProvider.kt` | 1208 |
| `core\data-local\src\main\kotlin\com\livetracker\core\datalocal\datastore\EncryptedSessionStore.kt` | 2180 |
| `core\data-local\src\main\kotlin\com\livetracker\core\datalocal\datastore\TinkAeadSerializer.kt` | 1859 |
| `core\data-local\src\main\kotlin\com\livetracker\core\datalocal\db\dao\CameraCacheDao.kt` | 3492 |
| `core\data-local\src\main\kotlin\com\livetracker\core\datalocal\db\dao\LocationOutboxDao.kt` | 3558 |
| `core\data-local\src\main\kotlin\com\livetracker\core\datalocal\db\entity\CameraCapabilitiesCacheEntity.kt` | 1573 |
| `core\data-local\src\main\kotlin\com\livetracker\core\datalocal\db\entity\CameraPrefsCacheEntity.kt` | 522 |
| `core\data-local\src\main\kotlin\com\livetracker\core\datalocal\db\entity\CameraSessionMetaCacheEntity.kt` | 750 |
| `core\data-local\src\main\kotlin\com\livetracker\core\datalocal\db\entity\LocationOutboxEntity.kt` | 1436 |
| `core\data-local\src\main\kotlin\com\livetracker\core\datalocal\db\TraceDatabase.kt` | 1472 |
| `core\data-local\src\main\kotlin\com\livetracker\core\datalocal\repository\RoomCameraCacheRepository.kt` | 6124 |
| `core\data-local\src\main\kotlin\com\livetracker\core\datalocal\repository\RoomLocationOutboxRepository.kt` | 3071 |
| `core\data-local\src\main\res\xml\trace_backup_rules_hint.xml` | 671 |
| `core\data-local\src\test\kotlin\com\livetracker\core\datalocal\CameraCachePolicyTest.kt` | 5093 |
| `core\data-local\src\test\kotlin\com\livetracker\core\datalocal\LocationOutboxModelTest.kt` | 2108 |
| `core\data-local\src\test\kotlin\com\livetracker\core\datalocal\TinkAeadSerializerTest.kt` | 3154 |

#### `supabase/migrations`
| Path | Bytes |
|---|---:|
| `supabase\migrations\202612200001_extensions_and_private_helpers.sql` | 3977 |
| `supabase\migrations\202612200002_core_identity_devices_enrollment.sql` | 25258 |
| `supabase\migrations\202612200003_leases_commands_push.sql` | 23566 |
| `supabase\migrations\202612200004_location_geofences_media_updates.sql` | 23165 |
| `supabase\migrations\202612200005_rls_policies_indexes.sql` | 20245 |
| `supabase\migrations\202612200006_pg_cron_webhooks.sql` | 7785 |
| `supabase\migrations\202612200007_fix_geofence_events_tracker_select.sql` | 606 |
| `supabase\migrations\202612200008_verifier_hardening_fixes.sql` | 21371 |
| `supabase\migrations\202612210001_list_active_media_sessions.sql` | 1708 |
| `supabase\migrations\202612210002_dispatch_fcm_admin_grants.sql` | 686 |
| `supabase\migrations\202612210003_remove_enrollment_auto_register.sql` | 7422 |
| `supabase\migrations\202612210004_realtime_messages_broadcast_rls.sql` | 1150 |
| `supabase\migrations\202612210005_realtime_messages_tracker_select.sql` | 1062 |
| `supabase\migrations\202612210006_sync_power_state_from_snapshots.sql` | 2723 |
| `supabase\migrations\202612210007_fix_snapshot_heartbeat_sync.sql` | 3070 |
| `supabase\migrations\202612210008_guard_command_seq_monotonic.sql` | 3478 |
| `supabase\migrations\202612220001_dus_select_and_udp_update_rls.sql` | 1468 |
| `supabase\migrations\202612230001_tighten_issue_command_media_perms.sql` | 4536 |
| `supabase\migrations\202612230002_app_releases_supabase_storage.sql` | 2958 |
| `supabase\migrations\202612230003_unhide_tracker_command.sql` | 5218 |
| `supabase\migrations\202612230004_revert_unhide_tracker_command.sql` | 4867 |

---

## 4. Draft Shared Contract (Controller UI ↔ Tracker Pipeline)

> Both streams build against this single contract. Changes require updating this contract first.
> Reuse existing modules: `:core:domain` (`MediaViewerPolicy`, `MediaViewerMode`, `CommandType`, `LeaseType`, `CameraCache`), `:core:data-local` (`CameraCacheDao`, `RoomCameraCacheRepository`, `EncryptedPreviewStore`), `:core:data-supabase` (`PrivateBroadcastClient`, `SupabaseCommandRepository`, `SupabaseMediaSessionRepository`, `SupabaseLeaseRepository`).

### 4.1 Hard Ceilings & Defaults (Locked Decisions #2, #5, #7)

| Parameter | Default | Hard Ceiling / Range | Notes |
|---|---|---|---|
| Video resolution | `640×480` (480p) | Every Camera2-supported size listed; ceiling `480p` enforced in encoder unless spec widened | UI lists all supported per-lens sizes |
| Video FPS | `15` | Max `24` (hard cap) | Fix `SharedMediaCapturer.DEFAULT_VIDEO_FPS` from `24` → `15` |
| Video bitrate | `600_000` bps (600 kbps) | Max `1_000_000` bps (1 Mbps) at 480p; `auto` or manual | Fix `SharedMediaCapturer.MAX_VIDEO_BITRATE_BPS` from `1_200_000` → `1_000_000` |
| Audio codec / tier | Opus `24–32` kbps (mid) | Tiers: `low` (16 kbps), `mid` (24–32 kbps), `high` (48 kbps) | Default `audio_enabled = true` |
| Audio master clock | ITU-R BT.1359 | `+45 ms` audio-leading / `−125 ms` audio-lagging | Never delay audio; degrade video → pause video |
| Concurrent viewers | 1+ | Max `2` video / `4` audio-only | Owner preempts lowest-priority non-owner; no second-viewer UI indicator |
| Snapshot retention | On-device only | `≤ 120 KB` JPEG, 5-frame LRU, Tink AEAD, 7-day prune | No server archive |

### 4.2 Handshake / Capabilities Payload (`camera_capabilities_v1`)

Keyed in D5 cache by: `device_id` + `tracker_version_code` + `hardware_fingerprint` + `permission_hash`.
Delivered via `camera_discovery` response (Broadcast on `fleet:live:<device_id>` or RPC/table snapshot — see Open Question #2).

```json
{
  "contract_version": 1,
  "device_id": "<uuid>",
  "tracker_version_code": 12,
  "hardware_fingerprint": "<sha256 hex of sorted lens IDs + characteristics + Build.FINGERPRINT>",
  "capabilities_hash": "<sha256 hex of canonical lenses + encoder + permissions>",
  "permission_hash": "<sha256 hex of camera_granted + mic_granted + fgs_latched>",
  "boot_id": "<epoch_ms_or_boot_uuid>",
  "generated_at_epoch_ms": 1767018000000,
  "camera_supported": true,
  "mic_supported": true,
  "wiu_bg_capable": false,
  "max_hw_encoder_instances": 2,
  "permissions": {
    "camera_granted": true,
    "mic_granted": true,
    "fgs_camera_latched": false,
    "fgs_mic_latched": false,
    "fgs_location_latched": true
  },
  "lenses": [
    {
      "camera_id": "0",
      "logical_group": null,
      "lens_facing": "BACK",
      "lens_role": "MAIN",
      "focal_length_mm": 6.81,
      "sensor_orientation_deg": 90,
      "flash": true,
      "supports_480p15": true,
      "supported_resolutions": [
        { "width": 640, "height": 480, "fps_ranges": [[15, 15], [15, 24], [15, 30]] }
      ]
    }
  ]
}
```

- **Cache invalidation rules (Locked Decision #4):**
  - **Soft (non-blocking — show stale + `Syncing…`):** `tracker_version_code` changed, `capabilities_hash` changed, `hardware_fingerprint` changed, `permission_hash` changed, `boot_id` changed, TTL expired (24 h metadata age; 5-min SWR debounce), manual Refresh tapped.
  - **Hard (immediate wipe):** `can_media_video`/`can_media_audio` revocation, user removal, device reassignment, logout, 10-fail PIN wipe.

### 4.3 Command Payloads

Reuses `public.issue_device_command(p_device_id, p_command_type, p_payload)` (3,072 B payload cap, collapse keys from `202612230001`).

1. **`media_start`** (collapse key: `media`, TTL: `30s`)
   ```json
   {
     "contract_version": 1,
     "session_id": "<uuid>",
     "mode": "audio_and_video",
     "camera_id": "0",
     "flash": false,
     "audio_enabled": true,
     "video": {
       "width": 640,
       "height": 480,
       "fps": 15,
       "bitrate_mode": "auto",
       "bitrate_bps": 600000
     },
     "audio": {
       "tier": "mid",
       "bitrate_bps": 28000
     }
   }
   ```
   *Compatibility note:* `202612230001` checks `mode` in `('audio','mic')` → `can_media_audio` and `('video','camera','snapshot')` → `can_media_video`. For `audio_and_video`, see Open Question #1 (must update SQL or send mode value recognized by the RPC).

2. **`media_stop`** (collapse key: `media`, TTL: `30s`)
   ```json
   {
     "contract_version": 1,
     "session_id": "<uuid>",
     "mode": "video",
     "reason": "explicit_close",
     "preempted_viewer_id": null
   }
   ```
   `reason` values: `explicit_close` | `owner_preempt` | `lease_expired` | `ice_timeout` | `sync_degraded_abort`.

3. **`snapshot`** (collapse key: `cmd`, TTL: `60s`, requires `can_media_video`)
   ```json
   {
     "contract_version": 1,
     "camera_id": "0",
     "width": 640,
     "height": 480,
     "flash": false,
     "max_bytes": 122880
   }
   ```
   *Note:* Locked Decision #7 says **snapshot on-device only** (Controller saves captured frame locally via `EncryptedPreviewStore`; tracker delivery path is ephemeral transfer or Broadcast chunk — see Open Question #3).

4. **`camera_discovery`** (NOT yet in `CommandType` enum or SQL `command_type` allowlist!)
   ```json
   {
     "contract_version": 1,
     "known_capabilities_hash": "<sha256_or_null>",
     "known_permission_hash": "<sha256_or_null>",
     "force_refresh": false
   }
   ```
   *Note:* Adding `camera_discovery` to `public.device_commands` requires a forward-only SQL migration + `CommandType` update (see Open Question #2).

### 4.4 Session States

| State (wire) | Meaning | UI Display |
|---|---|---|
| `NEVER_STARTED` | No media session has been opened for this device yet | Cached preview (if any) + "Ready to open" |
| `OPENING` | Lease acquired, `media_start` issued, negotiating STUN-only WebRTC | Cached preview + `Syncing…` |
| `OPEN` | Live ICE connected, tracks flowing (also tracks `SYNC_DEGRADED` sub-flag if BT.1359 violated) | Live frame + audio toggle (ON) + ICE RTT chip |
| `IN_USE` | Camera/mic hardware busy (another app or viewer cap reached) | Clear message + cap/busy error |
| `PERMISSION_DENIED` | `can_media_video`/`can_media_audio` missing, or Android `CAMERA`/`RECORD_AUDIO` denied | Permission-specific message (no retry loop) |
| `FROZEN` | Tracker `:bg` frozen or `wiu_bg_capable == false` (no pre-latched FGS) | Honest status note + keep cached preview |
| `OFF` | Explicitly closed, lease expired, or torn down cleanly | Idle / last on-device preview |

Sub-state flag (when `OPEN`): `sync_state` = `IN_BAND` (`-125 ms ≤ offset ≤ +45 ms`) | `SYNC_DEGRADED` (outside BT.1359 band; drift meter shown).

### 4.5 Lease Rules

- **Open = take lease:** Controller acquires `LeaseType.MEDIA_VIDEO` (if video requested) or `LeaseType.MEDIA_AUDIO` (audio-only) + calls `start_media_session`.
- **Renew:** Every `5_000 ms` (bounded by 15-min hard wake-ceiling, `MAX_SESSION_RENEWALS = 180`), aligned with `MediaTeardownCoordinator.MEDIA_LEASE_TTL_MS = 15_000L`.
- **Close = release:** `NonCancellable` D2 sequential teardown (`stopCapturer` → `stopAudio` → `disposeTracks` → `closePeerConnections` → `releaseEglBase` → `restoreAudioManager` → `stopForeground`), then `end_media_session(sessionId, reason)` and `release_lease(controllerId, deviceId, leaseType)`.
- **Owner preemption:** If cap reached (2 video / 4 audio), owner preempts lowest-priority non-owner viewer via `media_stop` with `reason = "owner_preempt"`.
- **No viewer leak on start failure:** If `start_media_session` fails after lease acquisition, immediately release the acquired lease (already implemented in `MediaViewModel.handleStartSessionFailure`).

### 4.6 Named Error Strings

| Error Code | Source | Meaning |
|---|---|---|
| `MEDIA_VIDEO_LIMIT_REACHED` | `MediaViewerPolicy` / `SharedMediaCapturer` | Max 2 concurrent video viewers @480p reached |
| `MEDIA_AUDIO_LIMIT_REACHED` | `MediaViewerPolicy` / `SharedMediaCapturer` | Max 4 concurrent audio-only viewers reached |
| `MEDIA_WIU_BG_NOT_CAPABLE` | `SharedMediaCapturer` / `TrackerCommandConsumer` / `SnapshotFallbackUploader` | Background camera/mic capture refused (`wiu_bg_capable == false`) |
| `MEDIA_VIEWER_NOT_FOUND` | `SharedMediaCapturer` | Mode switch / action for unattached viewer ID |
| `MEDIA_PERMISSION_DENIED` | Contract (new) | Android `CAMERA`/`RECORD_AUDIO` or server `can_media_*` denied |
| `MEDIA_CAMERA_IN_USE` | Contract (new) | Camera2 `CAMERA_IN_USE` / `MAX_CAMERAS_IN_USE` |
| `MEDIA_ICE_FAILED` | Contract (new) | STUN-only ICE failed after debounced restarts (CGNAT fallback triggered) |
| `MEDIA_SYNC_DEGRADED` | Contract (new) | Measured A/V offset outside ITU-R BT.1359 (`+45/−125 ms`) |
| `MEDIA_TRACKER_FROZEN` | Contract (new) | Tracker did not answer within timeout (process frozen/offline) |
| `MEDIA_CAPABILITY_STALE` | Contract (new) | Cached capabilities hash mismatch (non-blocking soft refresh) |
| `INVALID_MEDIA_MODE` | SQL `issue_device_command` | Payload `mode` not recognized by RPC |
| `FORBIDDEN_PERMISSION` | SQL `issue_device_command` | Caller lacks `can_media_video` / `can_media_audio` |

---

## 5. Open Questions & Manual Checks Required (Live `trace`: `zuwvofltmhrbakpvovgv`)

### 5.1 SQL Checks for User (Supabase SQL Editor on live `trace`)

Since this environment's Supabase MCP points to the **old** project, please run these read-only queries on live `trace` (`zuwvofltmhrbakpvovgv`):

```sql
-- 1. Confirm live enrolled fleet device IDs (resolve 2e0d3a0c-... vs 5ce67566-...)
select id, display_name, manufacturer, model, enrolled_at, revoked_at, last_seen_at
from public.devices
order by enrolled_at desc;

-- 2. Confirm 202612230001 per-payload media perm tightening is applied
select position('can_media_audio' in prosrc) > 0 as has_audio_check,
       position('can_media_video' in prosrc) > 0 as has_video_check,
       position('INVALID_MEDIA_MODE' in prosrc) > 0 as has_mode_check
from pg_proc
where proname = 'issue_device_command';

-- 3. Confirm list_active_media_sessions RPC exists
select proname, pg_get_function_identity_arguments(oid)
from pg_proc
where proname = 'list_active_media_sessions';

-- 4. Check applied migrations history
select version, name
from supabase_migrations.schema_migrations
where version >= '202612210001'
order by version;
```

And in the Supabase Dashboard → **Edge Functions**, check whether `cleanup-ephemeral-transfers` is deployed and scheduled (hourly/15m).

### 5.2 Open Design / Contract Questions Before Implementation

1. **`audio_and_video` permission check in `issue_device_command`:** `202612230001` only recognizes `audio`/`mic` and `video`/`camera`/`snapshot` — `audio_and_video` returns `INVALID_MEDIA_MODE`. Should a forward migration add `audio_and_video` requiring **both** `can_media_audio` AND `can_media_video`?
2. **`camera_discovery` transport:** Should `camera_discovery` be a new `command_type` in `public.device_commands` (requires migration) or a private Broadcast event on `fleet:live:<device_id>` (zero migration, works while awake)? How should capabilities be persisted server-side for fetch-while-sleeping (e.g., `device_health_snapshots.forensics` vs a new column)?
3. **Snapshot delivery path:** Locked Decision #7 states "snapshot on-device only" — confirm whether tracker sends the ≤120 KB encrypted JPEG via ephemeral Storage (with immediate delete after ACK) or directly over WebRTC DataChannel / Broadcast, and Controller persists only locally in `EncryptedPreviewStore`.
4. **Tracker FGS architecture decision:** `app-tracker/src/main/AndroidManifest.xml` currently declares zero Activities and only `FOREGROUND_SERVICE_LOCATION`. On Android 14+, background camera/mic capture requires an already-running `camera|location|microphone` FGS latched from a visible Activity. How do we handle the one-time attended setup across the 4 fleet phones while preserving headless operation?
5. **Reconciling `SharedMediaCapturer` constants:** Update `DEFAULT_VIDEO_FPS` (`24` → `15`) and `MAX_VIDEO_BITRATE_BPS` (`1_200_000` → `1_000_000`) / nominal default (`600_000`) during the tracker stream to match Locked Decision #2.
6. **Legacy `202612230003` / `202612230004` untracked migrations:** Confirm whether either was applied to live `trace` (they are untracked on disk).
7. **Live device ID mismatch:** Resolve `2e0d3a0c-...` vs `5ce67566-fab5-4f49-9ada-6c2d299c681b` and record all 4 fleet device UUIDs from Query #1 above.
