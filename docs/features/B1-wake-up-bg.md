# B1 — Wake-up & :bg process

**FRs:** FR-1, FR-16, FR-17, FR-18 (see `docs/prd.md`). **Status:** not started (`"passes": false` in `features.json`).

## Purpose

All background work runs in a lean UI-free :bg process; the tracker is headless and connects immediately after install and permissions.

## Acceptance checklist (each item testable on a device)

- [ ] All background receivers are bound to :bg; Application.onCreate branches on process name.
- [ ] No UI initialisation executes in :bg (verified by killing the UI process).
- [ ] Fresh install + permissions granted -> tracker connects and starts working with no login, no pairing code, no setup screen, no UI.
- [ ] Anonymous auth session is established and auto-refreshed in :bg.
- [ ] Tracker posts zero notifications while running.

## Dependencies (by name — reuse-first)

- B8 (token refresh in :bg)
- B12 (outbox lives in :bg)

## Reuse (existing code to use — name the exact file/function in the plan step)

:core:data-supabase auth session; :core:data-local outbox

## Files this feature must NOT touch

- Any file outside the plan approved in prompts/01-plan.md for this feature.
- Any table, column, or API payload without updating the contract + ADR first.

## Out of scope

Any tracker UI; any pairing flow; any account system on the tracker.

## Notes / open questions

Enrollment binding (10-min window + one-time Owner approve) is FR-17; exact RLS/claim mechanics TBD from the audit PDF Part 2.

## Verification

- `./scripts/verify-phase.sh` — paste the actual output.
- Manual checks on a real device (Pixel 6 Pro) per `docs/checklists/manual-qa-tracker.md` / `manual-qa-controller.md`.
- Fresh verifier (prompts/03-verify.md) reports PASS before the feature is marked passing.
