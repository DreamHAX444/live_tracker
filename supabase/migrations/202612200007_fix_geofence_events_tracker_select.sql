-- Phase 2b — Migration 7: Allow enrolled active tracker to SELECT its own geofence_events
-- Caught by supabase/tests/rls_smoke.sql: PostgreSQL requires SELECT policy visibility on
-- INSERT ... ON CONFLICT (device_id, geofence_id, crossed_at, transition) DO NOTHING
-- (idempotent outbox replay from tracker).

drop policy if exists ge_select on public.geofence_events;
create policy ge_select on public.geofence_events
  for select to authenticated
  using (
    private.is_owner()
    or private.has_device_perm(device_id, 'can_geofences')
    or device_id = private.current_tracker_device_id()
  );
