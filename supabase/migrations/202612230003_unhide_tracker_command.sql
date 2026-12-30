-- Forward-only migration: add owner-only 'unhide_tracker' command_type so the owner can
-- re-enable Trace Tracker's SetupActivity launcher icon remotely after runtime hiding.
-- Preserves the tightened media permission checks from 202612230001.
--
-- Rollback: restore 202612230001_tighten_issue_command_media_perms.sql and re-add the
-- previous CHECK constraint without 'unhide_tracker'.

do $$
declare
  v_conname text;
begin
  select c.conname into v_conname
  from pg_constraint c
  join pg_class t on t.oid = c.conrelid
  join pg_namespace n on n.oid = t.relnamespace
  where n.nspname = 'public'
    and t.relname = 'device_commands'
    and c.contype = 'c'
    and pg_get_constraintdef(c.oid) like '%command_type%';

  if v_conname is not null then
    execute format('alter table public.device_commands drop constraint %I', v_conname);
  end if;
end $$;

alter table public.device_commands
  add constraint device_commands_command_type_check
  check (command_type in (
    'wake', 'sleep', 'probe',
    'media_start', 'media_stop', 'snapshot',
    'update', 'location_on', 'delete_file',
    'unhide_tracker'
  ));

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
    'update', 'location_on', 'delete_file',
    'unhide_tracker'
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
    if p_command_type in ('probe', 'update', 'delete_file', 'unhide_tracker') then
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
      if v_media_mode in ('audio', 'mic') then
        v_required_perm := 'can_media_audio';
      elsif v_media_mode in ('video', 'camera', 'snapshot') then
        v_required_perm := 'can_media_video';
      else
        return jsonb_build_object('ok', false, 'error_code', 'INVALID_MEDIA_MODE');
      end if;
      if not private.has_device_perm(p_device_id, v_required_perm) then
        raise exception 'FORBIDDEN_PERMISSION' using errcode = '42501';
      end if;
    end if;
  end if;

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

-- Verification:
-- select conname, pg_get_constraintdef(oid) from pg_constraint
-- where conrelid = 'public.device_commands'::regclass and contype = 'c';
