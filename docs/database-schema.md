# Database Schema — Trace (Supabase Postgres)

**Status:** Phase 2b frozen schema (aligned with [gemini-phase2-verification.md](file:///c:/Users/ZNS/Music/Live_Tracker/docs/gemini-phase2-verification.md) §1–§8).
Authoritative base: [audit-part2-schema-source.md](file:///c:/Users/ZNS/Music/Live_Tracker/docs/audit-part2-schema-source.md) (Gemini audit PDF Part 2).
Where Gemini's verification (§1–§8) corrected proposed tables/columns or resolved open questions, **the corrected DDL wins**.

## 1. Exact Tables (18 total: 16 audit + 2 enrollment)

| # | Table | Migration | Key invariants |
|---|---|---|---|
| 1 | `profiles` | 0002 | `id` FK `auth.users` CASCADE; `role IN ('owner','user')`; `owner_geofence_ack_watermark`; no client `INSERT`; auto-created only when `is_anonymous = false`. |
| 2 | `devices` | 0002 | `owner_user_id` RESTRICT; `auth_user_id` UNIQUE SET NULL; separate `state_seq` (power) and `command_seq` (commands); `revoked_at`; `enrolled_by`; `last_*` updated by trigger only. |
| 3 | `user_device_permissions` | 0002 + 0008 | PK `(user_id, device_id)`; reverse index `(device_id)`; 7 boolean flags; `geofence_ack_watermark`; `created_at` locked against non-owner updates (`0008`). |
| 4 | `viewer_leases` | 0001 + 0003 | **Audit-exact 9 columns** + PK `(controller_id, device_id, lease_type)`. Migration 3 adds FKs, CHECKs (`'live'\|'media_video'\|'media_audio'`), partial indexes. |
| 5 | `device_commands` | 0003 + 0008 | `UNIQUE (device_id, state_seq)`; `state_seq` from `devices.command_seq`; frozen `command_type` allowlist; payload `<= 3072` B; transition guard trigger; expiry CHECK; full terminal immutability (`0008`). |
| 6 | `location_points` | 0004 | Native range-partitioned daily on `recorded_at` via `extensions.create_parent(..., p_type => 'range', p_premake => 7, p_default_table => false)`; PK `(device_id, recorded_at, seq)`; 30d drop. |
| 7 | `geofences` | 0004 | `scope_device_id` nullable (`NULL` = fleet-shared); `private.is_valid_geofence_vertices(vertices)` (array, 3..100, finite lat/lng objects). |
| 8 | `geofence_device_state` | 0004 | PK `(geofence_id, device_id)`; reverse index `(device_id)`; `dwell_started_at`; `last_recorded_at` out-of-order fence; server-stamped `last_evaluated_at`. |
| 9 | `geofence_events` | 0004 + 0007 | `uq_ge_dedupe (device_id, geofence_id, crossed_at, transition)`; paired `lat`/`lng` CHECK; no scalar `acked_at` (per-user/owner watermarks instead); tracker `SELECT` own added in `0007` (required for `INSERT ... ON CONFLICT DO NOTHING`); INSERT triggers `dispatch-fcm`. |
| 10 | `device_push_tokens` | 0003 | `fcm_token` UNIQUE (20..4096 chars); `purged_at` + `purged_reason`; soft-deactivate on `UNREGISTERED` 404, hard-delete after 30d; stale 30d / expire 270d. |
| 11 | `device_health_snapshots` | 0003 | All audit heartbeat fields + nullable `forensics jsonb`; `BEFORE INSERT` forces `received_at = now()`; `AFTER INSERT` syncs `devices.last_*`; indexed `(device_id, received_at DESC)`. |
| 12 | `controller_installations` | 0002 + 0004 | `fcm_token`, `fcm_token_is_active`, `fcm_token_updated_at` (controller alerts); `target_release_id` FK added in Migration 4; column-level `UPDATE` excludes `revoked_at`, `revoked_by`, `user_id`. |
| 13 | `media_sessions` | 0004 + 0008 | `controller_id` FK + 15s `lease_expires_at` / `last_seen_at`; terminal-state CHECK `(status IN ('ENDED','FAILED')) = (ended_at IS NOT NULL)`; active cap indexes; `BEFORE UPDATE` auto-stamp/terminal-lock trigger + `renew_media_session` RPC (`0008`). |
| 14 | `app_releases` | 0004 | GitHub Releases HTTPS `.apk` URL pin; lowercase hex SHA-256 regex on `sha256` & `signing_cert_sha256`; `file_size_bytes <= 2 GiB`. |
| 15 | `device_update_status` | 0004 | Tracker-only (`app_id = 'tracker'`); trigger verifies `target_release_id` points to a tracker release. |
| 16 | `keep_alive` | 0001 | 1 column `id smallint PK CHECK (id = 1)`, seeded with `1`, `SELECT (id)` for `anon`/`authenticated`. |
| 17 | `enrollment_windows` | 0002 + 0008 | Single open window (`idx_ew_single_open`); duration 60..600s (`<= 10 minutes`); `max_devices` 1..10; consistent `enrollment_windows -> enrollment_requests` lock ordering (`0008`). |
| 18 | `enrollment_requests` | 0002 + 0008 | Pending queue (max 10 per window); `pubkey_sha256` (Android Keystore ECDSA); one-time Owner approve / optional `p_rebind_device_id`; `REJECTED`/revoked guards + consistent lock ordering (`0008`). |

## 2. `viewer_leases` Awake Predicate (authoritative)

```sql
EXISTS (
  SELECT 1 FROM public.viewer_leases
  WHERE device_id = d.id
    AND closed_at IS NULL
    AND lease_expires_at > now()
)
```

- Live lease TTL `60s` (renew `20s`); media lease TTL `15s` (renew `5s`).
- `lease_type`: `'live' | 'media_video' | 'media_audio'` (caps: max `2` video / `4` audio).

## 3. Separate Counters Decision (§8 #2)

- `devices.state_seq`: power-state transitions only (`acquire_or_renew_lease` wake `0 -> 1`, `release_lease` / reaper sleep `1 -> 0`).
- `devices.command_seq`: monotonic command sequence; `issue_device_command` bumps `command_seq` and writes `device_commands.state_seq`. Probe commands never advance `devices.state_seq`.

## 4. RLS & Security Rules (D1 & D3)

- RLS enabled on **100% of `public` tables** + `trg_auto_enable_rls` event trigger (Migration 1).
- Default `anon` / `authenticated` privileges revoked; least-privilege grants re-applied per table/column in Migration 5.
- `private` helpers (`SECURITY DEFINER`, `SET search_path = ''`, `(select auth.uid())`):
  - `private.is_owner()` — checks `profiles.role = 'owner'` **and** `auth.users.is_anonymous IS FALSE`.
  - `private.has_device_perm(uuid, text)` — `STABLE`, `CASE` allowlist, fail-closed `false`.
  - `private.current_tracker_device_id()` — `STABLE`, requires `enrolled_at IS NOT NULL AND revoked_at IS NULL`.
  - `private.is_valid_geofence_vertices(jsonb)` — `IMMUTABLE`.
- All `auth.uid()` wrapped as `(select auth.uid())`. All RLS-filtered columns indexed.
- `enrollment_windows` and `enrollment_requests`: zero direct client writes; owner-only `SELECT`.
- `devices.last_*`: zero direct client `UPDATE`; synced via `AFTER INSERT` trigger on `device_health_snapshots`.
- `profiles`: zero client `INSERT`; column-level `UPDATE (display_name, owner_geofence_ack_watermark)`; trigger blocks `role` edits.
- `controller_installations`: column-level `UPDATE` excludes `revoked_at`, `revoked_by`, `user_id`.
- `app_releases`: `SELECT` restricted to owner, profiled users, or enrolled non-revoked trackers.
- `media_sessions`: Owner reads all; non-owner reads own (`started_by = (select auth.uid())`); tracker reads active sessions for own `device_id`.

## 5. Realtime (for Phase 3+)

- Private Broadcast channel `fleet:live:<device_id>`, `persist=false` on `realtime.messages`.
- Zero `postgres_changes` subscriptions on `location_points`.

## 6. Scheduled Jobs (`pg_cron`), Vault & Backups

- `pg_cron` **30s** lease/media/command/enrollment reaper: `SELECT private.reap_expired_leases();` (silent — zero `RAISE NOTICE`).
- `pg_cron` **daily** pruner (`SELECT private.run_daily_prune();`):
  - `cron.job_run_details` > 2 days
  - `device_health_snapshots`, terminal `device_commands`, `geofence_events`, `ENDED`/`FAILED` `media_sessions`, purged `device_push_tokens`, resolved `enrollment_requests` > 30 days
  - inactive `device_push_tokens` > 270 days (soft-deactivate)
  - unlinked anonymous `auth.users` > 24 hours
- `pg_cron` **daily** trail-partition pruner: `CALL extensions.run_maintenance_proc();` (30-day drop).
- `cron-job.org` **6h** keep-alive: `GET /rest/v1/keep_alive?select=id&limit=1` with `sb_publishable_` key only.
- Database Webhooks (`pg_net`): `device_commands` INSERT & `geofence_events` INSERT → `dispatch-fcm` reading `fcm_webhook_secret` from `vault.decrypted_secrets` (never hardcoded).
- Weekly encrypted `pg_dump` (last 4 snapshots) to owner's private Google Drive.
