-- Phase 2b — Migration 5: RLS policies, least-privilege grants, devices summary trigger, owner RPCs
-- Authoritative: docs/gemini-phase2-verification.md §1–§4, §8 & docs/phase-2-backend-plan.md §3
-- Note: keep_alive grants/policy were already applied in Migration 1 and are untouched here.

-- 1. AFTER INSERT trigger on device_health_snapshots -> updates devices.last_* (§4 decision 3)
-- Zero direct client UPDATE on devices.last_* columns.
create or replace function private.sync_device_summary_from_snapshot()
returns trigger
language plpgsql
security definer
set search_path = ''
as $$
begin
  update public.devices d
  set last_bearer             = coalesce(new.bearer, d.last_bearer),
      last_signal_level       = coalesce(new.signal_level, d.last_signal_level),
      last_signal_dbm         = coalesce(new.signal_dbm, d.last_signal_dbm),
      last_battery_pct        = coalesce(new.battery_pct, d.last_battery_pct),
      last_is_charging        = coalesce(new.is_charging, d.last_is_charging),
      last_location_enabled   = coalesce(new.location_enabled, d.last_location_enabled),
      location_disabled_since = case
                                  when new.location_enabled is false then
                                    case
                                      when d.last_location_enabled is false and d.location_disabled_since is not null
                                      then d.location_disabled_since
                                      else new.received_at
                                    end
                                  when new.location_enabled is true then null
                                  else d.location_disabled_since
                                end,
      bg_location_granted     = coalesce(new.bg_location_granted, d.bg_location_granted),
      fcm_deprioritized       = coalesce(new.fcm_deprioritized, d.fcm_deprioritized),
      outbox_backlog_count    = coalesce(new.outbox_backlog_count, d.outbox_backlog_count),
      last_heartbeat_at       = new.received_at,
      state_seq               = case
                                  when new.state_seq is not null and new.state_seq > d.state_seq
                                  then new.state_seq
                                  else d.state_seq
                                end
  where d.id = new.device_id
    and new.received_at >= coalesce(d.last_heartbeat_at, '-infinity'::timestamptz)
    and (new.state_seq is null or new.state_seq >= d.state_seq);

  return new;
end;
$$;
revoke all on function private.sync_device_summary_from_snapshot() from public, anon, authenticated;

create trigger trg_dhs_sync_device_summary
  after insert on public.device_health_snapshots
  for each row execute function private.sync_device_summary_from_snapshot();

-- Guard user_device_permissions non-owner updates: only geofence_ack_watermark may change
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
       or new.granted_by is distinct from old.granted_by then
      raise exception 'FORBIDDEN_OWNER_ONLY' using errcode = '42501';
    end if;
  end if;
  return new;
end;
$$;
revoke all on function private.guard_udp_non_owner_update() from public, anon, authenticated;

create trigger trg_udp_guard_non_owner
  before update on public.user_device_permissions
  for each row execute function private.guard_udp_non_owner_update();

-- Owner-only helper RPCs for privileged columns kept out of client column grants
create or replace function public.revoke_controller_installation(p_controller_id uuid)
returns jsonb
language plpgsql
security definer
set search_path = ''
as $$
declare
  v_uid uuid := (select auth.uid());
begin
  if v_uid is null or not private.is_owner() then
    raise exception 'FORBIDDEN_OWNER_ONLY' using errcode = '42501';
  end if;

  update public.controller_installations
  set revoked_at = coalesce(revoked_at, now()),
      revoked_by = coalesce(revoked_by, v_uid),
      fcm_token_is_active = false
  where id = p_controller_id;

  if not found then
    return jsonb_build_object('ok', false, 'error_code', 'CONTROLLER_NOT_FOUND');
  end if;

  return jsonb_build_object('ok', true, 'controller_id', p_controller_id);
end;
$$;
revoke all on function public.revoke_controller_installation(uuid) from public, anon;
grant execute on function public.revoke_controller_installation(uuid) to authenticated;

create or replace function public.revoke_device(p_device_id uuid)
returns jsonb
language plpgsql
security definer
set search_path = ''
as $$
declare
  v_uid uuid := (select auth.uid());
