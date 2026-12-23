-- Forward-only migration: least-privilege table grants for service_role used by dispatch-fcm.
-- service_role has BYPASSRLS = true, but PostgreSQL still requires explicit table/column GRANTs;
-- without these, PostgREST returns 42501 (permission denied for table device_push_tokens).
-- Zero RLS policy changes; zero grants to anon or authenticated.

grant select, update (last_used_at, is_active, purged_at, purged_reason)
  on public.device_push_tokens to service_role;

grant select on public.profiles to service_role;

grant select on public.user_device_permissions to service_role;

grant select, update (fcm_token_is_active)
  on public.controller_installations to service_role;
