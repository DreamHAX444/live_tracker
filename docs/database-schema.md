# Database Schema — Trace (Supabase Postgres)

**Status:** Phase 2 schema-source sync (audit facts only — **zero invented columns**).
Authoritative source: [audit-part2-schema-source.md](file:///c:/Users/ZNS/Music/Live_Tracker/docs/audit-part2-schema-source.md) (Gemini audit PDF Part 2).
Any proposed column lists for the 15 tables not fully enumerated in the audit live exclusively in [phase-2-backend-plan.md](file:///c:/Users/ZNS/Music/Live_Tracker/docs/phase-2-backend-plan.md) and are marked **PROPOSED — NOT audit**.

## 1. Exact Tables (16, authoritative names)

| # | Table | Audit status | Known facts from audit Part 2 |
|---|---|---|---|
| 1 | `profiles` | **OPEN QUESTION** (full columns not in audit) | Users / roles (`owner` / `user` per PRD). |
| 2 | `devices` | **OPEN QUESTION** (full columns not in audit) | Holds summary heartbeat columns listed in §3. |
| 3 | `user_device_permissions` | **OPEN QUESTION** (full columns not in audit) | Backing table for `private.has_device_perm(uuid, text)` (permission names include `can_files` referenced by `create-ephemeral-transfer-url`). |
| 4 | `viewer_leases` | **FULL COLUMNS IN AUDIT** | See §2 below. |
| 5 | `device_commands` | **OPEN QUESTION** (full columns not in audit) | States: `PENDING`, `ACKED`, `EXECUTING`, `COMPLETED`, `FAILED`, `EXPIRED`. Durable command machine + monotonic `state_seq` fencing; tracker ignores `state_seq <= last_applied`. |
| 6 | `location_points` | **OPEN QUESTION** (full columns not in audit) | Daily `pg_partman` partitions. Conflict target: `(device_id, recorded_at, seq)`. |
| 7 | `geofences` | **OPEN QUESTION** (full columns not in audit) | Must enforce `CHECK (jsonb_array_length(vertices) >= 3)`. |
| 8 | `geofence_device_state` | **OPEN QUESTION** (full columns not in audit) | Exact columns not in audit extract. |
| 9 | `geofence_events` | **OPEN QUESTION** (full columns not in audit) | INSERT triggers `dispatch-fcm` Database Webhook. Exact columns not in audit extract. |
| 10 | `device_push_tokens` | **OPEN QUESTION** (full columns not in audit) | FCM tokens; stale after 30 days, expire after 270 days inactivity; purge `UNREGISTERED` (HTTP 404) immediately on send failure. |
| 11 | `device_health_snapshots` | **OPEN QUESTION** (full columns not in audit) | Heartbeat telemetry fields listed in §3. |
| 12 | `controller_installations` | **OPEN QUESTION** (full columns not in audit) | Exact columns not in audit extract. |
| 13 | `media_sessions` | **OPEN QUESTION** (full columns not in audit) | Exact columns not in audit extract. |
| 14 | `app_releases` | **OPEN QUESTION** (full columns not in audit) | Signed release manifest for B15/C8. Exact columns not in audit extract. |
| 15 | `device_update_status` | **OPEN QUESTION** (full columns not in audit) | Exact columns not in audit extract. |
| 16 | `keep_alive` | **Partial** (`id` queried by keep-alive cron) | 1-row read-only table. Cron calls `GET /rest/v1/keep_alive?select=id&limit=1` with `sb_publishable_` key only. |

## 2. `viewer_leases` (ONLY full column list in audit Part 2)

```text
viewer_leases(
  controller_id    uuid,
  device_id        uuid,
  user_id          uuid,
  lease_type       text,
  seq              bigint,
  acquired_at      timestamptz,
  last_seen_at     timestamptz,
  lease_expires_at timestamptz,
  closed_at        timestamptz,
  PRIMARY KEY (controller_id, device_id, lease_type)
)
```

- **RPCs (`SECURITY DEFINER`, server `now()` only):**
  - `acquire_or_renew_lease` (exact parameter/response signature: **OPEN QUESTION**)
  - `release_lease` (exact parameter/response signature: **OPEN QUESTION**)
- **Timing:** TTL `60s`, renew every `20s`, `onStop` `10s` debounced release, `pg_cron` `30s` reaper.
- **Awake predicate (authoritative):**
  ```sql
  EXISTS (
    SELECT 1 FROM viewer_leases
    WHERE device_id = d.id
      AND closed_at IS NULL
      AND lease_expires_at > now()
  )
  ```

## 3. Heartbeat Payload Fields (`device_health_snapshots` + `devices` summary columns)

Known fields from audit Part 2 (exact SQL column names/types beyond these labels are **OPEN QUESTION**):

- `bearer` (`WIFI` / `5G` / `4G` / `3G` / `2G`)
- Signal strength `0–4` + `dBm`
- Battery `%` + charging state
- `location_enabled`
- `location_disabled_since`
- `bg_location_granted`
- `state_seq`
- `fcm_deprioritized`
- Room Outbox backlog count
- `received_at = now()` (server-stamped)

## 4. RLS & Security Rules (D1 & D3 — authoritative)

- **RLS on 100% of `public` tables.**
- **Revoke default `anon` / `authenticated` grants**, then re-grant least privilege per table/operation.
- **Event trigger** auto-enables RLS on every new `public` table.
- **Helper functions** in `private` schema (`SECURITY DEFINER`, `SET search_path = ''`):
  - `private.is_owner()`
  - `private.has_device_perm(uuid, text)`
- **InitPlan caching:** wrap every `auth.uid()` as `(select auth.uid())`.
- **Indexes:** index every RLS-filtered column.
- **No `using (true)` on private data**; never authorise from `user_metadata`; `service_role` / `sb_secret_` never leaves the server.
- **Anonymous tracker binding:** exact RLS/claim mechanics remain **OPEN QUESTION**.

## 5. Scheduled Jobs (`pg_cron`) & Backups

- `pg_cron` **30s** viewer-lease reaper.
- `pg_cron` **daily** `cron.job_run_details` pruner.
- `pg_cron` **daily** trail-partition pruner (`30-day` drop on `location_points`).
- **6h external keep-alive cron:** `GET /rest/v1/keep_alive?select=id&limit=1` with `sb_publishable_` key only (never secret/service keys).
- **Weekly encrypted `pg_dump`:** keep last 4 snapshots in owner's private Google Drive.

## 6. Realtime

- RLS-gated Private Broadcast channel: `fleet:live:<device_id>`, `persist=false`.
- Exact payload shapes: **OPEN QUESTION** (see [api-contracts.md](file:///c:/Users/ZNS/Music/Live_Tracker/docs/api-contracts.md)).

## 7. Open Questions (must be resolved before full migrations)

1. Full column lists for the 15 tables other than `viewer_leases` (proposed in [phase-2-backend-plan.md](file:///c:/Users/ZNS/Music/Live_Tracker/docs/phase-2-backend-plan.md) — NOT audit facts).
2. Exact RLS policy SQL per table × operation (especially anonymous tracker claims and enrollment window).
3. Exact parameter/return signatures of `acquire_or_renew_lease` and `release_lease`.
4. Exact outbox sync RPC name, request, and response shapes.
5. Exact Realtime broadcast payload shapes.
6. Supabase target project (new Free project vs existing; region; CLI login).
