# PROGRESS.md — running log (newest at top)

## 2026-12-20 — Phase 1 Foundation (in verification, not committed yet)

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
