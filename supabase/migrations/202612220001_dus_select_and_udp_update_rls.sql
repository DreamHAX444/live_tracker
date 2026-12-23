-- Forward-only additive migration:
-- 1. Allow normal users to read device_update_status for their assigned devices (can_view_live)
--    so the read-only Check for Updates summary shows tracker update status honestly.
-- 2. Harden user_device_permissions UPDATE policy to owner-only (a normal user must never
--    be able to update their own permission row).
--
-- Rollback:
--   drop policy if exists dus_select on public.device_update_status;
--   create policy dus_select on public.device_update_status
--     for select to authenticated
--     using (private.is_owner() or device_id = private.current_tracker_device_id());
--   drop policy if exists udp_update on public.user_device_permissions;
--   create policy udp_update on public.user_device_permissions
--     for update to authenticated
--     using (private.is_owner() or user_id = (select auth.uid()))
--     with check (private.is_owner() or user_id = (select auth.uid()));

drop policy if exists dus_select on public.device_update_status;
create policy dus_select on public.device_update_status
  for select to authenticated
  using (
    private.is_owner()
    or private.has_device_perm(device_id, 'can_view_live')
    or device_id = private.current_tracker_device_id()
  );

drop policy if exists udp_update on public.user_device_permissions;
create policy udp_update on public.user_device_permissions
  for update to authenticated
  using (private.is_owner())
  with check (private.is_owner());
