# Phase 1 — Foundation Plan

> Status: **DRAFT — awaiting user approval** (Plan mode; no code or config edited yet).

## Goal

Establish a compiling, empty multi-module Gradle monorepo matching `docs/architecture.md` §1–§2 with a working Gradle wrapper and `build-logic/` convention plugins so every subsequent phase builds on one shared configuration. Also update the stale `D4/D5` line in `PROGRESS.md`.

---

## 1. Existing Repo State (Exploration)

| File | Current Status | What It Already Covers |
|---|---|---|
| `settings.gradle.kts` | Skeleton | `includeBuild("build-logic")`, `pluginManagement` & `dependencyResolutionManagement` repos (`FAIL_ON_PROJECT_REPOS`), `rootProject.name = "trace"`, commented-out `include(...)` lines for all core/app modules + `:feature:auth` example. |
| `gradle/libs.versions.toml` | Skeleton | Pins `gradle = "9.9.4"`, `agp = "9.5.0"`, `kotlin = "2.5.0"`, `supabase-kt = "3.9.0"`, `room = "2.8.5"`, `datastore = "1.2.1"`. `[libraries]` and `[plugins]` sections are empty (`TBD`). |
| `init.sh` | Working shell script | Prints Java, Gradle wrapper presence, Android SDK, Supabase CLI; if `gradlew` exists, runs `./gradlew :app-tracker:assembleDebug :app-controller:assembleDebug` and `./gradlew testDebugUnitTest lintDebug`. |
| `scripts/verify-phase.sh` | Working shell script | Runs `clean`, `assembleDebug` (both apps), `testDebugUnitTest`, `lintDebug`, conditional `connectedDebugAndroidTest` if `adb devices` shows a device. `detekt ktlintCheck` line is commented out pending Phase 1. |
| `build-logic/` | Missing | Not yet created. |
| `gradlew` / `gradlew.bat` / `gradle/wrapper/` | Missing | Not yet created. Global `gradle` is not on `PATH` on this machine. |
| Root `build.gradle.kts` / `gradle.properties` | Missing | Not yet created. |
| Modules (`:app-*`, `:core:*`, `:feature:*`) | Missing | Not yet created. |

**Local toolchain snapshot (verified 2026-12-20):**
- Java: `openjdk version "21.0.13.1" 2026-11-17 LTS`
- Android SDK: `C:\Users\ZNS\AppData\Local\Android\Sdk`
- Installed SDK platforms: `android-34`, `android-35`, `android-36`, `android-36.1`, `android-37.0`
- Installed build-tools: `34.0.0`, `36.0.0`
- Supabase CLI: present
- Global `gradle`: NOT FOUND

---

## 2. Modules to Create (per `docs/architecture.md` §1)

| Module | Type | Purpose | Depends On |
|---|---|---|---|
| `build-logic/` (included build) | Gradle convention plugins | Single source of truth for `compileSdk` (`37`), `targetSdk` (`36`), `minSdk`, AGP built-in Kotlin, lint, and shared module settings (no per-module drift, no `buildSrc`). | Version catalog (`gradle/libs.versions.toml`) |
| `:app-tracker` | Android application (`com.livetracker.tracker`) | Headless Tracker composition root (empty `Application` + minimal manifest placeholder; no feature code). | `:core:common`, `:core:domain`, `:core:data-supabase`, `:core:data-local`, `:core:navigation`, placeholder `:feature:*` (TBD — Q1) |
| `:app-controller` | Android application (`com.livetracker.controller`) | Controller composition root (empty `Application` + minimal manifest placeholder; no feature code). | `:core:common`, `:core:domain`, `:core:data-supabase`, `:core:data-local`, `:core:design-system`, `:core:navigation`, placeholder `:feature:*` (TBD — Q1) |
| `:core:common` | Pure Kotlin (JVM library) | Shared primitives: `Result`/error types, time, validation (empty in Phase 1). | None |
| `:core:domain` | Pure Kotlin (JVM library) | Pure domain models, repository interfaces, use cases. Must NOT import Android/Room/Compose (empty in Phase 1). | `:core:common` |
| `:core:data-supabase` | Android library | Home of the ONE `SupabaseClient` + auth/realtime/safe-call helpers (empty in Phase 1). | `:core:domain` |
| `:core:data-local` | Android library | Room (WAL) / DataStore / offline outbox / camera cache (empty in Phase 1). | `:core:domain` |
| `:core:design-system` | Android library (Compose) | Theme, design tokens, reusable UI components (empty in Phase 1). | `:core:common` |
| `:core:navigation` | Android library (or JVM — see Q3/Q5) | Shared navigation contracts (empty in Phase 1). | `:core:common` (no app deps) |
| `:feature:*` placeholder | Android library | Placeholder feature module(s) proving the Gradle dependency rule (feature → core only, never another feature or `:app:*`). Exact module name(s) pending Q1. | `:core:domain`, `:core:common` (and `:core:design-system` / `:core:navigation` / `:core:data-*` only where needed) |

