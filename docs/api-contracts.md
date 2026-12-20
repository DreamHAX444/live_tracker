# API Contracts — Trace

**Status:** Phase 2b frozen contracts (aligned with [gemini-phase2-verification.md](file:///c:/Users/ZNS/Music/Live_Tracker/docs/gemini-phase2-verification.md) §2–§8).
Authoritative base: [audit-part2-schema-source.md](file:///c:/Users/ZNS/Music/Live_Tracker/docs/audit-part2-schema-source.md).

## 1. Conventions

- Auth: Controller = Google Sign-In (Credential Manager). Tracker = Anonymous Auth (`signInAnonymously`, auto-refreshed in `:bg`).
- Client ships `sb_publishable_` key only. `sb_secret_` / `service_role` / `FCM_WEBHOOK_SECRET` never leave the server.
- Error rule (protects 1 GB/month Logs Ingest cap): `SECURITY DEFINER` RPCs `RAISE EXCEPTION` for hard auth violations (`401`/`403`) and return `{ "ok": false, "error_code": "..." }` JSONB for expected domain/capacity conflicts.

## 2. Realtime — Private Broadcast (Phase 3+)

- **Channel:** `fleet:live:<device_id>`, `persist=false` on `realtime.messages`, RLS-gated.
- Zero `postgres_changes` subscriptions on `location_points`.
- Missed ticks are not replayed; outbox sync covers gaps. Controller shows "Syncing…" until first live frame resolves.

## 3. Enrollment RPCs (`SECURITY DEFINER`, anonymous tracker + owner)

| RPC | Caller | Parameters | Notes |
|---|---|---|---|
| `open_enrollment_window` | Owner | `(p_duration_seconds int = 600, p_max_devices smallint = 1)` | Duration `60..600s` (max 10 min), `max_devices 1..10`; closes prior open window. |
| `close_enrollment_window` | Owner | `(p_window_id uuid)` | Closes window & marks remaining `PENDING` requests `EXPIRED`. |
| `request_device_enrollment` | Anonymous tracker | `(p_pubkey_sha256 text, p_manufacturer text, p_model text, p_os_version text, p_app_version_code int)` | Verifies `auth.users.is_anonymous IS TRUE`; max 10 pending per window; idempotent on `auth_user_id`; returns `short_code = upper(left(p_pubkey_sha256, 8))`. |
| `get_my_enrollment_status` | Anonymous tracker | `()` | Returns only caller's row (`NOT_REQUESTED\|PENDING\|APPROVED\|REJECTED\|EXPIRED`, `device_id`, `short_code`). |
| `approve_enrollment_request` | Owner | `(p_request_id uuid, p_label text, p_rebind_device_id uuid = null)` | One-time approve; creates or rebinds `devices` row; closes window when `approved_count >= max_devices`. |
| `reject_enrollment_request` | Owner | `(p_request_id uuid)` | Marks `REJECTED`. |

## 4. Viewer Lease RPCs (`viewer_leases`)

- **`acquire_or_renew_lease(p_controller_id uuid, p_device_id uuid, p_lease_type text = 'live') -> jsonb`**
  - `lease_type`: `'live' | 'media_video' | 'media_audio'`.
  - TTL: `'live'` = `60s` (renew `20s`); `'media_video' | 'media_audio'` = `15s` (renew `5s`).
  - Caps: max `2` concurrent video / `4` concurrent audio (`FOR UPDATE` on `devices`).
  - Returns `{ ok, controller_id, device_id, lease_type, seq, acquired_at, last_seen_at, lease_expires_at, server_now, renew_after_seconds, device_awake, woke_device, device_state_seq, active_lease_count }`.
  - Domain errors: `INVALID_LEASE_TYPE`, `DEVICE_NOT_FOUND_OR_REVOKED`, `MEDIA_VIDEO_LIMIT_REACHED`, `MEDIA_AUDIO_LIMIT_REACHED`. Auth raises: `UNAUTHENTICATED`, `CONTROLLER_NOT_FOUND_OR_REVOKED`, `FORBIDDEN_PERMISSION`.
- **`release_lease(p_controller_id uuid, p_device_id uuid, p_lease_type text = 'live', p_expected_seq bigint = null) -> jsonb`**
  - `p_expected_seq` prevents stale 10s-debounced `onStop` release from closing a newer lease.
  - Idempotent; returns `{ ok, released, reason, device_id, lease_type, closed_at, device_still_awake, active_lease_count, device_state_seq, server_now }`.
  - `reason`: `'RELEASED' | 'ALREADY_CLOSED_OR_REAPED' | 'SUPERSEDED_BY_NEWER_SEQ'`.

## 5. Outbox Sync RPC (`sync_location_batch`)

- **`sync_location_batch(p_points jsonb) -> jsonb`** (enrolled non-revoked tracker only)
  - Derives `device_id` strictly from `private.current_tracker_device_id()`.
  - `p_points`: JSON array of `1..50` objects `{ recorded_at, seq, lat, lng, accuracy_m?, bearing_deg?, speed_mps?, altitude_m?, provider?, battery_pct? }`.
  - Validates `recorded_at` in `[now() - '30 days', now() + '10 minutes']`, finite coords/numerics; rejects bad rows per item without aborting batch.
  - Insert uses `ON CONFLICT (device_id, recorded_at, seq) DO NOTHING` with server-stamped `received_at = now()`.
  - Returns `{ ok, accepted_count, deduped_count, rejected[], server_now, device_awake, pending_command_count, latest_state_seq }`.
  - Rejected reasons: `MISSING_FIELD`, `CLOCK_SKEW_OUT_OF_WINDOW`, `OUT_OF_BOUNDS_COORDS`, `INVALID_NUMERIC`.

## 6. Device Commands, Push Tokens, Media & Posture RPCs

- **`issue_device_command(p_device_id uuid, p_command_type text, p_payload jsonb = '{}') -> jsonb`**
  - Frozen `command_type` allowlist & gating (§8 #8):
    - `wake`, `sleep`, `location_on` → `is_owner()` OR `can_commands`
    - `probe`, `update`, `delete_file` → `is_owner()` ONLY
    - `media_start`, `media_stop`, `snapshot` → `is_owner()` OR `can_media_video` OR `can_media_audio`
  - Bumps `devices.command_seq` (never `devices.state_seq`). Enforces `octet_length(payload::text) <= 3072`.
  - Collapse key & TTL: `media_start|media_stop` → `'media'` (`30s`); `probe` → `'probe'` (`60s`); `wake` → `'wake'` (`60s`); `sleep|snapshot|update|location_on|delete_file` → `'cmd'` (`60s`).
- **`register_device_push_token(p_fcm_token text) -> jsonb`** (enrolled tracker only)
- **`register_controller_push_token(p_controller_id uuid, p_fcm_token text) -> jsonb`** (owning non-revoked controller only)
- **`update_device_posture(p_manufacturer text, p_model text, p_os_version text, p_app_version_code int) -> jsonb`** (enrolled tracker only)
- **`start_media_session(p_device_id uuid, p_controller_id uuid, p_session_type text) -> jsonb`** (enforces `2` video / `4` audio cap + `15s` lease)
- **`renew_media_session(p_session_id uuid) -> jsonb`** (extends `15s` media lease, `renew_after_seconds: 5`)
- **`end_media_session(p_session_id uuid, p_end_reason text = 'explicit_close') -> jsonb`**

## 7. FCM Wake (HTTP v1 only — **DATA-ONLY on trackers**)

> **B4 correction note (2026-12-20, §8 #1):** Binding decision is **zero notifications on the tracker** (`POST_NOTIFICATIONS` revoked, FGS `IMPORTANCE_MIN`). `features.json` B4's text ("Visible notification on every wake") is **STALE** and intentionally not edited here; `dispatch-fcm` sends **data-only** messages to trackers.

- 4 tracker collapse keys only: `"wake"`, `"media"`, `"probe"`, `"cmd"`.
- TTL: `"30s"` for `"media"`; `"60s"` for `"wake"`, `"probe"`, `"cmd"` (capped to `expires_at - now()`).
- **`geofence_events` alerts to controllers OMIT `collapse_key`** (distinct crossings must never collapse).
- Data map values all strings; UTF-8 JSON `<= 4096` bytes (`2048` topics).
- Token lifecycle: stale after 30d, expire after 270d inactivity; on HTTP `404` `UNREGISTERED`, soft-deactivate (`is_active = false, purged_at = now(), purged_reason = 'UNREGISTERED_404'`), hard-delete after 30d.

## 8. Edge Functions

### `dispatch-fcm` (`--no-verify-jwt`)
- Trigger: Database Webhooks (`pg_net`) on `public.device_commands` INSERT and `public.geofence_events` INSERT.
- Auth: `X-Webhook-Secret` header matched in constant time against `FCM_WEBHOOK_SECRET` (stored in Vault for `pg_net`).
- Request: Supabase standard webhook JSON `{ type: "INSERT", schema: "public", table: "device_commands" | "geofence_events", record, old_record: null }`.
- Response: `{ ok, table, record_id, sent_count, purged_count, failed_count, skipped, skip_reason?, error_code? }`.
- Errors: `400 INVALID_PAYLOAD`, `401 UNAUTHORIZED`, `422 PAYLOAD_TOO_LARGE`, `500 FCM_CONFIG_MISSING`, `502 FCM_UPSTREAM_ERROR`.
- Logging: errors only; zero PII / tokens.

### `create-ephemeral-transfer-url` (JWT verification ON)
- Auth: caller JWT (`auth.getUser()`) + non-revoked controller/tracker + `can_files` (`is_owner()`, `has_device_perm(device_id, 'can_files')`, or tracker matching `device_id`).
- Bucket: private `ephemeral-transfers`, max **`45_000_000` bytes** (decimal, below Free 50 MB cap).
- Request: `{ device_id, transfer_id, filename, mode: "upload" | "download", content_length_bytes }`; `filename` matches `^[A-Za-z0-9._-]{1,128}$`.
- Verifies actual `storage.objects` size on `download`, bucket quota guard (800 MB of 1 GB Free quota) on `upload`, and **asserts numeric `exp` claim** (`download`: `600s`, `exp <= now + 605`; `upload`: Supabase `createSignedUploadUrl` fixed `7200s` TTL, `exp <= now + 7205`).
- Response: `{ ok: true, mode, bucket: "ephemeral-transfers", object_path, signed_url, exp, expires_at, expires_in_seconds: 600 | 7200, max_bytes: 45000000 }`.
- Errors: `400 INVALID_REQUEST|INVALID_OBJECT_PATH`, `401 UNAUTHORIZED`, `403 FORBIDDEN_NO_FILES_PERMISSION|REVOKED_IDENTITY`, `404 OBJECT_NOT_FOUND`, `413 FILE_TOO_LARGE_USE_DRIVE`, `429 STORAGE_QUOTA_GUARD`, `500 SIGNING_FAILED`.

## 9. Keep-Alive

- `GET /rest/v1/keep_alive?select=id&limit=1` every `6h` via `cron-job.org` using `sb_publishable_` key ONLY.
