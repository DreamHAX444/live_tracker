# Phase 2 schema source — Gemini audit PDF Part 2 (AUTHORITATIVE, never invent beyond this)

## Tables (16, exact names)
profiles, devices, user_device_permissions, viewer_leases, device_commands, location_points, geofences, geofence_device_state, geofence_events, device_push_tokens, device_health_snapshots, controller_installations, media_sessions, app_releases, device_update_status, keep_alive (1-row read-only).

## viewer_leases (full columns — the ONLY full column list in the audit)
viewer_leases(controller_id uuid, device_id uuid, user_id uuid, lease_type text, seq bigint, acquired_at timestamptz, last_seen_at timestamptz, lease_expires_at timestamptz, closed_at timestamptz, PRIMARY KEY (controller_id, device_id, lease_type))
RPCs (SECURITY DEFINER, server now() only): acquire_or_renew_lease, release_lease. TTL 60s, renew every 20s, onStop 10s debounced release, pg_cron 30s reaper. Tracker awake iff EXISTS (SELECT 1 FROM viewer_leases WHERE device_id = d.id AND closed_at IS NULL AND lease_expires_at > now()).

## device_commands
States: PENDING, ACKED, EXECUTING, COMPLETED, FAILED, EXPIRED. Durable command machine + monotonic state_seq fencing; tracker ignores state_seq <= last_applied. (Full column list NOT in the audit — open question, never guess.)

## location_points
Daily pg_partman partitions. Conflict target (device_id, recorded_at, seq). (Full column list NOT in the audit — open question.)

## geofences
CHECK (jsonb_array_length(vertices) >= 3). (Full column list NOT in the audit — open question.)

## device_health_snapshots + devices summary columns (heartbeat payload)
bearer (WIFI/5G/4G/3G/2G), signal 0–4 + dBm, battery % + charging state, location_enabled, location_disabled_since, bg_location_granted, state_seq, fcm_deprioritized, Room Outbox backlog count, received_at = now() (server-stamped).

## FCM
4 collapse keys only: "wake", "media", "probe", "cmd". Data limit 4096 bytes (2048 topics). TTL 60s wakes/probes, 30s media offers. Tokens in device_push_tokens; stale after 30 days, expire after 270 days inactivity; purge UNREGISTERED (HTTP 404) immediately on send failure.

## RLS (D1&D3)
RLS on 100% of public tables; revoke default anon/authenticated grants, re-grant least privilege; event trigger auto-enables RLS on every new public table. Helpers private.is_owner(), private.has_device_perm(uuid, text) — SECURITY DEFINER in private schema with SET search_path = ''. Wrap every auth.uid() as (select auth.uid()). Index every RLS-filtered column.

## Keep-alive + backups
keep_alive is 1-row read-only. 6h external cron: GET /rest/v1/keep_alive?select=id&limit=1 with sb_publishable_ key only (never secret/service keys). Weekly encrypted pg_dump, last 4 snapshots, owner's private Google Drive.

## Edge Functions (D4, ~900 invocations/month)
dispatch-fcm — Database Webhooks on device_commands + geofence_events INSERTs; shared webhook secret header; --no-verify-jwt (pg_net does not forward user JWTs).
create-ephemeral-transfer-url — validates caller JWT + can_files RLS; signs 10-min ≤45 MB Storage URL with mandatory numeric exp claim.

## pg_cron jobs
30s viewer-lease reaper; daily cron.job_run_details pruner; daily trail-partition pruner (30-day drop).
