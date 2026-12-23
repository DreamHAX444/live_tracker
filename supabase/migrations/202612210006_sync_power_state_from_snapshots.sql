-- Forward-only migration: carry tracker power_state in device_health_snapshots and
-- propagate it into public.devices.power_state inside trg_dhs_sync_device_summary.
-- Previously public.devices.power_state was never updated from its 'SLEEP_STANDBY' default,
-- causing DeviceHealthResolver to show "Idle healthy" even while AWAKE_LIVE.
-- Backward-compatible (nullable column), zero RLS changes.

alter table public.device_health_snapshots
  add column if not exists power_state text
  check (power_state is null or power_state in ('SLEEP_STANDBY', 'AWAKE_LIVE', 'MEDIA_ACTIVE'));

create or replace function private.sync_device_summary_from_snapshot()
returns trigger
language plpgsql
security definer
set search_path = ''
as $$
begin
  update public.devices d
  set power_state             = coalesce(new.power_state, d.power_state),
      last_bearer             = coalesce(new.bearer, d.last_bearer),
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
