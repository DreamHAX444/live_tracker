# C4 — Live location display

**FRs:** FR-23 (see `docs/prd.md`). **Status:** not started (`"passes": false` in `features.json`).

## Purpose

Live location renders with smooth marker interpolation between ticks.

## Acceptance checklist (each item testable on a device)

- [ ] Marker interpolation between ticks (smooth animation, not jumps).
- [ ] EglBase in remember (media-side, shared with C5).
- [ ] restartIce debounced 2-5 s; typed error taxonomy.
- [ ] Encrypted JPEG snapshot fallback on symmetric CGNAT (shared with C5).

## Dependencies (by name — reuse-first)

- B2 (live-send)
- C3 (leases keep the tracker awake)

## Reuse (existing code to use — name the exact file/function in the plan step)

Map marker component (C1); snapshot fallback (C5)

## Files this feature must NOT touch

- Any file outside the plan approved in prompts/01-plan.md for this feature.
- Any table, column, or API payload without updating the contract + ADR first.

## Out of scope

Jumping markers; un-debounced ICE restarts.

## Verification

- `./scripts/verify-phase.sh` — paste the actual output.
- Manual checks on a real device (Pixel 6 Pro) per `docs/checklists/manual-qa-tracker.md` / `manual-qa-controller.md`.
- Fresh verifier (prompts/03-verify.md) reports PASS before the feature is marked passing.
