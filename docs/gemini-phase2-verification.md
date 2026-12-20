# Gemini Phase 2 Verification — Full Output (2026-12-20)

Source: Gemini's reply to Prompt B (verify the 15 PROPOSED schemas + design enrollment/RPC/Edge Function JSON + free-limits audit). Saved verbatim from Gemini's message so Antigravity can implement Phase 2b from it. No files were modified by Gemini; no migrations were written by Gemini.

Exhaustive audit completed against **Postgres `17.12.0.010`** on `zuwvofltmhrbakpvovgv` (live read-only checks on `pg_proc` and `pg_settings`), Supabase Free docs, PostgreSQL 17 docs, `pg_partman` 5.3.1, and FCM HTTP v1 docs.

### Live Preconditions Checked on `zuwvofltmhrbakpvovgv`
- `extensions.create_parent`, `extensions.run_maintenance`, `extensions.run_maintenance_proc` exist in schema **`extensions`** (not `partman` — `pg_partman 5.3.1` drops `'native'`; use `p_type => 'range'`).
- `cron.log_run = on`, `cron.log_statement = on`, `cron.database_name = postgres`, `max_connections = 60`.
- Existing Migration 1: `public.keep_alive` has 1 column (`id`), `public.viewer_leases` has exact 9 audit columns + composite PK, `trg_auto_enable_rls` fires on `CREATE TABLE`, `CREATE TABLE AS`, `SELECT INTO` in `public`.

---

## 1. Per-Table Verdicts (15 Proposed Tables + Additive Notes on `viewer_leases`)

> **Legend:** `KEEP` = ship as proposed; `FIX` = keep table, apply corrected DDL/indexes/RLS; `REPLACE` = structural redesign required. All `ON DELETE` clauses are mandatory — Postgres defaults to `NO ACTION`, which breaks user/release/device cleanup.

### §3.1 `viewer_leases` (Audit-complete — DO NOT alter columns or PK)
Keep all 9 audit columns and `PRIMARY KEY (controller_id, device_id, lease_type)`. Add in Migration 3:
```sql
alter table public.viewer_leases
  add constraint fk_vl_controller foreign key (controller_id) references public.controller_installations(id) on delete cascade,
  add constraint fk_vl_device     foreign key (device_id)     references public.devices(id)                  on delete cascade,
  add constraint fk_vl_user       foreign key (user_id)       references public.profiles(id)                 on delete cascade,
  add constraint chk_vl_type      check (lease_type in ('live','media_video','media_audio')),
  add constraint chk_vl_seq       check (seq >= 0),
  add constraint chk_vl_expiry    check (lease_expires_at >= acquired_at);

create index idx_vl_active_device on public.viewer_leases (device_id, lease_expires_at) where closed_at is null;
create index idx_vl_reaper        on public.viewer_leases (lease_expires_at)            where closed_at is null;
create index idx_vl_user_id       on public.viewer_leases (user_id);
```

### §3.2 `profiles` — **FIX**
**Bugs found:** missing `ON DELETE CASCADE` on `auth.users(id)`; no guard preventing anonymous tracker UIDs from inserting a `profiles` row; no `updated_at` trigger; client `INSERT` allowed in §4 creates a privilege-escalation surface; missing `email` uniqueness/format note.
```sql
create table public.profiles (
  id           uuid primary key references auth.users(id) on delete cascade,
  email        text,
  display_name text check (display_name is null or char_length(btrim(display_name)) between 1 and 80),
  role         text not null default 'user' check (role in ('owner', 'user')),
  created_at   timestamptz not null default now(),
  updated_at   timestamptz not null default now()
);
-- No client INSERT grant. Auto-insert via AFTER INSERT ON auth.users trigger ONLY when NEW.is_anonymous = false.
-- Column-level GRANT UPDATE (display_name) only; BEFORE UPDATE trigger rejects role changes unless role = 'service_role' / owner DB session.
-- Bootstrap first 'owner' manually via SQL Editor, never from client or user_metadata.
create index idx_profiles_role on public.profiles (role);
```
*Bonus RLS check:* `private.is_owner()` MUST verify `profiles.role = 'owner'` **and** `not coalesce(auth.users.is_anonymous, true)`.

### §3.3 `devices` — **FIX**
**Bugs found:**
- `auth_user_id` lacks `ON DELETE SET NULL` (default `NO ACTION` blocks deleting an auth user; `CASCADE` would destroy 30-day trail history!).
- `owner_user_id` is nullable and lacks `ON DELETE RESTRICT`.
- Missing `revoked_at` (no way to cut off a stolen/compromised tracker immediately without deleting history!) and `enrolled_by`.
- Missing `CHECK`s on `state_seq`, `outbox_backlog_count`, `last_signal_dbm`, `app_version_code`, `label`.
- Missing FK index on `owner_user_id` and `auth_user_id` active lookup.
- Direct client `UPDATE` on `last_*` summary columns in §4 is unsafe (see Decision 4.2).
```sql
create table public.devices (
  id                      uuid primary key default gen_random_uuid(),
  owner_user_id           uuid not null references public.profiles(id) on delete restrict,
  auth_user_id            uuid unique references auth.users(id) on delete set null,
  label                   text not null check (char_length(btrim(label)) between 1 and 80),
  manufacturer            text check (manufacturer is null or char_length(manufacturer) <= 64),
  model                   text check (model is null or char_length(model) <= 64),
  os_version              text check (os_version is null or char_length(os_version) <= 32),
  app_version_code        int  check (app_version_code is null or app_version_code > 0),
  power_state             text not null default 'SLEEP_STANDBY'
                            check (power_state in ('SLEEP_STANDBY','AWAKE_LIVE','MEDIA_ACTIVE')),
  state_seq               bigint not null default 0 check (state_seq >= 0),
  last_bearer             text check (last_bearer in ('WIFI','5G','4G','3G','2G')),
  last_signal_level       smallint check (last_signal_level between 0 and 4),
  last_signal_dbm         int check (last_signal_dbm between -160 and 0),
  last_battery_pct        smallint check (last_battery_pct between 0 and 100),
  last_is_charging        boolean,
  last_location_enabled   boolean,
  location_disabled_since timestamptz,
  bg_location_granted     boolean,
  fcm_deprioritized       boolean,
  outbox_backlog_count    int not null default 0 check (outbox_backlog_count >= 0),
  last_heartbeat_at       timestamptz,
  enrolled_at             timestamptz,
  enrolled_by             uuid references public.profiles(id) on delete set null,
  revoked_at              timestamptz,
  created_at              timestamptz not null default now()
);
create index idx_devices_owner  on public.devices (owner_user_id);
create index idx_devices_active on public.devices (id) where enrolled_at is not null and revoked_at is null;
```
*Note:* `auth_user_id` already has a unique index. `private.current_tracker_device_id()` MUST require `enrolled_at IS NOT NULL AND revoked_at IS NULL`.

