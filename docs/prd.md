# PRD — Trace (Tracker + Controller)

**Source:** `final-plan.md` (approved by the user 2026-12-20 00:46) + the 5
locked Gemini designs for the user's 2026-12-20 08:50 decisions. Where this
PRD and Gemini's audit PDF disagree, the final plan wins. **No technology in
the requirement statements below** — technology lives in
`docs/technical-design.md`.

## 1. Problem

The owner needs to see, at any moment, where their tracked phones are and
what state they are in, wake a sleeping tracker on demand, look through its
camera, listen to audio, pull files, and know when it crosses a boundary —
without the tracker app ever announcing itself, and without paying for any
service.

## 2. Users and roles

- **Owner** — the fleet owner. Google sign-in. Full control: wake/sleep,
  camera, audio, files, geofences, diagnostics, user management, PIN.
- **User** — a tracked-phone user. Google sign-in. Sees only what the owner
  allows; permission-gated UI hides controls they must not see (hidden
  controls leave zero empty space).
- Exactly two roles. No admin. All settings live inside User Details.

## 3. Goals

- Open the controller and see live fleet state — never a wrong OFFLINE.
- Wake any tracker within seconds and watch it auto-sleep when nobody
  is watching.
- View camera/audio live (or a fresh encrypted snapshot when video cannot
  connect), pull files, and get geofence alerts only for fresh crossings.
- Survive force-stop, reboot, Doze, OEM killers, and network loss without
  losing queued data.

## 4. Non-goals / out of scope for v1

- No paid TURN/SFU, no paid tiers of any service, no permanent archive
  (retention: 30 days).
- No tracker UI of any kind, no pairing flow, no tracker account system.
- No remote location-on or background camera/mic on stock unrooted phones
  beyond Android's tap-to-accept limits (accepted limitation).
- No admin role. No email+password login. No fleet-data prefetch before PIN.
- Future expansion (more users, self-hosted/paid swaps) must not be blocked,
  but is not built in v1.

## 5. End-to-end journeys

**J1 — Owner opens the controller (live-first).** Owner unlocks with PIN/
biometric → personalized loading names what is loading and shows last-signal
time → per-device rows show a "Syncing" dot until the first live frame or
lease check resolves → live map with markers. Never a blank screen, never a
false OFFLINE on frame 1.

**J2 — Wake a sleeping tracker.** Owner opens a tracker → controller takes a
renewable 60 s viewer lease → tracker wakes and streams live location →
owner closes → lease releases → tracker auto-sleeps. Owner may take a
15-min "Keep Awake" hold. The tracker never stays awake forever (15-min
local hard ceiling).

**J3 — Look through the camera.** Owner opens Camera → cached last frame
shows instantly → live WebRTC negotiates → video (max 2 viewers @480p) or
encrypted periodic JPEG snapshot when video cannot connect → closing the
screen (or the 15 s media lease expiring) tears everything down in order.

**J4 — Geofence crossing.** Owner draws a ≥3-point fence → tracker detects
a fresh crossing with real `crossed_at` → owner gets an alarm only for
fresh events past the ack watermark (no alarm for old crossings when the
controller opens).

## 6. Functional requirements

Each requirement has a priority (P0 = must, P1 = should) and a testable
acceptance check. Feature ids in brackets map to `docs/features/`.

### Tracker — location & wake

- **FR-1 (P0) [B1]** Background work runs in a lean UI-free `:bg` process;
  no UI initialisation happens there. *Check: kill the UI process; `:bg`
  keeps running; no UI code executes in `:bg`.*
- **FR-2 (P0) [B2]** Live location is sent immediately when awake, with no
  pairing dependency, at an adaptive rate (fast/medium/slow), and duplicate
  points are dropped before upload. *Check: move the phone; a new point
  arrives within the fast interval; standing still for 15 min produces no
  duplicate upload.*
- **FR-3 (P0) [B3]** Location uses three tiers: low-power sleep sampling,
  high-accuracy live tracking, and a one-shot probe. *Check: in sleep the
  phone batches samples and uses no foreground service; awake it tracks at
  the live rate.*
- **FR-4 (P0) [B4]** A wake command reliably wakes the tracker, with a
  visible notification on every wake and a fallback when push is
  deprioritised. *Check: send Wake from the controller; the tracker wakes
  and shows its wake notification; with push delayed, the fallback wakes
  it within its window.*
- **FR-5 (P0) [B5]** First-launch onboarding guides the user through
  manufacturer-specific battery/permission whitelisting (Infinix/XOS,
  Xiaomi, Samsung). *Check: on each OEM, the wizard names the exact
  manufacturer settings and the tracker survives a reboot + a night idle.*
- **FR-6 (P0) [B6]** Tracker power is a deterministic 3-state machine
  (SLEEP_STANDBY / AWAKE_LIVE / MEDIA_ACTIVE) fenced by a monotonic
  sequence number. *Check: state transitions are logged with increasing
  sequence numbers; no state can be entered out of order.*
