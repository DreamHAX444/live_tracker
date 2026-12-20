# B5 — OEM whitelist (Survival Wizard)

**FRs:** FR-5 (see `docs/prd.md`). **Status:** not started (`"passes": false` in `features.json`).

## Purpose

First-launch onboarding guides the user through manufacturer-specific battery and permission whitelisting so the tracker survives.

## Acceptance checklist (each item testable on a device)

- [ ] Manufacturer-aware Survival Wizard covers Infinix/XOS (Phone Master, Battery Lab, Freezer, Sleep Mode Optimization), Xiaomi (autostart + No restrictions + recents lock + OTA-reset alert), Samsung (Never Sleeping Apps, ~3 d / ~16 d sleep).
- [ ] On each OEM the wizard names the exact manufacturer settings.
- [ ] Tracker survives a reboot + a night idle on each tested OEM.

## Dependencies (by name — reuse-first)

- B1 (setup UI process)
- B10 (boot)

## Reuse (existing code to use — name the exact file/function in the plan step)

None yet — this feature builds the wizard (registered in the reuse registry)

## Files this feature must NOT touch

- Any file outside the plan approved in prompts/01-plan.md for this feature.
- Any table, column, or API payload without updating the contract + ADR first.

## Out of scope

Putting the tracker in XHide/Freezer on Infinix/XOS.

## Verification

- `./scripts/verify-phase.sh` — paste the actual output.
- Manual checks on a real device (Pixel 6 Pro) per `docs/checklists/manual-qa-tracker.md` / `manual-qa-controller.md`.
- Fresh verifier (prompts/03-verify.md) reports PASS before the feature is marked passing.
