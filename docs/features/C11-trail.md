# C11 — Trail

**FRs:** FR-31 (see `docs/prd.md`). **Status:** not started (`"passes": false` in `features.json`).

## Purpose

30-day trails with on-device caching, zoom-adaptive simplification, a 60 fps scrubber, and gaps never interpolated.

## Acceptance checklist (each item testable on a device)

- [ ] pg_partman daily partitions, 30-day drop.
- [ ] Controller Room past-day cache (-93% egress).
- [ ] Okabe-Ito palette + shapes/dashes.
- [ ] On-device crossings (spatial <=25 m, spatio-temporal <=35 m / <=5 min) + 30 m directional-grid common roads.
- [ ] Douglas-Peucker zoom-adaptive simplification, 60 fps scrubber, gaps never interpolated.
- [ ] Scrub a day -> smooth, gaps shown as gaps; data older than 30 days is gone.

## Dependencies (by name — reuse-first)

- B12 (synced points feed trails)
- D3 (partitioning + pruner)

## Reuse (existing code to use — name the exact file/function in the plan step)

Trail cache (built in this feature)

## Files this feature must NOT touch

- Any file outside the plan approved in prompts/01-plan.md for this feature.
- Any table, column, or API payload without updating the contract + ADR first.

## Out of scope

Interpolating across gaps.

## Verification

- `./scripts/verify-phase.sh` — paste the actual output.
- Manual checks on a real device (Pixel 6 Pro) per `docs/checklists/manual-qa-tracker.md` / `manual-qa-controller.md`.
- Fresh verifier (prompts/03-verify.md) reports PASS before the feature is marked passing.
