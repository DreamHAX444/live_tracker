-- Phase 2b — Migration 4: location_points, sync_location_batch, geofences,
-- media_sessions, app_releases, device_update_status, controller_installations.target_release_id,
-- ephemeral-transfers bucket.
-- Authoritative: docs/gemini-phase2-verification.md §1 (§3.6–3.9, §3.13–3.15), §3.3, §4, §8

-- 1. public.location_points (§3.6 — daily native range partitions via extensions.create_parent)
create table public.location_points (
  device_id   uuid not null references public.devices(id) on delete cascade,
  recorded_at timestamptz not null,
  seq         bigint not null check (seq >= 0),
  lat         double precision not null check (lat between -90 and 90),
  lng         double precision not null check (lng between -180 and 180),
  accuracy_m  real check (accuracy_m is null or (accuracy_m >= 0 and accuracy_m < 100000)),
  bearing_deg real check (bearing_deg is null or bearing_deg between 0 and 360),
  speed_mps   real check (speed_mps is null or speed_mps >= 0),
  altitude_m  real check (altitude_m is null or altitude_m between -1000 and 50000),
  provider    text check (provider is null or char_length(provider) <= 32),
  battery_pct smallint check (battery_pct is null or battery_pct between 0 and 100),
  received_at timestamptz not null default now(),
  primary key (device_id, recorded_at, seq)
) partition by range (recorded_at);

alter table public.location_points enable row level security;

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

-- 2. public.sync_location_batch (§3.3 — outbox batch-sync RPC, 50-row cap)
create or replace function public.sync_location_batch(p_points jsonb)
returns jsonb
language plpgsql
security definer
set search_path = ''
as $$
declare
  v_device_id uuid := private.current_tracker_device_id();
  v_now timestamptz := now();
  v_elem jsonb;
  v_len int;
  v_recorded_at timestamptz;
  v_seq bigint;
  v_lat double precision;
  v_lng double precision;
  v_acc real;
  v_brg real;
  v_spd real;
  v_alt real;
  v_prov text;
  v_bat smallint;
  v_rc int;
  v_accepted int := 0;
  v_deduped int := 0;
  v_rejected jsonb := '[]'::jsonb;
  v_awake boolean := false;
  v_pending_cmds int := 0;
  v_state_seq bigint := 0;
