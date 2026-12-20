# B15 — Update system — tracker

**FRs:** FR-15 (see `docs/prd.md`). **Status:** not started (`"passes": false` in `features.json`).

## Purpose

The tracker updates itself from free GitHub Releases with a signed manifest and verified install.

## Acceptance checklist (each item testable on a device)

- [ ] APKs hosted free on GitHub Releases (<=2 GB/asset).
- [ ] Signed manifest in Postgres app_releases; SHA-256 + signing-cert verify before install.
- [ ] 3-tier install: silent self-update (Android 12-17) / STATUS_PENDING_USER_ACTION fallback / rooted pm install -r.
- [ ] A tampered APK is refused; a test release updates the tracker and the new version is reported.

## Dependencies (by name — reuse-first)

- C8 (controller-driven updates)
- D3 (manifest table + RLS)

## Reuse (existing code to use — name the exact file/function in the plan step)

Release manifest reader (shared with C8)

## Files this feature must NOT touch

- Any file outside the plan approved in prompts/01-plan.md for this feature.
- Any table, column, or API payload without updating the contract + ADR first.

## Out of scope

Silent install without signature/cert verification.

## Notes / open questions

Exact app_releases columns TBD from the audit PDF Part 2.

## Verification

- `./scripts/verify-phase.sh` — paste the actual output.
- Manual checks on a real device (Pixel 6 Pro) per `docs/checklists/manual-qa-tracker.md` / `manual-qa-controller.md`.
- Fresh verifier (prompts/03-verify.md) reports PASS before the feature is marked passing.