### §3.4 `user_device_permissions` — **FIX**
**Bugs found:** missing `ON DELETE` clauses (`user_id`, `device_id` need `CASCADE`; `granted_by` needs `SET NULL`); missing reverse index on `(device_id)`; missing `updated_at`; missing per-user geofence ack watermark (fixes C10 Bug #5 multi-user bug — see §3.9!).
**Flag set check:** `can_view_live`, `can_view_trail`, `can_media_video` (covers video + CGNAT JPEG snapshot fallback), `can_media_audio`, `can_files` (covers browse/transfer/send/delete — flag #9 below asks whether remote delete should be separate or owner-only), `can_commands` (**must NOT allow owner-only `update`/diagnostics commands**!), `can_geofences` (read geofences + device events/state; editing remains owner-only).
```sql
create table public.user_device_permissions (
  user_id                 uuid not null references public.profiles(id) on delete cascade,
  device_id               uuid not null references public.devices(id)  on delete cascade,
  can_view_live           boolean not null default false,
  can_view_trail          boolean not null default false,
  can_media_video         boolean not null default false,
  can_media_audio         boolean not null default false,
  can_files               boolean not null default false,
  can_commands            boolean not null default false,
  can_geofences           boolean not null default false,
  geofence_ack_watermark  timestamptz not null default now(),
  granted_by              uuid references public.profiles(id) on delete set null,
  created_at              timestamptz not null default now(),
  updated_at              timestamptz not null default now(),
  primary key (user_id, device_id)
);
create index idx_udp_device_id on public.user_device_permissions (device_id);
```
*`private.has_device_perm(p_device_id uuid, p_perm text)`*: `STABLE SECURITY DEFINER SET search_path = ''`, explicit `CASE` allowlist returning `false` on any unknown `p_perm` (fail-closed, zero dynamic SQL).

### §3.5 `device_commands` — **FIX**
**Bugs found:**
1. **`state_seq` has no uniqueness or server-side generator** — concurrent controllers can emit duplicate/out-of-order `state_seq`, breaking monotonic fencing. Add `UNIQUE (device_id, state_seq)` and generate `state_seq` server-side via RPC (`UPDATE public.devices SET state_seq = state_seq + 1 WHERE id = ... RETURNING state_seq`). *(If 3-state transitions and non-state `probe` commands must NOT share the same counter, see Open Question #2 below.)*
2. `device_id` missing `ON DELETE CASCADE`; `issued_by` missing `ON DELETE SET NULL` (nullable so deleting a user preserves command forensics).
3. No payload byte cap (FCM HTTP v1 hard limit is 4096 B total data).
4. No `expires_at > created_at` CHECK and no `state` transition guard trigger (`PENDING -> ACKED | EXECUTING | FAILED | EXPIRED`, `ACKED -> EXECUTING | COMPLETED | FAILED | EXPIRED`, `EXECUTING -> COMPLETED | FAILED | EXPIRED`; terminal states immutable!).
5. Missing `command_type` length/allowlist CHECK and missing partial index for tracker polling.
6. Non-owner with `can_commands = true` could insert owner-only commands (`update`, etc.) unless guarded in RPC/CHECK!
```sql
create table public.device_commands (
  id           uuid primary key default gen_random_uuid(),
  device_id    uuid not null references public.devices(id) on delete cascade,
  issued_by    uuid references public.profiles(id) on delete set null,
  command_type text not null check (char_length(btrim(command_type)) between 1 and 64),
  collapse_key text not null check (collapse_key in ('wake','media','probe','cmd')),
  payload      jsonb not null default '{}'::jsonb
                 check (jsonb_typeof(payload) = 'object' and octet_length(payload::text) <= 3072),
  state        text not null default 'PENDING'
                 check (state in ('PENDING','ACKED','EXECUTING','COMPLETED','FAILED','EXPIRED')),
  state_seq    bigint not null check (state_seq > 0),
  error_code   text check (error_code is null or char_length(error_code) <= 64),
  error_detail text check (error_detail is null or char_length(error_detail) <= 512),
  created_at   timestamptz not null default now(),
  expires_at   timestamptz not null,
  acked_at     timestamptz,
  completed_at timestamptz,
  constraint chk_dc_expiry check (expires_at > created_at and expires_at <= created_at + interval '1 hour'),
  constraint uq_dc_device_seq unique (device_id, state_seq)
);
create index idx_dc_pending   on public.device_commands (device_id, state_seq) where state in ('PENDING','ACKED','EXECUTING');
create index idx_dc_issued_by on public.device_commands (issued_by);
create index idx_dc_created   on public.device_commands (created_at);
```
*Retention:* delete terminal rows older than 30 days in the daily `pg_cron` job.

### §3.6 `location_points` — **FIX**
**Partitioning & PK check (PostgreSQL 17 + `pg_partman 5.3.1` on Free tier):**
- **Works.** Per PostgreSQL 17 partitioning rules, `PRIMARY KEY (device_id, recorded_at, seq)` **includes the partition key `recorded_at`**, which satisfies native range partitioning and supports the exact audit conflict target `ON CONFLICT (device_id, recorded_at, seq) DO NOTHING`.
- **Two critical `pg_partman 5.3.1` gotchas verified on live `zuwvofltmhrbakpvovgv`:**
  1. `pg_partman` is installed in **`extensions`**, not `partman` — call `extensions.create_parent(...)` and `CALL extensions.run_maintenance_proc();`. Use **`p_type => 'range'`** (`'native'` was removed in `pg_partman` 5.0). Verify `extensions.run_maintenance_proc()` runs cleanly on `zuwvofltmhrbakpvovgv` before prod (Supabase docs suggest a dedicated `partman` schema).
  2. **Clock-skew trap with `p_default_table`:** if `p_default_table => true`, skewed rows (e.g., year 1970) land in the default partition forever and block future partition creation; if `false`, one bad row throws an error and stalls the entire 50-row outbox batch. **Fix:** `p_default_table => false` + validate `recorded_at` window inside `sync_location_batch` RPC (Task 3).
- **RLS on child partitions (PG 17 docs):** child tables inherit `relrowsecurity = true` (and `trg_auto_enable_rls` also fires on `CREATE TABLE`), **but policies are NOT copied to child tables** — direct queries on a child table hit default-deny (good!). Never grant `anon`/`authenticated` access to child partitions.
- **Bugs found in proposed DDL:** missing FK `device_id -> devices(id) ON DELETE CASCADE`, missing range CHECKs (note: `BETWEEN` rejects `NaN` and `Infinity` in Postgres), missing `provider` length CHECK.
```sql
create table public.location_points (
  device_id    uuid not null references public.devices(id) on delete cascade,
  recorded_at  timestamptz not null,
  seq          bigint not null check (seq >= 0),
  lat          double precision not null check (lat between -90 and 90),
  lng          double precision not null check (lng between -180 and 180),
  accuracy_m   real check (accuracy_m is null or (accuracy_m >= 0 and accuracy_m < 100000)),
  bearing_deg  real check (bearing_deg is null or bearing_deg between 0 and 360),
  speed_mps    real check (speed_mps is null or speed_mps >= 0),
  altitude_m   real check (altitude_m is null or altitude_m between -1000 and 50000),
  provider     text check (provider is null or char_length(provider) <= 32),
  battery_pct  smallint check (battery_pct is null or battery_pct between 0 and 100),
  received_at  timestamptz not null default now(),
  primary key (device_id, recorded_at, seq)
) partition by range (recorded_at);

select extensions.create_parent(
  p_parent_table  => 'public.location_points',
  p_control       => 'recorded_at',
  p_interval      => '1 day',
  p_type          => 'range',
  p_premake       => 7,
  p_default_table => false
);

update extensions.part_config
set retention = '30 days',
    retention_keep_table = false
where parent_table = 'public.location_points';
```
*(No extra index needed beyond PK: `(device_id, recorded_at, seq)` covers both dedupe and per-device range queries inside pruned daily partitions.)*

### §3.7 `geofences` — **FIX**
**Bugs found:**
- `CHECK (jsonb_array_length(vertices) >= 3)` throws a raw error on non-arrays and accepts `[null, 1, "x"]`! Wrap with an `IMMUTABLE` validator checking array type, length `3..100` (prevents TOAST bloat), and each element's `{lat, lng}` bounds.
- Missing `ON DELETE RESTRICT` on `owner_user_id`, missing `dwell_seconds` / `name` CHECKs, missing `updated_at` trigger, missing optional `scope_device_id` (see Decision 4.1).
```sql
create or replace function private.is_valid_geofence_vertices(p_vertices jsonb)
returns boolean language sql immutable set search_path = '' as $$
  select jsonb_typeof(p_vertices) = 'array'
    and jsonb_array_length(p_vertices) between 3 and 100
    and not exists (
      select 1 from jsonb_array_elements(p_vertices) elem
      where jsonb_typeof(elem) <> 'object'
         or jsonb_typeof(elem->'lat') <> 'number'
         or jsonb_typeof(elem->'lng') <> 'number'
         or (elem->>'lat')::double precision not between -90 and 90
         or (elem->>'lng')::double precision not between -180 and 180
    );
$$;

create table public.geofences (
  id              uuid primary key default gen_random_uuid(),
  owner_user_id   uuid not null references public.profiles(id) on delete restrict,
  scope_device_id uuid references public.devices(id) on delete cascade, -- NULL = fleet-wide (see Decision 4.1)
  name            text not null check (char_length(btrim(name)) between 1 and 80),
  vertices        jsonb not null check (private.is_valid_geofence_vertices(vertices)),
  is_enabled      boolean not null default true,
  dwell_seconds   int not null default 0 check (dwell_seconds between 0 and 86400),
  created_at      timestamptz not null default now(),
  updated_at      timestamptz not null default now()
);
create index idx_geofences_owner  on public.geofences (owner_user_id);
create index idx_geofences_scope  on public.geofences (scope_device_id) where scope_device_id is not null;
create index idx_geofences_active on public.geofences (id) where is_enabled = true;
```

### §3.8 `geofence_device_state` — **FIX**
**Bugs found:** missing reverse index on `device_id` (slow cascade & tracker lookup); missing `dwell_started_at` (dwell state lost across sleep/reboot); missing `last_recorded_at` fence (delayed outbox replay can flip `is_inside` backwards!).
```sql
create table public.geofence_device_state (
  geofence_id       uuid not null references public.geofences(id) on delete cascade,
  device_id         uuid not null references public.devices(id)   on delete cascade,
  is_inside         boolean not null default false,
  dwell_started_at  timestamptz,
  last_crossed_at   timestamptz,
  last_recorded_at  timestamptz, -- ignore updates older than this fix timestamp
  last_evaluated_at timestamptz not null default now(), -- server-stamped via trigger
  primary key (geofence_id, device_id)
);
create index idx_gds_device_id on public.geofence_device_state (device_id);
```

### §3.9 `geofence_events` — **FIX**
**Bugs found:**
- **Missing idempotency UNIQUE constraint!** Outbox retry inserts duplicate rows → duplicate `dispatch-fcm` webhooks + duplicate alarms!
- **Single scalar `acked_at` breaks multi-user alarms** (User A acking suppresses User B's alarm; granting `UPDATE` to non-owners opens RLS risk). Move watermark to `user_device_permissions.geofence_ack_watermark` (and Owner watermark on `profiles` or `controller_installations` — see Open Question #4).
- Missing coordinate CHECKs + `(lat IS NULL) = (lng IS NULL)`.
- Missing indexes on `(device_id, crossed_at DESC)` and `(geofence_id)`.
- Missing 30-day retention cleanup.
```sql
create table public.geofence_events (
  id          uuid primary key default gen_random_uuid(),
  geofence_id uuid not null references public.geofences(id) on delete cascade,
  device_id   uuid not null references public.devices(id)   on delete cascade,
  transition  text not null check (transition in ('ENTER','EXIT','DWELL')),
  crossed_at  timestamptz not null,
  lat         double precision check (lat is null or lat between -90 and 90),
  lng         double precision check (lng is null or lng between -180 and 180),
  accuracy_m  real check (accuracy_m is null or (accuracy_m >= 0 and accuracy_m < 100000)),
  received_at timestamptz not null default now(),
  constraint chk_ge_coords_pair check ((lat is null) = (lng is null)),
  constraint uq_ge_dedupe unique (device_id, geofence_id, crossed_at, transition)
);
create index idx_ge_device_crossed on public.geofence_events (device_id, crossed_at desc);
create index idx_ge_geofence_id    on public.geofence_events (geofence_id);
create index idx_ge_received_at    on public.geofence_events (received_at); -- for 30d prune
```

### §3.10 `device_push_tokens` — **FIX**
**Bugs found:** missing `fcm_token` length CHECK; missing `purged_at` (needed alongside `purged_reason` for C9 diagnostics & cleanup); missing partial index on active tokens per device; tracker does not need direct `SELECT` or cross-device `UPDATE` — expose a `register_device_push_token(p_fcm_token text)` RPC instead. Also **note:** `device_push_tokens` is tracker-only — controller tokens for `geofence_events` alerts are missing from the entire proposed schema (fixed in §3.12 below!).
```sql
create table public.device_push_tokens (
  id                uuid primary key default gen_random_uuid(),
  device_id         uuid not null references public.devices(id) on delete cascade,
  fcm_token         text not null unique check (char_length(fcm_token) between 20 and 4096),
  is_active         boolean not null default true,
  last_refreshed_at timestamptz not null default now(),
  last_used_at      timestamptz not null default now(),
  purged_at         timestamptz,
  purged_reason     text check (purged_reason is null or char_length(purged_reason) <= 64),
  created_at        timestamptz not null default now(),
  constraint chk_dpt_purged check (is_active or purged_at is not null)
);
create index idx_dpt_active_device on public.device_push_tokens (device_id) where is_active = true;
```
*Note on audit "purge UNREGISTERED (HTTP 404) immediately":* setting `is_active = false, purged_at = now(), purged_reason = 'UNREGISTERED_404'` immediately stops sends and keeps 30-day forensics for C9, or hard-`DELETE` immediately if you want zero retention of dead tokens (Open Question #5). Daily cron deactivates stale tokens unused > 270 days and removes purged rows > 30 days.

### §3.11 `device_health_snapshots` — **FIX**
**Bugs found:** missing CHECKs (`signal_dbm`, `state_seq`, `outbox_backlog_count`); **critical missing index `(device_id, received_at DESC)`** (without it, C9 Diagnostics full-table-scans!); missing 30-day retention note (30s awake = **86,400 rows/device/month**!); missing `AFTER INSERT` trigger to update `devices.last_*` (Decision 4.2); **PRD gap:** C9 requires crash/kill forensics (`MemoryLimiter:AnonSwap`, `wasForceStopped`), which have no columns anywhere in §3 (see Open Question #6).
```sql
create table public.device_health_snapshots (
  id                      uuid primary key default gen_random_uuid(),
  device_id               uuid not null references public.devices(id) on delete cascade,
  bearer                  text check (bearer in ('WIFI','5G','4G','3G','2G')),
  signal_level            smallint check (signal_level between 0 and 4),
  signal_dbm              int check (signal_dbm between -160 and 0),
  battery_pct             smallint check (battery_pct between 0 and 100),
  is_charging             boolean,
  location_enabled        boolean,
  location_disabled_since timestamptz,
  bg_location_granted     boolean,
  state_seq               bigint check (state_seq is null or state_seq >= 0),
  fcm_deprioritized       boolean,
  outbox_backlog_count    int check (outbox_backlog_count is null or outbox_backlog_count >= 0),
  received_at             timestamptz not null default now()
);
create index idx_dhs_device_received on public.device_health_snapshots (device_id, received_at desc);
create index idx_dhs_received_at     on public.device_health_snapshots (received_at); -- for 30d prune
```
*Server-stamp trigger:* force `NEW.received_at := now()` on `BEFORE INSERT` so trackers cannot spoof `received_at`!

### §3.12 `controller_installations` — **FIX**
**Bugs found:**
1. **No FCM token columns for controllers** — `dispatch-fcm` triggered by `geofence_events` INSERT has *nowhere* to send alert pushes! Adding 3 nullable FCM columns avoids adding a 19th table.
2. **RLS bug in §4:** must use column-level `GRANT UPDATE` excluding `revoked_at`, `revoked_by`, `user_id` — otherwise a revoked controller can un-revoke itself!
3. Missing `idx_ci_user_id` index, `app_version_code > 0` CHECK, `revoked_by`, and `target_release_id` / `update_status` (fixes the `device_update_status` bug in §3.15!).
```sql
create table public.controller_installations (
  id                     uuid primary key default gen_random_uuid(),
  user_id                uuid not null references public.profiles(id) on delete cascade,
  device_model           text check (device_model is null or char_length(device_model) <= 64),
  os_version             text check (os_version is null or char_length(os_version) <= 32),
  app_version_code       int check (app_version_code is null or app_version_code > 0),
  fcm_token              text unique check (fcm_token is null or char_length(fcm_token) between 20 and 4096),
  fcm_token_is_active    boolean not null default false,
  fcm_token_updated_at   timestamptz,
  target_release_id      uuid references public.app_releases(id) on delete set null, -- C8 controller updates
  last_seen_at           timestamptz not null default now(),
  revoked_at             timestamptz,
  revoked_by             uuid references public.profiles(id) on delete set null,
  created_at             timestamptz not null default now()
);
create index idx_ci_user_id        on public.controller_installations (user_id);
create index idx_ci_active_fcm     on public.controller_installations (user_id) where revoked_at is null and fcm_token_is_active = true;
create index idx_ci_target_release on public.controller_installations (target_release_id) where target_release_id is not null;
```
*(Migration ordering note: create `app_releases` before adding the FK on `controller_installations.target_release_id`.)*

### §3.13 `media_sessions` — **FIX**
**Bugs found:** missing `controller_id` FK and `lease_expires_at` / `last_seen_at` (needed by D2's **15s media lease + 30s reaper** to kill orphaned media sessions!); missing `ON DELETE SET NULL` on `started_by`; missing terminal-state consistency CHECK (`ENDED`/`FAILED` ⇔ `ended_at IS NOT NULL`) and `ended_at >= started_at`; missing partial index for enforcing max 2 video / 4 audio concurrent sessions.
```sql
create table public.media_sessions (
  id               uuid primary key default gen_random_uuid(),
  device_id        uuid not null references public.devices(id) on delete cascade,
  controller_id    uuid references public.controller_installations(id) on delete set null,
  started_by       uuid references public.profiles(id) on delete set null,
  session_type     text not null check (session_type in ('VIDEO','AUDIO','SNAPSHOT')),
  status           text not null default 'NEGOTIATING'
                     check (status in ('NEGOTIATING','ACTIVE','FALLBACK_SNAPSHOT','ENDED','FAILED')),
  started_at       timestamptz not null default now(),
  last_seen_at     timestamptz not null default now(),
  lease_expires_at timestamptz not null default (now() + interval '15 seconds'),
  ended_at         timestamptz,
  end_reason       text check (end_reason is null or char_length(end_reason) <= 64),
  constraint chk_ms_time  check (ended_at is null or ended_at >= started_at),
  constraint chk_ms_state check ((status in ('ENDED','FAILED')) = (ended_at is not null))
);
create index idx_ms_active_device on public.media_sessions (device_id, session_type)
  where status in ('NEGOTIATING','ACTIVE','FALLBACK_SNAPSHOT');
create index idx_ms_reaper        on public.media_sessions (lease_expires_at)
  where status in ('NEGOTIATING','ACTIVE','FALLBACK_SNAPSHOT');
create index idx_ms_started_by    on public.media_sessions (started_by);
create index idx_ms_controller_id on public.media_sessions (controller_id);
```
*Retention:* delete `ENDED`/`FAILED` rows older than 30 days.

### §3.14 `app_releases` — **FIX**
**Bugs found:** no URL pinning CHECK (a compromised row could serve arbitrary HTTP/malware APK URLs!), no lowercase hex SHA-256 regex CHECK on `sha256` / `signing_cert_sha256`, no `version_code > 0` CHECK, no `file_size_bytes <= 2 GiB` CHECK, no `published_by`. **RLS fix:** restrict `SELECT` from bare `authenticated` to `private.is_owner() OR EXISTS (SELECT 1 FROM public.profiles WHERE id = (select auth.uid())) OR private.current_tracker_device_id() IS NOT NULL` so unapproved anonymous accounts cannot enumerate release URLs.
```sql
create table public.app_releases (
  id                  uuid primary key default gen_random_uuid(),
  app_id              text not null check (app_id in ('tracker','controller')),
  version_code        int  not null check (version_code > 0),
  version_name        text not null check (char_length(btrim(version_name)) between 1 and 32),
  apk_url             text not null check (apk_url ~ '^https://github\.com/[^/]+/[^/]+/releases/download/.+\.apk$'),
  file_size_bytes     bigint check (file_size_bytes is null or file_size_bytes between 1 and 2147483648),
  sha256              text not null check (sha256 ~ '^[0-9a-f]{64}$'),
  signing_cert_sha256 text not null check (signing_cert_sha256 ~ '^[0-9a-f]{64}$'),
  manifest_signature  text not null check (char_length(manifest_signature) >= 64),
  is_mandatory        boolean not null default false,
  published_by        uuid references public.profiles(id) on delete set null,
  published_at        timestamptz not null default now(),
  unique (app_id, version_code)
);
```

### §3.15 `device_update_status` — **FIX**
**Critical bug found:** `device_id` FKs to `devices(id)`, yet `app_id` allows `'controller'`! Controllers are in `controller_installations` — **most controller phones have no `devices` row and cannot report update status here.** Scope `device_update_status` to `app_id = 'tracker'` (controllers track `app_version_code` + `target_release_id` on `controller_installations` above!). Also add `ON DELETE SET NULL` on `target_release_id`, `installed_version_code > 0`, FK index, and a `BEFORE INSERT/UPDATE` trigger ensuring `target_release_id` points to a `'tracker'` release.
```sql
create table public.device_update_status (
  device_id              uuid not null references public.devices(id) on delete cascade,
  app_id                 text not null default 'tracker' check (app_id = 'tracker'),
  installed_version_code int check (installed_version_code is null or installed_version_code > 0),
  target_release_id      uuid references public.app_releases(id) on delete set null,
  status                 text not null check (status in ('pending','downloading','verified','installed','failed')),
  error_detail           text check (error_detail is null or char_length(error_detail) <= 512),
  updated_at             timestamptz not null default now(),
  primary key (device_id, app_id)
);
create index idx_dus_target_release on public.device_update_status (target_release_id) where target_release_id is not null;
```
*RLS split:* Owner sets `target_release_id`; tracker updates `installed_version_code`, `status`, `error_detail` only (column-level grant or RPC).

### §3.16 `keep_alive` — **REPLACE (drop proposed `label`, KEEP Migration 1 as-is)**
Migration 1 already deployed the exact minimal table (`id smallint PRIMARY KEY CHECK (id = 1)`, seeded with `1`, `GRANT SELECT (id)` to `anon, authenticated`, RLS `USING (id = 1)`). Drop the proposed `label` column — nothing queries it.

---

## 2. Anonymous-Tracker Enrollment Design (2 New Tables: 17th + 18th)

**Are extra tables needed? YES — 2 small tables** (`enrollment_windows`, `enrollment_requests`). Overloading `devices` with unapproved rows would pollute `devices`, force `owner_user_id` nullable, and risk rogue entries leaking into queries/triggers. You cannot store a window inside `enrollment_requests` because the window must exist *before* the first request arrives.

*PRD reconciliation note:* Tracker stays **100% UI-free / zero pairing code / zero login**. On first boot after permissions, `:bg` calls `signInAnonymously()`, generates an Android Keystore ECDSA keypair, and silently retries `request_device_enrollment()` until the Owner opens the 10-minute window and taps **Approve** on the **Controller** app.

```sql
-- 17th table: Owner-controlled 10-minute window
create table public.enrollment_windows (
  id             uuid primary key default gen_random_uuid(),
  opened_by      uuid not null references public.profiles(id) on delete restrict,
  opened_at      timestamptz not null default now(),
  expires_at     timestamptz not null,
  closed_at      timestamptz,
  max_devices    smallint not null default 1 check (max_devices between 1 and 10),
  approved_count smallint not null default 0 check (approved_count >= 0 and approved_count <= max_devices),
  constraint chk_ew_duration check (expires_at > opened_at and expires_at <= opened_at + interval '10 minutes')
);
-- Guarantee at most ONE open window at a time
create unique index idx_ew_single_open on public.enrollment_windows ((true)) where closed_at is null;

-- 18th table: Pending/resolved tracker enrollment queue
create table public.enrollment_requests (
  id                   uuid primary key default gen_random_uuid(),
  window_id            uuid not null references public.enrollment_windows(id) on delete cascade,
  auth_user_id         uuid not null unique references auth.users(id) on delete cascade,
  pubkey_sha256        text not null check (pubkey_sha256 ~ '^[0-9a-f]{64}$'), -- Android Keystore ECDSA pubkey hash
  manufacturer         text check (manufacturer is null or char_length(manufacturer) <= 64),
  model                text check (model is null or char_length(model) <= 64),
  os_version           text check (os_version is null or char_length(os_version) <= 32),
  app_version_code     int  check (app_version_code is null or app_version_code > 0),
  status               text not null default 'PENDING'
                         check (status in ('PENDING','APPROVED','REJECTED','EXPIRED')),
  device_id            uuid references public.devices(id) on delete set null,
  created_at           timestamptz not null default now(),
  resolved_at          timestamptz,
  resolved_by          uuid references public.profiles(id) on delete set null,
  constraint chk_er_resolved check ((status = 'PENDING') = (resolved_at is null))
);
create index idx_er_window_status on public.enrollment_requests (window_id, status);
```

### RLS on Both Tables
- **`REVOKE ALL`** from `anon` and `authenticated` on both tables (zero direct inserts/updates/deletes by clients!).
- `enrollment_windows`: `SELECT` for `private.is_owner()` only.
- `enrollment_requests`: `SELECT` for `private.is_owner()` only (trackers never read other trackers' pending rows — they poll `get_my_enrollment_status()`).

### `SECURITY DEFINER` RPCs (`SET search_path = ''`, all verify `auth.users.is_anonymous` directly per Supabase Anonymous Auth docs — NOT just the staleable JWT claim!)
1. **`open_enrollment_window(p_duration_seconds int default 600, p_max_devices smallint default 1) -> jsonb`** *(Owner only)*
   - Rejects `p_duration_seconds NOT BETWEEN 60 AND 600` or `p_max_devices NOT BETWEEN 1 AND 10`.
   - Closes any previous open window (`SET closed_at = now() WHERE closed_at IS NULL`), inserts new row with `expires_at = now() + make_interval(secs => p_duration_seconds)`.
2. **`close_enrollment_window(p_window_id uuid) -> jsonb`** *(Owner only)*
   - Sets `closed_at = now()` on the window and marks remaining `'PENDING'` requests `'EXPIRED'`.
3. **`request_device_enrollment(p_pubkey_sha256 text, p_manufacturer text, p_model text, p_os_version text, p_app_version_code int) -> jsonb`** *(Authenticated anonymous only)*
   - Checks caller `auth.users.is_anonymous IS TRUE` (else `NOT_ANONYMOUS_TRACKER`).
   - Checks caller is not already enrolled in `devices.auth_user_id` (else returns `{ ok: true, status: 'ALREADY_ENROLLED', device_id }`).
   - Locks active `enrollment_windows` row (`closed_at IS NULL AND expires_at > now() AND approved_count < max_devices FOR UPDATE`; if none → `{ ok: false, error_code: 'ENROLLMENT_WINDOW_CLOSED' }`).
   - Caps pending queue per window at **10 rows** (`SELECT count(*) ... WHERE window_id = w.id AND status = 'PENDING' >= 10` → `ENROLLMENT_QUEUE_FULL` — blocks DB-fill abuse!).
   - Upserts on `auth_user_id` (idempotent retry!). Returns `{ ok: true, request_id, status: 'PENDING', short_code: upper(left(p_pubkey_sha256, 8)), expires_at }`.
4. **`get_my_enrollment_status() -> jsonb`** *(Authenticated anonymous only)*
   - Returns ONLY caller's row: `{ status: 'NOT_REQUESTED'|'PENDING'|'APPROVED'|'REJECTED'|'EXPIRED', device_id, short_code }` — zero enumeration.
5. **`approve_enrollment_request(p_request_id uuid, p_label text, p_rebind_device_id uuid default null) -> jsonb`** *(Owner only, **one-time approve**)*
   - Locks window + request (`FOR UPDATE`); verifies `status = 'PENDING'`, window not closed/expired, `approved_count < max_devices`.
   - Verifies `auth_user_id` still has `is_anonymous = true`.
   - If `p_rebind_device_id IS NULL`: inserts new `devices` row with `owner_user_id = (select auth.uid())`, `auth_user_id = req.auth_user_id`, `enrolled_at = now()`, `enrolled_by = (select auth.uid())`.
   - If `p_rebind_device_id IS NOT NULL` (factory-reset/reinstall recovery preserving 30-day trail & permissions!): updates `devices.auth_user_id = req.auth_user_id, revoked_at = null, enrolled_at = now(), enrolled_by = (select auth.uid())`.
   - Marks request `status = 'APPROVED', resolved_at = now(), resolved_by = (select auth.uid()), device_id = v_device_id`.
   - Increments `approved_count`; if `approved_count >= max_devices`, sets `closed_at = now()` and expires remaining pending requests!
6. **`reject_enrollment_request(p_request_id uuid) -> jsonb`** *(Owner only)* — marks `'REJECTED', resolved_at = now(), resolved_by = (select auth.uid())`.

### Rogue-Tracker Defenses Summary
- Window closed by default + hard 10-min cap + max 10 pending rows per window.
- **DO NOT enable global interactive CAPTCHA** on `signInAnonymously()` (headless trackers have no UI to solve Turnstile/hCaptcha!). Rely on default 30/hr/IP anonymous rate limit + closed window + pending cap + **daily `pg_cron` cleanup** of unlinked anonymous `auth.users` older than 24h (Supabase docs explicitly warn Supabase never auto-deletes anonymous users!).
- Owner visually matches `manufacturer / model / short_code` (first 8 hex chars of Keystore `pubkey_sha256`) before tapping Approve — blocks a rogue attacker racing inside the 10-min window.
- Even if a compromised tracker somehow obtains a token later, setting `devices.revoked_at = now()` cuts off every RLS policy and RPC immediately.

---

## 3. Exact RPC Parameter & Response Shapes

> **Design rule (protects 1 GB/month Logs Ingest cap):** `RAISE EXCEPTION` for hard auth failures (`401`/`403` security signals); return `{ "ok": false, "error_code": "..." }` JSONB for expected domain/capacity conflicts (`MEDIA_VIDEO_LIMIT_REACHED`, `ENROLLMENT_WINDOW_CLOSED`, etc.) so normal app races do not spam Postgres error logs. All three RPCs are `SECURITY DEFINER`, `SET search_path = ''`, server `now()` only, `REVOKE ALL FROM PUBLIC, anon; GRANT EXECUTE TO authenticated;`.

### 3.1 `public.acquire_or_renew_lease`
- **Parameters:** `(p_controller_id uuid, p_device_id uuid, p_lease_type text default 'live')`
- **Guards:** caller non-anonymous; `controller_installations` belongs to `(select auth.uid())` and `revoked_at IS NULL`; `devices` exists with `enrolled_at IS NOT NULL AND revoked_at IS NULL`; permission check (`is_owner()`, or `can_view_live` for `'live'`, `can_media_video` for `'media_video'`, `can_media_audio` for `'media_audio'`).
- **TTL split (verify against D2!):** `'live'` → `60s` TTL (renew every `20s`); `'media_video'` / `'media_audio'` → **`15s` TTL** (D2 specifies 15s media lease; renew every `5s`).
- **Serialization & concurrency:** `SELECT ... FROM public.devices WHERE id = p_device_id FOR UPDATE;`
  - For `'media_video'`: count active distinct `controller_id <> p_controller_id` → reject if `>= 2` (`MEDIA_VIDEO_LIMIT_REACHED`).
  - For `'media_audio'`: count active distinct `controller_id <> p_controller_id` → reject if `>= 4` (`MEDIA_AUDIO_LIMIT_REACHED`).
- **Renewal / reopen conflict rule (on PK `(controller_id, device_id, lease_type)`):**
  - If row exists & `closed_at IS NULL AND lease_expires_at > now()`: keep `acquired_at`, update `last_seen_at = now()`, `lease_expires_at = now() + v_ttl`, `seq = seq + 1`.
  - If missing, closed, or expired: reset `acquired_at = now()`, `closed_at = NULL`, `last_seen_at = now()`, `lease_expires_at = now() + v_ttl`, `seq = COALESCE(old.seq, 0) + 1`.
  - If device had `0` active leases prior to this upsert (`v_was_awake = false`), increment `devices.state_seq` and set `woke_device = true` (signals Controller to dispatch `"wake"` if tracker isn't already online!).
- **Success response (`jsonb`):**
```json
{
  "ok": true,
  "controller_id": "uuid",
  "device_id": "uuid",
  "lease_type": "live",
  "seq": 42,
  "acquired_at": "2026-12-20T06:00:00Z",
  "last_seen_at": "2026-12-20T06:00:20Z",
  "lease_expires_at": "2026-12-20T06:01:20Z",
  "server_now": "2026-12-20T06:00:20Z",
  "renew_after_seconds": 20,
  "device_awake": true,
  "woke_device": false,
  "device_state_seq": 17,
  "active_lease_count": 1
}
```
- **Error codes:** `UNAUTHENTICATED` (raise), `INVALID_LEASE_TYPE`, `CONTROLLER_NOT_FOUND_OR_REVOKED` (raise), `DEVICE_NOT_FOUND_OR_REVOKED`, `FORBIDDEN_PERMISSION` (raise), `MEDIA_VIDEO_LIMIT_REACHED`, `MEDIA_AUDIO_LIMIT_REACHED`.

### 3.2 `public.release_lease`
- **Parameters:** `(p_controller_id uuid, p_device_id uuid, p_lease_type text default 'live', p_expected_seq bigint default null)`
  - *Race fix:* `p_expected_seq` prevents a delayed 10s-debounced `onStop` release from closing a *newer* lease opened when the user immediately reopened the device screen!
- **Guards:** caller owns `controller_installations` row OR `private.is_owner()` (lets Owner forcibly clear a revoked controller's lease).
- **Behavior:** locks `devices` row; updates `closed_at = now(), last_seen_at = now(), seq = seq + 1` where `closed_at IS NULL AND (p_expected_seq IS NULL OR seq <= p_expected_seq)`. Fully idempotent if already closed/reaped or superseded. Re-evaluates awake predicate (`EXISTS ... closed_at IS NULL AND lease_expires_at > now()`); if `false`, reports `device_still_awake: false` (and optionally bumps `devices.state_seq`).
- **Response (`jsonb`):**
```json
{
  "ok": true,
  "released": true,
  "reason": "RELEASED",
  "device_id": "uuid",
  "lease_type": "live",
  "closed_at": "2026-12-20T06:02:10Z",
  "device_still_awake": false,
  "active_lease_count": 0,
  "device_state_seq": 18,
  "server_now": "2026-12-20T06:02:10Z"
}
```
- **`reason` values:** `RELEASED`, `ALREADY_CLOSED_OR_REAPED`, `SUPERSEDED_BY_NEWER_SEQ`.
- **Error codes:** `UNAUTHENTICATED` (raise), `FORBIDDEN` (raise), `INVALID_LEASE_TYPE`.

### 3.3 `public.sync_location_batch` (Outbox batch-sync RPC — B12)
- **Why RPC over direct REST `INSERT`:** derives `device_id` strictly from `private.current_tracker_device_id()` (never trusts client `device_id`), forces server `received_at = now()`, enforces 50-row cap, isolates clock-skewed / invalid rows per item instead of aborting the entire batch, and piggybacks `device_awake` + `pending_command_count` in the same round-trip (saves egress + Edge calls!).
- **Parameters:** `(p_points jsonb)` — JSON array of `1..50` items:
```json
[
  {
    "recorded_at": "2026-12-20T06:00:00Z",
    "seq": 1001,
    "lat": 23.8103,
    "lng": 90.4125,
    "accuracy_m": 8.5,
    "bearing_deg": 182.0,
    "speed_mps": 1.4,
    "altitude_m": 12.0,
    "provider": "flp_live",
    "battery_pct": 78
  }
]
```
- **Per-row validation:** `recorded_at` in `[now() - interval '30 days', now() + interval '10 minutes']` (prevents `pg_partman` missing-partition errors); `seq >= 0`; `lat ∈ [-90, 90]`; `lng ∈ [-180, 180]`; non-negative accuracy/speed; `bearing_deg ∈ [0, 360]`; `battery_pct ∈ [0, 100]`.
- **Conflict rule (authoritative):** `INSERT INTO public.location_points (...) ON CONFLICT (device_id, recorded_at, seq) DO NOTHING`. Track `accepted_count` via `RETURNING 1` vs `valid_count - accepted_count` = `deduped_count`.
- **Response (`jsonb`):**
```json
{
  "ok": true,
  "accepted_count": 48,
  "deduped_count": 1,
  "rejected": [
    { "seq": 1049, "recorded_at": "2019-01-01T00:00:00Z", "reason": "CLOCK_SKEW_OUT_OF_WINDOW" }
  ],
  "server_now": "2026-12-20T06:01:00Z",
  "device_awake": true,
  "pending_command_count": 0,
  "latest_state_seq": 18
}
```
- **Error codes:** `UNAUTHENTICATED` (raise), `DEVICE_NOT_ENROLLED_OR_REVOKED` (raise), `BATCH_INVALID_TYPE`, `BATCH_SIZE_OUT_OF_RANGE` (`< 1` or `> 50`).
- *Per-row `rejected[].reason`:* `MISSING_FIELD`, `CLOCK_SKEW_OUT_OF_WINDOW`, `OUT_OF_BOUNDS_COORDS`, `INVALID_NUMERIC`. *(Note: tracker Room Outbox deletes accepted + deduped rows and quarantines rejected rows with a C9 diagnostic flag instead of looping forever!)*

---

## 4. The 4 Decisions (§9 item 3)

1. **Anonymous-tracker enrollment:** 2 new tables (`enrollment_windows`, `enrollment_requests`), closed by default, hard 10-min window, max 10 pending rows per window, Keystore `pubkey_sha256` short-code visual verification, one-time Owner approve (`approve_enrollment_request` with optional `p_rebind_device_id`), DB-level `auth.users.is_anonymous` verification, daily unlinked anon cleanup. Full spec in §2 above.
2. **`geofences` fleet-shared vs per-device/user scoping for non-owner reads:**
   - **Decision: Hybrid via 1 nullable column `scope_device_id uuid NULL` (zero extra tables).**
     - `scope_device_id IS NULL` = fleet-shared fence; non-owner reads only if they hold `can_geofences = true` on at least one device *and* the Owner marks the fence shared — wait: if a non-owner must NEVER see the Owner's private home geofence on an unassigned device, set `scope_device_id = <device_id>` (or add a `geofence_devices` M:N join table only if a private fence must span 2 of 5 devices — Open Question #3).
     - `CREATE/UPDATE/DELETE` on `geofences` is **Owner-only** (fixes the broken `id_via_device` placeholder in §4!).
     - **Tracker `SELECT` fix (missing from §4!):** enrolled, non-revoked trackers can `SELECT` enabled geofences where `scope_device_id IS NULL OR scope_device_id = private.current_tracker_device_id()`.
     - `geofence_device_state` and `geofence_events` remain strictly scoped per `device_id` via `private.has_device_perm(device_id, 'can_geofences')`.
3. **`devices.last_*` summary columns — trigger vs direct client UPDATE:**
   - **Decision: `AFTER INSERT` trigger on `public.device_health_snapshots` (`SECURITY DEFINER`, `SET search_path = ''`). Revoke direct client `UPDATE` on all `devices.last_*` columns.**
   - **Subtle fence rule (do NOT drop 30s heartbeats!):**
     - Telemetry fields (`last_bearer`, `last_signal_*`, `last_battery_*`, `last_is_charging`, `last_location_enabled`, `location_disabled_since`, `bg_location_granted`, `fcm_deprioritized`, `outbox_backlog_count`, `last_heartbeat_at`) update whenever `NEW.received_at >= COALESCE(d.last_heartbeat_at, '-infinity')` (and `NEW.state_seq IS NULL OR NEW.state_seq >= d.state_seq`).
     - Compute `location_disabled_since` server-side: set to `NEW.received_at` when transitioning `true/null -> false`; preserve existing timestamp while staying `false`; clear to `NULL` when `true`.
     - `power_state` / `state_seq` advance **only** when `NEW.state_seq > d.state_seq`.
     - Static device posture (`manufacturer`, `model`, `os_version`, `app_version_code`) updates via a small `update_device_posture` RPC on boot/update.
4. **Non-owner users viewing `media_sessions` / initiating media when `can_media_*` is true:**
   - **Decision:**
     - **Initiate (`INSERT` via `start_media_session` RPC):** Owner OR user with `can_media_video` (`'VIDEO'`/`'SNAPSHOT'`) / `can_media_audio` (`'AUDIO'`), enforcing `2` video / `4` audio concurrent cap and `controller_installations.revoked_at IS NULL`. Direct client `INSERT` revoked.
     - **Read (`SELECT`):** **Owner** sees all saved + active sessions (C9 Diagnostics + Owner Join). **Non-owner** sees **only their own** (`started_by = (select auth.uid())`) — never Owner's or other users' sessions. **Tracker** sees active sessions for its own `device_id`.
     - **Update/End:** Owner, tracker (own `device_id`), or initiator (only to transition own session to `'ENDED'`, via `end_media_session` RPC).

---

## 5. Edge Function JSON Schemas

### 5.1 `dispatch-fcm` (`--no-verify-jwt`, `pg_net` Database Webhooks)
- **Required Header:** `X-Webhook-Secret: <secret>` (verified with constant-time `crypto.timingSafeEqual` against `Deno.env.get('FCM_WEBHOOK_SECRET')`; fail closed `401` if unset/mismatch). Stored in Supabase Vault (`vault.secrets`) for the `pg_net` trigger — never in SQL files.
- **Request JSON Schema (Supabase Database Webhook standard `INSERT` format, per Supabase docs):**
```json
{
  "$schema": "https://json-schema.org/draft/2020-12/schema",
  "type": "object",
  "required": ["type", "table", "schema", "record", "old_record"],
  "properties": {
    "type": { "const": "INSERT" },
    "schema": { "const": "public" },
    "table": { "enum": ["device_commands", "geofence_events"] },
    "old_record": { "type": "null" },
    "record": {
      "oneOf": [
        {
          "type": "object",
          "required": ["id", "device_id", "command_type", "collapse_key", "payload", "state", "state_seq", "created_at", "expires_at"],
          "properties": {
            "id": { "type": "string", "format": "uuid" },
            "device_id": { "type": "string", "format": "uuid" },
            "command_type": { "type": "string" },
            "collapse_key": { "enum": ["wake", "media", "probe", "cmd"] },
            "payload": { "type": "object" },
            "state": { "type": "string" },
            "state_seq": { "type": "integer" },
            "created_at": { "type": "string", "format": "date-time" },
            "expires_at": { "type": "string", "format": "date-time" }
          }
        },
        {
          "type": "object",
          "required": ["id", "geofence_id", "device_id", "transition", "crossed_at"],
          "properties": {
            "id": { "type": "string", "format": "uuid" },
            "geofence_id": { "type": "string", "format": "uuid" },
            "device_id": { "type": "string", "format": "uuid" },
            "transition": { "enum": ["ENTER", "EXIT", "DWELL"] },
            "crossed_at": { "type": "string", "format": "date-time" },
            "lat": { "type": ["number", "null"] },
            "lng": { "type": ["number", "null"] }
          }
        }
      ]
    }
  }
}
```
- **Outbound FCM HTTP v1 rules (`POST https://fcm.googleapis.com/v1/projects/{FIREBASE_PROJECT_ID}/messages:send`):**
  - `data` map values must **all be strings** (FCM v1 requirement); UTF-8 JSON size strictly `<= 4096` bytes (`422 PAYLOAD_TOO_LARGE` if over).
  - `device_commands`: targets `device_push_tokens` (`is_active = true`). `android.priority = "high"`, `android.collapse_key = record.collapse_key`, `android.ttl = "30s"` for `'media'`, `"60s"` for `'wake'|'probe'` (see Open Question #7 for `'cmd'` TTL).
  - `geofence_events`: targets `controller_installations` (`revoked_at IS NULL AND fcm_token_is_active = true`) for Owner + users with `can_geofences = true` on `record.device_id`. Sends `event_id`, `device_id`, `geofence_id`, `transition`, `crossed_at` so controller filters against `geofence_ack_watermark`.
  - On HTTP `404` with `error.details[].errorCode === "UNREGISTERED"` (FCM HTTP v1 docs): immediately set `is_active = false, purged_at = now(), purged_reason = 'UNREGISTERED_404'` (or hard-delete per Open Question #5). Do NOT purge on `429`/`5xx`.
  - **Zero PII/tokens in `console.log` / responses** (Logs Ingest + privacy!).
- **Response JSON Schema:**
```json
{
  "type": "object",
  "required": ["ok", "table", "record_id", "sent_count", "purged_count", "failed_count", "skipped"],
  "properties": {
    "ok": { "type": "boolean" },
    "table": { "type": "string" },
    "record_id": { "type": "string" },
    "sent_count": { "type": "integer" },
    "purged_count": { "type": "integer" },
    "failed_count": { "type": "integer" },
    "skipped": { "type": "boolean" },
    "skip_reason": { "type": "string" },
    "error_code": {
      "enum": ["UNAUTHORIZED", "INVALID_PAYLOAD", "PAYLOAD_TOO_LARGE", "EXPIRED_COMMAND", "NO_ACTIVE_TOKENS", "FCM_CONFIG_MISSING", "FCM_UPSTREAM_ERROR"]
    }
  }
}
```
  - HTTP codes: `200` (sent / intentionally skipped like non-`PENDING` or no active tokens), `400` (`INVALID_PAYLOAD`), `401` (`UNAUTHORIZED`), `422` (`PAYLOAD_TOO_LARGE`), `500` (`FCM_CONFIG_MISSING`), `502` (`FCM_UPSTREAM_ERROR` — note `pg_net` does **not** auto-retry!).

### 5.2 `create-ephemeral-transfer-url` (JWT verification ON)
- **Auth & checks:** validate caller JWT (`supabase.auth.getUser()`), verify non-revoked controller (`controller_installations.revoked_at IS NULL`) OR non-revoked enrolled tracker (`devices.revoked_at IS NULL`), verify `can_files` (`is_owner()`, `has_device_perm(device_id, 'can_files')`, or tracker matching `device_id`).
- **Bucket:** private `ephemeral-transfers`, bucket limit `45000000` bytes (under Free plan's 50 MB hard cap!).
- **Path regex:** `^[0-9a-f-]{36}/[0-9a-f-]{36}/[A-Za-z0-9._-]{1,128}$` — first UUID **must equal `device_id`**; rejects `..`, leading `/`, whitespace, invalid Storage chars.
- **Request JSON Schema:**
```json
{
  "$schema": "https://json-schema.org/draft/2020-12/schema",
  "type": "object",
  "required": ["device_id", "transfer_id", "filename", "mode", "content_length_bytes"],
  "additionalProperties": false,
  "properties": {
    "device_id": { "type": "string", "format": "uuid" },
    "transfer_id": { "type": "string", "format": "uuid" },
    "filename": { "type": "string", "pattern": "^[A-Za-z0-9._-]{1,128}$" },
    "mode": { "enum": ["upload", "download"] },
    "content_length_bytes": { "type": "integer", "minimum": 1, "maximum": 45000000 }
  }
}
```
  - On `mode = "download"`, **also** verify actual object size in `storage.objects` `metadata->>'size' <= 45000000` (never trust client size alone!).
  - After `createSignedUrl` / `createSignedUploadUrl` (`expiresIn = 600`), **decode the token JWT payload and assert `typeof exp === 'number' && exp > nowSec && exp <= nowSec + 605`** (per Supabase Storage docs: signed URL tokens require numeric `exp`!).
- **Success Response JSON Schema (`200`):**
```json
{
  "type": "object",
  "required": ["ok", "mode", "bucket", "object_path", "signed_url", "exp", "expires_at", "expires_in_seconds", "max_bytes"],
  "properties": {
    "ok": { "const": true },
    "mode": { "enum": ["upload", "download"] },
    "bucket": { "const": "ephemeral-transfers" },
    "object_path": { "type": "string" },
    "signed_url": { "type": "string", "format": "uri" },
    "exp": { "type": "integer" },
    "expires_at": { "type": "string", "format": "date-time" },
    "expires_in_seconds": { "const": 600 },
    "max_bytes": { "const": 45000000 }
  }
}
```
- **Error Response JSON Schema:** `{ "ok": false, "error_code": "...", "message": "..." }`
  - `400 INVALID_REQUEST` / `INVALID_OBJECT_PATH`
  - `401 UNAUTHORIZED`
  - `403 FORBIDDEN_NO_FILES_PERMISSION` / `REVOKED_IDENTITY`
  - `404 OBJECT_NOT_FOUND`
  - `413 FILE_TOO_LARGE_USE_DRIVE` (`> 45,000,000` bytes — route to Drive relay)
  - `429 STORAGE_QUOTA_GUARD` (if bucket bytes approaching 800 MB of the 1 GB Free quota)
  - `500 SIGNING_FAILED`

---

## 6. Supabase Free Limits & Paid-Tier Audit (with Free Alternatives)

| Limit (cited from Supabase docs) | Verdict | Risk / Math | Free Fix |
|---|---|---|---|
| **DB Size: `500 MB`** | **Tight — monitor** | `location_points` (~170–200 B/row incl. PK index): 1 tracker moving 8h/d @ 3s = `9,600` rows/d = **`50–58 MB/device/mo`** (5 trackers = 250–290 MB!). `device_health_snapshots` @ 30s awake = `86,400` rows/device/mo. `cron.job_run_details` @ 30s reaper = **`86,400` rows/mo** alone. | `pg_partman` 30d `DROP TABLE` (instant space reclaim); daily prune `cron.job_run_details` (>2d), `device_health_snapshots`, `device_commands`, `geofence_events`, `media_sessions` (>30d), unlinked anon `auth.users` (>24h); pre-outbox dedupe (B2). |
| **Logs Ingest: `1 GB / month`** | **HIGH RISK** | Live check confirmed **`cron.log_run = on` & `cron.log_statement = on`**. A 30s reaper emits 2,880 runs/day (86,400/mo) + `pg_net` webhook calls + Edge Function logs. Free plan has strict enforcement/grace on overages. | Call one tiny function `SELECT private.reap_expired_leases();`; zero `RAISE NOTICE`; Edge Functions log errors only (no tokens/payloads). Watch **Settings → Usage** in week 1; fallback to 60s reaper if cron logging dominates. |
| **Egress: `5 GB / month`** | **Tight** | `45 MB` × ~110 ephemeral downloads = **5 GB** (entire month's egress!). Repeated trail fetches add up fast. | Prioritize C6 LAN HTTP Range → WebRTC DataChannel; Storage ≤45 MB strictly Tier 3 fallback; Room past-day trail cache (C11); route heavy transfers to Drive (`drive.file`). |
| **Realtime: `2M msgs/mo`, `200` peak conns** | **Tight if multi-device** | Billing formula (Supabase docs): **1 send + 1 per listener**. 1 device @ 3s × 8h/d × 30d with 2 listeners = `3 × 288k = 864k` msgs/mo (43%). **3 devices viewed 8h/d = 2.59M → OVER 2M.** | Adaptive 3s/15s/60s rate; lease-backed auto-sleep; Private Broadcast `persist=false` on `realtime.messages` (zero `postgres_changes` on `location_points`). |
| **Edge Functions: `500k / mo`** | Safe | ~900/mo predicted (0.18%). Only risk: infinite webhook loop. | Trigger on `INSERT` only (`device_commands` / `geofence_events`); never re-insert from `dispatch-fcm`. |
| **Storage: `1 GB` total, `50 MB` max single file** | Safe with cleanup | Free plan rejects single uploads >50 MB (`45_000_000` B fits cleanly). **Signed URLs do NOT auto-delete objects!** | Delete objects immediately after download ACK + daily cleanup job deleting `ephemeral-transfers` objects older than 1 hour. |
| **Connections: `60`** (live check) | Safe | Supavisor pools PostgREST/Realtime; avoid raw `pg` pools. | Keep Android clients on PostgREST + Realtime; Edge Functions use HTTP REST client. |
| **Extensions: `pg_cron`, `pg_partman`, `pg_net`** | **Available & verified live** | `pg_cron 1.6.4`, `pg_partman 5.3.1`, `pg_net 0.20.4` already enabled on `zuwvofltmhrbakpvovgv`. Caveats: `pg_net` uses **unlogged tables** (crashes drop queued webhooks; `net._http_response` auto-purges after 6h); `pg_partman` is in `extensions` schema (smoke-test `run_maintenance_proc()`!). | Tracker's 15-min WorkManager fallback covers dropped `pg_net` webhooks; keep `device_commands` durable in Postgres. |
| **Projects: `2` active max, auto-pause 7d** | At cap | Org `hi` already has `track` + `trace` (2/2). | `cron-job.org` 6h ping to `GET /rest/v1/keep_alive?select=id&limit=1` (`sb_publishable_` only). Do not create a 3rd project. |

**Paid-only items avoided → Free alternatives:**
- **PITR / automated backups** → weekly encrypted `pg_dump` (last 4 snapshots) to owner's private Google Drive.
- **Storage uploads > 50 MB** → Google Drive resumable upload relay (`drive.file`).
- **Managed TURN relay** → free STUN + encrypted JPEG snapshot fallback.
- **Log Drains** → bounded in-DB forensics (C9).
- **Dedicated compute / >500 MB DB** → 30-day drops + pre-outbox dedupe.

---

## 7. Numbered List of Anything Still Undecided (Gemini's 12 open questions)

1. **PRD conflict — Tracker notifications:** `AGENTS.md` says *"Zero notifications on the tracker"*, while `features.json` **B4** says *"Visible notification on every wake."* Resolve before implementing `dispatch-fcm` (`notification` vs data-only) and B4.
2. **`state_seq` scope:** Should `device_commands.state_seq` and `devices.state_seq` (3-state machine) share ONE server-incremented per-device counter, OR should `device_commands` have a separate `command_seq` so non-state `probe` commands never move `power_state`'s sequence?
3. **Geofence scoping:** Is nullable `geofences.scope_device_id` sufficient, or do you need a M:N `geofence_devices` join table for private fences shared across a subset of devices (e.g., 2 of 5)?
4. **Geofence ack watermark for Owner:** Confirm storing Owner's watermark on `profiles` (or `controller_installations` per phone) while non-owners use `user_device_permissions.geofence_ack_watermark`.
5. **FCM `UNREGISTERED` 404 token handling:** Soft-deactivate (`is_active = false, purged_at = now(), purged_reason = 'UNREGISTERED_404'`, hard-delete after 30d for C9 forensics) vs immediate hard `DELETE`?
6. **C9 crash/kill forensics storage:** Where should `MemoryLimiter:AnonSwap`, `wasForceStopped`, and `ApplicationExitInfo` live — extra nullable columns on `device_health_snapshots` or a separate table (which would add a 19th table)?
7. **FCM TTL for `"cmd"` & collapse key for `geofence_events`:** Audit specifies `60s` wakes/probes, `30s` media offers, and 4 collapse keys (`"wake"`, `"media"`, `"probe"`, `"cmd"`). Confirm TTL for `"cmd"` (recommend `60s` capped to `expires_at - now()`) and whether `geofence_events` alerts to controllers reuse `"cmd"` or omit `collapse_key` (since it's a controller alert, not a tracker wake).
8. **`device_commands.command_type` exact allowlist:** Freeze the exact list (and mark which ones require `private.is_owner()`, e.g., `update`, `wipe`, diagnostics probes).
9. **`can_files` destructive ops:** Should remote file **delete** (C6) be allowed for anyone with `can_files = true`, or require Owner / a separate `can_files_delete` flag?
10. **Byte unit for 45 MB limit:** Decimal `45_000_000` bytes (recommended — safest below Free 50 MB cap) vs `45 * 1024 * 1024` (`47_185_920`).
11. **`viewer_leases.lease_type` values & media TTL:** Confirm `'live' | 'media_video' | 'media_audio'` (matching max 2 video / 4 audio) and whether media leases use **15s** TTL (per D2) vs **60s** TTL (per §3.1 audit line).
12. **Vault availability:** Verify `supabase_vault` works on `zuwvofltmhrbakpvovgv` before Migration 6 so `pg_net` webhook triggers never hardcode `FCM_WEBHOOK_SECRET`.

### Citations (Gemini's)
- Supabase Free Limits & Logs Ingest: https://supabase.com/docs/guides/platform/manage-your-usage/logs-ingest · https://supabase.com/docs/guides/platform/billing-on-supabase
- Supabase `pg_cron` (sub-minute, `job_run_details`): https://supabase.com/docs/guides/cron · https://supabase.com/docs/guides/database/extensions/pg_cron
- Supabase `pg_partman`: https://supabase.com/docs/guides/database/extensions/pg_partman · `pg_partman` 5.x release (`p_type => 'range'`, no `'native'`): https://github.com/pgpartman/pg_partman
- Supabase `pg_net` (unlogged queue, 6h response retention) & Database Webhooks JSON: https://supabase.com/docs/guides/database/extensions/pg_net · https://supabase.com/docs/guides/database/webhooks
- Supabase Anonymous Auth (`is_anonymous`, stale JWT caveat, abuse/rate limits/cleanup): https://supabase.com/docs/guides/auth/auth-anonymous
- Supabase Realtime quotas & `realtime.messages` Broadcast authorization: https://supabase.com/docs/guides/realtime/pricing · https://supabase.com/docs/guides/realtime/authorization
- Supabase Storage Free 50 MB cap & signed URL numeric `exp` claim: https://supabase.com/docs/guides/storage/uploads/file-limits · https://supabase.com/docs/guides/storage/serving/downloads
- PostgreSQL 17 partitioning & RLS inheritance/child-policy behavior: https://www.postgresql.org/docs/17/ddl-partitioning.html · https://www.postgresql.org/docs/17/sql-createpolicy.html
- FCM HTTP v1 (`projects.messages:send`, `UNREGISTERED` 404): https://firebase.google.com/docs/reference/fcm/rest/v1/projects.messages

---

## 8. Decisions on Gemini's 12 Open Questions (Muse review, 2026-12-20 — user may override any)

1. **Tracker notifications: DATA-ONLY.** Binding user decision (2026-12-20 08:50) is zero notifications on the tracker. `features.json` B4 ("Visible notification on every wake") is STALE — record the correction in the plan file + PROGRESS.md (do NOT edit `features.json` passes; B4's text is corrected when B4 is built). Tracker FGS notification stays silent/hidden (IMPORTANCE_MIN + POST_NOTIFICATIONS revoked, as in the old app). `dispatch-fcm` sends data-only messages to trackers.
2. **SEPARATE counters.** Add `devices.command_seq bigint NOT NULL DEFAULT 0 CHECK (command_seq >= 0)`; `device_commands.state_seq` is generated from it (RPC bumps `command_seq`, never `state_seq`). `devices.state_seq` stays for power-state transitions only (lease wake/sleep, watchdog). Probe commands must never move the power-state sequence.
3. **`scope_device_id` only — NO M:N table.** Fleet is ~4–5 trackers; a fence spanning a subset is served by one fence per device (cheap duplication). Do not create a 19th table for this.
4. **Owner watermark on `profiles`.** Add `owner_geofence_ack_watermark timestamptz` to `profiles`. Non-owners use `user_device_permissions.geofence_ack_watermark`. (One owner, one primary phone — per-phone watermarks are over-engineering.)
5. **Soft-deactivate + hard-delete after 30d.** `is_active = false, purged_at = now(), purged_reason = 'UNREGISTERED_404'` immediately; daily cron hard-deletes purged rows older than 30 days (C9 forensics preserved meanwhile).
6. **Nullable `forensics jsonb` on `device_health_snapshots`.** One column (`forensics jsonb`, NULL by default) holds MemoryLimiter/AnonSwap/wasForceStopped/ApplicationExitInfo summary. No 19th table.
7. **`"cmd"` TTL 60s (capped to `expires_at - now()`); geofence alerts OMIT `collapse_key`.** Each geofence crossing is a distinct alert — collapsing would lose crossings.
8. **`command_type` allowlist (frozen):** `('wake', 'sleep', 'probe', 'media_start', 'media_stop', 'snapshot', 'update', 'location_on', 'delete_file')`. Gating: `wake`/`sleep`/`location_on` → `can_commands`; `probe`/`update`/`delete_file` → owner-only; `media_start`/`media_stop`/`snapshot` → `can_media_video` OR `can_media_audio`. (No `wipe` command — not in the plan.)
9. **Remote file delete is OWNER-ONLY.** `can_files` covers browse/transfer/send only. No separate `can_files_delete` flag.
10. **Decimal `45_000_000` bytes.** Safest below the Free 50 MB cap.
11. **`lease_type` = `'live' | 'media_video' | 'media_audio'`; media TTL 15s (D2), live TTL 60s.** Renew: live 20s, media 5s. Max 2 concurrent video / 4 concurrent audio.
12. **Verify Vault in implementation.** Before Migration 6, verify `supabase_vault` works on the live project (store + read + delete a test secret); if Vault is unavailable, STOP and report — never hardcode `FCM_WEBHOOK_SECRET` in SQL or function code.

**Extra implementation notes from Muse's review:**
- Logs Ingest is the #1 risk: reaper calls ONE tiny function (`SELECT private.reap_expired_leases();`), zero `RAISE NOTICE` anywhere, Edge Functions log errors only (no tokens/payloads). Watch Settings → Usage in week 1; fallback to 60s reaper if cron logging dominates.
- Daily prune job must cover: `cron.job_run_details` (>2 days), `device_health_snapshots` / `device_commands` terminal rows / `geofence_events` / `media_sessions` ENDED+FAILED (>30 days), purged push tokens (>30 days), unlinked anonymous `auth.users` (>24 hours — verify this cleanup is possible with a SECURITY DEFINER function before relying on it; if it cannot delete from `auth.users`, report it as a blocker, do not silently skip).
- `location_points` uses `extensions.create_parent` with `p_type => 'range'`, `p_premake => 7`, `p_default_table => false`, retention 30 days. Smoke-test `extensions.run_maintenance_proc()` on the live project before relying on it.
- Realtime Broadcast must use `persist=false` on `realtime.messages` (zero `postgres_changes` on `location_points`) — record this for Phase 3+.
- Migration order: `app_releases` BEFORE the FK on `controller_installations.target_release_id`. `profiles` BEFORE everything that references it. `enrollment_windows` + `enrollment_requests` (17th/18th tables) in Migration 2 with the enrollment RPCs.
- Bootstrap the first `owner` profile manually via SQL Editor (never from client or `user_metadata`).