begin
  if v_uid is null or not private.is_owner() then
    raise exception 'FORBIDDEN_OWNER_ONLY' using errcode = '42501';
  end if;

  update public.devices
  set revoked_at = coalesce(revoked_at, now())
  where id = p_device_id;

  if not found then
    return jsonb_build_object('ok', false, 'error_code', 'DEVICE_NOT_FOUND');
  end if;

  update public.viewer_leases
  set closed_at = now(), last_seen_at = now(), seq = seq + 1
  where device_id = p_device_id and closed_at is null;

  update public.device_push_tokens
  set is_active = false, purged_at = now(), purged_reason = 'DEVICE_REVOKED'
  where device_id = p_device_id and is_active = true;

  return jsonb_build_object('ok', true, 'device_id', p_device_id);
end;
$$;
revoke all on function public.revoke_device(uuid) from public, anon;
grant execute on function public.revoke_device(uuid) to authenticated;

create or replace function public.set_tracker_target_release(
  p_device_id uuid,
  p_target_release_id uuid
)
returns jsonb
language plpgsql
security definer
set search_path = ''
as $$
begin
  if (select auth.uid()) is null or not private.is_owner() then
    raise exception 'FORBIDDEN_OWNER_ONLY' using errcode = '42501';
  end if;

  if p_target_release_id is not null and not exists (
    select 1 from public.app_releases r where r.id = p_target_release_id and r.app_id = 'tracker'
  ) then
    return jsonb_build_object('ok', false, 'error_code', 'INVALID_TRACKER_RELEASE');
  end if;

  insert into public.device_update_status (device_id, app_id, target_release_id, status)
  values (p_device_id, 'tracker', p_target_release_id, 'pending')
  on conflict (device_id, app_id) do update
  set target_release_id = excluded.target_release_id,
      status = 'pending',
      error_detail = null,
      updated_at = now();

  return jsonb_build_object('ok', true, 'device_id', p_device_id, 'target_release_id', p_target_release_id);
end;
$$;
revoke all on function public.set_tracker_target_release(uuid, uuid) from public, anon;
grant execute on function public.set_tracker_target_release(uuid, uuid) to authenticated;

create or replace function public.set_controller_target_release(
  p_controller_id uuid,
  p_target_release_id uuid
)
returns jsonb
language plpgsql
security definer
set search_path = ''
as $$
begin
  if (select auth.uid()) is null or not private.is_owner() then
    raise exception 'FORBIDDEN_OWNER_ONLY' using errcode = '42501';
  end if;

  if p_target_release_id is not null and not exists (
    select 1 from public.app_releases r where r.id = p_target_release_id and r.app_id = 'controller'
  ) then
    return jsonb_build_object('ok', false, 'error_code', 'INVALID_CONTROLLER_RELEASE');
  end if;

  update public.controller_installations
  set target_release_id = p_target_release_id
  where id = p_controller_id;

  if not found then
    return jsonb_build_object('ok', false, 'error_code', 'CONTROLLER_NOT_FOUND');
  end if;

  return jsonb_build_object('ok', true, 'controller_id', p_controller_id, 'target_release_id', p_target_release_id);
end;
$$;
revoke all on function public.set_controller_target_release(uuid, uuid) from public, anon;
grant execute on function public.set_controller_target_release(uuid, uuid) to authenticated;

-- 2. Revoke all default privileges on the 17 non-keep_alive public tables
revoke all on table
  public.profiles,
  public.devices,
  public.user_device_permissions,
  public.controller_installations,
  public.enrollment_windows,
  public.enrollment_requests,
  public.viewer_leases,
  public.device_commands,
  public.device_push_tokens,
  public.device_health_snapshots,
  public.location_points,
  public.geofences,
  public.geofence_device_state,
  public.geofence_events,
  public.media_sessions,
  public.app_releases,
  public.device_update_status
from anon, authenticated;

-- 3. Explicit least-privilege grants (authenticated only; anon gets keep_alive only)
grant select, update (display_name, owner_geofence_ack_watermark) on public.profiles to authenticated;
grant select, delete on public.devices to authenticated;
grant select, insert, update, delete on public.user_device_permissions to authenticated;
-- Column-level UPDATE excludes revoked_at, revoked_by, user_id, fcm_*, target_release_id (§3.12)
grant select, insert, update (device_model, os_version, app_version_code, last_seen_at), delete on public.controller_installations to authenticated;
grant select on public.enrollment_windows to authenticated;
grant select on public.enrollment_requests to authenticated;
grant select, delete on public.viewer_leases to authenticated;
grant select, update (state, error_code, error_detail), delete on public.device_commands to authenticated;
grant select, delete on public.device_push_tokens to authenticated;
grant select, insert on public.device_health_snapshots to authenticated;
grant select on public.location_points to authenticated;
grant select, insert, update, delete on public.geofences to authenticated;
grant select, insert, update, delete on public.geofence_device_state to authenticated;
grant select, insert, delete on public.geofence_events to authenticated;
grant select, update (status, end_reason), delete on public.media_sessions to authenticated;
grant select, insert, update, delete on public.app_releases to authenticated;
-- Column-level UPDATE excludes target_release_id (owner uses set_tracker_target_release RPC)
grant select, insert, update (installed_version_code, status, error_detail), delete on public.device_update_status to authenticated;

