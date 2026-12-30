-- Forward-only migration: allow authorized controllers (owner or user with `can_view_live`)
-- to publish ephemeral Private Broadcast events (`camera_discovery`, `webrtc_signal` offer /
-- ICE candidate / bitrate_update) on `fleet:live:<device_id>`.
-- Previously only `rt_messages_tracker_insert` existed, so Supabase Realtime silently dropped
-- every controller -> tracker broadcast (when acknowledgeBroadcasts = false).
-- Keeps strictly ONE INSERT policy on realtime.messages (authenticated role ONLY).

drop policy if exists rt_messages_tracker_insert on realtime.messages;
drop policy if exists rt_messages_insert on realtime.messages;

create policy rt_messages_insert
  on realtime.messages
  for insert
  to authenticated
  with check (
    extension = 'broadcast'
    and realtime.topic() like 'fleet:live:%'
    and (
      realtime.topic() = ('fleet:live:' || private.current_tracker_device_id()::text)
      or private.is_owner()
      or case
        when substring(realtime.topic() from 12) ~* '^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$'
          then private.has_device_perm(substring(realtime.topic() from 12)::uuid, 'can_view_live')
        else false
      end
    )
  );
