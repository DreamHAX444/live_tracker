-- Phase 2b — Migration 3: viewer_leases hardening + RPCs, device_commands, push tokens, health snapshots
-- Authoritative: docs/gemini-phase2-verification.md §1 (§3.1, §3.5, §3.10–3.11), §3.1–3.2, §8
-- DO NOT alter Migration 1's viewer_leases columns or composite PK.

-- 1. viewer_leases additive FKs, CHECKs, and partial indexes (§3.1)
alter table public.viewer_leases
  add constraint fk_vl_controller foreign key (controller_id) references public.controller_installations(id) on delete cascade,
  add constraint fk_vl_device     foreign key (device_id)     references public.devices(id)                  on delete cascade,
  add constraint fk_vl_user       foreign key (user_id)       references public.profiles(id)                 on delete cascade,
  add constraint chk_vl_type      check (lease_type in ('live', 'media_video', 'media_audio')),
  add constraint chk_vl_seq       check (seq >= 0),
  add constraint chk_vl_expiry    check (lease_expires_at >= acquired_at);

create index idx_vl_active_device on public.viewer_leases (device_id, lease_expires_at) where closed_at is null;
create index idx_vl_reaper        on public.viewer_leases (lease_expires_at)            where closed_at is null;
create index idx_vl_user_id       on public.viewer_leases (user_id);

