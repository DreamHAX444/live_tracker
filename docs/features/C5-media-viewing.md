# C5 — Media viewing (camera/audio)

**FRs:** FR-24 (see `docs/prd.md`). **Status:** not started (`"passes": false` in `features.json`).

## Purpose

Live camera/audio over free STUN only, with an encrypted snapshot fallback when video cannot connect.

## Acceptance checklist (each item testable on a device)

- [ ] STUN-only WebRTC; max 2 concurrent video viewers at 480p / 4 audio-only.
- [ ] Encrypted periodic JPEG snapshot fallback when video cannot connect (double-symmetric CGNAT, 8-25% of mobile sessions).
- [ ] Force a CGNAT failure -> snapshot fallback appears with a clear state; two viewers work, a third is refused.
- [ ] Cached last snapshot is the first frame shown while live negotiates (D5).

## Dependencies (by name — reuse-first)

- B13 (capture fan-out)
- C4 (live display)
- D2 (teardown)
- D5 (camera cache)

## Reuse (existing code to use — name the exact file/function in the plan step)

WebRTC stack (B13); camera cache (D5)

## Files this feature must NOT touch

- Any file outside the plan approved in prompts/01-plan.md for this feature.
- Any table, column, or API payload without updating the contract + ADR first.

## Out of scope

Paid TURN/SFU (forbidden).

## Notes / open questions

Exact signalling/snapshot payload shapes TBD from the audit PDF Part 2.

## Verification

- `./scripts/verify-phase.sh` — paste the actual output.
- Manual checks on a real device (Pixel 6 Pro) per `docs/checklists/manual-qa-tracker.md` / `manual-qa-controller.md`.
- Fresh verifier (prompts/03-verify.md) reports PASS before the feature is marked passing.
