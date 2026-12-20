-- Phase 2a — Migration 1 ONLY (fully-specified audit pieces only)
-- Source: docs/audit-part2-schema-source.md & docs/phase-2-backend-plan.md §2 item 1
--
-- Scope:
--   1. Extensions: pg_cron, pg_partman, pg_net (NO PostGIS — ray-casting is on-device)
--   2. private schema (revoked from PUBLIC, anon, authenticated)
--   3. Default grant hardening on public schema (revoke default anon/authenticated)
--   4. Event trigger to auto-enable RLS on every newly created public table
--   5. public.keep_alive (1-row read-only, seeded with id = 1)
--   6. public.viewer_leases (exact 9 audit columns + composite PK)
--
-- DO NOT add Migrations 2–6 tables here.

-- 1. Extensions
create extension if not exists pg_cron;
create extension if not exists pg_partman with schema extensions;
create extension if not exists pg_net with schema extensions;

-- 2. private schema (helper functions live here in Migration 2+)
create schema if not exists private;
revoke all on schema private from public, anon, authenticated;

-- 3. Default grant hardening on public schema
revoke all on schema public from anon, authenticated;
grant usage on schema public to anon, authenticated;

revoke all on all tables in schema public from anon, authenticated;
revoke all on all functions in schema public from anon, authenticated;
revoke all on all sequences in schema public from anon, authenticated;

alter default privileges in schema public
  revoke all on tables from anon, authenticated;
alter default privileges in schema public
  revoke all on functions from anon, authenticated;
alter default privileges in schema public
  revoke all on sequences from anon, authenticated;

-- 4. Auto-enable RLS event trigger for every newly created public table
create or replace function private.auto_enable_rls()
returns event_trigger
language plpgsql
security definer
set search_path = ''
as $$
declare
  obj record;
begin
  for obj in
    select object_identity, schema_name
    from pg_catalog.pg_event_trigger_ddl_commands()
    where command_tag in ('CREATE TABLE', 'CREATE TABLE AS', 'SELECT INTO')
      and object_type = 'table'
      and schema_name = 'public'
  loop
    execute format('alter table %s enable row level security', obj.object_identity);
  end loop;
end;
$$;

revoke all on function private.auto_enable_rls() from public, anon, authenticated;

drop event trigger if exists trg_auto_enable_rls;
create event trigger trg_auto_enable_rls
  on ddl_command_end
  when tag in ('CREATE TABLE', 'CREATE TABLE AS', 'SELECT INTO')
  execute function private.auto_enable_rls();

-- 5. public.keep_alive (1-row read-only, seeded)
-- External 6h cron (cron-job.org): GET /rest/v1/keep_alive?select=id&limit=1
-- with sb_publishable_ key ONLY.
create table if not exists public.keep_alive (
  id smallint primary key check (id = 1)
);

alter table public.keep_alive enable row level security;

insert into public.keep_alive (id)
values (1)
on conflict (id) do nothing;

-- Explicit least-privilege grant: SELECT (id) only, no writes
grant select (id) on public.keep_alive to anon, authenticated;

drop policy if exists keep_alive_select_public on public.keep_alive;
create policy keep_alive_select_public
  on public.keep_alive
  for select
  to anon, authenticated
  using (id = 1);

-- 6. public.viewer_leases (ONLY full column list in Gemini audit PDF Part 2)
-- No anon/authenticated grants or permissive policies yet (RPCs & RLS in Migrations 3 & 5).
create table if not exists public.viewer_leases (
  controller_id    uuid not null,
  device_id        uuid not null,
  user_id          uuid not null,
  lease_type       text not null,
  seq              bigint not null default 0,
  acquired_at      timestamptz not null default now(),
  last_seen_at     timestamptz not null default now(),
  lease_expires_at timestamptz not null,
  closed_at        timestamptz,
  primary key (controller_id, device_id, lease_type)
);

alter table public.viewer_leases enable row level security;