begin
  if (select auth.uid()) is null then
    raise exception 'UNAUTHENTICATED' using errcode = '42501';
  end if;
  if v_device_id is null then
    raise exception 'DEVICE_NOT_ENROLLED_OR_REVOKED' using errcode = '42501';
  end if;

  if p_points is null or jsonb_typeof(p_points) <> 'array' then
    return jsonb_build_object('ok', false, 'error_code', 'BATCH_INVALID_TYPE');
  end if;

  v_len := jsonb_array_length(p_points);
  if v_len < 1 or v_len > 50 then
    return jsonb_build_object('ok', false, 'error_code', 'BATCH_SIZE_OUT_OF_RANGE', 'count', v_len);
  end if;

  for v_elem in select value from jsonb_array_elements(p_points)
  loop
    if jsonb_typeof(v_elem) <> 'object'
       or not (v_elem ? 'recorded_at' and v_elem ? 'seq' and v_elem ? 'lat' and v_elem ? 'lng') then
      v_rejected := v_rejected || jsonb_build_object(
        'seq', v_elem -> 'seq',
        'recorded_at', v_elem -> 'recorded_at',
        'reason', 'MISSING_FIELD'
      );
      continue;
    end if;

    begin
      v_recorded_at := (v_elem ->> 'recorded_at')::timestamptz;
      v_seq := (v_elem ->> 'seq')::bigint;
      v_lat := (v_elem ->> 'lat')::double precision;
      v_lng := (v_elem ->> 'lng')::double precision;
      v_acc := nullif(v_elem ->> 'accuracy_m', '')::real;
      v_brg := nullif(v_elem ->> 'bearing_deg', '')::real;
      v_spd := nullif(v_elem ->> 'speed_mps', '')::real;
      v_alt := nullif(v_elem ->> 'altitude_m', '')::real;
      v_prov := nullif(left(v_elem ->> 'provider', 32), '');
      v_bat := nullif(v_elem ->> 'battery_pct', '')::smallint;
    exception when others then
      v_rejected := v_rejected || jsonb_build_object(
        'seq', v_elem -> 'seq',
        'recorded_at', v_elem -> 'recorded_at',
        'reason', 'INVALID_NUMERIC'
      );
      continue;
    end;

    -- Clock-skew window guard prevents pg_partman missing-partition failures
    if v_recorded_at < v_now - interval '30 days'
       or v_recorded_at > v_now + interval '10 minutes' then
      v_rejected := v_rejected || jsonb_build_object(
        'seq', v_seq,
        'recorded_at', v_recorded_at,
        'reason', 'CLOCK_SKEW_OUT_OF_WINDOW'
      );
      continue;
    end if;

    if v_lat is null or v_lng is null
       or v_lat not between -90 and 90
       or v_lng not between -180 and 180 then
      v_rejected := v_rejected || jsonb_build_object(
        'seq', v_seq,
        'recorded_at', v_recorded_at,
        'reason', 'OUT_OF_BOUNDS_COORDS'
      );
      continue;
    end if;

    if v_seq < 0
       or (v_acc is not null and (v_acc < 0 or v_acc >= 100000 or v_acc <> v_acc))
       or (v_brg is not null and (v_brg not between 0 and 360))
       or (v_spd is not null and (v_spd < 0 or v_spd <> v_spd))
       or (v_alt is not null and (v_alt not between -1000 and 50000))
       or (v_bat is not null and (v_bat not between 0 and 100)) then
      v_rejected := v_rejected || jsonb_build_object(
        'seq', v_seq,
        'recorded_at', v_recorded_at,
        'reason', 'INVALID_NUMERIC'
      );
      continue;
    end if;

    begin
      insert into public.location_points (
        device_id, recorded_at, seq, lat, lng,
        accuracy_m, bearing_deg, speed_mps, altitude_m,
        provider, battery_pct, received_at
      )
      values (
        v_device_id, v_recorded_at, v_seq, v_lat, v_lng,
        v_acc, v_brg, v_spd, v_alt,
        v_prov, v_bat, v_now
      )
      on conflict (device_id, recorded_at, seq) do nothing;

      get diagnostics v_rc = row_count;
      if v_rc = 1 then
        v_accepted := v_accepted + 1;
      else
        v_deduped := v_deduped + 1;
      end if;
    exception when check_violation or invalid_parameter_value or object_not_in_prerequisite_state then
      v_rejected := v_rejected || jsonb_build_object(
        'seq', v_seq,
        'recorded_at', v_recorded_at,
        'reason', 'CLOCK_SKEW_OUT_OF_WINDOW'
      );
    end;
  end loop;

  select exists (
    select 1 from public.viewer_leases vl
    where vl.device_id = v_device_id
      and vl.closed_at is null
      and vl.lease_expires_at > v_now
  ) into v_awake;

  select count(*) into v_pending_cmds
  from public.device_commands dc
  where dc.device_id = v_device_id
    and dc.state in ('PENDING', 'ACKED', 'EXECUTING')
    and dc.expires_at > v_now;

  select state_seq into v_state_seq
  from public.devices
  where id = v_device_id;

  return jsonb_build_object(
    'ok', true,
    'accepted_count', v_accepted,
    'deduped_count', v_deduped,
    'rejected', v_rejected,
    'server_now', v_now,
    'device_awake', v_awake,
    'pending_command_count', v_pending_cmds,
    'latest_state_seq', coalesce(v_state_seq, 0)
  );
end;
$$;
revoke all on function public.sync_location_batch(jsonb) from public, anon;
grant execute on function public.sync_location_batch(jsonb) to authenticated;

