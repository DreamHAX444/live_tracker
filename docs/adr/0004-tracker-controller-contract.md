# ADR-0004 — Tracker ↔ Controller contract

- **Status:** Accepted
- **Date:** 2026-12-20
- **Deciders:** user (approved in final-plan.md 2026-12-20 00:46)

## Context

The two apps must agree exactly on how live data flows, or they will work
alone and break together. The contract is the shared assumption both sides
build against.

## Decision

- Live location: RLS-gated Private Broadcast channel
  `fleet:live:<device_id>`, `persist=false`, decoupled from pairing.
  Adaptive 3 s / 15 s / 60 s.
- Presence/wake: `viewer_leases` table (Postgres), server `now()` only,
  20 s renewal / 60 s TTL / 10 s debounced `onStop` release, 30 s pg_cron
  reaper, monotonic `state_seq` fencing.
- Media: STUN-only WebRTC (free), max 2 video @480p / 4 audio-only,
  encrypted periodic JPEG snapshot fallback on double-symmetric CGNAT.
- Files: 3-tier transport — (1) LAN HTTP Range, (2) WebRTC DataChannel +
  free STUN, (3) ≤45 MB ephemeral Supabase Storage / >45 MB owner's
  Google Drive relay.
- Wake: FCM HTTP v1 only (legacy dead), visible notification on every wake,
  15 min WorkManager fallback.

## Considered options

1. **Broadcast + leases + STUN-only (chosen)** — free, and each layer has a
   fallback (snapshot for video, WorkManager for FCM, LAN for files).
2. Paid TURN/SFU — rejected: violates the totally-free rule. 8–25% of
   mobile sessions may fail video; the snapshot fallback covers them.
3. Pairing-dependent live-send — rejected: the old app's failure; live-send
   is decoupled from pairing by design.

## Consequences

- Contracts freeze in Phase 0 (`docs/api-contracts.md`, `docs/database-
  schema.md`). A contract changes only via ADR + approval.
- Exact payload shapes are TBD from the audit PDF Part 2 — Phase 2 must
  fill them before any app code depends on them.
