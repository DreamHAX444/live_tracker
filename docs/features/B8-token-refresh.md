# B8 — Token refresh in :bg

**FRs:** FR-8 (see `docs/prd.md`). **Status:** not started (`"passes": false` in `features.json`).

## Purpose

Auth tokens refresh automatically in :bg before expiry; offline failure pauses sync, never logs out.

## Acceptance checklist (each item testable on a device)

- [ ] enableLifecycleCallbacks=false in :bg only (supabase-kt session-lifecycle trap).
- [ ] Mutex-serialized refresh; Json encodeDefaults=true.
- [ ] Refresh at >=80% JWT age (~48 min).
- [ ] Offline RefreshFailure = paused, never logout.
- [ ] Tink DataStore excluded from both backup rules files.

## Dependencies (by name — reuse-first)

- B1 (:bg process)

## Reuse (existing code to use — name the exact file/function in the plan step)

:core:data-supabase auth session (built in this feature)

## Files this feature must NOT touch

- Any file outside the plan approved in prompts/01-plan.md for this feature.
- Any table, column, or API payload without updating the contract + ADR first.

## Out of scope

Logging the user out on a refresh failure.

## Verification

- `./scripts/verify-phase.sh` — paste the actual output.
- Manual checks on a real device (Pixel 6 Pro) per `docs/checklists/manual-qa-tracker.md` / `manual-qa-controller.md`.
- Fresh verifier (prompts/03-verify.md) reports PASS before the feature is marked passing.
