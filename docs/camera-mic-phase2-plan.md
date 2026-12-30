# Camera + Mic — Phase 2 Plan

> **Scope:** Research & plan only. No code changes, no build, no commit/push.  
> **Baseline:** Branch `main`, HEAD `501998f` (working tree left untouched except this document).  
> **Rule:** Reuse existing contracts, repositories, and design tokens first (`search-first-reuse`). Zero paid TURN/SFU, zero root.

---

## 1. SYNC STUCK — Root-Cause Diagnosis

Observed on controller screenshot:
- Session badge stuck on **`OPENING`**, top-right **`Cache syncing...`** forever.
- Video card stuck on **`Waiting for live frame... Snapshot fallback (Active (3 s), on-device only) · STUN-only WebRTC (640x480) awaiting tracker SDP answer; using encrypted JPEG snapshot fallback.`**
- **`Audio ON`** toggle with **`Sync --`** and **`ICE --`**.
- **`CAMERAS (0)`** · **`Syncing camera list from tracker...`** forever.
- Separate **`AUDIO QUALITY TIER`** card below mode buttons.

### Root Cause Chain (4 Independent Breaks)

| # | Break | Exact File & Symbol Evidence | Why Nothing Arrives |
|---|---|---|---|
| **A** | **Controller WebRTC backend is a stub** | `app-controller/src/main/kotlin/com/livetracker/controller/di/ControllerModule.kt:229-232` (`provideControllerMediaBackend` → `StunOnlyWebRtcMediaBackend`)<br>`feature/media/src/main/kotlin/com/livetracker/feature/media/ControllerMediaBackend.kt:134-171` (`isLiveWebRtcAvailable = false`, `connect()` immediately emits `MediaBackendEvent.CgnatFallbackRequired` with the exact screenshot string) | Controller never creates a `PeerConnection`, never calls `createOffer()`, never sends `webrtc_signal` over `PrivateBroadcastClient`, and never listens for an SDP `answer`. `MediaViewModel.kt:607-618` flips `connectionState = SNAPSHOT_FALLBACK` while leaving `sessionState = OPENING` (contradictory state). |
| **B** | **Controller never issues `MEDIA_START` (or `WAKE`)** | Codebase-wide search shows **0** callers of `commandRepository.issueCommand(..., CommandType.MEDIA_START, ...)` in `app-controller` or `feature/media`.<br>`MediaViewModel.kt:191-196` only calls `acquireSessionAndLease()` + `connectBackend()`.<br>`MediaViewModel.kt:837-858` (`persistPrefsAndApply`) calls no-op `backend.applyStreamConfig()` (`ControllerMediaBackend.kt:112-122`) and `cameraCacheRepository.savePrefs()`. | Tracker in `SLEEP_STANDBY` never gets an FCM `CollapseKey.MEDIA` / `WAKE` push and never executes `handleMediaStartCommand()` (`BgGraph.kt:426-508`). No camera/mic capture or WebRTC listener is started for the session. |
| **C** | **Tracker `camera_discovery` listener is asleep + race + no timeout** | `app-tracker/src/main/kotlin/com/livetracker/tracker/bg/BgGraph.kt:617-657` (`ensureMediaBroadcastListenersStarted`) is only called at:<br>1. `TraceFirebaseMessagingService.kt:136` (on FCM arrival)<br>2. `HeartbeatCheckInWorker.kt:78` (15–30 min periodic check-in)<br>3. `BgGraph.kt:481` (inside `handleMediaStartCommand`, never called)<br>**NOT** called in `BgGraph.kt:135-145` (`syncHeartbeatLoop`).<br>`core/data-supabase/src/main/kotlin/com/livetracker/core/datasupabase/realtime/PrivateBroadcastClient.kt:85-88` uses `isPrivate = true`, `receiveOwnBroadcasts = false`, `acknowledgeBroadcasts = false` (ephemeral, no persistence).<br>`MediaViewModel.kt:109` & `184`: `observeCapabilitiesBroadcast()` and `dispatchCameraDiscovery()` race in parallel before `subscribe(blockUntilSubscribed = true)` completes.<br>`MediaViewModel.kt:284-289`: no timeout on `camera_capabilities_v1` wait → `isCapabilitiesSyncing` stays `true` forever. | When tracker is asleep/frozen, the Broadcast message is dropped silently. Even when awake, controller can broadcast before its own receive subscription is ready. Without a discovery timeout, `CAMERAS (0)` + `Syncing camera list from tracker…` spins indefinitely. |
| **D** | **Tracker `TrackerMediaFgs` latch, hardcoded 480p clamp & silent SDP/Camera2 errors** | `app-tracker/src/main/kotlin/com/livetracker/tracker/bg/media/TrackerMediaFgs.kt:141-147` (`isCameraLatched` / `isMicLatched` in-memory `@Volatile` flags).<br>`app-tracker/src/main/kotlin/com/livetracker/tracker/bg/BgGraph.kt:459-468` fails with `MEDIA_WIU_BG_NOT_CAPABLE` if not latched.<br>`app-tracker/src/main/kotlin/com/livetracker/tracker/bg/BgGraph.kt:483-487` ignores `video.width`/`height`/`fps` in `media_start` payload.<br>`app-tracker/src/main/kotlin/com/livetracker/tracker/bg/media/StreamWebRtcMediaBackend.kt:116-117` clamps capture size to `640×480`.<br>`StreamWebRtcMediaBackend.kt:299-310` & `445-505` swallow `setRemoteDescription` / `createAnswer` / `setLocalDescription` errors and return `AppResult.Success(Unit)`. | Even after wiring Breaks A–C: (1) if `MediaSetupActivity` wasn't run in the current `:bg` process lifetime, capture fails; (2) tracker ignores requested resolution and clamps to 480p; (3) SDP or Camera2 failures are hidden instead of reported to controller. |

