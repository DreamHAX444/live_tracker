# D5 — Camera cache

**FRs:** FR-35 (see `docs/prd.md`). **Status:** not started (`"passes": false` in `features.json`).

## Purpose

The first camera load for a device saves ALL camera information locally; later loads show the saved copy instantly and refresh in the background.

## Acceptance checklist (each item testable on a device)

- [ ] Room tables: camera_capabilities_cache (capabilities_hash, tracker_version_code, lenses, max_hw_encoder_instances, permission flags, wiu_bg_capable), camera_prefs_cache (lens/flash/mode, force_access_enabled — Bug #9), camera_session_meta_cache (last 5 media_sessions).
- [ ] Encrypted preview store: last_preview.enc (Tink-AEAD, ≤120 KB, 640×480) + 5-frame LRU (~2.5 MB fleet cap) in filesDir/camera_cache/<device_id>/, decoded off main thread; excluded from backup_rules.xml and both <cloud-backup> and <device-transfer> in data_extraction_rules.xml.
- [ ] Instant display: cached capabilities, prefs, session metadata and last_preview.enc render on frame 1 (<20 ms).
- [ ] Debounced SWR refresh: background Postgres check (capabilities_hash + tracker_version_code, ~200 B) even while Tracker sleeps, debounced to once per 5 minutes; live frames/session update once WebRTC connects.
- [ ] Soft invalidation (non-blocking): tracker_version_code change, capabilities_hash change, 24 h metadata age, pull-to-refresh — stale cache never blocks the camera screen, shows cached frame + 'Syncing…' badge.
- [ ] Hard security purge (immediate wipe): can_camera revocation, user removal, logout, 10-fail PIN wipe — deletes Room camera rows + all encrypted disk previews. Snapshots older than 7 days auto-prune daily.
- [ ] Snapshot fallback: only when STUN ICE fails AND wiu_bg_capable == true (AES-256-GCM ≤120 KB, ephemeral Storage with numeric exp claim, ACK delete + 15 m cron sweep, manual tap + 15-frame auto-cap); when wiu_bg_capable == false, keep last_preview.enc visible with status note — never fire failing Camera2 snapshot requests.
- [ ] Open Camera twice -> second open shows the cached frame instantly with a 'Syncing...' state.

## Dependencies (by name — reuse-first)

- C5 (camera viewing)
- C4 (snapshot fallback)
- D4 (Syncing badge / progress overlay)

## Reuse (existing code to use — name the exact file/function in the plan step)

:core:data-local camera cache (built in this feature)

## Files this feature must NOT touch

- Any file outside the plan approved in prompts/01-plan.md for this feature.
- Any table, column, or API payload without updating the contract + ADR first.

## Out of scope

Blocking the camera screen on a stale cache; a second camera-info store.

## Notes / open questions

Merged 2026-12-20 from Gemini's point-by-point diff against final-plan.md — this spec IS the merged version.

## Verification

- `./scripts/verify-phase.sh` — paste the actual output.
- Manual checks on a real device (Pixel 6 Pro) per `docs/checklists/manual-qa-tracker.md` / `manual-qa-controller.md`.
- Fresh verifier (prompts/03-verify.md) reports PASS before the feature is marked passing.
