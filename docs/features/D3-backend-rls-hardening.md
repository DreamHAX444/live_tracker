# D3 — Backend — RLS & hardening

**FRs:** FR-33, FR-37, FR-40 (see `docs/prd.md`). **Status:** not started (`"passes": false` in `features.json`).

## Purpose

RLS on 100% of tables, cached/indexed policies, keep-alive ping, weekly encrypted backups — all inside the free tier.

## Acceptance checklist (each item testable on a device)

- [ ] RLS on 100% of tables + auto-RLS event trigger + (select auth.uid()) initPlan caching + indexed RLS columns.
- [ ] Daily cron pruner + 6 h GitHub Actions keep-alive ping + weekly encrypted pg_dump (to Owner's private Drive).
- [ ] RLS checklist passes; a second user cannot read the first user's rows; the project stays awake.
- [ ] Free-tier sizing verified against the Supabase dashboard in the first month of use.

## Dependencies (by name — reuse-first)

- All features (every table they touch)

## Reuse (existing code to use — name the exact file/function in the plan step)

RLS matrix (docs/database-schema.md)

## Files this feature must NOT touch

- Any file outside the plan approved in prompts/01-plan.md for this feature.
- Any table, column, or API payload without updating the contract + ADR first.

## Out of scope

using (true) on private data; authorising from user_metadata; service_role in the client.

## Notes / open questions

Exact table/column names TBD from the audit PDF Part 2 (Phase 2). Free-tier sizing numbers are Gemini's estimates, not measurements.

## Verification

- `./scripts/verify-phase.sh` — paste the actual output.
- Manual checks on a real device (Pixel 6 Pro) per `docs/checklists/manual-qa-tracker.md` / `manual-qa-controller.md`.
- Fresh verifier (prompts/03-verify.md) reports PASS before the feature is marked passing.