- **FR-7 (P0) [B7]** While awake, the tracker sends a compact heartbeat
  (signal, battery, permissions, state, queue depth) every 30 s; in sleep
  it checks in every 15–30 min. No 60 s sleep heartbeat exists.
  *Check: observe the heartbeat interval in sleep vs awake on a real device.*
- **FR-8 (P0) [B8]** Auth tokens refresh automatically in `:bg` before
  expiry; offline refresh failure pauses sync, never logs out.
  *Check: go offline past token expiry, come back online — session resumes
  with no login prompt.*
- **FR-9 (P0) [B9]** No foreground service runs in sleep. A location
  foreground service runs only while awake and only after permission and
  master-toggle checks pass. *Check: in sleep, no foreground service is
  listed; awake, exactly one location service runs.*
- **FR-10 (P0) [B10]** The tracker restarts after reboot and after app
  update, and recovers correctly after a force-stop. *Check: reboot the
  phone — the tracker reconnects with no user action; force-stop it — it
  re-registers idempotently on next launch.*
- **FR-11 (P0) [B11]** The tracker survives the known kill paths
  (force-stop, restricted bucket, low-memory kill, Doze, Data Saver, job
  quotas, network handoff). *Check: run the scripted kill/Doze drills in
  the verification plan; the tracker recovers each time.*
- **FR-12 (P0) [B12]** Location and event data is queued locally in a
  transactional outbox and synced in batches; re-delivery never creates
  duplicates. *Check: go offline, move, come back online — all points
  arrive exactly once, in order.*
- **FR-13 (P0) [B13]** Camera/mic capture is shared to all viewers from one
  capture session; at most 2 video / 4 audio viewers. *Check: open camera
  from two controllers — both see video; a third video viewer is refused.*
- **FR-14 (P0) [B14]** The controller can detect whether the tracker's
  location is off, and turn it on silently only where allowed (rooted
  Pixel 6 Pro or Device Owner); on stock phones it asks the user via a
  notification that opens the system Location dialog. *Check: location off
  → banner + cross icon appear; on the rooted Pixel, remote turn-on works;
  on stock, the tap opens the system dialog.*
- **FR-15 (P0) [B15]** Both apps update themselves from free GitHub
  Releases with a signed manifest, hash + certificate verification, and a
  user-action fallback when silent install is not possible. *Check: publish
  a test release — the tracker updates and the manifest signature verifies;
  a tampered APK is refused.*

### Tracker — headless enrollment (locked design, 2026-12-20 08:50)

- **FR-16 (P0) [B1/B2]** The tracker has NO account system, NO pairing
  system, and NO UI at all. After install, once all permissions are granted,
  it connects immediately and starts working. *Check: fresh install → grant
  permissions → the tracker appears in the controller with no login, no
  code, no setup screen.*
- **FR-17 (P0) [B1/B2]** The tracker binds to the owner's fleet via
  anonymous auth plus a 10-minute Owner-controlled enrollment window and a
  one-time Owner approve; reinstalling reopens the window. *Check: install
  a fresh tracker — it appears as pending until the owner approves; after
  approval it streams; reinstall → pending again.*
- **FR-18 (P0) [B1]** The tracker shows NO notification at all (silent, as
  in the old app). *Check: while running, the tracker posts zero
  notifications; the notification shade shows nothing from the tracker.*

### Controller — UI, startup, live

- **FR-19 (P0) [C1]** One persistent full-screen map canvas (MapLibre +
  OpenFreeMap/VersaTiles, no card, no key). State dot = colour + shape;
  connection icon = transport badge + 5-level signal scale; a location-off
  banner, cross icon, and map marker appear when location is off. All
  settings live inside User Details (3-dot drawer → Users → User Details).
  *Check: every screen matches the UI spec; no bottom nav on the map; every
  setting is reachable from User Details.*
- **FR-20 (P0) [C1]** Device health shows 4 named states — ONLINE_LIVE,
  IDLE_HEALTHY, DEGRADED, OFFLINE_UNKNOWN — decoupled from the 3-state
  tracker power state. *Check: each state renders distinctly; a healthy
  idle tracker never renders as OFFLINE.*
- **FR-21 (P0) [C2]** Before PIN/biometric unlock, only non-PII warmup
  runs (map engine, blank tiles, token refresh). All fleet data loads after
  unlock. Recents is masked. *Check: with the app locked, no fleet data is
  in memory or on screen; Recents shows a blank/masked card.*
- **FR-22 (P0) [C3/D1]** Opening a tracker takes a renewable 60 s viewer
  lease; closing releases it (debounced); a server reaper cleans up
  orphaned leases; the tracker auto-sleeps when all controllers close.
  *Check: open a tracker — it wakes; close all controllers — it sleeps
  within the lease window; kill a controller mid-view — the reaper frees
  the lease and the tracker sleeps.*
- **FR-23 (P0) [C4]** Live location renders with smooth marker
  interpolation between ticks. *Check: a moving tracker animates smoothly,
  not in jumps.*
- **FR-24 (P0) [C5]** Live camera/audio works over free STUN only; when
  video cannot connect (double-symmetric CGNAT), an encrypted periodic
  JPEG snapshot is shown instead. Max 2 concurrent video viewers at 480p.
  *Check: force a CGNAT failure — the snapshot fallback appears with a
  clear state; two viewers work, a third is refused.*
