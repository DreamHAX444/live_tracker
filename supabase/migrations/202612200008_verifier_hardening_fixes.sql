-- Phase 2b — Migration 8: Fresh verifier hardening fixes (#1, #3, #4, #8, #9)
-- Forward-only migration; Migrations 1–7 are untouched.

-- Fix #1: sync_location_batch — reject JSON null required fields & non-finite Infinity/NaN floats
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

    -- Guard against JSON null values passing `?` existence checks
    if v_recorded_at is null or v_seq is null or v_lat is null or v_lng is null then
      v_rejected := v_rejected || jsonb_build_object(
        'seq', v_elem -> 'seq',
        'recorded_at', v_elem -> 'recorded_at',
        'reason', 'MISSING_FIELD'
      );
      continue;
    end if;

    if v_recorded_at < v_now - interval '30 days'
       or v_recorded_at > v_now + interval '10 minutes' then
      v_rejected := v_rejected || jsonb_build_object(
        'seq', v_seq,
        'recorded_at', v_recorded_at,
        'reason', 'CLOCK_SKEW_OUT_OF_WINDOW'
      );
      continue;
    end if;

    if v_lat not between -90 and 90 or v_lng not between -180 and 180 then
      v_rejected := v_rejected || jsonb_build_object(
        'seq', v_seq,
        'recorded_at', v_recorded_at,
        'reason', 'OUT_OF_BOUNDS_COORDS'
      );
      continue;
    end if;

    if v_seq < 0
       or (v_acc is not null and (v_acc < 0 or v_acc >= 100000 or v_acc <> v_acc or v_acc = 'Infinity'::real))
       or (v_brg is not null and (v_brg not between 0 and 360))
       or (v_spd is not null and (v_spd < 0 or v_spd <> v_spd or v_spd = 'Infinity'::real))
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

-- Fix #3: Make terminal device_commands rows fully immutable (including error_code/error_detail)
create or replace function private.guard_device_command_transition()
returns trigger
language plpgsql
set search_path = ''
as $$
begin
  if old.state in ('COMPLETED', 'FAILED', 'EXPIRED') then
    if new is distinct from old then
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

-- Fix #4: media_sessions BEFORE UPDATE trigger (auto-stamp last_seen_at/ended_at, lock terminal)
-- + renew_media_session RPC (15s media lease renewal)
create or replace function private.guard_media_session_update()
returns trigger
language plpgsql
set search_path = ''
as $$
begin
  if old.status in ('ENDED', 'FAILED') then
    if new is distinct from old then
      raise exception 'MEDIA_SESSION_TERMINAL' using errcode = '22000';
    end if;
    return new;
  end if;

  new.last_seen_at := now();
  if new.status in ('ENDED', 'FAILED') then
    new.ended_at := coalesce(new.ended_at, now());
  end if;
  return new;
end;
$$;
revoke all on function private.guard_media_session_update() from public, anon, authenticated;

drop trigger if exists trg_ms_guard_update on public.media_sessions;
create trigger trg_ms_guard_update
  before update on public.media_sessions
  for each row execute function private.guard_media_session_update();

create or replace function public.renew_media_session(p_session_id uuid)
returns jsonb
language plpgsql
security definer
set search_path = ''
as $$
declare
  v_uid uuid := (select auth.uid());
  v_tracker_id uuid := private.current_tracker_device_id();
  v_sess public.media_sessions%rowtype;
  v_now timestamptz := now();
begin
  if v_uid is null then
    raise exception 'UNAUTHENTICATED' using errcode = '42501';
  end if;

  select * into v_sess
  from public.media_sessions
  where id = p_session_id
  for update;

  if not found then
    return jsonb_build_object('ok', false, 'error_code', 'SESSION_NOT_FOUND');
  end if;

  if not (private.is_owner() or v_sess.started_by = v_uid or (v_tracker_id is not null and v_sess.device_id = v_tracker_id)) then
    raise exception 'FORBIDDEN' using errcode = '42501';
  end if;

  if v_sess.status in ('ENDED', 'FAILED') or v_sess.lease_expires_at <= v_now then
    return jsonb_build_object('ok', false, 'error_code', 'SESSION_EXPIRED_OR_ENDED');
  end if;

  update public.media_sessions
  set last_seen_at = v_now,
      lease_expires_at = v_now + interval '15 seconds'
  where id = v_sess.id
  returning * into v_sess;

  return jsonb_build_object(
    'ok', true,
    'session_id', v_sess.id,
    'status', v_sess.status,
    'lease_expires_at', v_sess.lease_expires_at,
    'renew_after_seconds', 5
  );
end;
$$;
revoke all on function public.renew_media_session(uuid) from public, anon;
grant execute on function public.renew_media_session(uuid) to authenticated;

-- Fix #8: Lock created_at against non-owner updates on user_device_permissions
create or replace function private.guard_udp_non_owner_update()
returns trigger
language plpgsql
set search_path = ''
as $$
begin
  if current_user = 'authenticated' and not private.is_owner() then
    if new.user_id is distinct from old.user_id
       or new.device_id is distinct from old.device_id
       or new.can_view_live is distinct from old.can_view_live
       or new.can_view_trail is distinct from old.can_view_trail
       or new.can_media_video is distinct from old.can_media_video
       or new.can_media_audio is distinct from old.can_media_audio
       or new.can_files is distinct from old.can_files
       or new.can_commands is distinct from old.can_commands
       or new.can_geofences is distinct from old.can_geofences
       or new.granted_by is distinct from old.granted_by
       or new.created_at is distinct from old.created_at then
      raise exception 'FORBIDDEN_OWNER_ONLY' using errcode = '42501';
    end if;
  end if;
  return new;
end;
$$;

-- Fix #9: Enrollment edge cases + consistent lock ordering (enrollment_windows -> enrollment_requests)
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
  v_open_ids uuid[];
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

  -- Lock enrollment_windows FIRST, then enrollment_requests
  with closed_win as (
    update public.enrollment_windows
    set closed_at = now()
    where closed_at is null
    returning id
  )
  select array_agg(id) into v_open_ids from closed_win;

  if v_open_ids is not null then
    update public.enrollment_requests
    set status = 'EXPIRED', resolved_at = now(), resolved_by = v_uid
    where window_id = any(v_open_ids)
      and status = 'PENDING';
  end if;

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
  v_existing_dev public.devices%rowtype;
  v_window public.enrollment_windows%rowtype;
  v_existing_req public.enrollment_requests%rowtype;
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

  -- Check devices regardless of revoked_at (prevents revoked device re-enrolling & 23505)
  select * into v_existing_dev
  from public.devices d
  where d.auth_user_id = v_uid
  limit 1;

  if found then
    if v_existing_dev.revoked_at is not null then
      return jsonb_build_object('ok', false, 'error_code', 'DEVICE_REVOKED');
    end if;
    if v_existing_dev.enrolled_at is not null then
      return jsonb_build_object('ok', true, 'status', 'ALREADY_ENROLLED', 'device_id', v_existing_dev.id);
    end if;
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

  -- Prevent a REJECTED requester from immediately re-entering PENDING in the same window
  select * into v_existing_req
  from public.enrollment_requests er
  where er.auth_user_id = v_uid
  for update;

  if found and v_existing_req.window_id = v_window.id and v_existing_req.status = 'REJECTED' then
    return jsonb_build_object('ok', false, 'error_code', 'REQUEST_REJECTED_THIS_WINDOW');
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

create or replace function public.get_my_enrollment_status()
returns jsonb
language plpgsql
stable
security definer
set search_path = ''
as $$
declare
  v_uid uuid := (select auth.uid());
  v_is_anon boolean := false;
  v_req public.enrollment_requests%rowtype;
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
  v_window_id uuid;
  v_window public.enrollment_windows%rowtype;
  v_req public.enrollment_requests%rowtype;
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

  -- Non-locking lookup of window_id, then lock enrollment_windows FIRST -> enrollment_requests
  select window_id into v_window_id
  from public.enrollment_requests
  where id = p_request_id;

  if v_window_id is null then
    return jsonb_build_object('ok', false, 'error_code', 'REQUEST_NOT_PENDING');
  end if;

  select * into v_window
  from public.enrollment_windows
  where id = v_window_id
  for update;

  if not found or v_window.closed_at is not null or v_window.expires_at <= now() then
    return jsonb_build_object('ok', false, 'error_code', 'ENROLLMENT_WINDOW_CLOSED');
  end if;
  if v_window.approved_count >= v_window.max_devices then
    return jsonb_build_object('ok', false, 'error_code', 'WINDOW_CAPACITY_REACHED');
  end if;

  select * into v_req
  from public.enrollment_requests
  where id = p_request_id
    and window_id = v_window.id
  for update;

  if not found or v_req.status <> 'PENDING' then
    return jsonb_build_object('ok', false, 'error_code', 'REQUEST_NOT_PENDING');
  end if;

  select coalesce(u.is_anonymous, false) into v_is_anon
  from auth.users u
  where u.id = v_req.auth_user_id;

  if v_is_anon is not true then
    return jsonb_build_object('ok', false, 'error_code', 'TARGET_NOT_ANONYMOUS');
  end if;

  if p_rebind_device_id is null then
    if exists (select 1 from public.devices d where d.auth_user_id = v_req.auth_user_id) then
      return jsonb_build_object('ok', false, 'error_code', 'DEVICE_ALREADY_BOUND');
    end if;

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
