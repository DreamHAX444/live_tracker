# C9 — Diagnostics

**FRs:** FR-29 (see `docs/prd.md`). **Status:** not started (`"passes": false` in `features.json`).

## Purpose

Owner-only diagnostics: per-device health matrix, probes with typed errors, installations inventory with remote revoke, media sessions with Owner Join.

## Acceptance checklist (each item testable on a device)

- [ ] Owner-only (RLS is_owner() + UI gating); unreachable as a user.
- [ ] Per-device health matrix: connectivity, OS/OEM/permission posture, FCM/auth/outbox, crash/kill/command forensics incl. MemoryLimiter:AnonSwap and wasForceStopped.
- [ ] 5 probe buttons with typed errors — never blank results, never a bare code.
- [ ] Controller installations inventory + remote revoke.
- [ ] Saved/active media sessions + Owner Join (max 2 video @480p).

## Dependencies (by name — reuse-first)

- C7 (roles + gating)
- B7 (telemetry)
- B11 (kill forensics)

## Reuse (existing code to use — name the exact file/function in the plan step)

Diagnostics data sources (B7/B11)

## Files this feature must NOT touch

- Any file outside the plan approved in prompts/01-plan.md for this feature.
- Any table, column, or API payload without updating the contract + ADR first.

## Out of scope

Showing diagnostics to non-owners.

## Notes / open questions

The 5 probe names and exact forensics fields TBD from the audit PDF Part 2.

## Verification

- `./scripts/verify-phase.sh` — paste the actual output.
- Manual checks on a real device (Pixel 6 Pro) per `docs/checklists/manual-qa-tracker.md` / `manual-qa-controller.md`.
- Fresh verifier (prompts/03-verify.md) reports PASS before the feature is marked passing.
