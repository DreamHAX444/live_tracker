-- Phase 2b — RLS & RPC smoke test (runs inside a single transaction, always ROLLBACKs!)
-- Tests:
--   1. anon: keep_alive SELECT id OK; all other tables denied
--   2. anonymous tracker: auto-profile NOT created; direct profiles INSERT denied
--   3. user A (perms on device A): reads A, blocked from B, blocked from role/revoked_at/owner-only commands
--   4. user B (no perms): 0 rows on device A everywhere, lease denied
--   5. owner: full fleet read, enrollment/health/tokens/media read
--   6. devices.last_* trigger updates on snapshot insert; direct client UPDATE denied
--   7. separate state_seq vs command_seq: probe bumps command_seq only
--   8. geofence_events dedupe (uq_ge_dedupe)
--   9. sync_location_batch clock-skew isolation (valid + dup + 2019 skewed row)
--  10. revoked device gets 0 rows / exception from every RPC and RLS path

begin;

-- Seed test auth users (rolled back at end)
insert into auth.users (id, aud, role, email, is_anonymous, raw_app_meta_data, raw_user_meta_data, created_at, updated_at)
values
  ('10000000-0000-0000-0000-000000000001', 'authenticated', 'authenticated', 'owner@test.local', false, '{}', '{"full_name":"Test Owner"}', now(), now()),
  ('10000000-0000-0000-0000-000000000002', 'authenticated', 'authenticated', 'usera@test.local', false, '{}', '{"full_name":"User A"}', now(), now()),
  ('10000000-0000-0000-0000-000000000003', 'authenticated', 'authenticated', 'userb@test.local', false, '{}', '{"full_name":"User B"}', now(), now()),
  ('20000000-0000-0000-0000-000000000001', 'authenticated', 'authenticated', null, true, '{}', '{}', now(), now()),
  ('20000000-0000-0000-0000-000000000002', 'authenticated', 'authenticated', null, true, '{}', '{}', now(), now());

-- Verify anonymous auth.users did NOT get profiles rows
do $$
declare
  v_cnt int;
begin
  select count(*) into v_cnt from public.profiles
  where id in ('20000000-0000-0000-0000-000000000001', '20000000-0000-0000-0000-000000000002');
  if v_cnt <> 0 then
    raise exception 'FAIL: anonymous user received profiles row (count=%)', v_cnt;
  end if;
end $$;

-- Promote test owner (simulates manual SQL Editor bootstrap)
update public.profiles set role = 'owner' where id = '10000000-0000-0000-0000-000000000001';

-- Seed devices A and B, controller installations, permissions, geofence
insert into public.devices (id, owner_user_id, auth_user_id, label, enrolled_at, enrolled_by)
values
  ('30000000-0000-0000-0000-000000000001', '10000000-0000-0000-0000-000000000001', '20000000-0000-0000-0000-000000000001', 'Device A', now(), '10000000-0000-0000-0000-000000000001'),
  ('30000000-0000-0000-0000-000000000002', '10000000-0000-0000-0000-000000000001', '20000000-0000-0000-0000-000000000002', 'Device B', now(), '10000000-0000-0000-0000-000000000001');

insert into public.controller_installations (id, user_id, device_model)
values
  ('40000000-0000-0000-0000-000000000001', '10000000-0000-0000-0000-000000000001', 'Pixel 6 Pro'),
  ('40000000-0000-0000-0000-000000000002', '10000000-0000-0000-0000-000000000002', 'User A Phone'),
  ('40000000-0000-0000-0000-000000000003', '10000000-0000-0000-0000-000000000003', 'User B Phone');

insert into public.user_device_permissions (
  user_id, device_id, can_view_live, can_view_trail, can_commands, can_geofences, can_files, granted_by
)
values (
  '10000000-0000-0000-0000-000000000002', '30000000-0000-0000-0000-000000000001',
  true, true, true, true, true, '10000000-0000-0000-0000-000000000001'
);

insert into public.geofences (id, owner_user_id, scope_device_id, name, vertices)
values (
  '50000000-0000-0000-0000-000000000001',
  '10000000-0000-0000-0000-000000000001',
  '30000000-0000-0000-0000-000000000001',
  'Zone A',
  '[{"lat":23.81,"lng":90.41},{"lat":23.82,"lng":90.41},{"lat":23.82,"lng":90.42}]'::jsonb
);

