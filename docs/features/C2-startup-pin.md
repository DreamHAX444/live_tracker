# C2 — Startup & PIN

**FRs:** FR-21 (see `docs/prd.md`). **Status:** not started (`"passes": false` in `features.json`).

## Purpose

Before PIN/biometric unlock only non-PII warmup runs; all fleet data loads after unlock.

## Acceptance checklist (each item testable on a device)

- [ ] Pre-PIN warmup = non-PII only (MapLibre engine, blank tiles, JWT refresh).
- [ ] All queries / Realtime / Room reads gated behind PIN/biometric.
- [ ] FLAG_SECURE on the lock screen (Recents masked).
- [ ] Locked app shows no fleet data in memory or on screen.

## Dependencies (by name — reuse-first)

- C7 (PIN system)
- D4 (loading takes over after PIN if recovery is not done)

## Reuse (existing code to use — name the exact file/function in the plan step)

PIN/biometric gate (C7)

## Files this feature must NOT touch

- Any file outside the plan approved in prompts/01-plan.md for this feature.
- Any table, column, or API payload without updating the contract + ADR first.

## Out of scope

Fleet-data prefetch before PIN (forbidden).

## Verification

- `./scripts/verify-phase.sh` — paste the actual output.
- Manual checks on a real device (Pixel 6 Pro) per `docs/checklists/manual-qa-tracker.md` / `manual-qa-controller.md`.
- Fresh verifier (prompts/03-verify.md) reports PASS before the feature is marked passing.
