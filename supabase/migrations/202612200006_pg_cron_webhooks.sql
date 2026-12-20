-- Phase 2b — Migration 6: pg_cron jobs (30s silent reaper, daily pruner, daily partition maintenance)
-- + Vault-authenticated pg_net Database Webhooks on device_commands & geofence_events INSERT -> dispatch-fcm.
-- Preconditions verified live on zuwvofltmhrbakpvovgv before writing:
--   - supabase_vault 0.3.2 create/read/delete works
--   - postgres role has DELETE privilege on auth.users
-- Never hardcode FCM_WEBHOOK_SECRET in SQL or source files.

-- 1. Silent 30s reaper: ONE tiny function call, zero RAISE NOTICE (protects 1 GB/mo Logs Ingest cap)
create or replace function private.reap_expired_leases()
returns void
language plpgsql
security definer
set search_path = ''
as $$
declare
  v_now timestamptz := now();
  v_affected_devices uuid[];
  v_expired_windows uuid[];
begin
  -- Reap expired viewer_leases and collect touched device_ids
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

  -- Advance devices.state_seq for any device that just transitioned to asleep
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

  -- Reap expired active media_sessions (15s media lease)
  update public.media_sessions
  set status = 'ENDED',
      ended_at = v_now,
      last_seen_at = v_now,
      end_reason = 'lease_expired'
  where status in ('NEGOTIATING', 'ACTIVE', 'FALLBACK_SNAPSHOT')
    and lease_expires_at <= v_now;

  -- Expire stale non-terminal device_commands
  update public.device_commands
  set state = 'EXPIRED',
      completed_at = v_now
  where state in ('PENDING', 'ACKED', 'EXECUTING')
    and expires_at <= v_now;

  -- Close expired enrollment windows and expire their remaining PENDING requests
  with closed_win as (
    update public.enrollment_windows
    set closed_at = v_now
    where closed_at is null
      and expires_at <= v_now
    returning id
  )
  select array_agg(id) into v_expired_windows from closed_win;

  if v_expired_windows is not null then
    update public.enrollment_requests
    set status = 'EXPIRED',
        resolved_at = v_now
    where window_id = any(v_expired_windows)
      and status = 'PENDING';
  end if;
end;
$$;
revoke all on function private.reap_expired_leases() from public, anon, authenticated;

-- 2. Daily pruner (protects 500 MB Free DB cap; zero RAISE NOTICE)
create or replace function private.run_daily_prune()
returns void
language plpgsql
security definer
set search_path = ''
as $$
declare
  v_now timestamptz := now();
begin
  -- pg_cron execution history (> 2 days)
  delete from cron.job_run_details
  where end_time < v_now - interval '2 days';

  -- 30-day retention tables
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

  -- Push tokens: soft-deactivate inactive > 270 days; hard-delete purged > 30 days (§8 #5)
  update public.device_push_tokens
  set is_active = false,
      purged_at = v_now,
      purged_reason = 'EXPIRED_270D'
  where is_active = true
    and last_used_at < v_now - interval '270 days';

  delete from public.device_push_tokens
  where is_active = false
    and purged_at < v_now - interval '30 days';

  -- Resolved enrollment requests (> 30 days)
  delete from public.enrollment_requests
  where status <> 'PENDING'
    and resolved_at < v_now - interval '30 days';

  -- Unlinked anonymous auth.users (> 24 hours; Supabase never auto-deletes anonymous users)
  delete from auth.users u
  where coalesce(u.is_anonymous, false) is true
    and u.created_at < v_now - interval '24 hours'
    and not exists (
      select 1 from public.devices d where d.auth_user_id = u.id
    )
    and not exists (
      select 1
      from public.enrollment_requests er
      join public.enrollment_windows ew on ew.id = er.window_id
      where er.auth_user_id = u.id
        and er.status = 'PENDING'
        and ew.closed_at is null
        and ew.expires_at > v_now
    );
end;
$$;
revoke all on function private.run_daily_prune() from public, anon, authenticated;

-- 3. Schedule pg_cron jobs (idempotent: unschedule if present, then schedule)
do $$
declare
  v_jobid bigint;
begin
  select jobid into v_jobid from cron.job where jobname = 'trace-reap-expired-leases';
  if v_jobid is not null then perform cron.unschedule(v_jobid); end if;

  select jobid into v_jobid from cron.job where jobname = 'trace-daily-prune';
  if v_jobid is not null then perform cron.unschedule(v_jobid); end if;

  select jobid into v_jobid from cron.job where jobname = 'trace-daily-partition-maintenance';
  if v_jobid is not null then perform cron.unschedule(v_jobid); end if;
end;
$$;

select cron.schedule(
  'trace-reap-expired-leases',
  '30 seconds',
  $$select private.reap_expired_leases();$$
);

select cron.schedule(
  'trace-daily-prune',
  '0 3 * * *',
  $$select private.run_daily_prune();$$
);

select cron.schedule(
  'trace-daily-partition-maintenance',
  '15 3 * * *',
  $$call extensions.run_maintenance_proc();$$
);

-- 4. Vault-authenticated pg_net webhook trigger -> dispatch-fcm
-- Setup (manual, never in SQL):
--   select vault.create_secret('<random-hex>', 'fcm_webhook_secret', 'Shared secret for dispatch-fcm');
--   (Optional override) select vault.create_secret('https://<ref>.supabase.co/functions/v1/dispatch-fcm', 'fcm_webhook_url');
create or replace function private.enqueue_fcm_webhook()
returns trigger
language plpgsql
security definer
set search_path = ''
as $$
declare
  v_secret text;
  v_url text;
  v_body jsonb;
begin
  select ds.decrypted_secret into v_secret
  from vault.decrypted_secrets ds
  where ds.name = 'fcm_webhook_secret'
  limit 1;

  -- If Vault secret is not configured yet, skip silently without sending an unauthenticated request.
  if v_secret is null or btrim(v_secret) = '' then
    return new;
  end if;

  select ds.decrypted_secret into v_url
  from vault.decrypted_secrets ds
  where ds.name = 'fcm_webhook_url'
  limit 1;

  if v_url is null or btrim(v_url) = '' then
    v_url := 'https://zuwvofltmhrbakpvovgv.supabase.co/functions/v1/dispatch-fcm';
  end if;

  v_body := jsonb_build_object(
    'type', tg_op,
    'table', tg_table_name,
    'schema', tg_table_schema,
    'record', to_jsonb(new),
    'old_record', null
  );

  perform net.http_post(
    url := v_url,
    body := v_body,
    headers := jsonb_build_object(
      'Content-Type', 'application/json',
      'X-Webhook-Secret', v_secret
    ),
    timeout_milliseconds := 5000
  );

  return new;
end;
$$;
revoke all on function private.enqueue_fcm_webhook() from public, anon, authenticated;

drop trigger if exists trg_dc_dispatch_fcm on public.device_commands;
create trigger trg_dc_dispatch_fcm
  after insert on public.device_commands
  for each row execute function private.enqueue_fcm_webhook();

drop trigger if exists trg_ge_dispatch_fcm on public.geofence_events;
create trigger trg_ge_dispatch_fcm
  after insert on public.geofence_events
  for each row execute function private.enqueue_fcm_webhook();
