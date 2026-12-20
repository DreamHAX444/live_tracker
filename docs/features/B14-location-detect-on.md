# B14 — Location detect + location-on

**FRs:** FR-14 (see `docs/prd.md`). **Status:** not started (`"passes": false` in `features.json`).

## Purpose

The controller can detect whether the tracker's location is off, and turn it on silently only where allowed.

## Acceptance checklist (each item testable on a device)

- [ ] Detect via LocationManagerCompat.isLocationEnabled() + PermissionChecker + FLP LocationAvailability.
- [ ] Silent location-on ONLY on rooted Pixel 6 Pro (su -c cmd location set-location-enabled true) or Device Owner.
- [ ] Stock phones: high-priority notification -> tap -> system Location dialog.
- [ ] Location off -> banner + cross icon + map marker in the controller.

## Dependencies (by name — reuse-first)

- B9 (PermissionChecker)
- C1 (banner/marker UI)

## Reuse (existing code to use — name the exact file/function in the plan step)

PermissionChecker (B9)

## Files this feature must NOT touch

- Any file outside the plan approved in prompts/01-plan.md for this feature.
- Any table, column, or API payload without updating the contract + ADR first.

## Out of scope

Silent location-on on stock unrooted phones.

## Verification

- `./scripts/verify-phase.sh` — paste the actual output.
- Manual checks on a real device (Pixel 6 Pro) per `docs/checklists/manual-qa-tracker.md` / `manual-qa-controller.md`.
- Fresh verifier (prompts/03-verify.md) reports PASS before the feature is marked passing.
