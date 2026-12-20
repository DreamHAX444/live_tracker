# C8 — Update system — controller

**FRs:** FR-15, FR-28 (see `docs/prd.md`). **Status:** not started (`"passes": false` in `features.json`).

## Purpose

The controller updates itself and drives tracker updates from GitHub Releases with a signed manifest.

## Acceptance checklist (each item testable on a device)

- [ ] Same manifest (app_releases), SHA-256 + signing-cert verify, and 3-tier install as B15.
- [ ] Controller-driven tracker update completes and the tracker reports the new version.
- [ ] Both apps covered (B15 = tracker side, C8 = controller side).

## Dependencies (by name — reuse-first)

- B15 (tracker update system)
- D3 (manifest table + RLS)

## Reuse (existing code to use — name the exact file/function in the plan step)

Release manifest reader (shared with B15)

## Files this feature must NOT touch

- Any file outside the plan approved in prompts/01-plan.md for this feature.
- Any table, column, or API payload without updating the contract + ADR first.

## Out of scope

Updating without manifest verification.

## Notes / open questions

Exact app_releases columns TBD from the audit PDF Part 2.

## Verification

- `./scripts/verify-phase.sh` — paste the actual output.
- Manual checks on a real device (Pixel 6 Pro) per `docs/checklists/manual-qa-tracker.md` / `manual-qa-controller.md`.
- Fresh verifier (prompts/03-verify.md) reports PASS before the feature is marked passing.
