# C10 — Geofence

**FRs:** FR-30 (see `docs/prd.md`). **Status:** not started (`"passes": false` in `features.json`).

## Purpose

Geofences with >=3 vertices, exact crossing detection, and alarms only for fresh events past the ack watermark.

## Acceptance checklist (each item testable on a device)

- [ ] Zero FGS.
- [ ] >=3 vertices enforced in UI + domain + Postgres CHECK (kills old Bug #4).
- [ ] Bounding-circle GeofencingClient + exact ray-casting + accuracy hysteresis + dwell debounce.
- [ ] Crossing stamped with real crossed_at; controller open = silent baseline; alarms only for fresh events past the ack watermark (kills old Bug #5).
- [ ] A 2-point fence cannot be saved anywhere; cross a fence -> one alarm with the real time; reopen -> no repeat alarm.

## Dependencies (by name — reuse-first)

- B3 (location engine)
- D3 (geofence table + CHECK)

## Reuse (existing code to use — name the exact file/function in the plan step)

Geofence domain (built in this feature)

## Files this feature must NOT touch

- Any file outside the plan approved in prompts/01-plan.md for this feature.
- Any table, column, or API payload without updating the contract + ADR first.

## Out of scope

Alarming on old crossings when the controller opens.

## Verification

- `./scripts/verify-phase.sh` — paste the actual output.
- Manual checks on a real device (Pixel 6 Pro) per `docs/checklists/manual-qa-tracker.md` / `manual-qa-controller.md`.
- Fresh verifier (prompts/03-verify.md) reports PASS before the feature is marked passing.
