# B12 — Outbox & sync

**FRs:** FR-12 (see `docs/prd.md`). **Status:** not started (`"passes": false` in `features.json`).

## Purpose

Location and event data is queued locally in a transactional outbox and synced in batches; re-delivery never duplicates.

## Acceptance checklist (each item testable on a device)

- [ ] Transactional Room Outbox.
- [ ] 50-row batches via idempotent RPC.
- [ ] ON CONFLICT (device_id, recorded_at, seq) DO NOTHING.
- [ ] Offline -> move -> online: all points arrive exactly once, in order.

## Dependencies (by name — reuse-first)

- B2 (dedupe feeds the outbox)
- B7 (outbox depth in heartbeat)

## Reuse (existing code to use — name the exact file/function in the plan step)

:core:data-local outbox (built in this feature)

## Files this feature must NOT touch

- Any file outside the plan approved in prompts/01-plan.md for this feature.
- Any table, column, or API payload without updating the contract + ADR first.

## Out of scope

Writing location/events straight to the network, bypassing the outbox.

## Notes / open questions

Exact RPC name and request/response shapes TBD from the audit PDF Part 2.

## Verification

- `./scripts/verify-phase.sh` — paste the actual output.
- Manual checks on a real device (Pixel 6 Pro) per `docs/checklists/manual-qa-tracker.md` / `manual-qa-controller.md`.
- Fresh verifier (prompts/03-verify.md) reports PASS before the feature is marked passing.