### Secondary Bug Noted
- `MediaScreenV2.kt:198-203` renders `AudioTierCard` inline when `mode == AUDIO_ONLY`, AND `QualityControlsSheetContent` (`MediaScreenV2.kt:948-968`) duplicates it.

---

## 2. UI Compact + Organized Redesign

Reuses `TraceScreenScaffold`, `TraceCard`, `SyncingChip`, `FilterChip`, `LocalSettingsColors`, and `SettingsTokens` — **no new design tokens**.

### Key Changes
1. **REMOVE** the separate `AUDIO QUALITY TIER` card (`AudioTierCard` at `MediaScreenV2.kt:785-811`) AND remove the duplicate block in `QualityControlsSheetContent` (`MediaScreenV2.kt:948-968`).
2. **Replace** with **3 compact inline buttons** (`Low` / `Medium` / `High`) directly inside the Audio control strip (under the level meter). Tapping selects `AudioQualityTier.LOW` (16 kbps) / `MID` (24–32 kbps) / `HIGH` (48 kbps). No descriptions, no section header, no `"Active"` text badge.
3. **Keep** the `Audio ON` toggle + `Sync` chip + `ICE` chip.
4. **Keep** the mode buttons (`Camera` / `Audio only` / `Both`).
5. **Keep** the caps line and make it **dynamic** based on selected resolution + audio tier:
   - e.g. `default 600 kbps / max 1 Mbps @640×480 · FPS 15 / max 24 · Opus 24–32 kbps`
   - updates `@WxH` when the user picks a resolution from the dropdown, and updates `Opus ...` when Low/Medium/High changes.
6. **Combine** camera selector + resolution dropdown into one compact card (no wasted vertical space).
7. **Show honest state** on the video area: if `SNAPSHOT_FALLBACK` because tracker is asleep/offline/unlatched, do not leave the top pill stuck on `OPENING`.
8. **Show timed discovery failure** when `camera_capabilities_v1` does not arrive within `DISCOVERY_TIMEOUT_MS` (e.g. 10 s): stop spinner, show reason + `Retry` button.

### Target Layout (Top → Bottom, Single Scrollable Screen)

