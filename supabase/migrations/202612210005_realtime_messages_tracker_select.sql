-- Forward-only migration: allow an enrolled tracker to pass the private-channel SELECT
-- authorization check on strictly its own `fleet:live:<device_id>` broadcast channel.
-- Supabase Realtime evaluates SELECT on realtime.messages during phx_join (subscribe())
-- even when the tracker only broadcasts (receiveOwnBroadcasts = false).
-- Keeps strictly ONE SELECT policy on realtime.messages (authenticated role ONLY).

drop policy if exists rt_messages_controller_select on realtime.messages;

create policy rt_messages_select
  on realtime.messages
  for select
  to authenticated
  using (
    extension = 'broadcast'
    and realtime.topic() like 'fleet:live:%'
    and (
      private.is_owner()
      or realtime.topic() = ('fleet:live:' || private.current_tracker_device_id()::text)
      or case
        when substring(realtime.topic() from 12) ~* '^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$'
          then private.has_device_perm(substring(realtime.topic() from 12)::uuid, 'can_view_live')
        else false
      end
    )
  );
