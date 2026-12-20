# B7 — Heartbeat telemetry

**FRs:** FR-7 (see `docs/prd.md`). **Status:** not started (`"passes": false` in `features.json`).

## Purpose

Compact typed heartbeat telemetry: 30 s while awake, 15-30 min WorkManager check-ins in sleep.

## Acceptance checklist (each item testable on a device)

- [ ] Payload is compact and typed: bearer, signal 0-4 + dBm, battery, location_enabled, bg permission, state_seq, fcm_deprioritized, outbox depth, server-stamped received_at = now().
- [ ] 30 s heartbeat runs ONLY while AWAKE_LIVE.
- [ ] Sleep uses 15-30 min WorkManager check-ins; no 60 s sleep heartbeat exists.
- [ ] Observed interval on a real device matches sleep vs awake.

## Dependencies (by name — reuse-first)

- B6 (state_seq)
- B8 (auth session)

## Reuse (existing code to use — name the exact file/function in the plan step)

:core:data-supabase safe-call wrapper

## Files this feature must NOT touch

- Any file outside the plan approved in prompts/01-plan.md for this feature.
- Any table, column, or API payload without updating the contract + ADR first.

## Out of scope

Any heartbeat in SLEEP_STANDBY faster than the 15-30 min check-in.

## Verification

- `./scripts/verify-phase.sh` — paste the actual output.
- Manual checks on a real device (Pixel 6 Pro) per `docs/checklists/manual-qa-tracker.md` / `manual-qa-controller.md`.
- Fresh verifier (prompts/03-verify.md) reports PASS before the feature is marked passing.
