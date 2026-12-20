# Constitution — Trace (Tracker + Controller)

**Status:** Phase 0 draft, pending user approval. This file outranks every
other document except `docs/prd.md`'s binding decisions. If it conflicts with
a feature spec, say so in PROGRESS.md and fix the doc — never silently drift.

## 1. Purpose

A private live-tracker fleet app: a headless Tracker app on a tracked phone
and a Controller app for the owner. Live location, Wake/Sleep, camera, audio,
geofence, file access, and an update system — built once, built right.

## 2. Non-negotiable principles

1. **Totally free — no premium/paid anything.** Supabase Free, FCM Spark,
   GitHub Releases, OpenFreeMap/VersaTiles, free STUN, owner's free 15 GB
   Google Drive. If a design needs a paid tier, replace it with a free
   alternative. Never design toward a paid upgrade.
2. **Never show false OFFLINE.** Loading means "waiting for live data";
   OFFLINE_UNKNOWN means "no signal within threshold". Never show OFFLINE
   while still waiting. On resume, hydrate from Room first and show a
   "Syncing…" chip for up to 5 s before any Offline transition is allowed.
3. **The tracker can never stay awake forever.** Lease-backed wake (60 s
   renewable viewer lease), 15-min "Keep Awake" hold, 15-min local hard
   wake-ceiling. No 60 s sleep heartbeat — 15–30 min WorkManager check-ins
   in sleep, 30 s heartbeat only while AWAKE_LIVE.
4. **Privacy by default.** No fleet-data prefetch before PIN — only non-PII
   warmup. All fleet data loads after unlock. FLAG_SECURE masks Recents.
   Tracker: no account, no pairing, no UI, zero notifications.
5. **Security is a gate, not a feature.** RLS on 100% of tables. Google
   sign-in only. Exactly two roles: owner and user — no admin. Service_role
   key never leaves the server. Secrets never committed; the repo is PUBLIC.
6. **Contracts freeze before code.** Schema and API contracts are frozen
   before either app's feature code. A contract changes only via ADR +
   approval, never silently to fit a bug.
7. **One feature at a time, verified, committed.** Fresh session per feature,
   plan approved before code, fresh verifier per feature, git commit per
   verified feature. The builder never grades its own work.
8. **Never guess.** If it is not in `docs/` or the code, stop and ask, or look
   it up in official docs and cite the page. Never invent a table, column,
   endpoint, or SDK call.

## 3. Stack (pinned)

Gradle 9.9.4, AGP 9.5.x, Kotlin 2.5.0, supabase-kt 3.9.0, API 34–37.2.
Room 2.8.5 WAL + stable DataStore 1.2.1 + custom Tink Aead serializer.
Ktor OkHttp engine. Single Gradle monorepo, build-logic included build
(no buildSrc), AGP built-in Kotlin, ParallelGC, arm64-v8a ABI split.
MapLibre Native + OpenFreeMap/VersaTiles (no card, no key). STUN-only
WebRTC (free). All versions in `gradle/libs.versions.toml` only.

## 4. Architecture pattern

Clean Architecture, feature modules. Domain = pure Kotlin (never imports
Android/Room/Compose). Data implements domain interfaces. UI calls use
cases, never the DB/client directly. A feature NEVER depends on another
feature or on `:app:*`. Tracker = UI process (setup only) + lean UI-free
`:bg` (service, auth, outbox, sync, WebRTC). Hilt for Controller UI,
manual DI in `:bg`. No Rust.

## 5. Testing bar

Testing pyramid + Konsist, Detekt, Spotless, LeakCanary, StrictMode,
16 KB ELF gate, `verification-metadata.xml`. Every feature ships with unit
tests (domain/use-cases) and, where it touches the screen or the device,
instrumented/manual checks on a real device (Pixel 6 Pro). Never edit a
test to make it pass. Never swallow errors. Definition of Done:
`docs/checklists/phase-definition-of-done.md`.

## 6. Security rules

- RLS on every table; one policy per operation; never `using (true)` on
  private data; never authorise from `user_metadata`.
- Wrap `auth.uid()` as `(select auth.uid())`; index RLS-filtered columns.
- Views use `security_invoker`; `security definer` functions check the
  caller and set `search_path`.
- PIN = Argon2id or PBKDF2-HMAC-SHA256 600k iterations + salt + Keystore
  pepper + progressive lockout.
- Test as three people: logged-out visitor, user A, user B (must not see
  each other's rows).

## 7. What "done" means

A phase is done only when its Definition of Done is fully ticked with
pasted evidence, the verifier reports PASS, and the user has approved.
Completion lives outside the model: only `features.json` + the Definition
of Done decide done.

## 8. Phases (order is the point)

0. Freeze the spec pack (this pack) → 1. Foundation (module skeleton) →
2. Backend first (Supabase migrations + RLS) → 3. Shared core → 4. Tracker
app → 5. Controller app → 6. Integration (two apps together) → 7. Hardening
& release → 8. Learn & maintain. Do not start the next phase until the
current gate is ticked and committed.