- **FR-25 (P0) [C6]** The controller browses the tracker's files
  (recent-first, paginated), downloads them over the fastest available
  transport, and can send files to the device and delete remotely.
  *Check: browse 100+ files — pages load off the main thread; download a
  file over LAN, then over relay; send a file to the device; delete it
  remotely.*
- **FR-26 (P0) [C6]** Files over the size limit for ephemeral storage go
  through the owner's Google Drive relay, with zero Google login on the
  tracker (controller opens the upload session and passes only the upload
  location to the tracker). *Check: transfer a large file — the tracker
  never sees a Google login; the file lands in the owner's Drive.*
- **FR-27 (P0) [C7]** Sign-in is Google only via Credential Manager.
  Exactly owner + user roles (enforced in the database, not just the UI).
  PIN uses strong hashing + Keystore pepper + progressive lockout. UI
  controls are permission-gated and hidden controls leave zero empty space.
  *Check: sign in as a user — owner-only controls are absent, not blank;
  five wrong PINs trigger lockout.*
- **FR-28 (P0) [C8]** The controller updates itself and the tracker from
  GitHub Releases (see FR-15). *Check: controller-driven tracker update
  completes and the tracker reports the new version.*
- **FR-29 (P0) [C9]** Owner-only diagnostics show a per-device health
  matrix (connectivity, OS/OEM/permission posture, FCM/auth/outbox,
  crash/kill/command forensics), probe buttons with typed errors, a
  controller-installations inventory with remote revoke, and saved/active
  media sessions with Owner Join. *Check: as a user, the diagnostics page
  is unreachable; as owner, every probe returns data or a typed error —
  never a blank result.*
- **FR-30 (P0) [C10]** Geofences need ≥3 vertices (enforced in UI, domain,
  and database). Crossings are stamped with the real crossing time;
  alarms fire only for fresh events past the ack watermark. *Check: a
  2-point fence cannot be saved anywhere; cross a fence — one alarm with
  the real time; reopen the controller — no repeat alarm for the old event.*
- **FR-31 (P0) [C11]** Trails show the last 30 days, cached per past day
  on-device, with zoom-adaptive simplification, a 60 fps scrubber, and gaps
  never interpolated. *Check: scrub a day's trail — smooth, gaps shown as
  gaps; data older than 30 days is gone.*
- **FR-32 (P0) [D2]** Closing a media session tears everything down in
  order (capturer → audio → tracks → connection → graphics → audio mode →
  foreground service), through explicit close, media-lease expiry, server
  reaper, and tracker timeout. *Check: close mid-stream — no camera/mic
  stays on; no orphaned session remains on the server.*
- **FR-33 (P0) [D3]** Every table has RLS; policies are cached and indexed;
  a keep-alive ping prevents free-tier pausing; encrypted backups run
  weekly. *Check: RLS checklist passes; a second user cannot read the
  first user's rows; the project stays awake.*
- **FR-34 (P0) [D4]** Wherever anything waits on network/server, a proper
  informative loading state shows — never blank, never wrong OFFLINE, never
  a bare spinner. On resume, a "Syncing…" chip shows for up to 5 s before
  any Offline transition is allowed. *Check: open on a slow network — named
  loading states with last-signal time; zero Offline flash on frame 1.*
- **FR-35 (P0) [D5]** The first camera load for a device saves ALL camera
  information locally; later loads show the saved copy instantly and refresh
  in the background; a stale cache never blocks the camera screen.
  *Check: open Camera twice — second open shows the cached frame instantly
  with a "Syncing…" state while live negotiates.*

### Cross-cutting

- **FR-36 (P0)** The rooted Pixel 6 Pro runs BOTH apps — testing phone AND
  primary owner phone. Owner credentials on the rooted phone is an accepted
  risk. *Check: both apps installed and exercised on the Pixel 6 Pro.*
- **FR-37 (P0)** The GitHub repo is PUBLIC; no secrets are ever committed.
  A free external cron (e.g. cron-job.org) pings the backend every 6 h.
  *Check: repo is public with zero secrets in history; the 6 h ping runs.*
- **FR-38 (P0)** The Google Drive OAuth Consent Screen is set to
  "In Production" (unverified, $0); the one-time "App isn't verified →
  Advanced → Continue" click on first Owner login is accepted.
  *Check: first Owner login completes via the Advanced → Continue path.*
- **FR-39 (P0)** All 9 old-app bugs have a binding prevention rule and an
  automated test each. *Check: the 9 regression tests exist and pass.*
- **FR-40 (P1)** Free-tier sizing stays inside Supabase Free limits
  (database, Realtime, egress, Edge Functions) under the modelled load;
  real usage is verified against the dashboard in the first month.
  *Check: dashboard numbers after one month of use, recorded in PROGRESS.md.*

## 7. Success metrics

- Controller open → live state, zero false OFFLINE on frame 1.
- Wake → live within seconds; auto-sleep when all controllers close.
- Zero tracker notifications; zero forever-awake trackers.
- Zero RLS gaps; zero secrets in the public repo; $0/month total cost.
