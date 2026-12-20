# B2 — Live-send rule

**FRs:** FR-2, FR-16, FR-17 (see `docs/prd.md`). **Status:** not started (`"passes": false` in `features.json`).

## Purpose

Live location is sent immediately when awake, with no pairing dependency, at an adaptive rate, with duplicates dropped before upload.

## Acceptance checklist (each item testable on a device)

- [ ] Live send is decoupled from pairing via RLS-gated Private Broadcast (fleet:live:<device_id>, persist=false).
- [ ] Adaptive rate: 3 s / 15 s / 60 s by state.
- [ ] Spatio-temporal dedupe (>=20 m / >=15 deg / >=15 min) happens BEFORE the Room Outbox.
- [ ] FLP batching + WorkManager when asleep.
- [ ] Standing still for 15 min produces no duplicate upload.

## Dependencies (by name — reuse-first)

- B1 (:bg process)
- B3 (location engine)
- B12 (outbox)
- D1 (leases)

## Reuse (existing code to use — name the exact file/function in the plan step)

:core:data-supabase realtime helper; :core:data-local outbox

## Files this feature must NOT touch

- Any file outside the plan approved in prompts/01-plan.md for this feature.
- Any table, column, or API payload without updating the contract + ADR first.

## Out of scope

60 s sleep heartbeat (forbidden); pairing-gated live send.

## Notes / open questions

Exact realtime payload shape TBD from the audit PDF Part 2.

## Verification

- `./scripts/verify-phase.sh` — paste the actual output.
- Manual checks on a real device (Pixel 6 Pro) per `docs/checklists/manual-qa-tracker.md` / `manual-qa-controller.md`.
- Fresh verifier (prompts/03-verify.md) reports PASS before the feature is marked passing.
