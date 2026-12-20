# ADR-0006 — Lease-backed wake (not 100% manual)

- **Status:** Accepted
- **Date:** 2026-12-20
- **Deciders:** user (approved in final-plan.md 2026-12-20 00:46)

## Context

The old app's wake was 100% manual: Wake stayed awake until Sleep was
tapped, and a forgotten wake drained the battery forever. The new design
must make "forgotten awake" impossible while keeping wake instant.

## Decision

- Opening a controller on a tracker acquires a renewable 60 s viewer lease
  (`viewer_leases`, server `now()` only, logical OR across controllers,
  20 s renewal, 10 s debounced `onStop` release, 30 s pg_cron reaper).
- When all controllers close, the tracker auto-sleeps. Zero false-sleeps
  while active, zero forever-awake.
- Owner may take an explicit 15-min "Keep Awake" hold.
- The tracker also has an independent 15-min local hard wake-ceiling — it
  can never stay awake forever, even if the server disagrees.
- Manual wake = renewable lease or bounded 15 min hold. No 60 s sleep
  heartbeat (15–30 min WorkManager check-ins instead; 30 s heartbeat only
  while AWAKE_LIVE).

## Considered options

1. **Lease-backed wake (chosen)** — auto-sleep is structural, not a habit.
2. 100% manual wake/sleep (old app) — rejected: forgotten wakes drain the
   battery; the user approved the change.
3. Fixed wake timer only — rejected: a timer cannot know whether a
   controller is still watching; leases can.

## Consequences

- The lease system is load-bearing: if leases break, trackers either never
  wake or never sleep. C3/D1 are P0 and get a fresh verifier.
- Monotonic `state_seq` fencing prevents stale lease state from waking a
  sleeping tracker.
