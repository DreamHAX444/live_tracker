# C6 — File system (browse / transfer)

**FRs:** FR-25, FR-26 (see `docs/prd.md`). **Status:** not started (`"passes": false` in `features.json`).

## Purpose

Browse the tracker's files recent-first and paginated, download over the fastest transport, send files to the device, delete remotely — including large files via the Drive relay.

## Acceptance checklist (each item testable on a device)

- [ ] Recent-first paginated MediaStore (50/page, DATE_MODIFIED DESC) off the main thread.
- [ ] UIDT jobs, 64 KB streaming .part + SHA-256 atomic commit.
- [ ] 3-tier transport: (1) LAN HTTP Range, (2) WebRTC DataChannel + free STUN, (3) <=45 MB ephemeral Supabase Storage (exp claim) / >45 MB owner's Google Drive (In Production, drive.file).
- [ ] Send-to-device + remote delete included.
- [ ] Drive relay: controller opens the resumable upload session, passes only the Location URI to Tracker (PUT needs no Bearer); Controller->Tracker via client-side AES-256-GCM + temp anyone-reader link + key over Supabase. Tracker never sees a Google login.

## Dependencies (by name — reuse-first)

- B13 (DataChannel)
- C7 (roles gate file access)

## Reuse (existing code to use — name the exact file/function in the plan step)

File transport (built in this feature, registered in the reuse registry)

## Files this feature must NOT touch

- Any file outside the plan approved in prompts/01-plan.md for this feature.
- Any table, column, or API payload without updating the contract + ADR first.

## Out of scope

Tracker-side Google login (forbidden).

## Notes / open questions

Exact bucket/claim/endpoint details TBD from the audit PDF Part 2.

## Verification

- `./scripts/verify-phase.sh` — paste the actual output.
- Manual checks on a real device (Pixel 6 Pro) per `docs/checklists/manual-qa-tracker.md` / `manual-qa-controller.md`.
- Fresh verifier (prompts/03-verify.md) reports PASS before the feature is marked passing.
