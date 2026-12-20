# UI/UX — Trace (Controller app; Tracker has NO UI)

**Status:** Phase 0 draft. The tracker app has no UI at all — this document
covers the Controller only. Design: minimalism, lively and professional
down to small details. The app normally runs full-screen immersive.

## 1. Design tokens

- **State dot = colour + shape (Okabe-Ito palette).** Never colour alone.
  States: ONLINE_LIVE, IDLE_HEALTHY, DEGRADED, OFFLINE_UNKNOWN + "Syncing"
  (sky-blue pulsing ring).
- **Connection icon = transport badge + 5-level signal colour scale.**
- **Touch targets:** 48dp minimum.
- **Tokens (hex colours, typography, spacing):** TBD in Phase 1 — pin in
  `:core:design-system` from the approved design; do not invent values here.

## 2. Map (home screen)

- One persistent full-screen map canvas: MapLibre Native +
  OpenFreeMap/VersaTiles (no card, no key).
- NO bottom nav on the map. A floating way reaches other screens.
- Location-cross icon + map marker + banner when location is off.
- Marker interpolation between ticks (smooth, not jumping).
- 3-dot drawer → Users → User Details holds ALL settings.

## 3. Per-screen states (every screen, no exceptions)

Every screen specifies: loading / empty / error / offline. A screen with
no empty/error state specified is not specified.

- **Loading (D4 — binding):** wherever anything waits on network/server,
  show a proper informative loading state — never blank, never wrong
  OFFLINE, never a bare spinner. The loading screen names what is loading
  (devices, live data) and shows last-signal time when known. Per-device
  rows show the state dot in "Syncing" until the first live frame or lease
  check resolves. If recovery is not done when the PIN is entered, the
  personalized loading system takes over (progress text + what is still
  loading) instead of a blank screen.
- **Resume grace (Bug #2 rule):** on resume, hydrate from Room first and
  show a subtle non-destructive "Syncing…" chip for up to 5 s before any
  Offline transition is allowed. Zero Offline flash on frame 1.
- **Loading ≠ Offline, everywhere:** loading means "waiting for live data";
  OFFLINE_UNKNOWN means "no signal within threshold". Never show OFFLINE
  while still waiting.

## 4. Screens (summary — per-screen specs in Phase 5 feature specs)

| Screen | Key states / rules |
|---|---|
| Map | Full-screen canvas; floating nav; location-off banner; state dots; transport badges |
| Device details | Mic/camera/files buttons; state dot; last-signal time; location status |
| Camera | Cached last frame first (D5), then live; "Syncing…" while negotiating; snapshot fallback state |
| Audio | Live audio; mute guardrails in testing |
| Files | Recent-first paginated list (50/page, DATE_MODIFIED DESC), off main thread |
| Diagnostics (owner-only) | Per-device health matrix; 5 probe buttons with typed errors; installations + revoke; media sessions + Owner Join |
| Geofence | ≥3 vertices enforced in UI; map drawing; crossing list with real `crossed_at` |
| Trail | Okabe-Ito palette + shapes/dashes; 60 fps scrubber; gaps shown as gaps |
| Users / User Details | ALL settings live here; permission-gated UI — hidden controls leave zero empty space |
| PIN / lock | FLAG_SECURE; pre-PIN warmup = non-PII only (map engine, blank tiles, token refresh) |

## 5. Camera cache (D5 — binding)

- First load for a device: download and save ALL camera information locally
  (capabilities, last snapshot/frame, session metadata) in Room + disk cache.
- Next loads: read from the saved copy first (instant display), then refresh
  in the background when live.
- Invalidation: per-device cache is invalidated on tracker version change or
  explicit refresh; a stale cache never blocks the camera screen — it shows
  the cached frame with a "Syncing…" state while live negotiates.
- The cached last snapshot is the first frame shown while live WebRTC
  negotiates (C4/C5 snapshot fallback).

## 6. Accessibility

- 48dp minimum touch targets; state never conveyed by colour alone
  (colour + shape); text alternatives for icons where the spec requires them.

## 7. Open questions

- D4/D5 Gemini diff (verification continuation, Tasks 4b–8) — merge the
  winning version per point into §§3/5 when it arrives.
- Exact design tokens (hex, typography, spacing) — pin in Phase 1.