---

## 3. Files to Create

- **Gradle wrapper & root config**
  - `gradlew`, `gradlew.bat`, `gradle/wrapper/gradle-wrapper.jar`, `gradle/wrapper/gradle-wrapper.properties` — pinned Gradle `9.9.4` wrapper (method pending Q2).
  - `build.gradle.kts` — root aggregator declaring plugins `apply false` from `gradle/libs.versions.toml`.
  - `gradle.properties` — JVM args (incl. `-XX:+UseParallelGC` per `constitution.md` §3, pending Q8), AndroidX flags, configuration-cache / non-transitive R-class settings.
- **Convention plugins (`build-logic/`)**
  - `build-logic/settings.gradle.kts` — links `../gradle/libs.versions.toml` as `libs`.
  - `build-logic/convention/build.gradle.kts` — registers convention plugin IDs (exact set pending Q4).
  - `build-logic/convention/src/main/kotlin/...` — plugin implementations:
    - Android application convention plugin (shared `compileSdk = 37`, `targetSdk = 36`, `minSdk`, lint, Java/Kotlin toolchain).
    - Android library convention plugin (same defaults for `:core:*` / `:feature:*`).
    - Pure JVM Kotlin library convention plugin (for `:core:common`, `:core:domain` — enforces no Android SDK on classpath).
    - Optional Compose / Hilt / quality plugins pending Q4 & Q5.
- **Empty module skeletons** (each with only `build.gradle.kts` + minimal `AndroidManifest.xml` for Android modules, zero feature logic):
  - `app-tracker/build.gradle.kts`, `app-tracker/src/main/AndroidManifest.xml`
  - `app-controller/build.gradle.kts`, `app-controller/src/main/AndroidManifest.xml`
  - `core/common/build.gradle.kts`
  - `core/domain/build.gradle.kts`
  - `core/data-supabase/build.gradle.kts`, `core/data-supabase/src/main/AndroidManifest.xml`
  - `core/data-local/build.gradle.kts`, `core/data-local/src/main/AndroidManifest.xml`
  - `core/design-system/build.gradle.kts`, `core/design-system/src/main/AndroidManifest.xml`
  - `core/navigation/build.gradle.kts`, `core/navigation/src/main/AndroidManifest.xml`
  - `feature/<placeholder>/build.gradle.kts`, `feature/<placeholder>/src/main/AndroidManifest.xml` (exact module(s) pending Q1)
- **Optional (only if approved in Q4/Q7/Q8)**
  - `gradle/verification-metadata.xml` (pending Q8)
  - `detekt` / `ktlint` / `spotless` / `konsist` configs (pending Q4)
  - PowerShell wrapper scripts if requested (pending Q7)

---

## 4. Files to Modify

| File | Exact Change |
|---|---|
| `settings.gradle.kts` | Uncomment/add `include(...)` for `:app-tracker`, `:app-controller`, `:core:common`, `:core:domain`, `:core:data-supabase`, `:core:data-local`, `:core:design-system`, `:core:navigation`, and the approved `:feature:*` placeholder(s). |
| `gradle/libs.versions.toml` | Add `[plugins]` entries (AGP, Kotlin, convention plugins, plus any approved quality plugins) and only the `[libraries]` entries approved in Q5. Keep all existing pinned versions unchanged. |
| `PROGRESS.md` | Fix the stale line stating the `D4`/`D5` diff is pending (record that it arrived 2026-12-20 ~10:09 and is merged into `final-plan.md`, `docs/features/D4-loading-screens.md`, and `docs/features/D5-camera-cache.md`). |
| `scripts/verify-phase.sh` | Only if approved in Q4: uncomment `./gradlew detekt ktlintCheck` once wired via `build-logic/`. Otherwise leave untouched. |

---

## 5. Files I Will NOT Touch

- `docs/constitution.md`, `docs/architecture.md`, `docs/prd.md`, `docs/technical-design.md`, `docs/database-schema.md`, `docs/api-contracts.md`, `docs/ui-ux.md`, `docs/adr/*`, `docs/features/*`
- `features.json` (no feature is implemented in Phase 1; all `"passes"` stay `false`)
- `AGENTS.md`, `GEMINI.md`, `README.md`, `prompts/*`
- `init.sh` (already handles `gradlew` presence/absence properly)
- `supabase/` (Phase 2)
- Any secret / keystore / `google-services.json` / `.env`

---

## 6. Open Questions (Must Be Answered Before Implementing)

