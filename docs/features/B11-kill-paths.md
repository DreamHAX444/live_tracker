# B11 — Kill paths (10-vector survival matrix)

**FRs:** FR-11 (see `docs/prd.md`). **Status:** not started (`"passes": false` in `features.json`).

## Purpose

The tracker survives the known kill paths and recovers from each.

## Acceptance checklist (each item testable on a device)

- [ ] 10-vector survival matrix covered: force-stop, Restricted bucket, LMK, Android 17 MemoryLimiter, Doze, Data Saver, Android 16 job quotas, network handoff, rooted-Pixel Keystore/Frida threat model.
- [ ] Scripted ADB kill / Doze / MemoryLimiter / FGS drills pass; the tracker recovers each time.
- [ ] Overnight soak shows no forever-awake tracker.

## Dependencies (by name — reuse-first)

- B1, B6, B9, B10

## Reuse (existing code to use — name the exact file/function in the plan step)

Survival mechanisms built by B1/B6/B9/B10

## Files this feature must NOT touch

- Any file outside the plan approved in prompts/01-plan.md for this feature.
- Any table, column, or API payload without updating the contract + ADR first.

## Out of scope

Freezing the tracker in Hail; whitelisting it out of Frosty/AFWall+ is forbidden — tracker must stay whitelisted/protected.

## Verification

- `./scripts/verify-phase.sh` — paste the actual output.
- Manual checks on a real device (Pixel 6 Pro) per `docs/checklists/manual-qa-tracker.md` / `manual-qa-controller.md`.
- Fresh verifier (prompts/03-verify.md) reports PASS before the feature is marked passing.
