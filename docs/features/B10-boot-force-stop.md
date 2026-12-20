# B10 — Boot & force-stop recovery

**FRs:** FR-10 (see `docs/prd.md`). **Status:** not started (`"passes": false` in `features.json`).

## Purpose

The tracker restarts after reboot and app update, and recovers correctly after a force-stop.

## Acceptance checklist (each item testable on a device)

- [ ] LOCKED_BOOT_COMPLETED (DE markers only) + BOOT_COMPLETED + MY_PACKAGE_REPLACED handled.
- [ ] Real reboot is distinguished from post-force-stop via wasForceStopped().
- [ ] Idempotent re-registration; no banned FGS started.
- [ ] Reboot -> tracker reconnects with no user action; force-stop -> re-registers on next launch.

## Dependencies (by name — reuse-first)

- B1 (:bg receivers)
- B9 (FGS rules)

## Reuse (existing code to use — name the exact file/function in the plan step)

Boot receivers (built in this feature)

## Files this feature must NOT touch

- Any file outside the plan approved in prompts/01-plan.md for this feature.
- Any table, column, or API payload without updating the contract + ADR first.

## Out of scope

Starting an FGS from a boot receiver on API 34/35.

## Verification

- `./scripts/verify-phase.sh` — paste the actual output.
- Manual checks on a real device (Pixel 6 Pro) per `docs/checklists/manual-qa-tracker.md` / `manual-qa-controller.md`.
- Fresh verifier (prompts/03-verify.md) reports PASS before the feature is marked passing.
