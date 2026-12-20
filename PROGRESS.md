# PROGRESS.md — running log (newest at top)

## 2026-12-20 — Phase 2a Migration 1 applied & verified (NOT committed yet)

- Linked repo to NEW Supabase Free project `trace`:
  - Project ref: `zuwvofltmhrbakpvovgv`
  - Region: `ap-southeast-1` (Singapore)
  - Postgres: `17.12.0.010` (`ACTIVE_HEALTHY`)
  - Existing project `track` (`oitocynxumzpbwmtzkfu`, `ap-northeast-1`) untouched.
- Applied 3 fixes to `docs/phase-2-backend-plan.md` (bearer CHECK lines checked,
  `device_update_status.status` CHECK added, `cron-job.org` replaces
  `.github/workflows/keep-alive.yml`).
- Created & applied `supabase/migrations/202612200001_extensions_and_private_helpers.sql`
  via `supabase db push --linked --yes` (Migrations 2–6 NOT written):
  - `viewer_leases`: 9 exact audit columns + `PRIMARY KEY (controller_id, device_id, lease_type)` + RLS enabled.
  - `keep_alive`: 1 row (`id = 1`), `SELECT (id)` granted to `anon`/`authenticated` only, RLS enabled.
  - Auto-RLS trigger `trg_auto_enable_rls`: verified on scratch table `_rls_trigger_smoke` (`relrowsecurity = true`), then dropped.
  - Extensions: `pg_cron` `1.6.4` (`pg_catalog`), `pg_net` `0.20.4` (`extensions`), `pg_partman` `5.3.1` (`extensions`); PostGIS NOT installed.
  - `private` schema: `anon_usage = false`, `auth_usage = false`.
- Not committed (user commits manually). Migrations 2–6 await Gemini verification.

## 2026-12-20 — Phase 2 Backend (plan mode, awaiting plan approval)

- Saved authoritative Gemini audit PDF Part 2 extract verbatim to
  `docs/audit-part2-schema-source.md` (zero paraphrasing, zero added columns).
- Synced `docs/database-schema.md` and `docs/api-contracts.md` strictly to audit
  facts; missing column lists and unspecified RPC/payload shapes marked
  `OPEN QUESTION`.
- Wrote `docs/phase-2-backend-plan.md` covering migrations 0001–0006, 15
  clearly labeled `PROPOSED — NOT audit` column lists, RLS matrix, `pg_cron`
  jobs, 2 Edge Functions (`dispatch-fcm`, `create-ephemeral-transfer-url`),
  verification plan, risks (Free-tier extensions + 1 GB/month Logs Ingest cap),
  and open questions (incl. Free-tier 2-project limit).
- No migration SQL written yet; no Supabase changes made. Next step: user
  approves `docs/phase-2-backend-plan.md` and resolves open questions.

## 2026-12-20 — Phase 1 Foundation (committed as `d9d6270`)

- Implemented Phase 1 empty monorepo skeleton per `docs/phase-1-foundation-plan.md`:
  - `build-logic/` included build with 5 convention plugins (`trace.android.application`,
    `trace.android.library`, `trace.jvm.library`, `trace.android.compose`, `trace.hilt`).
  - `app-tracker` (`com.livetracker.tracker`) + `app-controller` (`com.livetracker.controller`)
    with `minSdk = 34`, `targetSdk = 36`, `compileSdk = 37`, and `arm64-v8a` ABI split.
  - Core modules: `:core:common`, `:core:domain` (pure Kotlin JVM), `:core:data-supabase`,
    `:core:data-local`, `:core:design-system`, `:core:navigation` (Android libraries).
  - Single placeholder feature module: `:feature:placeholder` (depends on `:core:*` only).
  - `gradle.properties` with `-XX:+UseParallelGC`.
  - Gradle `9.9.4` wrapper bootstrapped from `services.gradle.org`.
  - `detekt` + `ktlint` wired via `build-logic/` and enabled in `scripts/verify-phase.sh`.
    Spotless + Konsist deferred to Phase 3; `verification-metadata.xml` deferred to Phase 7.
  - `connectedDebugAndroidTest`: SKIPPED (no device/emulator attached; empty Phase 1 skeleton).
- Resolved catalog versions in `gradle/libs.versions.toml` (catalog-only — no library deps
  wired into Phase 1 empty modules):
  - `gradle = "9.9.4"`, `agp = "9.5.0"`, `kotlin = "2.5.0"`, `ksp = "2.3.15"`
  - `supabase-kt = "3.9.0"`, `room = "2.8.5"`, `datastore = "1.2.1"`
  - `compose-bom = "2026.12.00"`, `hilt = "2.61"`, `ktor = "3.6.3"`, `tink = "1.24.0"`
  - `maplibre = "13.8.0"` (locked `android-sdk-opengl` variant)
  - `junit = "4.13.2"`, `detekt = "2.0.0-alpha.8"` (`dev.detekt`, Kotlin 2.5.0 compatible),
    `ktlint-gradle = "15.0.1"`, `konsist = "0.18.1"` (latest stable pre-1.0)
- Build order per `docs/constitution.md` §8: Phase 1 Foundation → Phase 2 Backend →
  Phase 3 Shared core → Phase 4 Tracker → Phase 5 Controller.

## 2026-12-20 — Phase 0 pack prepared (docs + skeleton only)

- Phase 0 starter pack built from `final-plan.md` (approved 2026-12-20 00:46)
  + build-workflow research (Spec-Kit structure + GSD fresh-context +
  Anthropic harness, hand-rolled for Antigravity).
- Pack contents: AGENTS.md, GEMINI.md, docs/ (constitution, PRD with FR-1…,
  technical design, architecture + reuse registry, SQL-first schema,
  API contracts, UI/UX), docs/adr/ (6 ADRs), docs/features/ (31 specs:
  B1–B15, C1–C11, D1–D5), features.json (31 features, all `"passes": false`),
  prompts/ (00–06), skeleton Gradle files, init.sh, scripts/verify-phase.sh.
- Plan status: D4/D5 diff arrived 2026-12-20 ~10:09 and is merged into
  `final-plan.md`, `docs/features/D4-loading-screens.md`, and
  `docs/features/D5-camera-cache.md`. Building: 0% feature code (Phase 1
  foundation only).
- Phase 0 open questions (deferred to Phase 2): exact table/column names beyond
  `viewer_leases` and `app_releases` (take from Gemini audit PDF Part 2);
  exact realtime payload shapes; the 4 FCM collapse-key names; headless
  tracker → fleet binding mechanics beyond the locked enrollment design.
- Next step: fresh verifier checks Phase 1 diff, then commit Phase 1 and start
  Phase 2 (Backend).
