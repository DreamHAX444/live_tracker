# Technical Design — Trace (Tracker + Controller)

**Status:** Phase 0 draft. How the PRD will be built. The full engineering
spec lives in Gemini's audit PDF (Part 2); where this file and the audit
disagree, `final-plan.md` wins.

## 1. System overview

Two Android/Kotlin apps in one monorepo, one Supabase project (Free plan):

- **Tracker app** — headless. UI process exists for setup/permissions only;
  all runtime work lives in a lean UI-free `:bg` process (service, auth,
  outbox, sync, WebRTC). No account, no pairing, no UI, zero notifications.
- **Controller app** — full UI (MapLibre map, device details, diagnostics,
  geofence, trail, files, camera/audio). Google sign-in, PIN/biometric lock,
  owner + user roles.
- **Backend** — Supabase Postgres + Auth + Realtime + Storage + Edge
  Functions (Free). RLS on 100% of tables. GitHub Releases hosts APKs
  (≤2 GB/asset); a signed manifest lives in Postgres. Google Drive (owner's
  free 15 GB) relays large files. Free external cron (cron-job.org) pings
  every 6 h to prevent the 7-day free-tier pause.

## 2. Module map (monorepo)

See `docs/architecture.md` for the full graph. Summary:

- `:app-tracker`, `:app-controller` — composition roots only (Activity,
  Application, DI wiring, manifest).
- `:core:common` — pure Kotlin: Result/error types, mappers, time, validation.
- `:core:domain` — pure-Kotlin domain: models, repository interfaces, use
  cases. No Android/Room/Compose.
- `:core:design-system` — Compose theme, tokens, reusable components.
- `:core:data-supabase` — THE ONE SupabaseClient, config, safe-call wrapper,
  auth, realtime helpers.
- `:core:data-local` — Room (WAL) / DataStore, offline queue, sync.
- `:core:navigation` — shared navigation contracts.
- `:feature:*` — one module per feature; consumes domain/data/design-system
  only; never depends on another feature or on `:app:*`.
- `build-logic/` — Gradle convention plugins (one place for compileSdk/
  targetSdk, lint, detekt/ktlint, KSP).
- `supabase/` — migrations (numbered, never edit a shipped one), seed,
  RLS tests, Edge Functions.

## 3. Tech stack (pinned)

Gradle 9.9.4, AGP 9.5.x, Kotlin 2.5.0, supabase-kt 3.9.0, API 34–37.2.
Room 2.8.5 WAL + stable DataStore 1.2.1 + custom Tink Aead serializer
(catches GeneralSecurityException → CorruptionException; avoids the
datastore-tink 1.3.0-alpha09 crash). No EncryptedSharedPreferences
(deprecated Jul 2025). Ktor OkHttp engine, compact JSON over Private
Broadcast, cleartext off, Certificate Transparency + ECH. Hilt for
Controller UI, manual DI in `:bg`. No Rust. All versions in
`gradle/libs.versions.toml` — never hard-code a version elsewhere.

## 4. Navigation

- Controller: one persistent full-screen map canvas; 3-dot drawer →
  Users → User Details holds ALL settings. No bottom nav on the map.
- Tracker: no navigation (no UI).

## 5. State management

- Per screen: ViewModel + single UI state. State transitions enumerated in
  the UI spec (loading / empty / error / offline) — a screen with no
  empty/error state specified is not specified.
- Tracker power: 3-state machine SLEEP_STANDBY / AWAKE_LIVE / MEDIA_ACTIVE,
  fenced by monotonic `state_seq`.
- Device health (controller display): 4 named states ONLINE_LIVE /
  IDLE_HEALTHY / DEGRADED / OFFLINE_UNKNOWN, decoupled from the power state.
- Never show false OFFLINE: loading ≠ offline; 5 s resume grace with a
  "Syncing…" chip; hydrate from Room first.

## 6. Error-handling strategy

- Typed error taxonomy everywhere (network, auth, permission, media,
  server). Every error path surfaces a user-visible message or a logged
  error with context. Empty catch blocks are forbidden.
- Offline auth-refresh failure = paused, never logout.
- Typed probe errors in diagnostics (never blank results, never a bare
  letter/code).

## 7. Offline / sync strategy

- Transactional Room Outbox on the tracker; 50-row batches via idempotent
  RPC; `ON CONFLICT (device_id, recorded_at, seq) DO NOTHING`.
- Spatio-temporal dedupe before the outbox (≥20 m / ≥15° / ≥15 min).
- FLP hardware batching + WorkManager check-ins (15–30 min) in sleep.
- Controller: Room past-day cache for trails; camera cache (D5) read-first.
- Single source of truth: server `now()` for leases/crossings; monotonic
  `state_seq` fences stale state.

## 8. Threading / coroutines

- Main thread only for UI. MediaStore, file I/O, and crypto off the main
  thread. Mutex-serialized token refresh in `:bg`. `enableLifecycleCallbacks
  = false` in `:bg` only (supabase-kt session-lifecycle trap — verify in
  Phase 3). JSON `encodeDefaults = true`.

## 9. Logging / observability

- Heartbeat telemetry: bearer, signal 0–4 + dBm, battery, location_enabled,
  bg permission, `state_seq`, `fcm_deprioritized`, outbox depth,
  server-stamped `received_at = now()`.
- FCM downgrade logging (priority vs originalPriority).
- Diagnostics forensics: crash/kill/command history incl. MemoryLimiter
  markers and force-stop detection.

## 10. Locked designs (user decisions 2026-12-20 08:50)

1. **Zero-account Tracker:** Supabase Anonymous Auth (`signInAnonymously`,
   auto-refreshed in `:bg`) + `is_anonymous` JWT claim in RLS + 10-minute
   Owner-controlled enrollment window + one-time Owner approve; reinstall =
   new `auth.uid()`, reopen window. (Exact RLS/claim mechanics: TBD — see
   `docs/database-schema.md` open questions.)
2. **Stock Android + zero notifications (tracker only):** location FGS still
   runs in AWAKE_LIVE but hidden from the shade (POST_NOTIFICATIONS not
   granted); unavoidable: Quick Settings Task Manager shows the active FGS +
   green privacy dot during GPS/mic/camera; FCM downgrades after ~7 days →
   ~15–30 min wake delay in deep Doze (accepted); no remote location-on /
   background camera-mic on stock unrooted; UIDT on Controller only,
   tracker streams chunks. Controller notifications are allowed.
3. **Public repo:** direct APK hosting from GitHub Releases; 6 h keep-alive
   via external cron (cron-job.org); never commit google-services.json /
   keystores / `sb_secret_` / FCM JSON / pg_dump — backups to Owner's
   private Drive.
4. **Drive relay, zero Google login on Tracker:** Controller opens the
   resumable upload session, passes only the Location URI to Tracker (PUT
   needs no Bearer); Controller→Tracker via client-side AES-256-GCM + temp
   anyone-reader link + key over Supabase.
5. **Rooted Pixel 6 Pro, both apps:** isolated DataStores/Room/FileProviders;
   Controller Keystore PIN pepper bound to biometric/lock-screen auth; Play
   Integrity off; Magisk su only to Tracker; self-testing guardrails (never
   validate Doze wake from the same phone, Force CGNAT toggle, mute speaker
   in audio tests).

## 11. Decision log

All architectural decisions: `docs/adr/`. If a decision contradicts the
PRD, the ADR wins — and the agent must say so.