```text
┌──────────────────────────────────────────────────────────┐
│ ←  <Device Label>                    [Syncing] [Refresh] │
├──────────────────────────────────────────────────────────┤
│ ● <SESSION STATE>                   <N lenses / Stale>   │
├──────────────────────────────────────────────────────────┤
│ ┌──────────────────────────────────────────────────────┐ │
│ │                                                      │ │
│ │         Video Surface (EGL / Cached Preview)         │ │
│ │         + Honest state / Snapshot age badge          │ │
│ │                                                      │ │
│ └──────────────────────────────────────────────────────┘ │
├──────────────────────────────────────────────────────────┤
│ Audio ON  [Sync --] [ICE --]                    [  ●]   │
│ ▓▓▓▓▓▓░░░░░░░░░░░░░░░░░░░░░░░░░░░░ (level meter)        │
│ [  Low  ]  [• Medium •]  [  High  ]   ← 3 inline btns   │
├──────────────────────────────────────────────────────────┤
│ Camera: [ Back · MAIN (#0) ▾ ]  Res: [ 1280×960 ▾ ]     │
│         (Aspect locked 4:3 · max 4032×3024)              │
├──────────────────────────────────────────────────────────┤
│ [ Camera ]  [• Audio only •]  [ Both ]                   │
│ default 600 kbps / max 1 Mbps @480p · FPS 15 / max 24    │
│ · Opus 24–32 kbps                          (dynamic)     │
├──────────────────────────────────────────────────────────┤
│ [     Controls (FPS / Bitrate / Flash)    ] [ Retry ICE ]│
├──────────────────────────────────────────────────────────┤
│ (Conditional) Error / Failure banner with Retry action   │
└──────────────────────────────────────────────────────────┘
```

*Notes:*
- `Controls` sheet keeps only **FPS slider**, **Bitrate Auto/Manual + slider**, and **Flash toggle** (if lens supports flash). Resolution and Audio Quality now live directly on the main screen.
- When `mode == AUDIO_ONLY`, the resolution dropdown is disabled/dimmed (or hidden) while the camera selector stays accessible so the user can pre-select before switching to `Camera`/`Both`.
- BT.1359 drift meter remains conditional (only shown when `avSyncOffsetMs != null`).
- Snapshot cadence chip row remains conditional (only shown in `SNAPSHOT_FALLBACK` or `FROZEN`).

---

## 3. Video Resolution Selection (Per-Camera, Ratio-Locked)

### Data Source (Zero New Enumeration Round-Trip)
Reuse `CameraCapabilitiesV1.lenses[i].supportedResolutions` already enumerated by `Camera2CapabilitiesEnumerator.kt:159-189` and delivered via `camera_capabilities_v1` Realtime broadcast (`CameraCapabilitiesContract.kt:99-119`).

### Ratio-Lock Algorithm (Pure Kotlin helper in `core/domain/media/`)
Add a small pure helper (e.g. `CameraResolutionFilter.filterByMaxAspectRatio(resolutions: List<SupportedResolution>): RatioLockedResolutions`) with unit tests:
1. If `resolutions` is empty → return empty list, `maxAspectRatio = null`.
2. Sort descending by pixel area (`width * height`), tie-breaking by `width`.
3. Define **max resolution** = first item (`maxRes`).
4. Compute **locked ratio** using normalized long-side / short-side ratio: `targetRatio = max(maxRes.width, maxRes.height).toDouble() / min(maxRes.width, maxRes.height).toDouble()` (and display GCD label e.g. `4:3`, `16:9`).
5. Keep **only** resolutions whose normalized ratio matches `targetRatio` within tolerance `RATIO_EPSILON = 0.02` (handles sensor rounding like `640×480` vs `1920×1440` vs `1440×1080`).
6. Deduplicate by `(width, height)` and sort **descending by area** so the **top entry in the dropdown is always the camera's max resolution**.
7. **No "mid" tier** — every matching hardware-supported resolution is listed directly in the dropdown.
8. **Per-camera:** switching from e.g. Front to Back Main or Back Ultrawide recomputes the locked ratio and dropdown list solely from that lens's `supportedResolutions`. Default selection when switching lens: keep previous resolution if present in the new lens's filtered list; otherwise select the max entry (or closest `<= 480p` if enforcing bandwidth cap — decision flagged in Phase 3 below).