-- 4. One RLS policy per operation across all tables

-- profiles (§3.2: no client INSERT, no client DELETE)
create policy profiles_select on public.profiles
  for select to authenticated
  using (id = (select auth.uid()) or private.is_owner());

create policy profiles_update on public.profiles
  for update to authenticated
  using (id = (select auth.uid()))
  with check (id = (select auth.uid()));

-- devices (enrollment/posture/summary updates go via RPC/trigger only)
create policy devices_select on public.devices
  for select to authenticated
  using (
    private.is_owner()
    or private.has_device_perm(id, 'can_view_live')
    or id = private.current_tracker_device_id()
  );

create policy devices_delete on public.devices
  for delete to authenticated
  using (private.is_owner());

-- user_device_permissions
create policy udp_select on public.user_device_permissions
  for select to authenticated
  using (private.is_owner() or user_id = (select auth.uid()));

create policy udp_insert on public.user_device_permissions
  for insert to authenticated
  with check (private.is_owner());

create policy udp_update on public.user_device_permissions
  for update to authenticated
  using (private.is_owner() or user_id = (select auth.uid()))
  with check (private.is_owner() or user_id = (select auth.uid()));

create policy udp_delete on public.user_device_permissions
  for delete to authenticated
  using (private.is_owner());

-- controller_installations
create policy ci_select on public.controller_installations
  for select to authenticated
  using (private.is_owner() or user_id = (select auth.uid()));

create policy ci_insert on public.controller_installations
  for insert to authenticated
  with check (
    user_id = (select auth.uid())
    and revoked_at is null
    and revoked_by is null
    and fcm_token is null
    and fcm_token_is_active = false
    and target_release_id is null
  );

create policy ci_update on public.controller_installations
  for update to authenticated
  using (user_id = (select auth.uid()) and revoked_at is null)
  with check (user_id = (select auth.uid()) and revoked_at is null);

create policy ci_delete on public.controller_installations
  for delete to authenticated
  using (private.is_owner());

-- enrollment_windows & enrollment_requests (owner-only SELECT; RPCs only for writes)
create policy ew_select on public.enrollment_windows
  for select to authenticated
  using (private.is_owner());

create policy er_select on public.enrollment_requests
  for select to authenticated
  using (private.is_owner());

-- viewer_leases (INSERT/UPDATE via acquire_or_renew_lease / release_lease RPCs only)
create policy vl_select on public.viewer_leases
  for select to authenticated
  using (
    private.is_owner()
    or user_id = (select auth.uid())
    or device_id = private.current_tracker_device_id()
  );

create policy vl_delete on public.viewer_leases
  for delete to authenticated
  using (private.is_owner());

-- device_commands (INSERT via issue_device_command RPC only)
create policy dc_select on public.device_commands
  for select to authenticated
  using (
    private.is_owner()
    or private.has_device_perm(device_id, 'can_commands')
    or private.has_device_perm(device_id, 'can_media_video')
    or private.has_device_perm(device_id, 'can_media_audio')
    or device_id = private.current_tracker_device_id()
  );

create policy dc_update on public.device_commands
  for update to authenticated
  using (private.is_owner() or device_id = private.current_tracker_device_id())
  with check (private.is_owner() or device_id = private.current_tracker_device_id());

create policy dc_delete on public.device_commands
  for delete to authenticated
  using (private.is_owner());

-- device_push_tokens (INSERT/UPDATE via register_device_push_token RPC only)
create policy dpt_select on public.device_push_tokens
  for select to authenticated
  using (private.is_owner());

create policy dpt_delete on public.device_push_tokens
  for delete to authenticated
  using (private.is_owner());

-- device_health_snapshots (append-only; owner reads, tracker inserts)
create policy dhs_select on public.device_health_snapshots
  for select to authenticated
  using (private.is_owner());

create policy dhs_insert on public.device_health_snapshots
  for insert to authenticated
  with check (device_id = private.current_tracker_device_id());

