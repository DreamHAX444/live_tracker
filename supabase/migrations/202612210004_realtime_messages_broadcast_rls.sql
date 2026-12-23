-- Forward-only migration: least-privilege RLS policies on realtime.messages for
-- Private Broadcast channel `fleet:live:<device_id>` (persist = false, zero postgres_changes).
-- Previously realtime.messages had relrowsecurity = true with ZERO policies, causing
-- Supabase Realtime to deny both tracker publishes (INSERT) and controller subscribes (SELECT).
-- Authenticated role ONLY; zero grants or policies for anon/public.

create policy rt_messages_tracker_insert
  on realtime.messages
  for insert
  to authenticated
  with check (
    extension = 'broadcast'
    and realtime.topic() = ('fleet:live:' || private.current_tracker_device_id()::text)
  );

create policy rt_messages_controller_select
  on realtime.messages
  for select
  to authenticated
  using (
    extension = 'broadcast'
    and realtime.topic() like 'fleet:live:%'
    and (
      private.is_owner()
      or case
        when substring(realtime.topic() from 12) ~* '^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$'
          then private.has_device_perm(substring(realtime.topic() from 12)::uuid, 'can_view_live')
        else false
      end
    )
  );
