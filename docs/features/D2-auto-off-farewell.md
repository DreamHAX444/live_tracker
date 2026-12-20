# D2 — Auto-off / farewell (media teardown)

**FRs:** FR-32 (see `docs/prd.md`). **Status:** not started (`"passes": false` in `features.json`).

## Purpose

Closing a media session tears everything down in order through four independent layers.

## Acceptance checklist (each item testable on a device)

- [ ] 4 layers: explicit close + 15 s media lease + 30 s pg_cron reaper + tracker ICE/local timeout.
- [ ] NonCancellable sequential teardown: capturer -> audio -> tracks -> PeerConnection -> EglBase -> AudioManager -> stopForeground.
- [ ] Close mid-stream -> no camera/mic stays on; no orphaned session remains on the server.

## Dependencies (by name — reuse-first)

- B13 (capture)
- C5 (viewing)
- D1 (reaper)

## Reuse (existing code to use — name the exact file/function in the plan step)

Teardown sequence (built in this feature)

## Files this feature must NOT touch

- Any file outside the plan approved in prompts/01-plan.md for this feature.
- Any table, column, or API payload without updating the contract + ADR first.

## Out of scope

Skipping a teardown step; swallowing a teardown error.

## Verification

- `./scripts/verify-phase.sh` — paste the actual output.
- Manual checks on a real device (Pixel 6 Pro) per `docs/checklists/manual-qa-tracker.md` / `manual-qa-controller.md`.
- Fresh verifier (prompts/03-verify.md) reports PASS before the feature is marked passing.
