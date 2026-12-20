# B3 — Location engine (FLP tiers)

**FRs:** FR-3 (see `docs/prd.md`). **Status:** not started (`"passes": false` in `features.json`).

## Purpose

Three Fused Location Provider tiers cover sleep, live, and one-shot location needs.

## Acceptance checklist (each item testable on a device)

- [ ] Sleep Standby tier: balanced accuracy, 10 min sample, 30-60 min batch, PendingIntent, zero FGS.
- [ ] Awake Live tier: high accuracy, 3 s / 15 s, location FGS.
- [ ] One-Shot Probe tier works on demand.
- [ ] Tier switches follow the 3-state machine (B6) exactly.

## Dependencies (by name — reuse-first)

- B6 (state machine)
- B9 (FGS types)

## Reuse (existing code to use — name the exact file/function in the plan step)

FLP wrapper built in this feature (registered in the reuse registry)

## Files this feature must NOT touch

- Any file outside the plan approved in prompts/01-plan.md for this feature.
- Any table, column, or API payload without updating the contract + ADR first.

## Out of scope

A second FLP wrapper anywhere else.

## Verification

- `./scripts/verify-phase.sh` — paste the actual output.
- Manual checks on a real device (Pixel 6 Pro) per `docs/checklists/manual-qa-tracker.md` / `manual-qa-controller.md`.
- Fresh verifier (prompts/03-verify.md) reports PASS before the feature is marked passing.
