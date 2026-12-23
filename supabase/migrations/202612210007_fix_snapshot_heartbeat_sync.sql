-- Forward-only migration: stop silently dropping tracker heartbeats when
-- acquire_or_renew_lease advances public.devices.state_seq ahead of the tracker's
-- local state_seq.
-- Live evidence: public.devices.state_seq was 33 with last_heartbeat_at = 13:14 UTC
-- (2+ hours stale) while device_health_snapshots was receiving state_seq = 22 rows
-- at 15:34 UTC — dropped by `and (new.state_seq is null or new.state_seq >= d.state_seq)`.
-- Keeps strict server-stamped received_at monotonicity and monotonic state_seq.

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
    and new.received_at >= coalesce(d.last_heartbeat_at, '-infinity'::timestamptz);

  return new;
end;
$$;

-- One-time backfill of devices.last_heartbeat_at / power_state from latest snapshot.
update public.devices d
set last_heartbeat_at = s.received_at,
    power_state       = coalesce(s.power_state, d.power_state)
from (
  select distinct on (device_id) device_id, received_at, power_state
  from public.device_health_snapshots
  order by device_id, received_at desc
) s
where d.id = s.device_id
  and s.received_at > coalesce(d.last_heartbeat_at, '-infinity'::timestamptz);
