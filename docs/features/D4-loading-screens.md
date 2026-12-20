# D4 — Loading screens (personalized)

**FRs:** FR-34 (see `docs/prd.md`). **Status:** not started (`"passes": false` in `features.json`).

## Purpose

Wherever anything waits on network/server, a proper informative loading state shows — never blank, never wrong OFFLINE, never a bare spinner.

## Acceptance checklist (each item testable on a device)

- [ ] Three orthogonal state axes (ControllerNetworkState × DataLoadState × DeviceHealthState); OFFLINE_UNKNOWN forbidden while Controller is offline or during any loading/grace window.
- [ ] Controller on open: warm Room cache renders pins, chips, last-signal time on frame 1; cold cache shows structured skeletons naming what is loading; per-device sky-blue (#56B4E9) pulsing 'Syncing' ring until first live frame / lease check.
- [ ] Slow-network escalation ladder: 0–1.5s 'Syncing…' → 1.5–5s 'Slow connection — syncing fleet…' → 5–12s 'Still connecting — showing saved view from <time>' + Retry → offline banner 'No internet on this phone · Showing saved data from <time>' (never marking trackers red).
- [ ] Resume grace (Bug #2 rule): hydrate from Room + SavedStateHandle on frame 1, renew viewer_leases in repeatOnLifecycle(STARTED), 'Syncing…' chip up to 5 s before any OFFLINE_UNKNOWN transition. Zero Offline flash on frame 1.
- [ ] Post-PIN handoff (zero pre-PIN PII): pre-PIN warmup is non-PII only; PIN unlocks offline via local PBKDF2 + Keystore; if the non-PII session check is still running when PIN succeeds, loading UI takes over ('Restoring session…' → 'Loading devices…'), never blank.
- [ ] Per-screen progress states: Wake (incl. Doze copy after 25 s on stock zero-notification trackers), Trail, Camera (D5 preview behind 3-step stepper), Files, Diagnostics — no bare spinners.
- [ ] Open on a slow network -> named loading states with last-signal time; zero Offline flash on frame 1.

## Dependencies (by name — reuse-first)

- C1 (map + device rows)
- C2 (post-PIN loading)
- C4 (first live frame)
- D5 (cached preview behind camera stepper)

## Reuse (existing code to use — name the exact file/function in the plan step)

:core:design-system loading components (built in this feature)

## Files this feature must NOT touch

- Any file outside the plan approved in prompts/01-plan.md for this feature.
- Any table, column, or API payload without updating the contract + ADR first.

## Out of scope

A bare spinner anywhere; a blank loading screen; OFFLINE shown while still waiting.

## Notes / open questions

Merged 2026-12-20 from Gemini's point-by-point diff against final-plan.md — this spec IS the merged version. The pre-PIN wording trap is fixed: no fleet recovery is implied before PIN.

## Verification

- `./scripts/verify-phase.sh` — paste the actual output.
- Manual checks on a real device (Pixel 6 Pro) per `docs/checklists/manual-qa-tracker.md` / `manual-qa-controller.md`.
- Fresh verifier (prompts/03-verify.md) reports PASS before the feature is marked passing.
