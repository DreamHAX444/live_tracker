-- Phase 2b — Migration 2: Core identity, devices, permissions, controllers, enrollment
-- Authoritative: docs/gemini-phase2-verification.md §1 (§3.2–3.4, §3.12), §2, §8
-- DO NOT alter Migration 1 (202612200001_extensions_and_private_helpers.sql).
-- Note: controller_installations.target_release_id FK is added in Migration 4
-- after public.app_releases is created.

-- Allow authenticated callers to resolve explicitly granted helper functions in private.
-- No table privileges, no CREATE privilege, and private is NOT exposed by PostgREST.
grant usage on schema private to authenticated;

-- Reusable updated_at server-stamp trigger
create or replace function private.touch_updated_at()
returns trigger
language plpgsql
set search_path = ''
as $$
begin
  new.updated_at := now();
  return new;
end;
$$;
revoke all on function private.touch_updated_at() from public, anon, authenticated;

-- 1. public.profiles (§3.2 + §8 #4)
create table public.profiles (
  id                             uuid primary key references auth.users(id) on delete cascade,
  email                          text,
  display_name                   text check (display_name is null or char_length(btrim(display_name)) between 1 and 80),
  role                           text not null default 'user' check (role in ('owner', 'user')),
  owner_geofence_ack_watermark   timestamptz,
  created_at                     timestamptz not null default now(),
  updated_at                     timestamptz not null default now()
);
alter table public.profiles enable row level security;
create index idx_profiles_role on public.profiles (role);

create trigger trg_profiles_updated_at
  before update on public.profiles
  for each row execute function private.touch_updated_at();

-- Block client role edits (belt-and-suspenders alongside column-level grants in Migration 5)
create or replace function private.guard_profile_role()
returns trigger
language plpgsql
set search_path = ''
as $$
begin
  if new.role is distinct from old.role and current_user in ('anon', 'authenticated') then
    raise exception 'ROLE_IMMUTABLE' using errcode = '42501';
  end if;
  return new;
end;
$$;
revoke all on function private.guard_profile_role() from public, anon, authenticated;

create trigger trg_profiles_guard_role
  before update on public.profiles
  for each row execute function private.guard_profile_role();

-- Auto-create profile row ONLY for non-anonymous auth.users.
-- Never reads role from user_metadata; always defaults to 'user'.
create or replace function private.handle_new_auth_user()
returns trigger
language plpgsql
security definer
set search_path = ''
as $$
declare
  v_name text;
begin
  if coalesce(new.is_anonymous, false) is true then
    return new;
  end if;

  v_name := nullif(btrim(coalesce(new.raw_user_meta_data ->> 'full_name', new.raw_user_meta_data ->> 'name', '')), '');
  if v_name is not null then
    v_name := left(v_name, 80);
  end if;

  insert into public.profiles (id, email, display_name, role)
  values (new.id, new.email, v_name, 'user')
  on conflict (id) do nothing;

  return new;
end;
$$;
revoke all on function private.handle_new_auth_user() from public, anon, authenticated;

drop trigger if exists on_auth_user_created on auth.users;
create trigger on_auth_user_created
  after insert on auth.users
  for each row execute function private.handle_new_auth_user();

-- 2. public.devices (§3.3 + §8 #2 separate state_seq vs command_seq)
create table public.devices (
  id                      uuid primary key default gen_random_uuid(),
  owner_user_id           uuid not null references public.profiles(id) on delete restrict,
  auth_user_id            uuid unique references auth.users(id) on delete set null,
  label                   text not null check (char_length(btrim(label)) between 1 and 80),
  manufacturer            text check (manufacturer is null or char_length(manufacturer) <= 64),
  model                   text check (model is null or char_length(model) <= 64),
  os_version              text check (os_version is null or char_length(os_version) <= 32),
  app_version_code        int check (app_version_code is null or app_version_code > 0),
  power_state             text not null default 'SLEEP_STANDBY'
                            check (power_state in ('SLEEP_STANDBY', 'AWAKE_LIVE', 'MEDIA_ACTIVE')),
  state_seq               bigint not null default 0 check (state_seq >= 0),
  command_seq             bigint not null default 0 check (command_seq >= 0),
  last_bearer             text check (last_bearer in ('WIFI', '5G', '4G', '3G', '2G')),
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
alter table public.devices enable row level security;
create index idx_devices_owner  on public.devices (owner_user_id);
create index idx_devices_active on public.devices (id) where enrolled_at is not null and revoked_at is null;

-- 3. public.user_device_permissions (§3.4)
create table public.user_device_permissions (
  user_id                uuid not null references public.profiles(id) on delete cascade,
  device_id              uuid not null references public.devices(id)  on delete cascade,
  can_view_live          boolean not null default false,
  can_view_trail         boolean not null default false,
  can_media_video        boolean not null default false,
  can_media_audio        boolean not null default false,
  can_files              boolean not null default false,
  can_commands           boolean not null default false,
  can_geofences          boolean not null default false,
  geofence_ack_watermark timestamptz not null default now(),
  granted_by             uuid references public.profiles(id) on delete set null,
  created_at             timestamptz not null default now(),
  updated_at             timestamptz not null default now(),
  primary key (user_id, device_id)
);
alter table public.user_device_permissions enable row level security;
create index idx_udp_device_id on public.user_device_permissions (device_id);

create trigger trg_udp_updated_at
  before update on public.user_device_permissions
  for each row execute function private.touch_updated_at();

-- 4. public.controller_installations (§3.12 — target_release_id FK added in Migration 4)
create table public.controller_installations (
  id                   uuid primary key default gen_random_uuid(),
  user_id              uuid not null references public.profiles(id) on delete cascade,
  device_model         text check (device_model is null or char_length(device_model) <= 64),
  os_version           text check (os_version is null or char_length(os_version) <= 32),
  app_version_code     int check (app_version_code is null or app_version_code > 0),
  fcm_token            text unique check (fcm_token is null or char_length(fcm_token) between 20 and 4096),
  fcm_token_is_active  boolean not null default false,
  fcm_token_updated_at timestamptz,
  last_seen_at         timestamptz not null default now(),
  revoked_at           timestamptz,
  revoked_by           uuid references public.profiles(id) on delete set null,
  created_at           timestamptz not null default now()
);
alter table public.controller_installations enable row level security;
create index idx_ci_user_id    on public.controller_installations (user_id);
create index idx_ci_active_fcm on public.controller_installations (user_id)
  where revoked_at is null and fcm_token_is_active = true;

-- 5. Security-definer helper functions in private schema
-- is_owner(): requires profiles.role = 'owner' AND auth.users.is_anonymous IS FALSE
create or replace function private.is_owner()
returns boolean
language sql
stable
security definer
set search_path = ''
as $$
  select coalesce((
    select (p.role = 'owner' and coalesce(u.is_anonymous, true) is false)
    from public.profiles p
    join auth.users u on u.id = p.id
    where p.id = (select auth.uid())
  ), false);
$$;
revoke all on function private.is_owner() from public, anon;
grant execute on function private.is_owner() to authenticated;

-- has_device_perm(): CASE allowlist, fail-closed false on unknown permission name
create or replace function private.has_device_perm(p_device_id uuid, p_perm text)
returns boolean
language sql
stable
security definer
set search_path = ''
as $$
  select case p_perm
    when 'can_view_live'   then coalesce((select udp.can_view_live   from public.user_device_permissions udp where udp.user_id = (select auth.uid()) and udp.device_id = p_device_id), false)
    when 'can_view_trail'  then coalesce((select udp.can_view_trail  from public.user_device_permissions udp where udp.user_id = (select auth.uid()) and udp.device_id = p_device_id), false)
    when 'can_media_video' then coalesce((select udp.can_media_video from public.user_device_permissions udp where udp.user_id = (select auth.uid()) and udp.device_id = p_device_id), false)
    when 'can_media_audio' then coalesce((select udp.can_media_audio from public.user_device_permissions udp where udp.user_id = (select auth.uid()) and udp.device_id = p_device_id), false)
    when 'can_files'       then coalesce((select udp.can_files       from public.user_device_permissions udp where udp.user_id = (select auth.uid()) and udp.device_id = p_device_id), false)
    when 'can_commands'    then coalesce((select udp.can_commands    from public.user_device_permissions udp where udp.user_id = (select auth.uid()) and udp.device_id = p_device_id), false)
    when 'can_geofences'   then coalesce((select udp.can_geofences   from public.user_device_permissions udp where udp.user_id = (select auth.uid()) and udp.device_id = p_device_id), false)
    else false
  end;
$$;
revoke all on function private.has_device_perm(uuid, text) from public, anon;
grant execute on function private.has_device_perm(uuid, text) to authenticated;

-- current_tracker_device_id(): enrolled_at NOT NULL AND revoked_at IS NULL AND is_anonymous IS TRUE
create or replace function private.current_tracker_device_id()
returns uuid
language sql
stable
security definer
set search_path = ''
as $$
  select d.id
  from public.devices d
  join auth.users u on u.id = d.auth_user_id
  where d.auth_user_id = (select auth.uid())
    and d.enrolled_at is not null
    and d.revoked_at is null
    and coalesce(u.is_anonymous, false) is true
  limit 1;
$$;
revoke all on function private.current_tracker_device_id() from public, anon;
grant execute on function private.current_tracker_device_id() to authenticated;

-- 6. 17th & 18th tables: enrollment_windows & enrollment_requests (§2)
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
alter table public.enrollment_windows enable row level security;
create unique index idx_ew_single_open on public.enrollment_windows ((true)) where closed_at is null;

create table public.enrollment_requests (
  id               uuid primary key default gen_random_uuid(),
  window_id        uuid not null references public.enrollment_windows(id) on delete cascade,
  auth_user_id     uuid not null unique references auth.users(id) on delete cascade,
  pubkey_sha256    text not null check (pubkey_sha256 ~ '^[0-9a-f]{64}$'),
  manufacturer     text check (manufacturer is null or char_length(manufacturer) <= 64),
  model            text check (model is null or char_length(model) <= 64),
  os_version       text check (os_version is null or char_length(os_version) <= 32),
  app_version_code int check (app_version_code is null or app_version_code > 0),
  status           text not null default 'PENDING'
                     check (status in ('PENDING', 'APPROVED', 'REJECTED', 'EXPIRED')),
  device_id        uuid references public.devices(id) on delete set null,
  created_at       timestamptz not null default now(),
  resolved_at      timestamptz,
  resolved_by      uuid references public.profiles(id) on delete set null,
  constraint chk_er_resolved check ((status = 'PENDING') = (resolved_at is null))
);
alter table public.enrollment_requests enable row level security;
create index idx_er_window_status on public.enrollment_requests (window_id, status);

-- 7. Enrollment RPCs (SECURITY DEFINER, SET search_path = '')

create or replace function public.open_enrollment_window(
  p_duration_seconds int default 600,
  p_max_devices smallint default 1
)
returns jsonb
language plpgsql
security definer
set search_path = ''
as $$
declare
  v_uid uuid := (select auth.uid());
  v_window public.enrollment_windows%rowtype;
begin
  if v_uid is null then
    raise exception 'UNAUTHENTICATED' using errcode = '42501';
  end if;
  if not private.is_owner() then
    raise exception 'FORBIDDEN_OWNER_ONLY' using errcode = '42501';
  end if;
  if p_duration_seconds is null or p_duration_seconds not between 60 and 600 then
    return jsonb_build_object('ok', false, 'error_code', 'INVALID_DURATION');
  end if;
  if p_max_devices is null or p_max_devices not between 1 and 10 then
    return jsonb_build_object('ok', false, 'error_code', 'INVALID_MAX_DEVICES');
  end if;

  update public.enrollment_requests er
  set status = 'EXPIRED', resolved_at = now(), resolved_by = v_uid
  from public.enrollment_windows ew
  where er.window_id = ew.id
    and ew.closed_at is null
    and er.status = 'PENDING';

  update public.enrollment_windows
  set closed_at = now()
  where closed_at is null;

  insert into public.enrollment_windows (opened_by, opened_at, expires_at, max_devices)
  values (v_uid, now(), now() + make_interval(secs => p_duration_seconds), p_max_devices)
  returning * into v_window;

  return jsonb_build_object(
    'ok', true,
    'window_id', v_window.id,
    'opened_at', v_window.opened_at,
    'expires_at', v_window.expires_at,
    'max_devices', v_window.max_devices
  );
end;
$$;
revoke all on function public.open_enrollment_window(int, smallint) from public, anon;
grant execute on function public.open_enrollment_window(int, smallint) to authenticated;

create or replace function public.close_enrollment_window(p_window_id uuid)
returns jsonb
language plpgsql
security definer
set search_path = ''
as $$
declare
  v_uid uuid := (select auth.uid());
  v_expired int := 0;
  v_closed boolean := false;
begin
  if v_uid is null then
    raise exception 'UNAUTHENTICATED' using errcode = '42501';
  end if;
  if not private.is_owner() then
    raise exception 'FORBIDDEN_OWNER_ONLY' using errcode = '42501';
  end if;

  update public.enrollment_windows
  set closed_at = now()
  where id = p_window_id
    and closed_at is null;
  v_closed := found;

  update public.enrollment_requests
  set status = 'EXPIRED', resolved_at = now(), resolved_by = v_uid
  where window_id = p_window_id
    and status = 'PENDING';
  get diagnostics v_expired = row_count;

  return jsonb_build_object(
    'ok', true,
    'window_id', p_window_id,
    'closed', v_closed,
    'expired_requests', v_expired
  );
end;
$$;
revoke all on function public.close_enrollment_window(uuid) from public, anon;
grant execute on function public.close_enrollment_window(uuid) to authenticated;

create or replace function public.request_device_enrollment(
  p_pubkey_sha256 text,
  p_manufacturer text,
  p_model text,
  p_os_version text,
  p_app_version_code int
)
returns jsonb
language plpgsql
security definer
set search_path = ''
as $$
declare
  v_uid uuid := (select auth.uid());
  v_is_anon boolean := false;
  v_existing_device_id uuid;
  v_window public.enrollment_windows%rowtype;
  v_pending_count int;
  v_req public.enrollment_requests%rowtype;
  v_hash text := lower(btrim(coalesce(p_pubkey_sha256, '')));
begin
  if v_uid is null then
    raise exception 'UNAUTHENTICATED' using errcode = '42501';
  end if;

  select coalesce(u.is_anonymous, false)
  into v_is_anon
  from auth.users u
  where u.id = v_uid;

  if v_is_anon is not true then
    return jsonb_build_object('ok', false, 'error_code', 'NOT_ANONYMOUS_TRACKER');
  end if;

  if v_hash !~ '^[0-9a-f]{64}$' then
    return jsonb_build_object('ok', false, 'error_code', 'INVALID_PUBKEY_HASH');
  end if;

  if p_app_version_code is not null and p_app_version_code <= 0 then
    return jsonb_build_object('ok', false, 'error_code', 'INVALID_VERSION_CODE');
  end if;

  select d.id into v_existing_device_id
  from public.devices d
  where d.auth_user_id = v_uid
    and d.enrolled_at is not null
    and d.revoked_at is null
  limit 1;

  if v_existing_device_id is not null then
    return jsonb_build_object('ok', true, 'status', 'ALREADY_ENROLLED', 'device_id', v_existing_device_id);
  end if;

  select * into v_window
  from public.enrollment_windows ew
  where ew.closed_at is null
    and ew.expires_at > now()
    and ew.approved_count < ew.max_devices
  limit 1
  for update;

  if not found then
    return jsonb_build_object('ok', false, 'error_code', 'ENROLLMENT_WINDOW_CLOSED');
  end if;

  select count(*) into v_pending_count
  from public.enrollment_requests er
  where er.window_id = v_window.id
    and er.status = 'PENDING'
    and er.auth_user_id <> v_uid;

  if v_pending_count >= 10 then
    return jsonb_build_object('ok', false, 'error_code', 'ENROLLMENT_QUEUE_FULL');
  end if;

  insert into public.enrollment_requests (
    window_id, auth_user_id, pubkey_sha256, manufacturer, model, os_version, app_version_code, status, device_id, resolved_at, resolved_by
  )
  values (
    v_window.id, v_uid, v_hash,
    left(p_manufacturer, 64), left(p_model, 64), left(p_os_version, 32), p_app_version_code,
    'PENDING', null, null, null
  )
  on conflict (auth_user_id) do update
  set window_id        = excluded.window_id,
      pubkey_sha256    = excluded.pubkey_sha256,
      manufacturer     = excluded.manufacturer,
      model            = excluded.model,
      os_version       = excluded.os_version,
      app_version_code = excluded.app_version_code,
      status           = 'PENDING',
      device_id        = null,
      resolved_at      = null,
      resolved_by      = null
  returning * into v_req;

  return jsonb_build_object(
    'ok', true,
    'request_id', v_req.id,
    'status', v_req.status,
    'short_code', upper(left(v_req.pubkey_sha256, 8)),
    'expires_at', v_window.expires_at
  );
end;
$$;
revoke all on function public.request_device_enrollment(text, text, text, text, int) from public, anon;
grant execute on function public.request_device_enrollment(text, text, text, text, int) to authenticated;

create or replace function public.get_my_enrollment_status()
returns jsonb
language plpgsql
stable
security definer
set search_path = ''
as $$
declare
  v_uid uuid := (select auth.uid());
  v_req public.enrollment_requests%rowtype;
begin
  if v_uid is null then
    raise exception 'UNAUTHENTICATED' using errcode = '42501';
  end if;

  select * into v_req
  from public.enrollment_requests er
  where er.auth_user_id = v_uid
  limit 1;

  if not found then
    return jsonb_build_object('ok', true, 'status', 'NOT_REQUESTED', 'device_id', null, 'short_code', null);
  end if;

  return jsonb_build_object(
    'ok', true,
    'status', v_req.status,
    'device_id', v_req.device_id,
    'short_code', upper(left(v_req.pubkey_sha256, 8))
  );
end;
$$;
revoke all on function public.get_my_enrollment_status() from public, anon;
grant execute on function public.get_my_enrollment_status() to authenticated;

create or replace function public.approve_enrollment_request(
  p_request_id uuid,
  p_label text,
  p_rebind_device_id uuid default null
)
returns jsonb
language plpgsql
security definer
set search_path = ''
as $$
declare
  v_uid uuid := (select auth.uid());
  v_req public.enrollment_requests%rowtype;
  v_window public.enrollment_windows%rowtype;
  v_is_anon boolean := false;
  v_device_id uuid;
  v_label text := btrim(coalesce(p_label, ''));
  v_new_count smallint;
begin
  if v_uid is null then
    raise exception 'UNAUTHENTICATED' using errcode = '42501';
  end if;
  if not private.is_owner() then
    raise exception 'FORBIDDEN_OWNER_ONLY' using errcode = '42501';
  end if;
  if char_length(v_label) not between 1 and 80 then
    return jsonb_build_object('ok', false, 'error_code', 'INVALID_LABEL');
  end if;

  select * into v_req
  from public.enrollment_requests
  where id = p_request_id
  for update;

  if not found or v_req.status <> 'PENDING' then
    return jsonb_build_object('ok', false, 'error_code', 'REQUEST_NOT_PENDING');
  end if;

  select * into v_window
  from public.enrollment_windows
  where id = v_req.window_id
  for update;

  if not found or v_window.closed_at is not null or v_window.expires_at <= now() then
    return jsonb_build_object('ok', false, 'error_code', 'ENROLLMENT_WINDOW_CLOSED');
  end if;
  if v_window.approved_count >= v_window.max_devices then
    return jsonb_build_object('ok', false, 'error_code', 'WINDOW_CAPACITY_REACHED');
  end if;

  select coalesce(u.is_anonymous, false) into v_is_anon
  from auth.users u
  where u.id = v_req.auth_user_id;

  if v_is_anon is not true then
    return jsonb_build_object('ok', false, 'error_code', 'TARGET_NOT_ANONYMOUS');
  end if;

  if p_rebind_device_id is null then
    insert into public.devices (
      owner_user_id, auth_user_id, label, manufacturer, model, os_version, app_version_code, enrolled_at, enrolled_by
    )
    values (
      v_uid, v_req.auth_user_id, v_label, v_req.manufacturer, v_req.model, v_req.os_version, v_req.app_version_code, now(), v_uid
    )
    returning id into v_device_id;
  else
    update public.devices
    set auth_user_id     = v_req.auth_user_id,
        label            = v_label,
        manufacturer     = coalesce(v_req.manufacturer, manufacturer),
        model            = coalesce(v_req.model, model),
        os_version       = coalesce(v_req.os_version, os_version),
        app_version_code = coalesce(v_req.app_version_code, app_version_code),
        revoked_at       = null,
        enrolled_at      = now(),
        enrolled_by      = v_uid
    where id = p_rebind_device_id
      and owner_user_id = v_uid
    returning id into v_device_id;

    if v_device_id is null then
      return jsonb_build_object('ok', false, 'error_code', 'DEVICE_NOT_FOUND');
    end if;
  end if;

  update public.enrollment_requests
  set status = 'APPROVED',
      device_id = v_device_id,
      resolved_at = now(),
      resolved_by = v_uid
  where id = v_req.id;

  v_new_count := v_window.approved_count + 1;
  update public.enrollment_windows
  set approved_count = v_new_count,
      closed_at = case when v_new_count >= v_window.max_devices then now() else closed_at end
  where id = v_window.id;

  if v_new_count >= v_window.max_devices then
    update public.enrollment_requests
    set status = 'EXPIRED', resolved_at = now(), resolved_by = v_uid
    where window_id = v_window.id
      and status = 'PENDING';
  end if;

  return jsonb_build_object(
    'ok', true,
    'device_id', v_device_id,
    'window_closed', (v_new_count >= v_window.max_devices)
  );
end;
$$;
revoke all on function public.approve_enrollment_request(uuid, text, uuid) from public, anon;
grant execute on function public.approve_enrollment_request(uuid, text, uuid) to authenticated;

create or replace function public.reject_enrollment_request(p_request_id uuid)
returns jsonb
language plpgsql
security definer
set search_path = ''
as $$
declare
  v_uid uuid := (select auth.uid());
begin
  if v_uid is null then
    raise exception 'UNAUTHENTICATED' using errcode = '42501';
  end if;
  if not private.is_owner() then
    raise exception 'FORBIDDEN_OWNER_ONLY' using errcode = '42501';
  end if;

  update public.enrollment_requests
  set status = 'REJECTED', resolved_at = now(), resolved_by = v_uid
  where id = p_request_id
    and status = 'PENDING';

  if not found then
    return jsonb_build_object('ok', false, 'error_code', 'REQUEST_NOT_PENDING');
  end if;

  return jsonb_build_object('ok', true, 'request_id', p_request_id, 'status', 'REJECTED');
end;
$$;
revoke all on function public.reject_enrollment_request(uuid) from public, anon;
grant execute on function public.reject_enrollment_request(uuid) to authenticated;