-- 3. public.geofences (§3.7 + §8 #3 scope_device_id only)
create or replace function private.is_valid_geofence_vertices(p_vertices jsonb)
returns boolean
language sql
immutable
set search_path = ''
as $$
  select jsonb_typeof(p_vertices) = 'array'
    and jsonb_array_length(p_vertices) between 3 and 100
    and not exists (
      select 1
      from jsonb_array_elements(p_vertices) elem
      where jsonb_typeof(elem) <> 'object'
         or jsonb_typeof(elem -> 'lat') <> 'number'
         or jsonb_typeof(elem -> 'lng') <> 'number'
         or (elem ->> 'lat')::double precision not between -90 and 90
         or (elem ->> 'lng')::double precision not between -180 and 180
    );
$$;
revoke all on function private.is_valid_geofence_vertices(jsonb) from public, anon;
grant execute on function private.is_valid_geofence_vertices(jsonb) to authenticated;

create table public.geofences (
  id              uuid primary key default gen_random_uuid(),
  owner_user_id   uuid not null references public.profiles(id) on delete restrict,
  scope_device_id uuid references public.devices(id) on delete cascade,
  name            text not null check (char_length(btrim(name)) between 1 and 80),
  vertices        jsonb not null check (private.is_valid_geofence_vertices(vertices)),
  is_enabled      boolean not null default true,
  dwell_seconds   int not null default 0 check (dwell_seconds between 0 and 86400),
  created_at      timestamptz not null default now(),
  updated_at      timestamptz not null default now()
);
alter table public.geofences enable row level security;
create index idx_geofences_owner  on public.geofences (owner_user_id);
create index idx_geofences_scope  on public.geofences (scope_device_id) where scope_device_id is not null;
create index idx_geofences_active on public.geofences (id) where is_enabled = true;

create trigger trg_geofences_updated_at
  before update on public.geofences
  for each row execute function private.touch_updated_at();

-- 4. public.geofence_device_state (§3.8)
create table public.geofence_device_state (
  geofence_id       uuid not null references public.geofences(id) on delete cascade,
  device_id         uuid not null references public.devices(id)   on delete cascade,
  is_inside         boolean not null default false,
  dwell_started_at  timestamptz,
  last_crossed_at   timestamptz,
  last_recorded_at  timestamptz,
  last_evaluated_at timestamptz not null default now(),
  primary key (geofence_id, device_id)
);
alter table public.geofence_device_state enable row level security;
create index idx_gds_device_id on public.geofence_device_state (device_id);

create or replace function private.guard_geofence_device_state()
returns trigger
language plpgsql
set search_path = ''
as $$
begin
  if tg_op = 'UPDATE'
     and old.last_recorded_at is not null
     and new.last_recorded_at is not null
     and new.last_recorded_at < old.last_recorded_at then
    return old;
  end if;
  new.last_evaluated_at := now();
  return new;
end;
$$;
revoke all on function private.guard_geofence_device_state() from public, anon, authenticated;

create trigger trg_gds_guard
  before insert or update on public.geofence_device_state
  for each row execute function private.guard_geofence_device_state();

-- 5. public.geofence_events (§3.9 — deduped, no scalar acked_at)
create table public.geofence_events (
  id          uuid primary key default gen_random_uuid(),
  geofence_id uuid not null references public.geofences(id) on delete cascade,
  device_id   uuid not null references public.devices(id)   on delete cascade,
  transition  text not null check (transition in ('ENTER', 'EXIT', 'DWELL')),
  crossed_at  timestamptz not null,
  lat         double precision check (lat is null or lat between -90 and 90),
  lng         double precision check (lng is null or lng between -180 and 180),
  accuracy_m  real check (accuracy_m is null or (accuracy_m >= 0 and accuracy_m < 100000)),
  received_at timestamptz not null default now(),
  constraint chk_ge_coords_pair check ((lat is null) = (lng is null)),
  constraint uq_ge_dedupe unique (device_id, geofence_id, crossed_at, transition)
);
alter table public.geofence_events enable row level security;
create index idx_ge_device_crossed on public.geofence_events (device_id, crossed_at desc);
create index idx_ge_geofence_id    on public.geofence_events (geofence_id);
create index idx_ge_received_at    on public.geofence_events (received_at);

create or replace function private.stamp_ge_received_at()
returns trigger
language plpgsql
set search_path = ''
as $$
begin
  new.received_at := now();
  return new;
end;
$$;
revoke all on function private.stamp_ge_received_at() from public, anon, authenticated;

create trigger trg_ge_stamp_received_at
  before insert on public.geofence_events
  for each row execute function private.stamp_ge_received_at();

-- 6. public.media_sessions (§3.13 + §4 decision 4)
create table public.media_sessions (
  id               uuid primary key default gen_random_uuid(),
  device_id        uuid not null references public.devices(id) on delete cascade,
  controller_id    uuid references public.controller_installations(id) on delete set null,
  started_by       uuid references public.profiles(id) on delete set null,
  session_type     text not null check (session_type in ('VIDEO', 'AUDIO', 'SNAPSHOT')),
  status           text not null default 'NEGOTIATING'
                     check (status in ('NEGOTIATING', 'ACTIVE', 'FALLBACK_SNAPSHOT', 'ENDED', 'FAILED')),
  started_at       timestamptz not null default now(),
  last_seen_at     timestamptz not null default now(),
  lease_expires_at timestamptz not null default (now() + interval '15 seconds'),
  ended_at         timestamptz,
  end_reason       text check (end_reason is null or char_length(end_reason) <= 64),
  constraint chk_ms_time  check (ended_at is null or ended_at >= started_at),
  constraint chk_ms_state check ((status in ('ENDED', 'FAILED')) = (ended_at is not null))
);
alter table public.media_sessions enable row level security;
create index idx_ms_active_device on public.media_sessions (device_id, session_type)
  where status in ('NEGOTIATING', 'ACTIVE', 'FALLBACK_SNAPSHOT');
create index idx_ms_reaper        on public.media_sessions (lease_expires_at)
  where status in ('NEGOTIATING', 'ACTIVE', 'FALLBACK_SNAPSHOT');
create index idx_ms_started_by    on public.media_sessions (started_by);
create index idx_ms_controller_id on public.media_sessions (controller_id);

create or replace function public.start_media_session(
  p_device_id uuid,
  p_controller_id uuid,
  p_session_type text
)
returns jsonb
language plpgsql
security definer
set search_path = ''
as $$
declare
  v_uid uuid := (select auth.uid());
  v_active_count int := 0;
  v_sess public.media_sessions%rowtype;
begin
  if v_uid is null then
    raise exception 'UNAUTHENTICATED' using errcode = '42501';
  end if;
  if p_session_type not in ('VIDEO', 'AUDIO', 'SNAPSHOT') then
    return jsonb_build_object('ok', false, 'error_code', 'INVALID_SESSION_TYPE');
  end if;

  if not exists (
    select 1 from public.controller_installations ci
    where ci.id = p_controller_id and ci.user_id = v_uid and ci.revoked_at is null
  ) then
    raise exception 'CONTROLLER_NOT_FOUND_OR_REVOKED' using errcode = '42501';
  end if;

  perform 1 from public.devices d
  where d.id = p_device_id and d.enrolled_at is not null and d.revoked_at is null
  for update;
  if not found then
    return jsonb_build_object('ok', false, 'error_code', 'DEVICE_NOT_FOUND_OR_REVOKED');
  end if;

  if not private.is_owner() then
    if p_session_type in ('VIDEO', 'SNAPSHOT') and not private.has_device_perm(p_device_id, 'can_media_video') then
      raise exception 'FORBIDDEN_PERMISSION' using errcode = '42501';
    elsif p_session_type = 'AUDIO' and not private.has_device_perm(p_device_id, 'can_media_audio') then
      raise exception 'FORBIDDEN_PERMISSION' using errcode = '42501';
    end if;
  end if;

  if p_session_type = 'VIDEO' then
    select count(*) into v_active_count
    from public.media_sessions ms
    where ms.device_id = p_device_id
      and ms.session_type = 'VIDEO'
      and ms.status in ('NEGOTIATING', 'ACTIVE', 'FALLBACK_SNAPSHOT')
      and ms.lease_expires_at > now();
    if v_active_count >= 2 then
      return jsonb_build_object('ok', false, 'error_code', 'MEDIA_VIDEO_LIMIT_REACHED', 'max_viewers', 2);
    end if;
  elsif p_session_type = 'AUDIO' then
    select count(*) into v_active_count
    from public.media_sessions ms
    where ms.device_id = p_device_id
      and ms.session_type = 'AUDIO'
      and ms.status in ('NEGOTIATING', 'ACTIVE', 'FALLBACK_SNAPSHOT')
      and ms.lease_expires_at > now();
    if v_active_count >= 4 then
      return jsonb_build_object('ok', false, 'error_code', 'MEDIA_AUDIO_LIMIT_REACHED', 'max_viewers', 4);
    end if;
  end if;

  insert into public.media_sessions (
    device_id, controller_id, started_by, session_type, status, started_at, last_seen_at, lease_expires_at
  )
  values (
    p_device_id, p_controller_id, v_uid, p_session_type, 'NEGOTIATING', now(), now(), now() + interval '15 seconds'
  )
  returning * into v_sess;

  return jsonb_build_object(
    'ok', true,
    'session_id', v_sess.id,
    'device_id', v_sess.device_id,
    'session_type', v_sess.session_type,
    'status', v_sess.status,
    'lease_expires_at', v_sess.lease_expires_at
  );
end;
$$;
revoke all on function public.start_media_session(uuid, uuid, text) from public, anon;
grant execute on function public.start_media_session(uuid, uuid, text) to authenticated;

create or replace function public.end_media_session(
  p_session_id uuid,
  p_end_reason text default 'explicit_close'
)
returns jsonb
language plpgsql
security definer
set search_path = ''
as $$
declare
  v_uid uuid := (select auth.uid());
  v_tracker_id uuid := private.current_tracker_device_id();
  v_sess public.media_sessions%rowtype;
begin
  if v_uid is null then
    raise exception 'UNAUTHENTICATED' using errcode = '42501';
  end if;

  select * into v_sess from public.media_sessions where id = p_session_id for update;
  if not found then
    return jsonb_build_object('ok', false, 'error_code', 'SESSION_NOT_FOUND');
  end if;

  if not (private.is_owner() or v_sess.started_by = v_uid or (v_tracker_id is not null and v_sess.device_id = v_tracker_id)) then
    raise exception 'FORBIDDEN' using errcode = '42501';
  end if;

  if v_sess.status in ('ENDED', 'FAILED') then
    return jsonb_build_object('ok', true, 'session_id', v_sess.id, 'already_ended', true);
  end if;

  update public.media_sessions
  set status = 'ENDED',
      ended_at = now(),
      last_seen_at = now(),
      end_reason = left(coalesce(p_end_reason, 'explicit_close'), 64)
  where id = v_sess.id;

  return jsonb_build_object('ok', true, 'session_id', v_sess.id, 'status', 'ENDED');
end;
$$;
revoke all on function public.end_media_session(uuid, text) from public, anon;
grant execute on function public.end_media_session(uuid, text) to authenticated;

-- 7. public.app_releases (§3.14)
create table public.app_releases (
  id                  uuid primary key default gen_random_uuid(),
  app_id              text not null check (app_id in ('tracker', 'controller')),
  version_code        int not null check (version_code > 0),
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
alter table public.app_releases enable row level security;

-- 8. public.device_update_status (§3.15 — tracker-only)
create table public.device_update_status (
  device_id              uuid not null references public.devices(id) on delete cascade,
  app_id                 text not null default 'tracker' check (app_id = 'tracker'),
  installed_version_code int check (installed_version_code is null or installed_version_code > 0),
  target_release_id      uuid references public.app_releases(id) on delete set null,
  status                 text not null check (status in ('pending', 'downloading', 'verified', 'installed', 'failed')),
  error_detail           text check (error_detail is null or char_length(error_detail) <= 512),
  updated_at             timestamptz not null default now(),
  primary key (device_id, app_id)
);
alter table public.device_update_status enable row level security;
create index idx_dus_target_release on public.device_update_status (target_release_id) where target_release_id is not null;

create or replace function private.guard_tracker_release_fk()
returns trigger
language plpgsql
set search_path = ''
as $$
begin
  if new.target_release_id is not null and not exists (
    select 1 from public.app_releases r
    where r.id = new.target_release_id and r.app_id = 'tracker'
  ) then
    raise exception 'INVALID_TRACKER_RELEASE' using errcode = '22000';
  end if;
  new.updated_at := now();
  return new;
end;
$$;
revoke all on function private.guard_tracker_release_fk() from public, anon, authenticated;

create trigger trg_dus_guard_release
  before insert or update on public.device_update_status
  for each row execute function private.guard_tracker_release_fk();

-- 9. Add controller_installations.target_release_id FK (deferred from Migration 2)
alter table public.controller_installations
  add column target_release_id uuid references public.app_releases(id) on delete set null;

create index idx_ci_target_release on public.controller_installations (target_release_id)
  where target_release_id is not null;

create or replace function private.guard_controller_release_fk()
returns trigger
language plpgsql
set search_path = ''
as $$
begin
  if new.target_release_id is not null and not exists (
    select 1 from public.app_releases r
    where r.id = new.target_release_id and r.app_id = 'controller'
  ) then
    raise exception 'INVALID_CONTROLLER_RELEASE' using errcode = '22000';
  end if;
  return new;
end;
$$;
revoke all on function private.guard_controller_release_fk() from public, anon, authenticated;

create trigger trg_ci_guard_release
  before insert or update of target_release_id on public.controller_installations
  for each row execute function private.guard_controller_release_fk();

-- 10. Private Storage bucket for ephemeral transfers (45_000_000 bytes decimal cap, §8 #10)
insert into storage.buckets (id, name, public, file_size_limit)
values ('ephemeral-transfers', 'ephemeral-transfers', false, 45000000)
on conflict (id) do update
set public = false,
    file_size_limit = 45000000;

-- Service-role-only helper so create-ephemeral-transfer-url checks total bucket bytes
-- without exposing the storage schema to PostgREST.
create or replace function public.get_ephemeral_bucket_bytes()
returns bigint
language sql
stable
security definer
set search_path = ''
as $$
  select coalesce(sum(coalesce((metadata ->> 'size')::bigint, 0)), 0)::bigint
  from storage.objects
  where bucket_id = 'ephemeral-transfers';
$$;
revoke all on function public.get_ephemeral_bucket_bytes() from public, anon, authenticated;
grant execute on function public.get_ephemeral_bucket_bytes() to service_role;
