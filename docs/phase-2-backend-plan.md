# Phase 2 — Backend Plan (Supabase Postgres, RLS, pg_cron, Edge Functions)

**Status:** Draft plan — **awaiting approval before any migration SQL or Supabase changes.**
**Authoritative source:** [audit-part2-schema-source.md](file:///c:/Users/ZNS/Music/Live_Tracker/docs/audit-part2-schema-source.md) (Gemini audit PDF Part 2).
**Related features:** `D1` (watchdog backend), `D3` (RLS & hardening), plus schema/contract foundation for `B1–B15`, `C1–C11`, `D2`, `D4`, `D5`.

## 1. Goal

Stand up the complete free-tier Supabase backend for Trace—16 RLS-protected tables, server-clock lease/watchdog RPCs, `pg_cron` maintenance jobs, and 2 Edge Functions (`dispatch-fcm`, `create-ephemeral-transfer-url`)—strictly inside the Gemini audit Part 2 design. Zero invented columns are committed to SQL until every **PROPOSED** column list below is explicitly approved.

## 2. Migrations to Create in Order (after approval)

> **Implementation note:** Until the 15 proposed table schemas in §3 are approved, **only** Migration 1 (minimal fully-specified pieces) may be written first: `private` schema + auto-RLS event trigger, `viewer_leases` (9 audit columns + composite PK), and `keep_alive` (1-row read-only).

1. `supabase/migrations/202612200001_extensions_and_private_helpers.sql`
   - Verify/enable extensions: `pg_cron`, `pg_partman`, `pg_net` (and `postgis` only if approved — see Risks §8).
   - Create `private` schema (revoked from `anon`, `authenticated`).
   - Create `public` default grant hardening: revoke default `anon` / `authenticated` privileges on `public` tables/functions/sequences, alter default privileges.
   - Create event trigger function + `ON ddl_command_end` trigger to auto-enable RLS on every newly created `public` table.
   - Create `keep_alive` (1-row read-only, seeded with single row).
   - Create `viewer_leases` (exact 9 audit columns + composite PK).
2. `supabase/migrations/202612200002_core_identity_and_devices.sql` *(requires approval of §3)*
   - `profiles` + role immutability trigger (`owner` | `user`, blocks client role edits).
   - `devices` + heartbeat summary columns.
   - `user_device_permissions` + indexes on `(user_id, device_id)`.
   - `private.is_owner()` and `private.has_device_perm(uuid, text)` (`SECURITY DEFINER`, `SET search_path = ''`, `(select auth.uid())`).
   - `controller_installations`.
3. `supabase/migrations/202612200003_leases_commands_and_push.sql` *(requires approval of §3)*
   - Foreign keys from `viewer_leases` → `devices`, `profiles`, `controller_installations` (if approved).
   - `acquire_or_renew_lease` & `release_lease` RPCs (`SECURITY DEFINER`, `SET search_path = ''`, server `now()` only).
   - `device_commands` (`PENDING` | `ACKED` | `EXECUTING` | `COMPLETED` | `FAILED` | `EXPIRED`, monotonic `state_seq`).
   - `device_push_tokens` (stale 30d, expire 270d).
   - `device_health_snapshots`.
4. `supabase/migrations/202612200004_location_geofences_media_updates.sql` *(requires approval of §3)*
   - `location_points` (partitioned daily by `recorded_at` via `pg_partman`, conflict target `(device_id, recorded_at, seq)`).
   - `geofences` (`CHECK (jsonb_array_length(vertices) >= 3)`).
   - `geofence_device_state`.
   - `geofence_events`.
   - `media_sessions`.
   - `app_releases`.
   - `device_update_status`.
5. `supabase/migrations/202612200005_rls_policies_and_indexes.sql`
   - Explicit least-privilege `GRANT`s + one policy per operation on 100% of `public` tables (§4).
   - Indexes on every RLS-filtered column.
   - Realtime Private Broadcast authorization policy on `fleet:live:<device_id>`.
6. `supabase/migrations/202612200006_pg_cron_and_webhooks.sql`
   - Schedule the 3 `pg_cron` jobs (§5).
   - Configure Database Webhooks (`pg_net`) on `device_commands` INSERT and `geofence_events` INSERT → `dispatch-fcm` (shared webhook secret header via Vault/secret, never hardcoded).

## 3. Table Column Lists (1 Audit-Complete + 15 **PROPOSED — NOT audit**)

### 3.1 `viewer_leases` — **AUDIT COMPLETE (exact)**
- `controller_id uuid` — controller installation ID
- `device_id uuid` — target tracker device ID
- `user_id uuid` — authenticated user owning the lease
- `lease_type text` — lease category (e.g. live view / media)
- `seq bigint` — monotonic fencing sequence
- `acquired_at timestamptz` — server time lease was created
- `last_seen_at timestamptz` — server time of last renewal
- `lease_expires_at timestamptz` — server `now() + interval '60 seconds'`
- `closed_at timestamptz` — server time explicitly closed or reaped (`NULL` while active)
- `PRIMARY KEY (controller_id, device_id, lease_type)`

---

> **Everything in §3.2–§3.16 is `PROPOSED — NOT audit`.** Do **not** write migration SQL for these tables until each is approved or amended.

### 3.2 `profiles` — **PROPOSED — NOT audit**
- `id uuid PK REFERENCES auth.users(id)` — matches `auth.uid()`
- `email text` — Google account email (display only)
- `display_name text` — UI display name
- `role text NOT NULL CHECK (role IN ('owner', 'user'))` — immutable from client via trigger
- `created_at timestamptz NOT NULL DEFAULT now()` — creation timestamp
- `updated_at timestamptz NOT NULL DEFAULT now()` — last profile update

### 3.3 `devices` — **PROPOSED — NOT audit**
- `id uuid PK DEFAULT gen_random_uuid()` — tracker device ID
- `owner_user_id uuid REFERENCES profiles(id)` — owning fleet user (owner)
- `auth_user_id uuid UNIQUE REFERENCES auth.users(id)` — anonymous tracker `auth.uid()`
- `label text NOT NULL` — human-readable device name
- `manufacturer text` / `model text` / `os_version text` / `app_version_code int` — OEM Survival Wizard & update posture
- `power_state text NOT NULL DEFAULT 'SLEEP_STANDBY' CHECK (power_state IN ('SLEEP_STANDBY','AWAKE_LIVE','MEDIA_ACTIVE'))` — 3-state machine mirror
- `state_seq bigint NOT NULL DEFAULT 0` — monotonic state sequence
- `last_bearer text CHECK (last_bearer IN ('WIFI','5G','4G','3G','2G'))` — latest bearer summary
- `last_signal_level smallint CHECK (last_signal_level BETWEEN 0 AND 4)` — latest 0–4 bar level
- `last_signal_dbm int` — latest dBm
- `last_battery_pct smallint CHECK (last_battery_pct BETWEEN 0 AND 100)` — latest battery %
- `last_is_charging boolean` — latest charging state
- `last_location_enabled boolean` — latest master location toggle
- `location_disabled_since timestamptz` — when location went off
- `bg_location_granted boolean` — background location permission state
- `fcm_deprioritized boolean` — last FCM downgrade flag
- `outbox_backlog_count int NOT NULL DEFAULT 0` — tracker Room outbox depth
- `last_heartbeat_at timestamptz` — server `received_at = now()` mirror
- `enrolled_at timestamptz` — enrollment approval timestamp
- `created_at timestamptz NOT NULL DEFAULT now()` — creation timestamp

### 3.4 `user_device_permissions` — **PROPOSED — NOT audit**
- `user_id uuid NOT NULL REFERENCES profiles(id)` — granted user
- `device_id uuid NOT NULL REFERENCES devices(id)` — target device
- `can_view_live boolean NOT NULL DEFAULT false` — live location & leases
- `can_view_trail boolean NOT NULL DEFAULT false` — 30-day trail access
- `can_media_video boolean NOT NULL DEFAULT false` — camera stream access
- `can_media_audio boolean NOT NULL DEFAULT false` — audio stream access
- `can_files boolean NOT NULL DEFAULT false` — file browse/transfer (referenced by `create-ephemeral-transfer-url`)
- `can_commands boolean NOT NULL DEFAULT false` — wake/probe/cmd issuance
- `can_geofences boolean NOT NULL DEFAULT false` — geofence read/edit
- `granted_by uuid REFERENCES profiles(id)` — owner who granted permission
- `created_at timestamptz NOT NULL DEFAULT now()` — grant time
- `PRIMARY KEY (user_id, device_id)`

### 3.5 `device_commands` — **PROPOSED — NOT audit**
- `id uuid PK DEFAULT gen_random_uuid()` — command ID
- `device_id uuid NOT NULL REFERENCES devices(id)` — target tracker
- `issued_by uuid NOT NULL REFERENCES profiles(id)` — requesting controller user
- `command_type text NOT NULL` — command kind (e.g., wake/probe/media/update)
- `collapse_key text NOT NULL CHECK (collapse_key IN ('wake','media','probe','cmd'))` — FCM collapse key
- `payload jsonb NOT NULL DEFAULT '{}'::jsonb` — typed command parameters
- `state text NOT NULL DEFAULT 'PENDING' CHECK (state IN ('PENDING','ACKED','EXECUTING','COMPLETED','FAILED','EXPIRED'))` — audit state machine
- `state_seq bigint NOT NULL` — monotonic fencing seq (tracker ignores `<= last_applied`)
- `error_code text` / `error_detail text` — typed failure reason
- `created_at timestamptz NOT NULL DEFAULT now()` — enqueue time
- `expires_at timestamptz NOT NULL` — expiry deadline
- `acked_at timestamptz` / `completed_at timestamptz` — lifecycle timestamps

### 3.6 `location_points` — **PROPOSED — NOT audit** (daily `pg_partman` partitioned on `recorded_at`)
- `device_id uuid NOT NULL` — tracker ID (part of conflict target)
- `recorded_at timestamptz NOT NULL` — device fix timestamp (partition key + conflict target)
- `seq bigint NOT NULL` — per-device sequence (conflict target)
- `lat double precision NOT NULL` — WGS84 latitude
- `lng double precision NOT NULL` — WGS84 longitude
- `accuracy_m real` — horizontal accuracy meters
- `bearing_deg real` — heading degrees
- `speed_mps real` — speed m/s
- `altitude_m real` — altitude meters
- `provider text` — fix provider/tier
- `battery_pct smallint` — battery at fix time
- `received_at timestamptz NOT NULL DEFAULT now()` — server ingest timestamp
- `PRIMARY KEY (device_id, recorded_at, seq)` — exact audit conflict target

### 3.7 `geofences` — **PROPOSED — NOT audit**
- `id uuid PK DEFAULT gen_random_uuid()` — fence ID
- `owner_user_id uuid NOT NULL REFERENCES profiles(id)` — owner
- `name text NOT NULL` — display name
- `vertices jsonb NOT NULL CHECK (jsonb_array_length(vertices) >= 3)` — exact audit CHECK
- `is_enabled boolean NOT NULL DEFAULT true` — active flag
- `dwell_seconds int NOT NULL DEFAULT 0` — dwell debounce setting
- `created_at timestamptz NOT NULL DEFAULT now()` — creation timestamp
- `updated_at timestamptz NOT NULL DEFAULT now()` — last edit timestamp

### 3.8 `geofence_device_state` — **PROPOSED — NOT audit**
- `geofence_id uuid NOT NULL REFERENCES geofences(id) ON DELETE CASCADE` — fence ID
- `device_id uuid NOT NULL REFERENCES devices(id) ON DELETE CASCADE` — tracker ID
- `is_inside boolean NOT NULL DEFAULT false` — last evaluated state
- `last_crossed_at timestamptz` — last transition timestamp
- `last_evaluated_at timestamptz NOT NULL DEFAULT now()` — server evaluation time
- `PRIMARY KEY (geofence_id, device_id)`

### 3.9 `geofence_events` — **PROPOSED — NOT audit** (INSERT triggers `dispatch-fcm`)
- `id uuid PK DEFAULT gen_random_uuid()` — event ID
- `geofence_id uuid NOT NULL REFERENCES geofences(id) ON DELETE CASCADE` — fence ID
- `device_id uuid NOT NULL REFERENCES devices(id) ON DELETE CASCADE` — tracker ID
- `transition text NOT NULL CHECK (transition IN ('ENTER','EXIT','DWELL'))` — crossing type
- `crossed_at timestamptz NOT NULL` — real crossing time (PRD Bug #5 fix)
- `lat double precision` / `lng double precision` / `accuracy_m real` — fix at crossing
- `acked_at timestamptz` — controller ack watermark support
- `received_at timestamptz NOT NULL DEFAULT now()` — server receipt time

### 3.10 `device_push_tokens` — **PROPOSED — NOT audit**
- `id uuid PK DEFAULT gen_random_uuid()` — row ID
- `device_id uuid NOT NULL REFERENCES devices(id) ON DELETE CASCADE` — tracker ID
- `fcm_token text NOT NULL UNIQUE` — FCM HTTP v1 registration token
- `is_active boolean NOT NULL DEFAULT true` — active/purged state
- `last_refreshed_at timestamptz NOT NULL DEFAULT now()` — stale after 30d check
- `last_used_at timestamptz NOT NULL DEFAULT now()` — expire after 270d check
- `purged_reason text` — e.g. `UNREGISTERED_404`
- `created_at timestamptz NOT NULL DEFAULT now()` — creation timestamp

### 3.11 `device_health_snapshots` — **PROPOSED — NOT audit**
- `id uuid PK DEFAULT gen_random_uuid()` — snapshot ID
- `device_id uuid NOT NULL REFERENCES devices(id) ON DELETE CASCADE` — tracker ID
- `bearer text CHECK (bearer IN ('WIFI','5G','4G','3G','2G'))` — audit heartbeat field
- `signal_level smallint CHECK (signal_level BETWEEN 0 AND 4)` — audit heartbeat field
- `signal_dbm int` — audit heartbeat field
- `battery_pct smallint CHECK (battery_pct BETWEEN 0 AND 100)` — audit heartbeat field
- `is_charging boolean` — audit heartbeat field
- `location_enabled boolean` — audit heartbeat field
- `location_disabled_since timestamptz` — audit heartbeat field
- `bg_location_granted boolean` — audit heartbeat field
- `state_seq bigint` — audit heartbeat field
- `fcm_deprioritized boolean` — audit heartbeat field
- `outbox_backlog_count int` — audit heartbeat field
- `received_at timestamptz NOT NULL DEFAULT now()` — server-stamped receipt time

### 3.12 `controller_installations` — **PROPOSED — NOT audit**
- `id uuid PK DEFAULT gen_random_uuid()` — `controller_id` referenced by `viewer_leases`
- `user_id uuid NOT NULL REFERENCES profiles(id) ON DELETE CASCADE` — owning user
- `device_model text` / `os_version text` / `app_version_code int` — inventory posture
- `last_seen_at timestamptz NOT NULL DEFAULT now()` — activity tracking
- `revoked_at timestamptz` — remote revoke flag (owner-only)
- `created_at timestamptz NOT NULL DEFAULT now()` — registration time

### 3.13 `media_sessions` — **PROPOSED — NOT audit**
- `id uuid PK DEFAULT gen_random_uuid()` — session ID
- `device_id uuid NOT NULL REFERENCES devices(id) ON DELETE CASCADE` — tracker ID
- `started_by uuid REFERENCES profiles(id)` — initiator
- `session_type text NOT NULL CHECK (session_type IN ('VIDEO','AUDIO','SNAPSHOT'))` — stream kind
- `status text NOT NULL CHECK (status IN ('NEGOTIATING','ACTIVE','FALLBACK_SNAPSHOT','ENDED','FAILED'))` — session state
- `started_at timestamptz NOT NULL DEFAULT now()` — start time
- `ended_at timestamptz` — teardown time
- `end_reason text` — explicit close / reaper / ICE timeout

### 3.14 `app_releases` — **PROPOSED — NOT audit**
- `id uuid PK DEFAULT gen_random_uuid()` — release ID
- `app_id text NOT NULL CHECK (app_id IN ('tracker','controller'))` — target APK
- `version_code int NOT NULL` — Android versionCode
- `version_name text NOT NULL` — semver label
- `apk_url text NOT NULL` — GitHub Releases URL (≤2 GB/asset)
- `sha256 text NOT NULL` — APK integrity hash
- `signing_cert_sha256 text NOT NULL` — cert pin hash
- `manifest_signature text NOT NULL` — signed manifest signature
- `is_mandatory boolean NOT NULL DEFAULT false` — force-update flag
- `published_at timestamptz NOT NULL DEFAULT now()` — release timestamp
- `UNIQUE (app_id, version_code)`

### 3.15 `device_update_status` — **PROPOSED — NOT audit**
- `device_id uuid NOT NULL REFERENCES devices(id) ON DELETE CASCADE` — tracker ID
- `app_id text NOT NULL CHECK (app_id IN ('tracker','controller'))` — app identifier
- `installed_version_code int` — reported running version
- `target_release_id uuid REFERENCES app_releases(id)` — desired release
- `status text NOT NULL CHECK (status IN ('pending','downloading','verified','installed','failed'))` — update lifecycle state
- `error_detail text` — failure reason
- `updated_at timestamptz NOT NULL DEFAULT now()` — last report
- `PRIMARY KEY (device_id, app_id)`

### 3.16 `keep_alive` — **Partial in audit (`id` queried, 1-row read-only)**
- `id smallint PK CHECK (id = 1)` — single-row guard
- `label text NOT NULL DEFAULT 'keep_alive'` — static marker (**PROPOSED**)

## 4. RLS Policies per Table × Operation (one policy per op, `(select auth.uid())`, least privilege)

Default: `REVOKE ALL` from `anon` and `authenticated`; re-grant only required operations per role.

| Table | SELECT | INSERT | UPDATE | DELETE |
|---|---|---|---|---|
| `profiles` | Own row OR `private.is_owner()` | Own row (non-owner role only) | Own display fields (trigger blocks `role`) | Deny (owner via server only) |
| `devices` | `private.is_owner()` OR `private.has_device_perm(id,'can_view_live')` OR own tracker `auth_user_id` | Owner OR anonymous enrollment flow (open Q) | Owner OR own tracker (heartbeat summary cols only) | `private.is_owner()` |
| `user_device_permissions` | `private.is_owner()` OR `user_id = (select auth.uid())` | `private.is_owner()` | `private.is_owner()` | `private.is_owner()` |
| `viewer_leases` | `private.is_owner()` OR `user_id = (select auth.uid())` OR tracker's `device_id` | Via `acquire_or_renew_lease` RPC only | Via `acquire_or_renew_lease` / `release_lease` RPCs only | Via reaper / `private.is_owner()` |
| `device_commands` | `private.is_owner()` OR `private.has_device_perm(device_id,'can_commands')` OR tracker's `device_id` | `private.is_owner()` OR `private.has_device_perm(device_id,'can_commands')` | Tracker's `device_id` (state ack/exec) OR `private.is_owner()` | `private.is_owner()` |
| `location_points` | `private.is_owner()` OR `private.has_device_perm(device_id,'can_view_trail')` | Tracker's `device_id` only | Deny (append-only) | Deny (cron pruner only) |
| `geofences` | `private.is_owner()` OR `private.has_device_perm(id_via_device,'can_geofences')` | `private.is_owner()` | `private.is_owner()` | `private.is_owner()` |
| `geofence_device_state` | `private.is_owner()` OR `private.has_device_perm(device_id,'can_geofences')` | Tracker's `device_id` OR `private.is_owner()` | Tracker's `device_id` OR `private.is_owner()` | `private.is_owner()` |
| `geofence_events` | `private.is_owner()` OR `private.has_device_perm(device_id,'can_geofences')` | Tracker's `device_id` only | Owner / permitted user (`acked_at` only) | `private.is_owner()` |
| `device_push_tokens` | `private.is_owner()` OR tracker's `device_id` | Tracker's `device_id` only | Tracker's `device_id` only | `private.is_owner()` (Edge Fn uses service role) |
| `device_health_snapshots` | `private.is_owner()` | Tracker's `device_id` only | Deny (append-only) | Deny (cron pruner only) |
| `controller_installations` | `private.is_owner()` OR `user_id = (select auth.uid())` | `user_id = (select auth.uid())` | `private.is_owner()` OR own `last_seen_at` | `private.is_owner()` |
| `media_sessions` | `private.is_owner()` | `private.is_owner()` OR permitted media user | `private.is_owner()` OR tracker's `device_id` | `private.is_owner()` |
| `app_releases` | `authenticated` (read-only) | `private.is_owner()` | `private.is_owner()` | `private.is_owner()` |
| `device_update_status` | `private.is_owner()` OR tracker's `device_id` | Tracker's `device_id` | Tracker's `device_id` OR `private.is_owner()` | `private.is_owner()` |
| `keep_alive` | `anon` & `authenticated` (`SELECT id` only, 1 row) | Deny | Deny | Deny |

*Note: `geofences` user-level read scoping needs a finalized rule (open question §9).*

## 5. `pg_cron` Jobs

1. **Viewer-lease reaper** — every `30s`: sets `closed_at = now()` where `closed_at IS NULL AND lease_expires_at <= now()`.
2. **`cron.job_run_details` pruner** — daily: deletes old cron run log rows to control DB/log growth.
3. **Trail-partition pruner** — daily: runs `pg_partman` retention maintenance to drop `location_points` partitions older than `30 days`.

## 6. Edge Functions (`supabase/functions/`, ~900 invocations/month)

1. **`dispatch-fcm`**
   - Deploy flag: `--no-verify-jwt` (`pg_net` does not forward user JWTs).
   - Security: validates shared webhook secret header before doing any work.
   - Triggers: Database Webhooks on `device_commands` INSERT and `geofence_events` INSERT.
   - Behavior: sends FCM HTTP v1 using collapse keys `"wake" | "media" | "probe" | "cmd"`, TTL `60s` (wakes/probes) or `30s` (media offers), data ≤4096 B. Immediately purges `device_push_tokens` row on HTTP `404` `UNREGISTERED`.
2. **`create-ephemeral-transfer-url`**
   - Security: validates caller JWT + checks `can_files` via RLS (user-scoped client).
   - Behavior: signs a **10-min** Supabase Storage URL for files **≤45 MB** with mandatory numeric `exp` claim. Rejects files >45 MB (routed to Drive relay instead).

## 7. Files to Create / Modify (during implementation) vs NOT Touch

- **Create (after approval):** `supabase/config.toml`, `supabase/migrations/202612200001..0006_*.sql`, `supabase/functions/dispatch-fcm/index.ts`, `supabase/functions/create-ephemeral-transfer-url/index.ts`, `supabase/tests/rls_smoke.sql`. *(No `.github/workflows/keep-alive.yml` — 6h keep-alive runs via `cron-job.org` because GitHub Actions scheduled workflows on a public repo disable after 60 days of no activity.)*
- **Modify (already done in this plan step):** [audit-part2-schema-source.md](file:///c:/Users/ZNS/Music/Live_Tracker/docs/audit-part2-schema-source.md), [database-schema.md](file:///c:/Users/ZNS/Music/Live_Tracker/docs/database-schema.md), [api-contracts.md](file:///c:/Users/ZNS/Music/Live_Tracker/docs/api-contracts.md), [PROGRESS.md](file:///c:/Users/ZNS/Music/Live_Tracker/PROGRESS.md).
- **Must NOT touch:** Android/Kotlin modules (`app-tracker/`, `app-controller/`, `core/`, `feature/`), `gradle/`, `build-logic/`, `features.json` (until verified by fresh verifier), secrets / `.env` / `sb_secret_`.

## 8. Verification Plan (incl. RLS matrix) & Risks

### Verification steps
- Run Supabase DB lint / migration dry-run against target project (or local `supabase db reset` if Docker available).
- Run `supabase/tests/rls_smoke.sql` with 4 identities:
  1. **Logged-out visitor (`anon`):** can `SELECT id FROM keep_alive LIMIT 1` only; denied on all 15 other tables.
  2. **User A (`user` with perm on device A):** reads/writes only allowed device A rows; cannot read `controller_installations` of others, `media_sessions` (if owner-only), or mutate `profiles.role` / `app_releases`.
  3. **User B (`user` with no perm on device A):** receives 0 rows / RLS error on every device A table, `location_points`, `geofence_events`, `device_commands`, `viewer_leases`.
  4. **Owner (`owner`):** full fleet read, diagnostics/installations/releases write, lease & command management.
- Verify `pg_cron` jobs scheduled (`SELECT jobname, schedule FROM cron.job`).
- Verify auto-RLS event trigger by creating and dropping a scratch test table.
- Verify both Edge Functions reject missing/bad auth (`401`/`403`) and succeed on valid calls.
- Run `./scripts/verify-phase.sh` (paste actual output) + fresh verifier (`prompts/03-verify.md`).

### Risks
- **Free-tier extensions:** verify `pg_cron`, `pg_partman`, and `pg_net` (and `postgis` if ever needed — current ray-casting is on-device, so PostGIS is likely unnecessary) are enabled and supported on the target Free-tier Postgres version before migrating.
- **1 GB/month Logs Ingest cap:** noisy `pg_cron` 30s reaper logs, `pg_net` webhook logs, or Edge Function console spam can burn through the 1 GB/month Supabase Logs Ingest cap. Keep reaper/webhook logging minimal (errors only) and prune `cron.job_run_details` daily.
- **Auto-RLS / explicit grants:** Supabase stopped auto-granting API access to new tables on existing projects; forgetting explicit `GRANT`s breaks PostgREST calls even when RLS allows them.
- **Uncommitted secret risk:** webhook secret and `sb_secret_` must live strictly in Supabase Vault / Edge Function secrets, never in repo SQL or workflows.

## 9. Open Questions (do NOT guess — decide before implementation)

1. **Supabase project setup:** create a **new Free project** vs reuse an **existing project**? *(Note: the account already has 2 projects; Supabase Free tier allows max 2 active projects per org/account unless one is paused/deleted or a separate org is used.)* Also confirm **region** and **CLI login** status.
2. **Column approval:** approve/amend the 15 **PROPOSED** table schemas in §3.2–§3.16.
3. **RLS edge details not in audit:**
   - Exact anonymous-tracker enrollment window (10-min window + one-time owner approve) RLS/column mechanics.
   - Whether `geofences` are fleet-shared or scoped per device/user when a non-owner views them.
   - Whether `devices.last_*` summary updates should happen via a trigger on `device_health_snapshots` INSERT instead of direct client `UPDATE`.
   - Whether non-owner users can view `media_sessions` / initiate media when `can_media_*` is true.
4. **RPC parameter/response shapes not in audit:**
   - `acquire_or_renew_lease` exact arguments, lease renewal/conflict behavior, and return row/JSON.
   - `release_lease` exact arguments and return value.
   - Outbox batch-sync RPC name, payload shape, and response shape.
5. **External keep-alive hosting:** **DECIDED** — `cron-job.org` (6h `GET /rest/v1/keep_alive?select=id&limit=1` with `sb_publishable_` key only). Do **not** create `.github/workflows/keep-alive.yml` (GitHub Actions scheduled workflows on a public repo disable after 60 days of inactivity).
6. **Edge Function request/response JSON:** exact schemas for `dispatch-fcm` webhook body handling and `create-ephemeral-transfer-url` request/response/error codes.
