# B4 — FCM wake

**FRs:** FR-4 (see `docs/prd.md`). **Status:** not started (`"passes": false` in `features.json`).

## Purpose

A wake command reliably wakes the tracker over FCM HTTP v1, with a visible notification on every wake and a fallback when push is deprioritised.

## Acceptance checklist (each item testable on a device)

- [ ] FCM HTTP v1 only (legacy dead; Device Groups / InstanceId dead Sep 29, 2027).
- [ ] Visible notification on every wake.
- [ ] Downgrades logged (priority vs originalPriority).
- [ ] 4 collapse keys, short TTL, monthly token refresh.
- [ ] 15 min WorkManager fallback wakes the tracker when push is delayed.

## Dependencies (by name — reuse-first)

- B1 (:bg receivers)
- B6 (state machine)

## Reuse (existing code to use — name the exact file/function in the plan step)

:core:data-supabase FCM/token helper (Phase 3)

## Files this feature must NOT touch

- Any file outside the plan approved in prompts/01-plan.md for this feature.
- Any table, column, or API payload without updating the contract + ADR first.

## Out of scope

Legacy FCM APIs; silent wake with no notification.

## Notes / open questions

The 4 collapse-key names and exact payload are TBD from the audit PDF Part 2.

## Verification

- `./scripts/verify-phase.sh` — paste the actual output.
- Manual checks on a real device (Pixel 6 Pro) per `docs/checklists/manual-qa-tracker.md` / `manual-qa-controller.md`.
- Fresh verifier (prompts/03-verify.md) reports PASS before the feature is marked passing.