### Required Tracker-Side Fix for Resolutions > 480p
- `StreamWebRtcMediaBackend.kt:116-117` currently clamps `widthPx`/`heightPx` to `MediaHardCaps.DEFAULT_VIDEO_WIDTH` (640) / `DEFAULT_VIDEO_HEIGHT` (480).
- `BgGraph.kt:483-487` ignores `video.width` / `video.height` / `video.fps` from the `media_start` JSON payload.
- **Change needed:** Parse `video.width`, `video.height`, `video.fps` from `media_start` payload (validating against the selected lens's `supportedResolutions` — never invent a size), pass them to `SharedMediaCapturer` / `StreamWebRtcMediaBackend`, and remove the hard 640×480 clamp inside `startVideoCapturer()` (keeping bitrate hard cap at 1 Mbps and FPS cap at 24 unless user approves raising them).

---

## 4. Camera Access Failure Handling

### Holding-App Identification Verdict (No Root)
> **VERDICT: Identifying or naming the holding app is IMPOSSIBLE from a non-root, non-system Android app.**

Evidence from Android public APIs:
- `CameraManager.AvailabilityCallback.onCameraUnavailable(String cameraId)` passes **only** `cameraId` — no UID, PID, or package name.
- `CameraDevice.StateCallback.onError(CameraDevice camera, int error)` passes only integer codes (`ERROR_CAMERA_IN_USE = 1`, `ERROR_MAX_CAMERAS_IN_USE = 2`, `ERROR_CAMERA_DISABLED = 3`, `ERROR_CAMERA_DEVICE = 4`, `ERROR_CAMERA_SERVICE = 5`) — no caller info.
- `dumpsys media.camera` requires `android.permission.DUMP` (`signature|privileged` / shell / root).
- `ActivityManager.getRunningAppProcesses()` only returns the caller's own process on Android 5.1+.
- `UsageStatsManager` does not expose active camera hardware ownership.
- **Consequence:** For `CAMERA_IN_USE` / `MAX_CAMERAS_IN_USE`, the error message must NOT guess or fabricate an app name. It must state clearly that the camera is already in use by another app, suggest closing the other camera app, and offer **Retry** + **Audio only** fallback.

### Failure Taxonomy & Handling Matrix

| # | Failure Mode | Android / System Signal (Tracker) | Wire Error Code | User-Facing Message (Controller) | Retry / Fallback |
|---|---|---|---|---|---|
| 1 | **Camera already in use by another app** | `CameraAccessException.CAMERA_IN_USE` (4) or `MAX_CAMERAS_IN_USE` (5); `StateCallback.onError(1 or 2)` | `MEDIA_CAMERA_IN_USE` | `"Camera is already in use by another app. Close the other camera app and try again."` | **Retry** button + **Audio only** fallback + cached preview |
| 2 | **Camera disconnected** | `CameraAccessException.CAMERA_DISCONNECTED` (2); `StateCallback.onDisconnected(camera)` | `MEDIA_CAMERA_DISCONNECTED` *(new)* | `"Selected camera was disconnected. Choose another lens or try again."` | Re-enumerate lenses + **Retry** + switch-lens prompt |
| 3 | **Permission revoked mid-session** | `SecurityException` on `openCamera` / `getCameraCharacteristics` / `AudioRecord`, or `PermissionChecker` false | `MEDIA_PERMISSION_DENIED` | `"Camera (or mic) permission was revoked on the tracker. Re-grant it on the tracker phone."` | No auto-retry loop; disable affected mode buttons; keep the other mode (e.g. Audio only if cam revoked) |
| 4 | **Camera disabled by policy** | `CameraAccessException.CAMERA_DISABLED` (1); `StateCallback.onError(3)` | `MEDIA_CAMERA_DISABLED` *(new)* | `"Camera is disabled by device policy or privacy toggle on the tracker."` | No auto-retry; suggest checking system Camera access toggle / MDM policy; offer **Audio only** |
| 5 | **Hardware / camera service error** | `CameraAccessException.CAMERA_ERROR` (3); `StateCallback.onError(4 or 5)` | `MEDIA_CAMERA_HARDWARE_ERROR` *(new)* | `"Tracker camera reported a hardware/service error (code N). Try again or switch lens."` | 1 automatic backoff retry (2 s), then **Retry** + switch lens + snapshot fallback |
| 6 | **SDP / signaling timeout (no answer)** | Controller waits `SDP_ANSWER_TIMEOUT_MS` (12 s) after sending offer + `MEDIA_START` | `MEDIA_SDP_TIMEOUT` *(new)* | `"No WebRTC answer from tracker within 12 s. Check tracker connection and try again."` | Offer **Retry** + fall back cleanly to encrypted JPEG snapshot fallback (if tracker reachable) |
| 7 | **Tracker asleep / offline / FGS not latched** | No heartbeat / `camera_discovery` timeout (10 s) / `MEDIA_WIU_BG_NOT_CAPABLE` | `MEDIA_WIU_BG_NOT_CAPABLE` / `MEDIA_TRACKER_FROZEN` | Asleep/offline: `"Tracker is asleep or unreachable. Wake tracker or wait for check-in."`<br>Not latched: `"Tracker background camera service isn't active. Run one-time setup on tracker."` | Show cached preview if available; **Wake & Retry** button (or setup hint for `WIU_BG_NOT_CAPABLE`) |
| 8 | **Enumeration returning empty (`0` lenses)** | `CameraManager.cameraIdList` is empty or all lenses threw exceptions | `MEDIA_NO_CAMERAS` *(new)* | `"Tracker reported 0 cameras available. Check permissions or hardware and tap Retry."` | Stop syncing spinner; show **Retry Discovery** + allow **Audio only** if `micSupported == true` |

---

## 5. Phased Implementation Plan

> Execute strictly one phase at a time after user approval. No phase starts until the previous phase passes verification with pasted output.

### Phase 2.1 — Diagnose & Fix Sync Stuck (Discovery + Wake + WebRTC Signaling)
- **Changes:**
  1. `BgGraph.kt`: Call `ensureMediaBroadcastListenersStarted(deviceId)` inside `syncHeartbeatLoop()` whenever entering `AWAKE_LIVE` or `MEDIA_ACTIVE` (cancel when entering `SLEEP_STANDBY` if desired).
  2. `MediaViewModel.kt`:
     - Await `PrivateBroadcastClient` subscription ready before calling `dispatchCameraDiscovery()` (eliminates subscribe/broadcast race).
     - Add `DISCOVERY_TIMEOUT_MS` (10 s) so `isCapabilitiesSyncing` always terminates cleanly instead of spinning forever.
     - Dispatch `CommandType.MEDIA_START` (with `session_id`, `mode`, `camera_id`, `width`, `height`, `fps`, `bitrate_mode`, `bitrate_bps`, `audio.tier`, `flash`) when opening a live session, waking the tracker via existing FCM `CollapseKey.MEDIA`.
     - Send `CommandType.MEDIA_STOP` on `closeAndTeardown()`.
     - Reconcile `sessionState` so `OPENING` + `SNAPSHOT_FALLBACK` never contradict each other.
  3. `ControllerMediaBackend.kt` + `ControllerModule.kt`:
     - Replace stub `StunOnlyWebRtcMediaBackend` with a real STUN-only Stream WebRTC `PeerConnection` backend using `PrivateBroadcastClient` for `webrtc_signal` (`offer` / `answer` / `ice_candidate`).
     - Wire real `getStats()` → `AvSyncUpdated` and `IceStatsUpdated` (populating `Sync` & `ICE` chips).
     - Add `SDP_ANSWER_TIMEOUT_MS` (12 s) emitting a typed failure/fallback event.
  4. `StreamWebRtcMediaBackend.kt`:
     - Stop swallowing `setRemoteDescription` / `createAnswer` / `setLocalDescription` errors; broadcast typed `webrtc_error` back on `webrtc_signal`.
     - Guard `createCamera2Capturer()` + `startCapture()` so failures propagate to controller.
- **Evidence Expected:** Unit tests for discovery timeout, `MEDIA_START` payload issuance, SDP offer/answer handshake (faked broadcast), and `sessionState` transitions.
- **Pixel Verification Steps (User):**
  1. Confirm `TrackerMediaFgs` is latched (run `MediaSetupActivity` once if `:bg` was restarted).
  2. With tracker in Sleep, open live session on controller.
  3. Verify tracker wakes (logcat `TraceFcmService` + `TrackerCommandConsumer` shows `MEDIA_START`), `camera_capabilities_v1` arrives within 10 s, `CAMERAS (N)` shows `N > 0`.
  4. Verify SDP offer → answer completes, `sessionState` becomes `OPEN · LIVE`, live video/audio flows, and `Sync` / `ICE` chips populate (not `--`).

### Phase 2.2 — Compact & Organized UI
- **Changes:**
  1. `MediaScreenV2.kt`:
     - Remove `AudioTierCard` and duplicate audio tier block in `QualityControlsSheetContent`.
     - Add 3 inline buttons (`Low` / `Medium` / `High`) inside `AudioControlStrip`.
     - Make the caps line dynamic from `selectedResolution` + `audioTier`.
     - Consolidate camera selector + resolution dropdown into one compact card (placeholder wired in Phase 2.3).
     - Add timed discovery failure state with `Retry` button.
- **Evidence Expected:** Unit/state tests verifying dynamic caps string formatting; `assembleDebug` + `lintDebug` clean.
- **Pixel Verification Steps (User):**
  1. Open live session on Pixel; confirm no separate `AUDIO QUALITY TIER` section appears in main screen or `Controls` sheet.
  2. Confirm `Low` / `Medium` / `High` inline buttons work and update the caps line's `Opus ...` segment.
  3. Confirm layout fits cleanly on screen with minimal scrolling.

### Phase 2.3 — Per-Camera Ratio-Locked Video Resolution Dropdown
- **Changes:**
  1. `core/domain/media/CameraCapabilitiesContract.kt` (or new `CameraResolutionFilter.kt`): Add pure `filterByMaxAspectRatio()` helper + unit tests covering 4:3, 16:9, mixed ratios, deduplication, empty list, and descending order.
  2. `MediaUiState.kt` + `MediaViewModel.kt`: Expose `lockedAspectRatioLabel` and `filteredResolutionsForSelectedLens`; update `selectCamera()` and `selectResolution()`.
  3. `MediaScreenV2.kt`: Add compact per-camera resolution dropdown (top entry = max resolution; no `"mid"` tier).
  4. `BgGraph.kt` + `StreamWebRtcMediaBackend.kt`: Parse `video.width`/`height`/`fps` from `media_start`, validate against selected lens capabilities, and lift the hardcoded `640×480` clamp in `startVideoCapturer()`.
- **Evidence Expected:** Unit tests for `filterByMaxAspectRatio()` + tracker payload parsing tests.
- **Pixel Verification Steps (User):**
  1. Select Front camera → note locked max ratio and verify every dropdown item has that exact ratio with max at the top.
  2. Switch to each Back camera (Main / Ultrawide / Telephoto) → verify each shows its own max ratio and matching resolutions.
  3. Pick a resolution and verify the caps line `@WxH` updates and tracker logcat logs the chosen capture size.

### Phase 2.4 — Camera Access Failure Handling
- **Changes:**
  1. `core/domain/media/CameraCapabilitiesContract.kt`: Add missing error codes (`MEDIA_CAMERA_DISCONNECTED`, `MEDIA_CAMERA_DISABLED`, `MEDIA_CAMERA_HARDWARE_ERROR`, `MEDIA_SDP_TIMEOUT`, `MEDIA_NO_CAMERAS`).
  2. `StreamWebRtcMediaBackend.kt` + `Camera2SnapshotCapturer.kt`: Map every `CameraAccessException` reason, `CameraDevice.StateCallback.onError()` code, `onDisconnected()`, `SecurityException`, and empty `cameraIdList` to the exact error codes above and emit them over `webrtc_signal` / command result.
  3. `MediaViewModel.kt` + `MediaScreenV2.kt`: Handle all 8 failure modes with the exact messages, retry policies, and Audio-only / cached-preview fallbacks from Section 4.
- **Evidence Expected:** Unit tests covering all 8 error code mappings and retry/fallback state transitions.
- **Pixel Verification Steps (User):**
  1. **In use:** Open stock Camera app on tracker, then open live video on controller → verify `"Camera is already in use by another app. Close the other camera app and try again."` + **Retry** + **Audio only**. Close Camera app, tap **Retry** → video starts.
  2. **Permission revoked:** Revoke Camera permission in Android Settings → verify `"permission was revoked"` message, no retry loop, Audio only still works.
  3. **Empty / asleep / timeout:** Test with tracker offline / airplane mode → verify discovery stops after 10 s and SDP times out after 12 s with clear Retry + snapshot fallback messaging.

---

## 6. Open Decisions for User Approval Before Implementation
1. **Default resolution on lens select:** Pick the camera's **max** resolution (top dropdown item) or default to **closest ≤ 480p** (matches existing 1 Mbps cap) while letting the user pick higher from the dropdown?
2. **Bitrate cap for > 480p:** Keep the existing `1 Mbps` hard cap even when the user selects 720p/1080p+, or scale the cap by resolution tier?
3. **Foreground service note:** Confirm whether `MediaSetupActivity` should remain manual (`adb shell am start ...`) after reboot/process death (current design, zero tracker UI).