-- 2. viewer_leases RPCs (§3.1–3.2, §8 #11)
create or replace function public.acquire_or_renew_lease(
  p_controller_id uuid,
  p_device_id uuid,
  p_lease_type text default 'live'
)
returns jsonb
language plpgsql
security definer
set search_path = ''
as $$
declare
  v_uid uuid := (select auth.uid());
  v_is_anon boolean := true;
  v_ttl interval;
  v_renew_secs int;
  v_device public.devices%rowtype;
  v_was_awake boolean := false;
  v_active_other int := 0;
  v_active_count int := 0;
  v_lease public.viewer_leases%rowtype;
  v_woke boolean := false;
  v_now timestamptz := now();
begin
  if v_uid is null then
    raise exception 'UNAUTHENTICATED' using errcode = '42501';
  end if;

  select coalesce(u.is_anonymous, true) into v_is_anon
  from auth.users u where u.id = v_uid;
  if v_is_anon is true then
    raise exception 'UNAUTHENTICATED' using errcode = '42501';
  end if;

  if p_lease_type = 'live' then
    v_ttl := interval '60 seconds';
    v_renew_secs := 20;
  elsif p_lease_type in ('media_video', 'media_audio') then
    v_ttl := interval '15 seconds';
    v_renew_secs := 5;
  else
    return jsonb_build_object('ok', false, 'error_code', 'INVALID_LEASE_TYPE');
  end if;

  if not exists (
    select 1 from public.controller_installations ci
    where ci.id = p_controller_id
      and ci.user_id = v_uid
      and ci.revoked_at is null
  ) then
    raise exception 'CONTROLLER_NOT_FOUND_OR_REVOKED' using errcode = '42501';
  end if;

  select * into v_device
  from public.devices d
  where d.id = p_device_id
    and d.enrolled_at is not null
    and d.revoked_at is null
  for update;

  if not found then
    return jsonb_build_object('ok', false, 'error_code', 'DEVICE_NOT_FOUND_OR_REVOKED');
  end if;

  if not private.is_owner() then
    if p_lease_type = 'live' and not private.has_device_perm(p_device_id, 'can_view_live') then
      raise exception 'FORBIDDEN_PERMISSION' using errcode = '42501';
    elsif p_lease_type = 'media_video' and not private.has_device_perm(p_device_id, 'can_media_video') then
      raise exception 'FORBIDDEN_PERMISSION' using errcode = '42501';
    elsif p_lease_type = 'media_audio' and not private.has_device_perm(p_device_id, 'can_media_audio') then
      raise exception 'FORBIDDEN_PERMISSION' using errcode = '42501';
    end if;
  end if;

  -- Check concurrent media caps (max 2 video / 4 audio)
  if p_lease_type = 'media_video' then
    select count(distinct vl.controller_id) into v_active_other
    from public.viewer_leases vl
    where vl.device_id = p_device_id
      and vl.lease_type = 'media_video'
      and vl.controller_id <> p_controller_id
      and vl.closed_at is null
      and vl.lease_expires_at > v_now;
    if v_active_other >= 2 then
      return jsonb_build_object('ok', false, 'error_code', 'MEDIA_VIDEO_LIMIT_REACHED', 'max_viewers', 2);
    end if;
  elsif p_lease_type = 'media_audio' then
    select count(distinct vl.controller_id) into v_active_other
    from public.viewer_leases vl
    where vl.device_id = p_device_id
      and vl.lease_type = 'media_audio'
      and vl.controller_id <> p_controller_id
      and vl.closed_at is null
      and vl.lease_expires_at > v_now;
    if v_active_other >= 4 then
      return jsonb_build_object('ok', false, 'error_code', 'MEDIA_AUDIO_LIMIT_REACHED', 'max_viewers', 4);
    end if;
  end if;

  select exists (
    select 1 from public.viewer_leases vl
    where vl.device_id = p_device_id
      and vl.closed_at is null
      and vl.lease_expires_at > v_now
  ) into v_was_awake;

  insert into public.viewer_leases (
    controller_id, device_id, user_id, lease_type, seq, acquired_at, last_seen_at, lease_expires_at, closed_at
  )
  values (
    p_controller_id, p_device_id, v_uid, p_lease_type, 1, v_now, v_now, v_now + v_ttl, null
  )
  on conflict (controller_id, device_id, lease_type) do update
  set user_id          = v_uid,
      seq              = public.viewer_leases.seq + 1,
      acquired_at      = case
                           when public.viewer_leases.closed_at is null
                            and public.viewer_leases.lease_expires_at > v_now
                           then public.viewer_leases.acquired_at
                           else v_now
                         end,
      last_seen_at     = v_now,
      lease_expires_at = v_now + v_ttl,
      closed_at        = null
  returning * into v_lease;

  if not v_was_awake then
    v_woke := true;
    update public.devices
    set state_seq = state_seq + 1
    where id = p_device_id
    returning state_seq into v_device.state_seq;
  end if;

  select count(*) into v_active_count
  from public.viewer_leases vl
  where vl.device_id = p_device_id
    and vl.closed_at is null
    and vl.lease_expires_at > v_now;

  return jsonb_build_object(
    'ok', true,
    'controller_id', v_lease.controller_id,
    'device_id', v_lease.device_id,
    'lease_type', v_lease.lease_type,
    'seq', v_lease.seq,
    'acquired_at', v_lease.acquired_at,
    'last_seen_at', v_lease.last_seen_at,
    'lease_expires_at', v_lease.lease_expires_at,
    'server_now', v_now,
    'renew_after_seconds', v_renew_secs,
    'device_awake', true,
    'woke_device', v_woke,
    'device_state_seq', v_device.state_seq,
    'active_lease_count', v_active_count
  );
end;
$$;
revoke all on function public.acquire_or_renew_lease(uuid, uuid, text) from public, anon;
grant execute on function public.acquire_or_renew_lease(uuid, uuid, text) to authenticated;

create or replace function public.release_lease(
  p_controller_id uuid,
  p_device_id uuid,
  p_lease_type text default 'live',
  p_expected_seq bigint default null
)
returns jsonb
language plpgsql
security definer
set search_path = ''
as $$
declare
  v_uid uuid := (select auth.uid());
  v_is_owner boolean := false;
  v_now timestamptz := now();
  v_existing public.viewer_leases%rowtype;
  v_released boolean := false;
  v_reason text := 'ALREADY_CLOSED_OR_REAPED';
  v_closed_at timestamptz := null;
  v_active_count int := 0;
  v_still_awake boolean := false;
  v_state_seq bigint := 0;
begin
  if v_uid is null then
    raise exception 'UNAUTHENTICATED' using errcode = '42501';
  end if;

  if p_lease_type not in ('live', 'media_video', 'media_audio') then
    return jsonb_build_object('ok', false, 'error_code', 'INVALID_LEASE_TYPE');
  end if;

  v_is_owner := private.is_owner();
  if not v_is_owner and not exists (
    select 1 from public.controller_installations ci
    where ci.id = p_controller_id and ci.user_id = v_uid
  ) then
    raise exception 'FORBIDDEN' using errcode = '42501';
  end if;

  select state_seq into v_state_seq
  from public.devices
  where id = p_device_id
  for update;

  select * into v_existing
  from public.viewer_leases vl
  where vl.controller_id = p_controller_id
    and vl.device_id = p_device_id
    and vl.lease_type = p_lease_type
  for update;

  if found and v_existing.closed_at is null then
    if p_expected_seq is not null and v_existing.seq > p_expected_seq then
      v_released := false;
      v_reason := 'SUPERSEDED_BY_NEWER_SEQ';
    else
      update public.viewer_leases
      set closed_at = v_now,
          last_seen_at = v_now,
          seq = seq + 1
      where controller_id = p_controller_id
        and device_id = p_device_id
        and lease_type = p_lease_type;
      v_released := true;
      v_reason := 'RELEASED';
      v_closed_at := v_now;
    end if;
  end if;

  select count(*) into v_active_count
  from public.viewer_leases vl
  where vl.device_id = p_device_id
    and vl.closed_at is null
    and vl.lease_expires_at > v_now;

  v_still_awake := v_active_count > 0;

  if v_released and not v_still_awake and v_state_seq is not null then
    update public.devices
    set state_seq = state_seq + 1
    where id = p_device_id
    returning state_seq into v_state_seq;
  end if;

  return jsonb_build_object(
    'ok', true,
    'released', v_released,
    'reason', v_reason,
    'device_id', p_device_id,
    'lease_type', p_lease_type,
    'closed_at', v_closed_at,
    'device_still_awake', v_still_awake,
    'active_lease_count', v_active_count,
    'device_state_seq', coalesce(v_state_seq, 0),
    'server_now', v_now
  );
end;
$$;
revoke all on function public.release_lease(uuid, uuid, text, bigint) from public, anon;
grant execute on function public.release_lease(uuid, uuid, text, bigint) to authenticated;

-- 3. public.device_commands (§3.5 + §8 #2, #7, #8)
create table public.device_commands (
  id           uuid primary key default gen_random_uuid(),
  device_id    uuid not null references public.devices(id) on delete cascade,
  issued_by    uuid references public.profiles(id) on delete set null,
  command_type text not null check (command_type in (
                 'wake', 'sleep', 'probe',
                 'media_start', 'media_stop', 'snapshot',
                 'update', 'location_on', 'delete_file'
               )),
  collapse_key text not null check (collapse_key in ('wake', 'media', 'probe', 'cmd')),
  payload      jsonb not null default '{}'::jsonb
                 check (jsonb_typeof(payload) = 'object' and octet_length(payload::text) <= 3072),
  state        text not null default 'PENDING'
                 check (state in ('PENDING', 'ACKED', 'EXECUTING', 'COMPLETED', 'FAILED', 'EXPIRED')),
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
alter table public.device_commands enable row level security;
create index idx_dc_pending   on public.device_commands (device_id, state_seq) where state in ('PENDING', 'ACKED', 'EXECUTING');
create index idx_dc_issued_by on public.device_commands (issued_by);
create index idx_dc_created   on public.device_commands (created_at);

create or replace function private.guard_device_command_transition()
returns trigger
language plpgsql
set search_path = ''
as $$
begin
  if old.state in ('COMPLETED', 'FAILED', 'EXPIRED') then
    if new.state is distinct from old.state then
      raise exception 'COMMAND_TERMINAL_STATE' using errcode = '22000';
    end if;
    return new;
  end if;

  if new.state is distinct from old.state then
    if not (
      (old.state = 'PENDING'   and new.state in ('ACKED', 'EXECUTING', 'FAILED', 'EXPIRED')) or
      (old.state = 'ACKED'     and new.state in ('EXECUTING', 'COMPLETED', 'FAILED', 'EXPIRED')) or
      (old.state = 'EXECUTING' and new.state in ('COMPLETED', 'FAILED', 'EXPIRED'))
    ) then
      raise exception 'INVALID_COMMAND_TRANSITION' using errcode = '22000';
    end if;

    if new.state = 'ACKED' and old.acked_at is null then
      new.acked_at := now();
    end if;
    if new.state in ('COMPLETED', 'FAILED', 'EXPIRED') and old.completed_at is null then
      new.completed_at := now();
    end if;
  end if;

  return new;
end;
$$;
revoke all on function private.guard_device_command_transition() from public, anon, authenticated;

create trigger trg_dc_transition_guard
  before update on public.device_commands
  for each row execute function private.guard_device_command_transition();

-- RPC: issue_device_command — bumps devices.command_seq (NEVER devices.state_seq!)
create or replace function public.issue_device_command(
  p_device_id uuid,
  p_command_type text,
  p_payload jsonb default '{}'::jsonb
)
returns jsonb
language plpgsql
security definer
set search_path = ''
as $$
declare
  v_uid uuid := (select auth.uid());
  v_is_owner boolean := false;
  v_collapse_key text;
  v_ttl interval;
  v_cmd_seq bigint;
  v_cmd public.device_commands%rowtype;
begin
  if v_uid is null then
    raise exception 'UNAUTHENTICATED' using errcode = '42501';
  end if;

  if p_command_type not in (
    'wake', 'sleep', 'probe',
    'media_start', 'media_stop', 'snapshot',
    'update', 'location_on', 'delete_file'
  ) then
    return jsonb_build_object('ok', false, 'error_code', 'INVALID_COMMAND_TYPE');
  end if;

  if p_payload is null or jsonb_typeof(p_payload) <> 'object' then
    return jsonb_build_object('ok', false, 'error_code', 'INVALID_PAYLOAD');
  end if;
  if octet_length(p_payload::text) > 3072 then
    return jsonb_build_object('ok', false, 'error_code', 'PAYLOAD_TOO_LARGE');
  end if;

  v_is_owner := private.is_owner();
  if not v_is_owner then
    if p_command_type in ('probe', 'update', 'delete_file') then
      raise exception 'FORBIDDEN_OWNER_ONLY' using errcode = '42501';
    elsif p_command_type in ('wake', 'sleep', 'location_on')
          and not private.has_device_perm(p_device_id, 'can_commands') then
      raise exception 'FORBIDDEN_PERMISSION' using errcode = '42501';
    elsif p_command_type in ('media_start', 'media_stop', 'snapshot')
          and not (private.has_device_perm(p_device_id, 'can_media_video')
                   or private.has_device_perm(p_device_id, 'can_media_audio')) then
      raise exception 'FORBIDDEN_PERMISSION' using errcode = '42501';
    end if;
  end if;

  -- Collapse key & TTL (§8 #7)
  if p_command_type = 'wake' then
    v_collapse_key := 'wake';
    v_ttl := interval '60 seconds';
  elsif p_command_type = 'probe' then
    v_collapse_key := 'probe';
    v_ttl := interval '60 seconds';
  elsif p_command_type in ('media_start', 'media_stop') then
    v_collapse_key := 'media';
    v_ttl := interval '30 seconds';
  else
    v_collapse_key := 'cmd';
    v_ttl := interval '60 seconds';
  end if;

  update public.devices
  set command_seq = command_seq + 1
  where id = p_device_id
    and enrolled_at is not null
    and revoked_at is null
  returning command_seq into v_cmd_seq;

  if v_cmd_seq is null then
    return jsonb_build_object('ok', false, 'error_code', 'DEVICE_NOT_FOUND_OR_REVOKED');
  end if;

  insert into public.device_commands (
    device_id, issued_by, command_type, collapse_key, payload, state, state_seq, created_at, expires_at
  )
  values (
    p_device_id, v_uid, p_command_type, v_collapse_key, p_payload, 'PENDING', v_cmd_seq, now(), now() + v_ttl
  )
  returning * into v_cmd;

  return jsonb_build_object(
    'ok', true,
    'command_id', v_cmd.id,
    'device_id', v_cmd.device_id,
    'command_type', v_cmd.command_type,
    'collapse_key', v_cmd.collapse_key,
    'state', v_cmd.state,
    'state_seq', v_cmd.state_seq,
    'created_at', v_cmd.created_at,
    'expires_at', v_cmd.expires_at
  );
end;
$$;
revoke all on function public.issue_device_command(uuid, text, jsonb) from public, anon;
grant execute on function public.issue_device_command(uuid, text, jsonb) to authenticated;

-- 4. public.device_push_tokens (§3.10 + §8 #5)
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
alter table public.device_push_tokens enable row level security;
create index idx_dpt_active_device on public.device_push_tokens (device_id) where is_active = true;
create index idx_dpt_purged_at     on public.device_push_tokens (purged_at) where is_active = false;

create or replace function public.register_device_push_token(p_fcm_token text)
returns jsonb
language plpgsql
security definer
set search_path = ''
as $$
declare
  v_device_id uuid := private.current_tracker_device_id();
  v_token text := btrim(coalesce(p_fcm_token, ''));
  v_owner_device uuid;
begin
  if (select auth.uid()) is null then
    raise exception 'UNAUTHENTICATED' using errcode = '42501';
  end if;
  if v_device_id is null then
    raise exception 'DEVICE_NOT_ENROLLED_OR_REVOKED' using errcode = '42501';
  end if;
  if char_length(v_token) not between 20 and 4096 then
    return jsonb_build_object('ok', false, 'error_code', 'INVALID_TOKEN');
  end if;

  select device_id into v_owner_device
  from public.device_push_tokens
  where fcm_token = v_token
  for update;

  if v_owner_device is not null and v_owner_device <> v_device_id then
    return jsonb_build_object('ok', false, 'error_code', 'TOKEN_OWNED_BY_OTHER_DEVICE');
  end if;

  insert into public.device_push_tokens (device_id, fcm_token, is_active, last_refreshed_at, last_used_at, purged_at, purged_reason)
  values (v_device_id, v_token, true, now(), now(), null, null)
  on conflict (fcm_token) do update
  set is_active         = true,
      last_refreshed_at = now(),
      last_used_at      = now(),
      purged_at         = null,
      purged_reason     = null;

  return jsonb_build_object('ok', true, 'device_id', v_device_id);
end;
$$;
revoke all on function public.register_device_push_token(text) from public, anon;
grant execute on function public.register_device_push_token(text) to authenticated;

create or replace function public.register_controller_push_token(
  p_controller_id uuid,
  p_fcm_token text
)
returns jsonb
language plpgsql
security definer
set search_path = ''
as $$
declare
  v_uid uuid := (select auth.uid());
  v_token text := btrim(coalesce(p_fcm_token, ''));
  v_existing_owner uuid;
begin
  if v_uid is null then
    raise exception 'UNAUTHENTICATED' using errcode = '42501';
  end if;
  if char_length(v_token) not between 20 and 4096 then
    return jsonb_build_object('ok', false, 'error_code', 'INVALID_TOKEN');
  end if;

  if not exists (
    select 1 from public.controller_installations ci
    where ci.id = p_controller_id
      and ci.user_id = v_uid
      and ci.revoked_at is null
  ) then
    raise exception 'CONTROLLER_NOT_FOUND_OR_REVOKED' using errcode = '42501';
  end if;

  select id into v_existing_owner
  from public.controller_installations
  where fcm_token = v_token and id <> p_controller_id
  limit 1;
  if v_existing_owner is not null then
    return jsonb_build_object('ok', false, 'error_code', 'TOKEN_OWNED_BY_OTHER_CONTROLLER');
  end if;

  update public.controller_installations
  set fcm_token            = v_token,
      fcm_token_is_active  = true,
      fcm_token_updated_at = now(),
      last_seen_at         = now()
  where id = p_controller_id;

  return jsonb_build_object('ok', true, 'controller_id', p_controller_id);
end;
$$;
revoke all on function public.register_controller_push_token(uuid, text) from public, anon;
grant execute on function public.register_controller_push_token(uuid, text) to authenticated;

-- Tracker posture update RPC (static metadata updated on boot/update)
create or replace function public.update_device_posture(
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
  v_device_id uuid := private.current_tracker_device_id();
begin
  if (select auth.uid()) is null then
    raise exception 'UNAUTHENTICATED' using errcode = '42501';
  end if;
  if v_device_id is null then
    raise exception 'DEVICE_NOT_ENROLLED_OR_REVOKED' using errcode = '42501';
  end if;
  if p_app_version_code is not null and p_app_version_code <= 0 then
    return jsonb_build_object('ok', false, 'error_code', 'INVALID_VERSION_CODE');
  end if;

  update public.devices
  set manufacturer     = coalesce(left(p_manufacturer, 64), manufacturer),
      model            = coalesce(left(p_model, 64), model),
      os_version       = coalesce(left(p_os_version, 32), os_version),
      app_version_code = coalesce(p_app_version_code, app_version_code)
  where id = v_device_id;

  return jsonb_build_object('ok', true, 'device_id', v_device_id);
end;
$$;
revoke all on function public.update_device_posture(text, text, text, int) from public, anon;
grant execute on function public.update_device_posture(text, text, text, int) to authenticated;

-- 5. public.device_health_snapshots (§3.11 + §8 #6 forensics jsonb)
create table public.device_health_snapshots (
  id                      uuid primary key default gen_random_uuid(),
  device_id               uuid not null references public.devices(id) on delete cascade,
  bearer                  text check (bearer in ('WIFI', '5G', '4G', '3G', '2G')),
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
  forensics               jsonb check (forensics is null or (jsonb_typeof(forensics) = 'object' and octet_length(forensics::text) <= 4096)),
  received_at             timestamptz not null default now()
);
alter table public.device_health_snapshots enable row level security;
create index idx_dhs_device_received on public.device_health_snapshots (device_id, received_at desc);
create index idx_dhs_received_at     on public.device_health_snapshots (received_at);

create or replace function private.stamp_dhs_received_at()
returns trigger
language plpgsql
set search_path = ''
as $$
begin
  new.received_at := now();
  return new;
end;
$$;
revoke all on function private.stamp_dhs_received_at() from public, anon, authenticated;

create trigger trg_dhs_stamp_received_at
  before insert on public.device_health_snapshots
  for each row execute function private.stamp_dhs_received_at();