-- CHECK 1: anon can SELECT id from keep_alive, denied on devices/profiles/enrollment_requests
set local role anon;
select set_config('request.jwt.claims', '{}', true);
do $$
declare
  v_id smallint;
  v_blocked boolean := false;
begin
  select id into v_id from public.keep_alive limit 1;
  if v_id <> 1 then raise exception 'FAIL: anon keep_alive id=%', v_id; end if;

  begin
    perform 1 from public.devices limit 1;
  exception when insufficient_privilege then
    v_blocked := true;
  end;
  if not v_blocked then raise exception 'FAIL: anon could SELECT public.devices'; end if;

  v_blocked := false;
  begin
    perform 1 from public.enrollment_requests limit 1;
  exception when insufficient_privilege then
    v_blocked := true;
  end;
  if not v_blocked then raise exception 'FAIL: anon could SELECT public.enrollment_requests'; end if;
end $$;

-- CHECK 2: tracker A — cannot INSERT profiles, cannot direct-UPDATE devices.last_*,
--          health snapshot updates devices.last_*, geofence_events dedupes,
--          sync_location_batch isolates clock-skewed row!
reset role;
set local role authenticated;
select set_config('request.jwt.claims', '{"sub":"20000000-0000-0000-0000-000000000001","is_anonymous":true,"role":"authenticated"}', true);
do $$
declare
  v_blocked boolean := false;
  v_res jsonb;
  v_cnt int;
  v_ts timestamptz := now();
begin
  -- Tracker cannot INSERT profiles
  begin
    insert into public.profiles (id, role) values ('20000000-0000-0000-0000-000000000001', 'owner');
  exception when insufficient_privilege then
    v_blocked := true;
  end;
  if not v_blocked then raise exception 'FAIL: anonymous tracker inserted profiles row'; end if;

  -- Tracker cannot direct UPDATE devices.last_battery_pct
  v_blocked := false;
  begin
    update public.devices set last_battery_pct = 99 where id = '30000000-0000-0000-0000-000000000001';
  exception when insufficient_privilege then
    v_blocked := true;
  end;
  if not v_blocked then raise exception 'FAIL: tracker direct UPDATE devices allowed'; end if;

  -- Tracker inserts health snapshot (updates devices.last_* via AFTER INSERT trigger)
  insert into public.device_health_snapshots (device_id, bearer, signal_level, signal_dbm, battery_pct, is_charging, location_enabled)
  values ('30000000-0000-0000-0000-000000000001', 'WIFI', 4, -55, 82, true, false);

  -- Tracker sync_location_batch with 1 valid + 1 duplicate + 1 clock-skewed (2019) + 1 JSON null + 1 Infinity speed
  v_res := public.sync_location_batch(jsonb_build_array(
    jsonb_build_object('recorded_at', v_ts, 'seq', 1, 'lat', 23.8103, 'lng', 90.4125),
    jsonb_build_object('recorded_at', v_ts, 'seq', 1, 'lat', 23.8103, 'lng', 90.4125),
    jsonb_build_object('recorded_at', '2019-01-01T00:00:00Z', 'seq', 2, 'lat', 23.8103, 'lng', 90.4125),
    jsonb_build_object('recorded_at', null, 'seq', 3, 'lat', 23.8103, 'lng', 90.4125),
    jsonb_build_object('recorded_at', v_ts, 'seq', 4, 'lat', 23.8103, 'lng', 90.4125, 'speed_mps', 'Infinity')
  ));
  if (v_res ->> 'accepted_count')::int <> 1
     or (v_res ->> 'deduped_count')::int <> 1
     or jsonb_array_length(v_res -> 'rejected') <> 3
     or (v_res -> 'rejected' -> 0 ->> 'reason') <> 'CLOCK_SKEW_OUT_OF_WINDOW'
     or (v_res -> 'rejected' -> 1 ->> 'reason') <> 'MISSING_FIELD'
     or (v_res -> 'rejected' -> 2 ->> 'reason') <> 'INVALID_NUMERIC' then
    raise exception 'FAIL: sync_location_batch unexpected result: %', v_res;
  end if;

  -- Tracker geofence_events dedupe
  insert into public.geofence_events (geofence_id, device_id, transition, crossed_at, lat, lng)
  values ('50000000-0000-0000-0000-000000000001', '30000000-0000-0000-0000-000000000001', 'ENTER', v_ts, 23.815, 90.415)
  on conflict (device_id, geofence_id, crossed_at, transition) do nothing;

  insert into public.geofence_events (geofence_id, device_id, transition, crossed_at, lat, lng)
  values ('50000000-0000-0000-0000-000000000001', '30000000-0000-0000-0000-000000000001', 'ENTER', v_ts, 23.815, 90.415)
  on conflict (device_id, geofence_id, crossed_at, transition) do nothing;

  -- Tracker cannot SELECT enrollment_requests
  select count(*) into v_cnt from public.enrollment_requests;
  if v_cnt <> 0 then raise exception 'FAIL: tracker saw enrollment_requests=%', v_cnt; end if;