-- location_points (INSERT via sync_location_batch RPC only; append-only)
create policy lp_select on public.location_points
  for select to authenticated
  using (
    private.is_owner()
    or private.has_device_perm(device_id, 'can_view_trail')
  );

-- geofences (owner CUD; tracker reads enabled matching scope; non-owner reads with can_geofences)
create policy geofences_select on public.geofences
  for select to authenticated
  using (
    private.is_owner()
    or (
      is_enabled = true
      and private.current_tracker_device_id() is not null
      and (scope_device_id is null or scope_device_id = private.current_tracker_device_id())
    )
    or (
      scope_device_id is not null
      and private.has_device_perm(scope_device_id, 'can_geofences')
    )
    or (
      scope_device_id is null
      and exists (
        select 1 from public.user_device_permissions udp
        where udp.user_id = (select auth.uid())
          and udp.can_geofences = true
      )
    )
  );

create policy geofences_insert on public.geofences
  for insert to authenticated
  with check (private.is_owner() and owner_user_id = (select auth.uid()));

create policy geofences_update on public.geofences
  for update to authenticated
  using (private.is_owner())
  with check (private.is_owner());

create policy geofences_delete on public.geofences
  for delete to authenticated
  using (private.is_owner());

-- geofence_device_state
create policy gds_select on public.geofence_device_state
  for select to authenticated
  using (
    private.is_owner()
    or private.has_device_perm(device_id, 'can_geofences')
    or device_id = private.current_tracker_device_id()
  );

create policy gds_insert on public.geofence_device_state
  for insert to authenticated
  with check (private.is_owner() or device_id = private.current_tracker_device_id());

create policy gds_update on public.geofence_device_state
  for update to authenticated
  using (private.is_owner() or device_id = private.current_tracker_device_id())
  with check (private.is_owner() or device_id = private.current_tracker_device_id());

create policy gds_delete on public.geofence_device_state
  for delete to authenticated
  using (private.is_owner());

-- geofence_events (no client UPDATE — per-user/owner ack watermarks used instead)
create policy ge_select on public.geofence_events
  for select to authenticated
  using (
    private.is_owner()
    or private.has_device_perm(device_id, 'can_geofences')
  );

create policy ge_insert on public.geofence_events
  for insert to authenticated
  with check (device_id = private.current_tracker_device_id());

create policy ge_delete on public.geofence_events
  for delete to authenticated
  using (private.is_owner());

-- media_sessions (INSERT via start_media_session RPC; owner reads all, user reads own, tracker reads active own)
create policy ms_select on public.media_sessions
  for select to authenticated
  using (
    private.is_owner()
    or started_by = (select auth.uid())
    or (
      device_id = private.current_tracker_device_id()
      and status in ('NEGOTIATING', 'ACTIVE', 'FALLBACK_SNAPSHOT')
    )
  );

create policy ms_update on public.media_sessions
  for update to authenticated
  using (
    private.is_owner()
    or device_id = private.current_tracker_device_id()
  )
  with check (
    private.is_owner()
    or device_id = private.current_tracker_device_id()
  );

create policy ms_delete on public.media_sessions
  for delete to authenticated
  using (private.is_owner());

-- app_releases (§3.14: restricted SELECT — no unapproved anonymous enumeration)
create policy ar_select on public.app_releases
  for select to authenticated
  using (
    private.is_owner()
    or exists (select 1 from public.profiles p where p.id = (select auth.uid()))
    or private.current_tracker_device_id() is not null
  );

create policy ar_insert on public.app_releases
  for insert to authenticated
  with check (private.is_owner());

create policy ar_update on public.app_releases
  for update to authenticated
  using (private.is_owner())
  with check (private.is_owner());

create policy ar_delete on public.app_releases
  for delete to authenticated
  using (private.is_owner());

-- device_update_status (§3.15: column-level UPDATE split excludes target_release_id)
create policy dus_select on public.device_update_status
  for select to authenticated
  using (private.is_owner() or device_id = private.current_tracker_device_id());

create policy dus_insert on public.device_update_status
  for insert to authenticated
  with check (
    private.is_owner()
    or (device_id = private.current_tracker_device_id() and target_release_id is null)
  );

create policy dus_update on public.device_update_status
  for update to authenticated
  using (private.is_owner() or device_id = private.current_tracker_device_id())
  with check (private.is_owner() or device_id = private.current_tracker_device_id());

create policy dus_delete on public.device_update_status
  for delete to authenticated
  using (private.is_owner());
