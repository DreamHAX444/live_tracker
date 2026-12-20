# C1 — Controller UI/UX (MapLibre map)

**FRs:** FR-19, FR-20 (see `docs/prd.md`). **Status:** not started (`"passes": false` in `features.json`).

## Purpose

One persistent full-screen MapLibre map canvas with colour+shape state dots, transport-badge connection icons, and all settings inside User Details.

## Acceptance checklist (each item testable on a device)

- [ ] MapLibre Native + OpenFreeMap/VersaTiles (no card, no key). One persistent full-screen map canvas.
- [ ] State dot = colour + shape (Okabe-Ito). Connection icon = transport badge + 5-level signal colour scale.
- [ ] Location-cross icon + map marker + banner when location off.
- [ ] Mic/camera/files buttons in device details. 3-dot drawer -> Users -> User Details holds ALL settings.
- [ ] 4 named health states (ONLINE_LIVE, IDLE_HEALTHY, DEGRADED, OFFLINE_UNKNOWN) render distinctly; a healthy idle tracker never renders as OFFLINE.
- [ ] NO bottom nav on the map; a floating way reaches other screens; app runs full-screen immersive.

## Dependencies (by name — reuse-first)

- D4 (loading states on the map)
- D5 (camera cache feeds the Camera screen)

## Reuse (existing code to use — name the exact file/function in the plan step)

:core:design-system tokens + state-dot component (built in this feature)

## Files this feature must NOT touch

- Any file outside the plan approved in prompts/01-plan.md for this feature.
- Any table, column, or API payload without updating the contract + ADR first.

## Out of scope

Any bottom nav on the map; colour-only state.

## Notes / open questions

Exact design tokens (hex, typography, spacing) TBD in Phase 1.

## Verification

- `./scripts/verify-phase.sh` — paste the actual output.
- Manual checks on a real device (Pixel 6 Pro) per `docs/checklists/manual-qa-tracker.md` / `manual-qa-controller.md`.
- Fresh verifier (prompts/03-verify.md) reports PASS before the feature is marked passing.
