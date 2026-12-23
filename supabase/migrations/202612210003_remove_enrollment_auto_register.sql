-- Phase 4 — Remove enrollment windows/requests and replace with pubkey-keyed auto-registration.
-- Forward-only migration; Migrations 1–10 untouched.
-- Preserves all existing public.devices rows (incl. 5ce67566-fab5-4f49-9ada-6c2d299c681b) and device_push_tokens.

-- 1. Optional unique pubkey identity on devices so reinstalls/token rotations preserve identity.
alter table public.devices
  add column if not exists pubkey_sha256 text
    check (pubkey_sha256 is null or pubkey_sha256 ~ '^[0-9a-f]{64}$');

create unique index if not exists idx_devices_pubkey_sha256
  on public.devices (pubkey_sha256)
  where pubkey_sha256 is not null;

-- 2. RPC: auto_register_tracker — headless anonymous tracker registers on first check-in.
--    Owner-scoped: bound to the earliest owner profile in public.profiles (personal-use fleet).
create or replace function public.auto_register_tracker(
  p_pubkey_sha256 text,
  p_manufacturer text default null,
  p_model text default null,
  p_os_version text default null,
  p_app_version_code int default null
)
returns jsonb
language plpgsql
security definer
set search_path = ''
as $$
declare
  v_uid uuid := (select auth.uid());
  v_is_anon boolean := false;
  v_hash text := lower(btrim(coalesce(p_pubkey_sha256, '')));
  v_existing public.devices%rowtype;
  v_owner_id uuid;
  v_label text;
  v_device_id uuid;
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

  -- Match existing device by current auth_user_id first, then by pubkey_sha256.
  select * into v_existing
  from public.devices d
  where d.auth_user_id = v_uid
     or d.pubkey_sha256 = v_hash
  order by (d.auth_user_id = v_uid) desc
  limit 1
  for update;

  if found then
    if v_existing.revoked_at is not null then
      return jsonb_build_object('ok', false, 'error_code', 'DEVICE_REVOKED');
    end if;

    update public.devices
    set auth_user_id     = v_uid,
        pubkey_sha256    = coalesce(pubkey_sha256, v_hash),
        manufacturer     = coalesce(nullif(left(p_manufacturer, 64), ''), manufacturer),
        model            = coalesce(nullif(left(p_model, 64), ''), model),
        os_version       = coalesce(nullif(left(p_os_version, 32), ''), os_version),
        app_version_code = coalesce(p_app_version_code, app_version_code),
        enrolled_at      = coalesce(enrolled_at, now())
    where id = v_existing.id
    returning id into v_device_id;

    return jsonb_build_object('ok', true, 'status', 'ALREADY_ENROLLED', 'device_id', v_device_id);
  end if;

  select p.id into v_owner_id
  from public.profiles p
  where p.role = 'owner'
  order by p.created_at asc
  limit 1;

  if v_owner_id is null then
    return jsonb_build_object('ok', false, 'error_code', 'NO_OWNER_CONFIGURED');
  end if;

  v_label := coalesce(
    nullif(btrim(concat_ws(' ', left(p_manufacturer, 32), left(p_model, 47))), ''),
    'Tracker'
  );

  insert into public.devices (
    owner_user_id, auth_user_id, pubkey_sha256, label,
    manufacturer, model, os_version, app_version_code,
    enrolled_at, enrolled_by
  )
  values (
    v_owner_id, v_uid, v_hash, v_label,
    left(p_manufacturer, 64), left(p_model, 64), left(p_os_version, 32), p_app_version_code,
    now(), v_owner_id
  )
  returning id into v_device_id;

  return jsonb_build_object('ok', true, 'status', 'AUTO_REGISTERED', 'device_id', v_device_id);
end;
$$;

revoke all on function public.auto_register_tracker(text, text, text, text, int) from public, anon;
grant execute on function public.auto_register_tracker(text, text, text, text, int) to authenticated;

-- 3. Update pg_cron helper functions so they no longer touch retired enrollment tables.
create or replace function private.reap_expired_leases()
returns void
language plpgsql
security definer
set search_path = ''
as $$
declare
  v_now timestamptz := now();
  v_affected_devices uuid[];
begin
  with reaped as (
    update public.viewer_leases
    set closed_at = v_now,
        last_seen_at = v_now,
        seq = seq + 1
    where closed_at is null
      and lease_expires_at <= v_now
    returning device_id
  )
  select array_agg(distinct device_id) into v_affected_devices from reaped;

  if v_affected_devices is not null then
    update public.devices d
    set state_seq = d.state_seq + 1
    where d.id = any(v_affected_devices)
      and not exists (
        select 1 from public.viewer_leases vl
        where vl.device_id = d.id
          and vl.closed_at is null
          and vl.lease_expires_at > v_now
      );
  end if;

  update public.media_sessions
  set status = 'ENDED',
      ended_at = v_now,
      last_seen_at = v_now,
      end_reason = 'lease_expired'
  where status in ('NEGOTIATING', 'ACTIVE', 'FALLBACK_SNAPSHOT')
    and lease_expires_at <= v_now;

  update public.device_commands
  set state = 'EXPIRED',
      completed_at = v_now
  where state in ('PENDING', 'ACKED', 'EXECUTING')
    and expires_at <= v_now;
end;
$$;

create or replace function private.run_daily_prune()
returns void
language plpgsql
security definer
set search_path = ''
as $$
declare
  v_now timestamptz := now();
begin
  delete from cron.job_run_details
  where end_time < v_now - interval '2 days';

  delete from public.device_health_snapshots
  where received_at < v_now - interval '30 days';

  delete from public.device_commands
  where state in ('COMPLETED', 'FAILED', 'EXPIRED')
    and created_at < v_now - interval '30 days';

  delete from public.geofence_events
  where received_at < v_now - interval '30 days';

  delete from public.media_sessions
  where status in ('ENDED', 'FAILED')
    and ended_at < v_now - interval '30 days';

  update public.device_push_tokens
  set is_active = false,
      purged_at = v_now,
      purged_reason = 'EXPIRED_270D'
  where is_active = true
    and last_used_at < v_now - interval '270 days';

  delete from public.device_push_tokens
  where is_active = false
    and purged_at < v_now - interval '30 days';

  -- Unlinked anonymous auth.users (> 24 hours; Supabase never auto-deletes anonymous users)
  delete from auth.users u
  where coalesce(u.is_anonymous, false) is true
    and u.created_at < v_now - interval '24 hours'
    and not exists (
      select 1 from public.devices d where d.auth_user_id = u.id
    );
end;
$$;

-- 4. Drop retired enrollment RPCs and tables (owner-scoped fleet; zero approval flow).
drop function if exists public.open_enrollment_window(int, smallint);
drop function if exists public.close_enrollment_window(uuid);
drop function if exists public.request_device_enrollment(text, text, text, text, int);
drop function if exists public.get_my_enrollment_status();
drop function if exists public.approve_enrollment_request(uuid, text, uuid);
drop function if exists public.reject_enrollment_request(uuid);

drop table if exists public.enrollment_requests;
drop table if exists public.enrollment_windows;
