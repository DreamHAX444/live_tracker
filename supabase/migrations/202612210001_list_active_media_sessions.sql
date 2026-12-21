-- Forward-only migration: list_active_media_sessions(p_device_id uuid)
-- Matches start_media_session active filter (including server-side lease_expires_at > now())
-- and returns started_by_role from public.profiles so owners never preempt other owners.
-- Note: push to live Supabase project is a separate owner/deploy step.

create or replace function public.list_active_media_sessions(
  p_device_id uuid
)
returns table (
  id uuid,
  device_id uuid,
  controller_id uuid,
  started_by uuid,
  started_by_role text,
  session_type text,
  status text,
  started_at timestamptz,
  last_seen_at timestamptz,
  lease_expires_at timestamptz,
  ended_at timestamptz,
  end_reason text
)
language plpgsql
security definer
set search_path = ''
as $$
declare
  v_uid uuid := (select auth.uid());
  v_is_owner boolean := private.is_owner();
begin
  if v_uid is null then
    raise exception 'UNAUTHENTICATED' using errcode = '42501';
  end if;

  return query
  select
    ms.id,
    ms.device_id,
    ms.controller_id,
    ms.started_by,
    p.role as started_by_role,
    ms.session_type,
    ms.status,
    ms.started_at,
    ms.last_seen_at,
    ms.lease_expires_at,
    ms.ended_at,
    ms.end_reason
  from public.media_sessions ms
  left join public.profiles p on p.id = ms.started_by
  where ms.device_id = p_device_id
    and ms.status in ('NEGOTIATING', 'ACTIVE', 'FALLBACK_SNAPSHOT')
    and ms.ended_at is null
    and ms.lease_expires_at > now()
    and (v_is_owner or ms.started_by = v_uid)
  order by ms.started_at asc;
end;
$$;

revoke all on function public.list_active_media_sessions(uuid) from public, anon;
grant execute on function public.list_active_media_sessions(uuid) to authenticated;
