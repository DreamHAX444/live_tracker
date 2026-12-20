# B9 — Foreground service types

**FRs:** FR-9 (see `docs/prd.md`). **Status:** not started (`"passes": false` in `features.json`).

## Purpose

Zero foreground service in sleep; location FGS only while awake and only after permission and master-toggle checks pass.

## Acceptance checklist (each item testable on a device)

- [ ] Zero FGS in SLEEP_STANDBY.
- [ ] Location FGS only in AWAKE_LIVE after PermissionChecker passes (permission + master toggle).
- [ ] Respects API 34/35 BOOT_COMPLETED FGS bans + Android 17 audio hardening.
- [ ] In sleep, no foreground service is listed on the device; awake, exactly one location service runs.

## Dependencies (by name — reuse-first)

- B6 (state machine)
- B10 (boot)

## Reuse (existing code to use — name the exact file/function in the plan step)

PermissionChecker (built in this feature, registered in the reuse registry)

## Files this feature must NOT touch

- Any file outside the plan approved in prompts/01-plan.md for this feature.
- Any table, column, or API payload without updating the contract + ADR first.

## Out of scope

Starting an FGS from BOOT_COMPLETED on API 34/35.

## Notes / open questions

Tracker FGS runs hidden from the shade (POST_NOTIFICATIONS not granted) — Quick Settings Task Manager still shows the active FGS + green privacy dot during GPS/mic/camera (unavoidable, accepted).

## Verification

- `./scripts/verify-phase.sh` — paste the actual output.
- Manual checks on a real device (Pixel 6 Pro) per `docs/checklists/manual-qa-tracker.md` / `manual-qa-controller.md`.
- Fresh verifier (prompts/03-verify.md) reports PASS before the feature is marked passing.
