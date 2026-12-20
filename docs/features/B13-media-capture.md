# B13 — Media capture (Camera2 fan-out)

**FRs:** FR-13 (see `docs/prd.md`). **Status:** not started (`"passes": false` in `features.json`).

## Purpose

Camera/mic capture is shared to all viewers from one capture session, capped at 2 video / 4 audio viewers.

## Acceptance checklist (each item testable on a device)

- [ ] Camera2 single shared VideoTrack/AudioTrack fanned out to per-viewer PeerConnections.
- [ ] Max 2 video / 4 audio viewers; a third video viewer is refused with a typed error.
- [ ] Device Owner or tap-to-accept for stock background camera/mic limits (accepted Android 14-17 limitation).

## Dependencies (by name — reuse-first)

- B6 (MEDIA_ACTIVE state)
- D2 (teardown)

## Reuse (existing code to use — name the exact file/function in the plan step)

WebRTC stack (built in this feature; signalling contract in docs/api-contracts.md)

## Files this feature must NOT touch

- Any file outside the plan approved in prompts/01-plan.md for this feature.
- Any table, column, or API payload without updating the contract + ADR first.

## Out of scope

One capture session per viewer.

## Notes / open questions

Exact signalling payload shapes TBD from the audit PDF Part 2.

## Verification

- `./scripts/verify-phase.sh` — paste the actual output.
- Manual checks on a real device (Pixel 6 Pro) per `docs/checklists/manual-qa-tracker.md` / `manual-qa-controller.md`.
- Fresh verifier (prompts/03-verify.md) reports PASS before the feature is marked passing.