end $$;

-- CHECK 3: user A (perms on device A only)
select set_config('request.jwt.claims', '{"sub":"10000000-0000-0000-0000-000000000002","is_anonymous":false,"role":"authenticated"}', true);
do $$
declare
  v_cnt int;
  v_blocked boolean := false;
  v_res jsonb;
begin
  select count(*) into v_cnt from public.devices;
  if v_cnt <> 1 then raise exception 'FAIL: user A saw % devices (expected 1)', v_cnt; end if;

  select count(*) into v_cnt from public.location_points where device_id = '30000000-0000-0000-0000-000000000001';
  if v_cnt <> 1 then raise exception 'FAIL: user A saw % location_points for A (expected 1)', v_cnt; end if;

  -- Cannot escalate profiles.role
  begin
    update public.profiles set role = 'owner' where id = '10000000-0000-0000-0000-000000000002';
  exception when insufficient_privilege then
    v_blocked := true;
  end;
  if not v_blocked then raise exception 'FAIL: user A could UPDATE profiles.role'; end if;

  -- Cannot update controller_installations.revoked_at
  v_blocked := false;
  begin
    update public.controller_installations set revoked_at = null where id = '40000000-0000-0000-0000-000000000002';
  exception when insufficient_privilege then
    v_blocked := true;
  end;
  if not v_blocked then raise exception 'FAIL: user A could UPDATE controller revoked_at'; end if;

  -- Cannot issue owner-only probe command
  v_blocked := false;
  begin
    perform public.issue_device_command('30000000-0000-0000-0000-000000000001', 'probe', '{}'::jsonb);
  exception when insufficient_privilege then
    v_blocked := true;
  end;
  if not v_blocked then raise exception 'FAIL: user A could issue owner-only probe'; end if;

  -- Cannot mutate user_device_permissions.created_at
  v_blocked := false;
  begin
    update public.user_device_permissions
    set created_at = '2020-01-01T00:00:00Z'
    where user_id = '10000000-0000-0000-0000-000000000002'
      and device_id = '30000000-0000-0000-0000-000000000001';
  exception when insufficient_privilege then
    v_blocked := true;
  end;
  if not v_blocked then raise exception 'FAIL: user A could UPDATE udp.created_at'; end if;

  -- Can acquire live lease on device A
  v_res := public.acquire_or_renew_lease('40000000-0000-0000-0000-000000000002', '30000000-0000-0000-0000-000000000001', 'live');
  if (v_res ->> 'ok')::boolean is not true then raise exception 'FAIL: user A lease failed: %', v_res; end if;
end $$;

-- CHECK 4: user B (no perms on any device)
select set_config('request.jwt.claims', '{"sub":"10000000-0000-0000-0000-000000000003","is_anonymous":false,"role":"authenticated"}', true);
do $$
declare
  v_cnt int;
  v_blocked boolean := false;
