# C7 — Auth, roles, PIN

**FRs:** FR-27 (see `docs/prd.md`). **Status:** not started (`"passes": false` in `features.json`).

## Purpose

Google-only sign-in, exactly owner + user roles enforced in the database, strong PIN with lockout, permission-gated UI.

## Acceptance checklist (each item testable on a device)

- [ ] Google Sign-In via Credential Manager only.
- [ ] Exactly owner + user (DB CHECK, trigger blocks client role edits).
- [ ] PIN = Argon2id or PBKDF2-HMAC-SHA256 600k iterations + salt + Keystore pepper + progressive lockout.
- [ ] Dynamic permission-gated UI — hidden controls leave zero empty space.
- [ ] Sign in as a user -> owner-only controls are absent, not blank; five wrong PINs trigger lockout.

## Dependencies (by name — reuse-first)

- C2 (PIN gate)
- D3 (role tables + RLS)

## Reuse (existing code to use — name the exact file/function in the plan step)

PIN hashing/lockout (built in this feature)

## Files this feature must NOT touch

- Any file outside the plan approved in prompts/01-plan.md for this feature.
- Any table, column, or API payload without updating the contract + ADR first.

## Out of scope

Email+password login; an admin role; role checks from user_metadata.

## Verification

- `./scripts/verify-phase.sh` — paste the actual output.
- Manual checks on a real device (Pixel 6 Pro) per `docs/checklists/manual-qa-tracker.md` / `manual-qa-controller.md`.
- Fresh verifier (prompts/03-verify.md) reports PASS before the feature is marked passing.
