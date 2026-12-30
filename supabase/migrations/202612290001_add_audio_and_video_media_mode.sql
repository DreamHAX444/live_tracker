-- Forward-only migration (Camera + Mic Phase 1):
-- Adds 'audio_and_video' mode to public.issue_device_command so media_start / media_stop
-- with mode = 'audio_and_video' require BOTH can_media_audio AND can_media_video for non-owners.
--
-- Written against repo file: supabase/migrations/202612230001_tighten_issue_command_media_perms.sql
-- Do NOT assume live pg_proc source matches; review and apply manually in Supabase SQL Editor.
--
-- Note: On live trace (2026-12-29), issue_device_command contained can_media_audio + can_media_video
-- checks but NOT 'INVALID_MEDIA_MODE'. This migration installs the complete tightened check
-- including 'audio_and_video'.
--
-- Rollback: restore the issue_device_command body from 202612230001_tighten_issue_command_media_perms.sql.

create or replace function public.issue_device_command(
  p_device_id uuid,
  p_command_type text,
  p_payload jsonb default '{}'::jsonb
)
returns jsonb
language plpgsql
security definer
set search_path = ''
as $$
declare
  v_uid uuid := (select auth.uid());
  v_is_owner boolean := false;
  v_media_mode text;
  v_required_perm text;
  v_collapse_key text;
  v_ttl interval;
  v_cmd_seq bigint;
  v_cmd public.device_commands%rowtype;
begin
  if v_uid is null then
    raise exception 'UNAUTHENTICATED' using errcode = '42501';
  end if;

  if p_command_type not in (
    'wake', 'sleep', 'probe',
    'media_start', 'media_stop', 'snapshot',
    'update', 'location_on', 'delete_file'
  ) then
    return jsonb_build_object('ok', false, 'error_code', 'INVALID_COMMAND_TYPE');
  end if;

  if p_payload is null or jsonb_typeof(p_payload) <> 'object' then
    return jsonb_build_object('ok', false, 'error_code', 'INVALID_PAYLOAD');
  end if;
  if octet_length(p_payload::text) > 3072 then
    return jsonb_build_object('ok', false, 'error_code', 'PAYLOAD_TOO_LARGE');
  end if;

  v_is_owner := private.is_owner();
  if not v_is_owner then
    if p_command_type in ('probe', 'update', 'delete_file') then
      raise exception 'FORBIDDEN_OWNER_ONLY' using errcode = '42501';
    elsif p_command_type in ('wake', 'sleep', 'location_on')
          and not private.has_device_perm(p_device_id, 'can_commands') then
      raise exception 'FORBIDDEN_PERMISSION' using errcode = '42501';
    elsif p_command_type = 'snapshot' then
      if not private.has_device_perm(p_device_id, 'can_media_video') then
        raise exception 'FORBIDDEN_PERMISSION' using errcode = '42501';
      end if;
    elsif p_command_type in ('media_start', 'media_stop') then
      v_media_mode := lower(coalesce(p_payload->>'mode', p_payload->>'session_type', p_payload->>'media', ''));
      if v_media_mode = 'audio_and_video' then
        if not (
          private.has_device_perm(p_device_id, 'can_media_audio')
          and private.has_device_perm(p_device_id, 'can_media_video')
        ) then
          raise exception 'FORBIDDEN_PERMISSION' using errcode = '42501';
        end if;
      elsif v_media_mode in ('audio', 'mic') then
        v_required_perm := 'can_media_audio';
        if not private.has_device_perm(p_device_id, v_required_perm) then
          raise exception 'FORBIDDEN_PERMISSION' using errcode = '42501';
        end if;
      elsif v_media_mode in ('video', 'camera', 'snapshot') then
        v_required_perm := 'can_media_video';
        if not private.has_device_perm(p_device_id, v_required_perm) then
          raise exception 'FORBIDDEN_PERMISSION' using errcode = '42501';
        end if;
      else
        return jsonb_build_object('ok', false, 'error_code', 'INVALID_MEDIA_MODE');
      end if;
    end if;
  end if;

  -- Collapse key & TTL (§8 #7)
  if p_command_type = 'wake' then
    v_collapse_key := 'wake';
    v_ttl := interval '60 seconds';
  elsif p_command_type = 'probe' then
    v_collapse_key := 'probe';
    v_ttl := interval '60 seconds';
  elsif p_command_type in ('media_start', 'media_stop') then
    v_collapse_key := 'media';
    v_ttl := interval '30 seconds';
  else
    v_collapse_key := 'cmd';
    v_ttl := interval '60 seconds';
  end if;

  update public.devices
  set command_seq = command_seq + 1
  where id = p_device_id
    and enrolled_at is not null
    and revoked_at is null
  returning command_seq into v_cmd_seq;

  if v_cmd_seq is null then
    return jsonb_build_object('ok', false, 'error_code', 'DEVICE_NOT_FOUND_OR_REVOKED');
  end if;

  insert into public.device_commands (
    device_id, issued_by, command_type, collapse_key, payload, state, state_seq, created_at, expires_at
  )
  values (
    p_device_id, v_uid, p_command_type, v_collapse_key, p_payload, 'PENDING', v_cmd_seq, now(), now() + v_ttl
  )
  returning * into v_cmd;

  return jsonb_build_object(
    'ok', true,
    'command_id', v_cmd.id,
    'device_id', v_cmd.device_id,
    'command_type', v_cmd.command_type,
    'collapse_key', v_cmd.collapse_key,
    'state', v_cmd.state,
    'state_seq', v_cmd.state_seq,
    'created_at', v_cmd.created_at,
    'expires_at', v_cmd.expires_at
  );
end;
$$;
revoke all on function public.issue_device_command(uuid, text, jsonb) from public, anon;
grant execute on function public.issue_device_command(uuid, text, jsonb) to authenticated;

-- Verification queries (run after applying):
-- select position('audio_and_video' in prosrc) > 0 as has_av_mode,
--        position('can_media_audio' in prosrc) > 0 as has_audio_check,
--        position('can_media_video' in prosrc) > 0 as has_video_check,
--        position('INVALID_MEDIA_MODE' in prosrc) > 0 as has_mode_check
-- from pg_proc where proname = 'issue_device_command';