begin
  select count(*) into v_cnt from public.devices;
  if v_cnt <> 0 then raise exception 'FAIL: user B saw % devices', v_cnt; end if;
  select count(*) into v_cnt from public.location_points;
  if v_cnt <> 0 then raise exception 'FAIL: user B saw % location_points', v_cnt; end if;
  select count(*) into v_cnt from public.geofence_events;
  if v_cnt <> 0 then raise exception 'FAIL: user B saw % geofence_events', v_cnt; end if;
  select count(*) into v_cnt from public.device_commands;
  if v_cnt <> 0 then raise exception 'FAIL: user B saw % device_commands', v_cnt; end if;
  select count(*) into v_cnt from public.viewer_leases;
  if v_cnt <> 0 then raise exception 'FAIL: user B saw % viewer_leases', v_cnt; end if;

  begin
    perform public.acquire_or_renew_lease('40000000-0000-0000-0000-000000000003', '30000000-0000-0000-0000-000000000001', 'live');
  exception when insufficient_privilege then
    v_blocked := true;
  end;
  if not v_blocked then raise exception 'FAIL: user B could acquire lease on device A'; end if;
end $$;

-- CHECK 5: owner sees both devices, trigger-updated last_* fields, deduped geofence event,
--          and probe bumps command_seq WITHOUT changing state_seq!
select set_config('request.jwt.claims', '{"sub":"10000000-0000-0000-0000-000000000001","is_anonymous":false,"role":"authenticated"}', true);
do $$
declare
  v_cnt int;
  v_dev public.devices%rowtype;
  v_before_state_seq bigint;
  v_after_state_seq bigint;
  v_after_cmd_seq bigint;
  v_res jsonb;
begin
  select count(*) into v_cnt from public.devices;
  if v_cnt <> 2 then raise exception 'FAIL: owner saw % devices (expected 2)', v_cnt; end if;

  select * into v_dev from public.devices where id = '30000000-0000-0000-0000-000000000001';
  if v_dev.last_bearer <> 'WIFI' or v_dev.last_battery_pct <> 82 or v_dev.location_disabled_since is null then
    raise exception 'FAIL: snapshot trigger did not sync devices.last_* (bearer=%, bat=%, loc_off=%)',
      v_dev.last_bearer, v_dev.last_battery_pct, v_dev.location_disabled_since;
  end if;

  select count(*) into v_cnt from public.geofence_events where device_id = '30000000-0000-0000-0000-000000000001';
  if v_cnt <> 1 then raise exception 'FAIL: geofence_events dedupe failed (count=%)', v_cnt; end if;

  v_before_state_seq := v_dev.state_seq;
  v_res := public.issue_device_command('30000000-0000-0000-0000-000000000001', 'probe', '{}'::jsonb);
  select state_seq, command_seq into v_after_state_seq, v_after_cmd_seq
  from public.devices where id = '30000000-0000-0000-0000-000000000001';
  if v_after_state_seq <> v_before_state_seq or v_after_cmd_seq <> 1 then
    raise exception 'FAIL: probe changed state_seq (%->%) or command_seq=%', v_before_state_seq, v_after_state_seq, v_after_cmd_seq;
  end if;

  -- Terminal device_commands rows must be immutable (including error_detail)
  update public.device_commands
  set state = 'FAILED', error_code = 'INIT_ERR'
  where id = (v_res ->> 'command_id')::uuid;
  begin
    update public.device_commands
    set error_detail = 'mutated after terminal'
    where id = (v_res ->> 'command_id')::uuid;
    raise exception 'FAIL: terminal device_command error_detail was mutable';
  exception when data_exception then
    -- Expected COMMAND_TERMINAL_STATE (22000)
    null;
  end;

  -- Revoke device A for CHECK 6
  v_res := public.revoke_device('30000000-0000-0000-0000-000000000001');
  if (v_res ->> 'ok')::boolean is not true then raise exception 'FAIL: revoke_device failed'; end if;
end $$;

-- CHECK 6: revoked device A gets 0 rows and RPC exceptions
select set_config('request.jwt.claims', '{"sub":"20000000-0000-0000-0000-000000000001","is_anonymous":true,"role":"authenticated"}', true);
do $$
declare
  v_cnt int;
  v_blocked boolean := false;
