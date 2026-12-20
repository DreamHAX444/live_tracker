# RLS Checklist — run after EVERY migration

- [ ] RLS enabled on every table in an exposed schema:
      `select tablename from pg_tables where schemaname='public' and
      rowsecurity=false;` returns zero rows.
- [ ] One policy per operation (SELECT / INSERT / UPDATE / DELETE), naming
      the role (`to authenticated`), `USING` for reads/updates/deletes,
      `WITH CHECK` for inserts/updates.
- [ ] Never `using (true)` on private data.
- [ ] Never authorise from `user_metadata`; use `raw_app_meta_data` or a
      membership table. Anonymous tracker rows gated by the `is_anonymous`
      JWT claim.
- [ ] `auth.uid()` wrapped as `(select auth.uid())`; columns policies filter
      on are indexed.
- [ ] Views use `security_invoker`; `security definer` functions check the
      caller and set `search_path`.
- [ ] Service_role key never in the client.
- [ ] Test as three people: logged-out visitor, user A, user B (B must not
      see A's rows), plus owner.
- [ ] Supabase Security Advisor run after every schema change.
- [ ] New tables have explicit API grants (Supabase stopped auto-granting
      on existing projects, 30 Oct 2026).
- [ ] RLS tests in `supabase/tests/` updated and green.
