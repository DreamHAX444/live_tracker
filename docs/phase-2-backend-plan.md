# Phase 2 — Backend Plan (Supabase Postgres, RLS, pg_cron, Edge Functions)

**Status:** Phase 2b complete (Migrations 1–8 + Edge Functions deployed; awaiting user commit).
**Authoritative sources:**
1. [gemini-phase2-verification.md](file:///c:/Users/ZNS/Music/Live_Tracker/docs/gemini-phase2-verification.md) §1–§8 (wins wherever it corrects earlier proposals)
2. [audit-part2-schema-source.md](file:///c:/Users/ZNS/Music/Live_Tracker/docs/audit-part2-schema-source.md) (Gemini audit PDF Part 2)

**Related features:** `D1`, `D3`, plus schema/contract foundation for `B1–B15`, `C1–C11`, `D2`, `D4`, `D5`.

> **B4 correction note (§8 #1):** Tracker FCM is **DATA-ONLY** (binding decision: zero notifications on the tracker; `POST_NOTIFICATIONS` revoked, FGS `IMPORTANCE_MIN`). `features.json` B4 text ("Visible notification on every wake") is **stale** — do **not** edit `features.json` until B4 is built.

## 1. Goal

Stand up the complete free-tier Supabase backend for Trace on project `trace` (`zuwvofltmhrbakpvovgv`, `ap-southeast-1`, Postgres `17.12.0.010`) — 18 RLS-protected tables (16 audit + 2 enrollment), `SECURITY DEFINER` RPCs, `pg_cron` maintenance jobs, Vault-authenticated `pg_net` webhooks, and 2 Edge Functions (`dispatch-fcm`, `create-ephemeral-transfer-url`). Migration 1 is already committed (`dd54f8f`) and applied; do not modify it.

## 2. Migrations in Order

1. `202612200001_extensions_and_private_helpers.sql` — **DONE (`dd54f8f`)**: `pg_cron`, `pg_partman`, `pg_net`, `private` schema, default grant hardening, `trg_auto_enable_rls`, `keep_alive`, `viewer_leases`.
2. `202612200002_core_identity_devices_enrollment.sql` — `profiles` (with `owner_geofence_ack_watermark`, auto-insert trigger for `is_anonymous = false`, role-lock trigger), `devices` (with `revoked_at`, `enrolled_by`, separate `state_seq` and `command_seq`), `user_device_permissions` (with `geofence_ack_watermark`), `controller_installations` (with FCM columns; **without** `target_release_id` until Migration 4), `enrollment_windows` + `enrollment_requests`, `private.is_owner()`, `private.has_device_perm()`, `private.current_tracker_device_id()`, and 6 enrollment RPCs.
3. `202612200003_leases_commands_push.sql` — `viewer_leases` FKs/CHECKs/indexes, `acquire_or_renew_lease`, `release_lease`, `device_commands` (`UNIQUE (device_id, state_seq)`, bumped from `devices.command_seq`, frozen `command_type` allowlist, payload `<= 3072` B, transition guard trigger) + `issue_device_command`, `device_push_tokens` + `register_device_push_token`, `register_controller_push_token`, `update_device_posture`, `device_health_snapshots` (with `forensics jsonb` + `BEFORE INSERT` server-stamp trigger).
4. `202612200004_location_geofences_media_updates.sql` — `location_points` (daily `extensions.create_parent(..., p_type => 'range', p_premake => 7, p_default_table => false)`, 30d retention), `sync_location_batch`, `geofences` (`is_valid_geofence_vertices`, `scope_device_id`), `geofence_device_state`, `geofence_events` (`uq_ge_dedupe`), `media_sessions` (with `controller_id` + 15s lease) + `start_media_session` / `end_media_session`, `app_releases` (URL pin + SHA-256 regex + `file_size_bytes`), `device_update_status` (tracker-only + release-type trigger), add `controller_installations.target_release_id` FK, and private `ephemeral-transfers` Storage bucket (`45_000_000` B limit).
5. `202612200005_rls_policies_indexes.sql` — least-privilege grants, one RLS policy per operation across all 18 tables per Gemini-corrected matrix (§3), `AFTER INSERT` trigger on `device_health_snapshots` updating `devices.last_*` (zero direct client `UPDATE` on `devices.last_*`), column-level `UPDATE` grants on `profiles` / `controller_installations` / `device_update_status`, remaining indexes.
6. `202612200006_pg_cron_webhooks.sql` — `private.reap_expired_leases()` (30s cron, silent), `private.run_daily_prune()` (daily cron: `cron.job_run_details` >2d, 30d tables, inactive push tokens >270d, purged tokens >30d, unlinked anon `auth.users` >24h), daily `extensions.run_maintenance_proc()` (30d partition drop), `pg_net` Database Webhooks on `device_commands` INSERT & `geofence_events` INSERT → `dispatch-fcm` using `vault.decrypted_secrets` (`fcm_webhook_secret`).
7. `202612200007_fix_geofence_events_tracker_select.sql` — allows enrolled active tracker to `SELECT` its own `geofence_events` (required by PostgreSQL for `INSERT ... ON CONFLICT DO NOTHING`).
8. `202612200008_verifier_hardening_fixes.sql` — fresh-verifier fixes: `sync_location_batch` JSON `null` / `Infinity` guards, full immutability on terminal `device_commands`, `media_sessions` `BEFORE UPDATE` auto-stamp trigger + `renew_media_session` RPC, `user_device_permissions.created_at` lock, enrollment `REJECTED`/revoked guards + consistent `enrollment_windows -> enrollment_requests` lock ordering.

## 3. Corrected RLS Summary (one policy per op, `(select auth.uid())`, least privilege)

- `profiles`: SELECT own or `is_owner()`; **NO client INSERT**; UPDATE `(display_name, owner_geofence_ack_watermark)` own only (role locked); NO client DELETE.
- `devices`: SELECT `is_owner()` OR `has_device_perm(id, 'can_view_live')` OR own active tracker; NO direct client INSERT/UPDATE (`last_*` updated via snapshot trigger, enrollment via RPC, posture via RPC); DELETE `is_owner()`.
- `user_device_permissions`: SELECT `is_owner()` OR own row; INSERT/DELETE `is_owner()`; UPDATE trigger-guarded (non-owners may update `geofence_ack_watermark` on own row only; `created_at` and all permission flags locked).
- `viewer_leases`: SELECT `is_owner()` OR `user_id = (select auth.uid())` OR own tracker; INSERT/UPDATE via RPCs only; DELETE `is_owner()`.
- `device_commands`: SELECT `is_owner()` OR `has_device_perm(device_id, 'can_commands')` OR `has_device_perm(device_id, 'can_media_video')` OR `has_device_perm(device_id, 'can_media_audio')` OR own tracker; INSERT via `issue_device_command` RPC only; UPDATE own tracker (state lifecycle cols) OR `is_owner()`; DELETE `is_owner()`.
- `location_points`: SELECT `is_owner()` OR `has_device_perm(device_id, 'can_view_trail')`; INSERT via `sync_location_batch` RPC only; NO UPDATE/DELETE.
- `geofences`: SELECT `is_owner()` OR (`is_enabled = true` AND tracker matching `scope_device_id IS NULL OR scope_device_id = current_tracker_device_id()`) OR non-owner with `can_geofences` on target/any device; INSERT/UPDATE/DELETE `is_owner()` only.
- `geofence_device_state`: SELECT `is_owner()` OR `has_device_perm(device_id, 'can_geofences')` OR own tracker; INSERT/UPDATE own tracker OR `is_owner()`; DELETE `is_owner()`.
- `geofence_events`: SELECT `is_owner()` OR `has_device_perm(device_id, 'can_geofences')` OR own active tracker (required for `INSERT ... ON CONFLICT DO NOTHING`); INSERT own tracker only; NO UPDATE (per-user/owner watermarks used instead); DELETE `is_owner()`.
- `device_push_tokens`: SELECT `is_owner()` only; INSERT/UPDATE via `register_device_push_token` RPC only; DELETE `is_owner()`.
- `device_health_snapshots`: SELECT `is_owner()`; INSERT own tracker only; NO UPDATE/DELETE.
- `controller_installations`: SELECT `is_owner()` OR own; INSERT own (`revoked_at IS NULL`); UPDATE own `(device_model, os_version, app_version_code, last_seen_at)` ONLY (excludes `revoked_at`, `revoked_by`, `user_id`, `fcm_*` via RPC) OR `is_owner()`; DELETE `is_owner()`.
- `media_sessions`: SELECT `is_owner()` OR own (`started_by = (select auth.uid())`) OR own active tracker; INSERT via `start_media_session` RPC; UPDATE via `end_media_session` RPC or own tracker / `is_owner()`; DELETE `is_owner()`.
- `app_releases`: SELECT restricted to `is_owner()` OR profiled user OR enrolled active tracker; INSERT/UPDATE/DELETE `is_owner()`.
- `device_update_status`: SELECT `is_owner()` OR own tracker; INSERT own tracker or `is_owner()`; UPDATE column-split (tracker: `installed_version_code, status, error_detail, updated_at`; owner: full incl. `target_release_id`); DELETE `is_owner()`.
- `keep_alive`: unchanged from Migration 1 (`SELECT (id)` for `anon, authenticated`).
- `enrollment_windows` / `enrollment_requests`: SELECT `is_owner()` only; NO direct client writes (RPCs only).

## 4. `pg_cron` Jobs & Edge Functions

- **30s reaper:** `SELECT private.reap_expired_leases();` (silent; reaps leases, media sessions, expired commands, expired enrollment windows).
- **Daily pruner:** `SELECT private.run_daily_prune();` (`cron.job_run_details` >2d, 30d rows, inactive tokens >270d, purged tokens >30d, unlinked anon `auth.users` >24h).
- **Daily partition maintenance:** `CALL extensions.run_maintenance_proc();` (30d drop on `location_points`).
- **`dispatch-fcm`** (`--no-verify-jwt`, data-only to trackers, omits `collapse_key` on `geofence_events`, errors-only logging).
- **`create-ephemeral-transfer-url`** (JWT on, bucket `ephemeral-transfers`, `45_000_000` B decimal cap, numeric `exp` claim assertion — `download` TTL `600s` (`exp <= now + 605`), `upload` TTL Supabase fixed `7200s` (`exp <= now + 7205`)).
- *(Deferred to C6: Storage API cleanup Edge Function deleting `ephemeral-transfers` objects older than 1 hour — do not raw-`DELETE` from `storage.objects` in SQL.)*

## 5. Verification & Pending Manual Steps

- Smoke-test `extensions.run_maintenance_proc()` live on `zuwvofltmhrbakpvovgv`.
- `supabase_vault` create/read/delete and `postgres` `DELETE` on `auth.users` verified live before Migration 6.
- Run `supabase/tests/rls_smoke.sql` covering `anon`, user A, user B, owner, anonymous tracker `profiles` block, revoked device cutoff, `geofence_events` dedupe, and `sync_location_batch` clock-skew isolation.
- Run `./scripts/verify-phase.sh` + fresh read-only verifier (`prompts/03-verify.md`).
- **Pending manual Owner actions (recorded in `PROGRESS.md`):**
  1. First Google sign-in → manually promote Owner `profiles.role = 'owner'` via SQL Editor (never invent an owner UID).
  2. Insert `fcm_webhook_secret` into Supabase Vault and set matching `FCM_WEBHOOK_SECRET`, `FIREBASE_PROJECT_ID`, and `FIREBASE_SERVICE_ACCOUNT_JSON` secrets on `dispatch-fcm`.
  3. Configure `cron-job.org` 6h ping on `GET /rest/v1/keep_alive?select=id&limit=1` (`sb_publishable_` key only).
