# C3 — Watchdog — controller-open detection (client)

**FRs:** FR-22 (see `docs/prd.md`). **Status:** not started (`"passes": false` in `features.json`).

## Purpose

Opening a tracker takes a renewable 60 s viewer lease; closing releases it; the tracker auto-sleeps when all controllers close.

## Acceptance checklist (each item testable on a device)

- [ ] Postgres viewer_leases, server now() only, logical OR across controllers.
- [ ] 20 s renewal / 60 s TTL / 10 s debounced onStop release.
- [ ] 30 s pg_cron reaper + daily cron.job_run_details pruner (server side, D1).
- [ ] Monotonic state_seq fencing; 15 min local tracker ceiling.
- [ ] Zero false-sleeps while active, zero forever-awake.
- [ ] Open -> tracker wakes; close all controllers -> tracker sleeps within the lease window; kill a controller mid-view -> reaper frees the lease.

## Dependencies (by name — reuse-first)

- D1 (server watchdog)
- B6 (state machine)

## Reuse (existing code to use — name the exact file/function in the plan step)

:core:data-supabase lease client (built in this feature)

## Files this feature must NOT touch

- Any file outside the plan approved in prompts/01-plan.md for this feature.
- Any table, column, or API payload without updating the contract + ADR first.

## Out of scope

Client-side time for lease decisions (server now() only).

## Notes / open questions

Exact viewer_leases columns TBD from the audit PDF Part 2.

## Verification

- `./scripts/verify-phase.sh` — paste the actual output.
- Manual checks on a real device (Pixel 6 Pro) per `docs/checklists/manual-qa-tracker.md` / `manual-qa-controller.md`.
- Fresh verifier (prompts/03-verify.md) reports PASS before the feature is marked passing.
