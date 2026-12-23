-- Forward-only migration (Phase 3B release hosting addendum):
-- 1. Creates the `app-releases` Storage bucket (public-read by direct unguessable URL,
--    NOT publicly listable, uploads/deletes restricted to owner/service_role).
--    Note: Supabase Free tier caps single-object uploads at 50 MB (52_428_800 bytes).
-- 2. Relaxes `public.app_releases.apk_url` check constraint so Supabase Storage URLs
--    on live trace (`zuwvofltmhrbakpvovgv.supabase.co`) are accepted alongside HTTPS APK links.
--
-- Rollback:
--   alter table public.app_releases drop constraint if exists app_releases_apk_url_check;
--   alter table public.app_releases add constraint app_releases_apk_url_check
--     check (apk_url ~ '^https://github\.com/[^/]+/[^/]+/releases/download/.+\.apk$');
--   drop policy if exists ar_storage_owner_insert on storage.objects;
--   drop policy if exists ar_storage_owner_update on storage.objects;
--   drop policy if exists ar_storage_owner_delete on storage.objects;
--   delete from storage.buckets where id = 'app-releases';

insert into storage.buckets (id, name, public, file_size_limit, allowed_mime_types)
values (
  'app-releases',
  'app-releases',
  true,
  52428800,
  array['application/vnd.android.package-archive', 'application/octet-stream']
)
on conflict (id) do update
set public = true,
    file_size_limit = 52428800,
    allowed_mime_types = array['application/vnd.android.package-archive', 'application/octet-stream'];

-- Public bucket serves direct unguessable object URLs without needing a storage.objects SELECT policy.
-- Do NOT add a broad SELECT policy for anon/authenticated on storage.objects, so listing is blocked.
drop policy if exists ar_storage_owner_select on storage.objects;
create policy ar_storage_owner_select on storage.objects
  for select to authenticated
  using (bucket_id = 'app-releases' and private.is_owner());

drop policy if exists ar_storage_owner_insert on storage.objects;
create policy ar_storage_owner_insert on storage.objects
  for insert to authenticated
  with check (bucket_id = 'app-releases' and private.is_owner());

drop policy if exists ar_storage_owner_update on storage.objects;
create policy ar_storage_owner_update on storage.objects
  for update to authenticated
  using (bucket_id = 'app-releases' and private.is_owner())
  with check (bucket_id = 'app-releases' and private.is_owner());

drop policy if exists ar_storage_owner_delete on storage.objects;
create policy ar_storage_owner_delete on storage.objects
  for delete to authenticated
  using (bucket_id = 'app-releases' and private.is_owner());

alter table public.app_releases drop constraint if exists app_releases_apk_url_check;
alter table public.app_releases add constraint app_releases_apk_url_check
  check (
    apk_url ~ '^https://zuwvofltmhrbakpvovgv\.supabase\.co/storage/v1/object/public/app-releases/.+\.apk$'
    or apk_url ~ '^https://github\.com/[^/]+/[^/]+/releases/download/.+\.apk$'
  );
