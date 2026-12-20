# Database Schema — Trace (Supabase Postgres)

**Status:** Phase 0 draft — SQL-FIRST, but incomplete by design. The final
plan names only two tables explicitly (`viewer_leases`, `app_releases`) and
one conflict target (`device_id, recorded_at, seq`). **No other table or
column names are invented here.** The full table/column list lives in
Gemini's audit PDF (Part 2); Phase 2 must take exact names from there and
fill the TBDs below. Never invent a column, table, or relationship.

## 1. Known tables (named in final-plan.md)

### `viewer_leases` (C3/D1)

- Purpose: one row per controller currently viewing a tracker. Server
  `now()` only; logical OR across controllers; 20 s renewal / 60 s TTL /
  10 s debounced `onStop` release; 30 s pg_cron reaper.
- Columns: **TBD** — take exact names from the audit PDF Part 2.
  (Expected conceptually: tracker/device reference, controller reference,
  expiry timestamp, monotonic `state_seq` fencing — confirm against audit.)
- RLS: **TBD** — controllers may insert/renew only their own lease;
  tracker reads leases for its own device. Exact policies from audit.

### `app_releases` (B15/C8)

- Purpose: signed release manifest for both apps' update system.
- Columns: **TBD** — take exact names from the audit PDF Part 2.
  (Expected conceptually: app, version, APK URL on GitHub Releases,
  SHA-256, signing-certificate fingerprint — confirm against audit.)
- RLS: **TBD** — read for fleet members; write owner-only. Exact policies
  from audit.

## 2. Tables referenced by concept (names TBD — from audit PDF Part 2)

The final plan refers to these concepts without naming their tables. Do not
guess names; Phase 2 resolves each one from the audit and records it here.

| Concept (from final plan) | Table name | Key columns | RLS direction |
|---|---|---|---|
| Tracker devices / fleet membership | TBD | TBD | Owner sees fleet; user sees own device(s) only |
| Live location points | TBD | TBD — conflict target `(device_id, recorded_at, seq)` is named in the plan | Insert: tracker (own device); Select: fleet members |
| Heartbeat telemetry | TBD | TBD — payload: bearer, signal 0–4 + dBm, battery, location_enabled, bg permission, `state_seq`, `fcm_deprioritized`, outbox depth, server `received_at = now()` | TBD |
| Geofences | TBD | TBD — must include a Postgres CHECK enforcing ≥3 vertices | TBD |
| Geofence crossings | TBD | TBD — must stamp real `crossed_at` | TBD |
| Trails (30-day, partitioned) | TBD | TBD — pg_partman daily partitions, 30-day drop | TBD |
| Users / roles (owner + user) | TBD | TBD — DB CHECK + trigger blocks client role edits | TBD |
| Controller installations + remote revoke | TBD | TBD | Owner-only |
| Media sessions (saved/active) | TBD | TBD | Owner-only |
| Commands / wake (FCM + fallback) | TBD | TBD | TBD |
| Enrollment (anonymous tracker binding) | TBD | TBD — anonymous `auth.uid()` + 10-min enrollment window + one-time Owner approve | TBD |

## 3. RLS policy matrix (direction — exact SQL in Phase 2)

- RLS enabled on **every** table in an exposed schema. One policy per
  operation (SELECT / INSERT / UPDATE / DELETE), naming the role
  (`to authenticated`), `USING` for reads/updates/deletes, `WITH CHECK`
  for inserts/updates. Never `using (true)` on private data.
- Never authorise from `user_metadata` (users can edit it); use
  `raw_app_meta_data` or a membership table.
- Wrap `auth.uid()` as `(select auth.uid())`; index the columns policies
  filter on. Anonymous tracker rows are gated by the `is_anonymous` JWT
  claim (locked design #1).
- Owner-only areas (diagnostics, installations, revoke): `is_owner()` +
  UI gating.
- Views use `security_invoker`; `security definer` functions check the
  caller and set `search_path`.
- Supabase stopped granting API access to new tables automatically on
  existing projects (30 Oct 2026) — new tables need explicit grants;
  verify per project.

## 4. Realtime

- RLS-gated Private Broadcast channel `fleet:live:<device_id>`,
  `persist=false` (named in the final plan).
- Exact payload shapes: **TBD** — from audit PDF Part 2
  (`docs/api-contracts.md`).

## 5. Scheduled jobs (pg_cron)

- 30 s viewer-lease reaper; daily `cron.job_run_details` pruner; daily
  trail-partition pruner (30-day drop); 6 h external keep-alive ping
  (cron-job.org) to prevent the 7-day free-tier pause.
- Weekly encrypted `pg_dump` to the owner's private Google Drive.

## 6. Free-tier sizing (Gemini's model — estimates, NOT measurements)

Database ~90.2 MB of 500 MB (18%) under heavy 8 h/day movement. Realtime
~388.8k of 2M messages/month (19.4%). Egress ≤231 MB of 5 GB (4.5%).
Edge Functions ~900 of 500k (0.18%). Real usage will differ — verify
against the Supabase dashboard in the first month of use.

## 7. Phase 0 open questions (must be resolved before Phase 2)

1. Exact table + column names for every concept in §2 — source: Gemini
   audit PDF Part 2. (Highest priority.)
2. Exact RLS policies per table × operation.
3. Exact realtime payload shapes (see `docs/api-contracts.md`).
4. The 4 FCM collapse-key names (final plan says "4 collapse keys" only).
5. Anonymous-tracker enrollment: exact RLS/claim mechanics for the
   10-minute window + one-time approve.
6. D4/D5 Gemini diff (verification continuation, Tasks 4b–8) — may add
   schema needs (e.g. camera-cache metadata).