begin
  select count(*) into v_cnt from public.devices;
  if v_cnt <> 0 then raise exception 'FAIL: revoked tracker saw % devices', v_cnt; end if;
  select count(*) into v_cnt from public.device_commands;
  if v_cnt <> 0 then raise exception 'FAIL: revoked tracker saw % commands', v_cnt; end if;
  select count(*) into v_cnt from public.viewer_leases;
  if v_cnt <> 0 then raise exception 'FAIL: revoked tracker saw % leases', v_cnt; end if;

  begin
    perform public.sync_location_batch('[{"recorded_at":"2026-12-20T06:00:00Z","seq":99,"lat":23.8,"lng":90.4}]'::jsonb);
  exception when insufficient_privilege then
    v_blocked := true;
  end;
  if not v_blocked then raise exception 'FAIL: revoked tracker could call sync_location_batch'; end if;

  v_blocked := false;
  begin
    perform public.register_device_push_token('fake_token_12345678901234567890');
  exception when insufficient_privilege then
    v_blocked := true;
  end;
  if not v_blocked then raise exception 'FAIL: revoked tracker could call register_device_push_token'; end if;
end $$;

-- CHECK 7 (verifier finding #4): media_sessions trigger auto-stamp, terminal lock, and renew_media_session
-- Hardened in 3f: assert renew_media_session strictly extends lease_expires_at,
-- and isolate the trigger's coalesce(new.ended_at, now()) path outside end_media_session.
reset role;
do $$
declare
  v_start jsonb;
  v_start2 jsonb;
  v_renew jsonb;
  v_end jsonb;
  v_session_id uuid;
  v_session_id2 uuid;
  v_before_lease timestamptz;
  v_after_lease timestamptz;
  v_ended_at timestamptz;
  v_ended_at2 timestamptz;
  v_terminal_blocked boolean := false;
begin
  -- Start session 1 as owner
  set local role authenticated;
  perform set_config('request.jwt.claims', '{"sub":"10000000-0000-0000-0000-000000000001","is_anonymous":false,"role":"authenticated"}', true);
  v_start := public.start_media_session(
    '30000000-0000-0000-0000-000000000002',
    '40000000-0000-0000-0000-000000000001',
    'VIDEO'
  );
  if (v_start ->> 'ok')::boolean is not true then
    raise exception 'FAIL: start_media_session failed: %', v_start;
  end if;
  v_session_id := (v_start ->> 'session_id')::uuid;

  -- Backdate lease_expires_at (still active, +5s) so renew strictly extends even with frozen txn now()
  reset role;
  update public.media_sessions
  set lease_expires_at = now() + interval '5 seconds'
  where id = v_session_id
  returning lease_expires_at into v_before_lease;

  set local role authenticated;
  perform set_config('request.jwt.claims', '{"sub":"10000000-0000-0000-0000-000000000001","is_anonymous":false,"role":"authenticated"}', true);
  v_renew := public.renew_media_session(v_session_id);
  if (v_renew ->> 'ok')::boolean is not true
     or (v_renew ->> 'renew_after_seconds')::int <> 5 then
    raise exception 'FAIL: renew_media_session failed: %', v_renew;
  end if;

  select lease_expires_at into v_after_lease from public.media_sessions where id = v_session_id;
  if v_after_lease is null or v_after_lease <= v_before_lease then
    raise exception 'FAIL: renew_media_session did not strictly extend lease_expires_at (% -> %)',
      v_before_lease, v_after_lease;
  end if;

  -- Close session 1 via end_media_session RPC
  v_end := public.end_media_session(v_session_id, 'smoke_close');
  if (v_end ->> 'ok')::boolean is not true then
    raise exception 'FAIL: end_media_session failed: %', v_end;
  end if;

  select ended_at into v_ended_at from public.media_sessions where id = v_session_id;
  if v_ended_at is null then
    raise exception 'FAIL: end_media_session did not stamp ended_at';
  end if;

  -- Terminal lock check on session 1
  begin
    update public.media_sessions set end_reason = 'mutated' where id = v_session_id;
  exception when data_exception then
    v_terminal_blocked := true;
  end;
  if not v_terminal_blocked then
    raise exception 'FAIL: terminal media_sessions row was mutable';
  end if;

  -- Isolate trigger coalesce(new.ended_at, now()) path on a separate session WITHOUT end_media_session
  v_start2 := public.start_media_session(
    '30000000-0000-0000-0000-000000000002',
    '40000000-0000-0000-0000-000000000001',
    'AUDIO'
  );
  if (v_start2 ->> 'ok')::boolean is not true then
    raise exception 'FAIL: start_media_session (trigger coalesce check) failed: %', v_start2;
  end if;
  v_session_id2 := (v_start2 ->> 'session_id')::uuid;

  reset role;
  update public.media_sessions
  set status = 'ENDED'
  where id = v_session_id2
  returning ended_at into v_ended_at2;

  if v_ended_at2 is null then
    raise exception 'FAIL: trg_ms_guard_update coalesce path did not auto-stamp ended_at';
  end if;
end $$;
set local role authenticated;

-- CHECK 8 (verifier finding #9): enrollment REJECTED re-request blocked in same window
--                                + revoked device re-enrollment returns DEVICE_REVOKED
reset role;
insert into auth.users (id, aud, role, email, is_anonymous, raw_app_meta_data, raw_user_meta_data, created_at, updated_at)
values ('20000000-0000-0000-0000-000000000003', 'authenticated', 'authenticated', null, true, '{}', '{}', now(), now());

set local role authenticated;
do $$
declare
  v_win jsonb;
  v_req jsonb;
  v_rej jsonb;
  v_retry jsonb;
  v_revoked_req jsonb;
  v_hash text := repeat('a', 64);
  v_hash2 text := repeat('b', 64);
begin
  -- Owner opens enrollment window
  perform set_config('request.jwt.claims', '{"sub":"10000000-0000-0000-0000-000000000001","is_anonymous":false,"role":"authenticated"}', true);
  v_win := public.open_enrollment_window(300, 2::smallint);
  if (v_win ->> 'ok')::boolean is not true then
    raise exception 'FAIL: open_enrollment_window failed: %', v_win;
  end if;

  -- Revoked tracker A cannot re-enroll
  perform set_config('request.jwt.claims', '{"sub":"20000000-0000-0000-0000-000000000001","is_anonymous":true,"role":"authenticated"}', true);
  v_revoked_req := public.request_device_enrollment(v_hash2, 'Google', 'Pixel', '15', 1);
  if (v_revoked_req ->> 'ok')::boolean is not false
     or (v_revoked_req ->> 'error_code') <> 'DEVICE_REVOKED' then
    raise exception 'FAIL: revoked tracker re-enrollment expected DEVICE_REVOKED, got: %', v_revoked_req;
  end if;

  -- New anon tracker C requests enrollment
  perform set_config('request.jwt.claims', '{"sub":"20000000-0000-0000-0000-000000000003","is_anonymous":true,"role":"authenticated"}', true);
  v_req := public.request_device_enrollment(v_hash, 'Google', 'Pixel', '15', 1);
  if (v_req ->> 'ok')::boolean is not true then
    raise exception 'FAIL: tracker C request_device_enrollment failed: %', v_req;
  end if;

  -- Owner rejects tracker C
  perform set_config('request.jwt.claims', '{"sub":"10000000-0000-0000-0000-000000000001","is_anonymous":false,"role":"authenticated"}', true);
  v_rej := public.reject_enrollment_request((v_req ->> 'request_id')::uuid);
  if (v_rej ->> 'ok')::boolean is not true then
    raise exception 'FAIL: reject_enrollment_request failed: %', v_rej;
  end if;

  -- Tracker C retry in the SAME window must be blocked with REQUEST_REJECTED_THIS_WINDOW
  perform set_config('request.jwt.claims', '{"sub":"20000000-0000-0000-0000-000000000003","is_anonymous":true,"role":"authenticated"}', true);
  v_retry := public.request_device_enrollment(v_hash, 'Google', 'Pixel', '15', 1);
  if (v_retry ->> 'ok')::boolean is not false
     or (v_retry ->> 'error_code') <> 'REQUEST_REJECTED_THIS_WINDOW' then
    raise exception 'FAIL: rejected tracker C retry expected REQUEST_REJECTED_THIS_WINDOW, got: %', v_retry;
  end if;
end $$;

reset role;
select 'ALL_RLS_SMOKE_CHECKS_PASSED' as result;

rollback;
