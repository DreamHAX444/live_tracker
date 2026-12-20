# D1 — Watchdog — backend (leases, reaper, pruner)

**FRs:** FR-22, FR-32 (see `docs/prd.md`). **Status:** not started (`"passes": false` in `features.json`).

## Purpose

Server side of the watchdog: viewer_leases table, pg_cron reaper, daily pruner, state_seq fencing.

## Acceptance checklist (each item testable on a device)

- [ ] viewer_leases table with server now() only; logical OR across controllers.
- [ ] 30 s pg_cron reaper frees orphaned leases; daily cron.job_run_details pruner.
- [ ] Monotonic state_seq fencing on the server.
- [ ] 15 min local tracker ceiling enforced on the tracker (B6/C3).
- [ ] Kill a controller mid-view -> reaper frees the lease and the tracker sleeps.

## Dependencies (by name — reuse-first)

- C3 (client leases)
- B6 (state machine)

## Reuse (existing code to use — name the exact file/function in the plan step)

viewer_leases table + reaper (built in this feature)

## Files this feature must NOT touch

- Any file outside the plan approved in prompts/01-plan.md for this feature.
- Any table, column, or API payload without updating the contract + ADR first.

## Out of scope

Client-side time for lease decisions.

## Notes / open questions

Exact viewer_leases columns and reaper function names TBD from the audit PDF Part 2.

## Verification

- `./scripts/verify-phase.sh` — paste the actual output.
- Manual checks on a real device (Pixel 6 Pro) per `docs/checklists/manual-qa-tracker.md` / `manual-qa-controller.md`.
- Fresh verifier (prompts/03-verify.md) reports PASS before the feature is marked passing.
