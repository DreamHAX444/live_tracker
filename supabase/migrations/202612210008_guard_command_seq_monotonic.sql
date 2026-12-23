-- Forward-only migration: ensure issue_device_command never collides on (device_id, state_seq)
-- even if a row was inserted directly into public.device_commands outside the RPC.

create or replace function public.issue_device_command(
  p_device_id uuid,
  p_command_type text,
  p_payload jsonb default '{}'::jsonb
)
returns jsonb
language plpgsql
security definer
set search_path to ''
as $function$
declare
  v_uid uuid := (select auth.uid());
  v_is_owner boolean := false;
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
    elsif p_command_type in ('media_start', 'media_stop', 'snapshot')
          and not (private.has_device_perm(p_device_id, 'can_media_video')
                   or private.has_device_perm(p_device_id, 'can_media_audio')) then
      raise exception 'FORBIDDEN_PERMISSION' using errcode = '42501';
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
  set command_seq = greatest(
    command_seq,
    coalesce((select max(dc.state_seq) from public.device_commands dc where dc.device_id = p_device_id), 0)
  ) + 1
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
$function$;
