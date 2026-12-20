# B6 — State machine (3-state)

**FRs:** FR-6 (see `docs/prd.md`). **Status:** not started (`"passes": false` in `features.json`).

## Purpose

Tracker power is a deterministic 3-state machine fenced by a monotonic sequence number.

## Acceptance checklist (each item testable on a device)

- [ ] States: SLEEP_STANDBY / AWAKE_LIVE / MEDIA_ACTIVE only.
- [ ] Every transition is fenced by monotonic state_seq; out-of-order transitions are rejected and logged.
- [ ] Zero 60 s sleep heartbeats exist anywhere in the code.
- [ ] Manual wake = renewable lease or bounded 15 min hold only.

## Dependencies (by name — reuse-first)

- B7 (heartbeat carries state_seq)
- C3/D1 (leases drive transitions)

## Reuse (existing code to use — name the exact file/function in the plan step)

:core:domain state machine (built in this feature)

## Files this feature must NOT touch

- Any file outside the plan approved in prompts/01-plan.md for this feature.
- Any table, column, or API payload without updating the contract + ADR first.

## Out of scope

A fourth power state; time-based state decisions (server now() only for leases).

## Notes / open questions

The 4 named DeviceHealthState values (ONLINE_LIVE, IDLE_HEALTHY, DEGRADED, OFFLINE_UNKNOWN) are a separate controller display concern — decoupled from this machine.

## Verification

- `./scripts/verify-phase.sh` — paste the actual output.
- Manual checks on a real device (Pixel 6 Pro) per `docs/checklists/manual-qa-tracker.md` / `manual-qa-controller.md`.
- Fresh verifier (prompts/03-verify.md) reports PASS before the feature is marked passing.