1. **`:feature:*` placeholder modules:** Should Phase 1 create a single placeholder (e.g. `:feature:placeholder` or `:feature:auth`), or the full set of named `:feature:*` modules up front? If the full set, please list the exact module names and which app(s) depend on each.
2. **Gradle wrapper bootstrap:** Global `gradle` is not installed on this machine. How should we generate `gradlew`, `gradlew.bat`, and `gradle/wrapper/*` for Gradle `9.9.4` — download the official Gradle `9.9.4` distribution zip and run `gradle wrapper`, or use an existing local Gradle installation/path?
3. **Namespaces / package names:** App IDs are fixed (`com.livetracker.tracker`, `com.livetracker.controller`). Confirm library namespaces should be `com.livetracker.core.<name>` (no hyphens, e.g. `com.livetracker.core.datasupabase`, `com.livetracker.core.datalocal`, `com.livetracker.core.designsystem`, `com.livetracker.core.navigation`) and `com.livetracker.feature.<name>`.
4. **Convention plugins & static analysis in Phase 1:** What plugin set should `build-logic/` expose (e.g. `trace.android.application`, `trace.android.library`, `trace.jvm.library`, `trace.android.compose`, `trace.hilt`), and should **detekt / ktlint / Spotless / Konsist** be wired now in Phase 1 (uncommenting `scripts/verify-phase.sh` line 18) or deferred until Phase 3/7?
5. **Version pins in `gradle/libs.versions.toml`:** Should Phase 1 stay strictly minimal (only AGP/Kotlin/build-logic plugins, zero extra libraries until Phase 3), OR pin versions now for Compose BOM, Hilt, KSP, Ktor, Tink, MapLibre, JUnit, detekt/ktlint/Konsist? (If pinning now, please confirm exact versions or approve resolving the latest stable compatible with Kotlin 2.5.0 / AGP 9.5.0.)
6. **`minSdk` & ABI split:** Confirm `minSdk = 34` (per stack "API 34–37.2") and whether the `arm64-v8a` ABI split should be configured in Phase 1 or deferred to release hardening.
7. **Windows shell execution:** `init.sh` and `scripts/verify-phase.sh` are Bash scripts. Should we verify via Git Bash (`bash ./init.sh`, `bash ./scripts/verify-phase.sh`) only, or also add PowerShell equivalents?
8. **`gradle.properties` & `verification-metadata.xml`:** Confirm `gradle.properties` should enable `-XX:+UseParallelGC` (per `constitution.md` §3), and whether `gradle/verification-metadata.xml` should be generated in Phase 1 or deferred.

---

## 7. Verification Steps (Post-Implementation)

Run and paste actual output for all of the following:

1. `bash ./init.sh` (or approved equivalent per Q7) — must detect `gradlew: present` and pass baseline `assembleDebug`, `testDebugUnitTest`, and `lintDebug`.
2. `./gradlew tasks --all` (or `.\gradlew.bat tasks --all`) — confirms every module and convention plugin resolves cleanly.
3. `./gradlew :core:common:compileKotlin :core:domain:compileKotlin :core:data-supabase:assembleDebug :core:data-local:assembleDebug :core:design-system:assembleDebug :core:navigation:assembleDebug :app-tracker:assembleDebug :app-controller:assembleDebug` (plus approved `:feature:*` module(s)) — confirms every empty module compiles.
4. `bash ./scripts/verify-phase.sh` — full Phase 1 gate (`clean`, both `assembleDebug`, `testDebugUnitTest`, `lintDebug`, conditional `connectedDebugAndroidTest` or explicit blocked note).
5. Confirm `:core:domain` and `:core:common` have zero Android SDK dependencies (pure Kotlin JVM plugin).
6. Fresh read-only verifier (`prompts/03-verify.md`) checks the diff and reports PASS before committing.

---

## 8. Risks & Mitigations

| Risk | Likelihood | Impact | Mitigation |
|---|---|---|---|
| **Gradle 9.9.4 / AGP 9.5.0 / Kotlin 2.5.0 availability or plugin incompatibility** | Medium | High | Do not downgrade or swap pinned versions silently. If a pinned artifact does not resolve from Maven Central / Google / Gradle Plugin Portal, stop and report the exact resolution error for user decision. |
| **AGP 9.5 built-in Kotlin vs `org.jetbrains.kotlin.android`** | Medium | Medium | AGP 9.x includes built-in Kotlin; applying the standalone `kotlin-android` plugin can cause duplicate/unsupported plugin errors. Use AGP built-in Kotlin in `build-logic/` and verify with `gradlew tasks`. |
| **No global `gradle` on Windows host** | High (confirmed) | Low | Bootstrap wrapper cleanly via Q2; verify both `./gradlew` (Git Bash) and `.\gradlew.bat` (PowerShell). |
| **Empty Android library modules failing `lintDebug` or `assembleDebug` without `namespace` / `AndroidManifest.xml`** | Low | Low | Give every Android module an explicit `namespace` and minimal `AndroidManifest.xml`. |
| **Build-tools 37.0 vs `android-37.0` platform** | Low | Medium | Host has `android-37.0` platform and build-tools `36.0.0` (no `37.0.0` yet). AGP 9.5 normally selects its default build-tools automatically; flag immediately if AGP asks for `37.0.0`. |
| **Over-scoping Phase 1 with feature/UI libraries** | Medium | Medium | Keep Phase 1 strictly empty skeletons + convention plugins; add runtime libraries when their owning phase (3–5) starts. |
