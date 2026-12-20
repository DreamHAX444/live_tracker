# Trace — Tracker + Controller — Agent Instructions

Canonical rules for coding agents. `GEMINI.md` points here. Subsystem rules live
next to their code; the list is at the bottom. If any rule here conflicts with a
feature spec, the spec wins for that feature only — and say so in PROGRESS.md.

## How to talk to me (settled prompt rules — apply to every message)

- Use ALL available Antigravity skills (Gravitas, Ponytail, Untangle, UI/UX Pro,
  reuse-first, plus every other integrated skill/plugin incl. UI-related and
  token-saving ones). Keep token/quota use low.
- Model power: LOW for small tasks, MEDIUM for bigger ones, never above medium.
- Always start a new AI task in Plan mode — re-select Plan mode before EVERY
  message. Plan first, code only after the plan is approved.
- The user pastes prompts into Antigravity themself. Never drive the browser to
  send a prompt. Never auto-approve a gate.

## Stack (pinned — versions in gradle/libs.versions.toml only)

- Gradle 9.9.4, AGP 9.5.x, Kotlin 2.5.0, supabase-kt 3.9.0, API 34–37.2.
- Single Gradle monorepo, build-logic included build (no buildSrc), AGP built-in
  Kotlin, ParallelGC, arm64-v8a ABI split.
- Room 2.8.5 WAL + stable DataStore 1.2.1 + custom Tink Aead serializer.
  No EncryptedSharedPreferences (deprecated Jul 2025).
- Ktor OkHttp engine. Supabase Free, FCM Spark, GitHub Releases,
  OpenFreeMap/VersaTiles, free STUN only — totally free, no premium/paid anything.
  If a design needs a paid tier, replace it with a free alternative.
- Tracker = UI process (setup only) + lean UI-free `:bg` (service, auth, outbox,
  sync, WebRTC). Hilt for Controller UI, manual DI in `:bg`. No Rust.

## Commands (the ONLY commands to run)

- `./init.sh` — first thing in every session (baseline smoke test).
- `./gradlew :app-tracker:assembleDebug :app-controller:assembleDebug`
- `./gradlew testDebugUnitTest` · `./gradlew lintDebug`
- `./gradlew connectedDebugAndroidTest` (needs a device/emulator)
- `./scripts/verify-phase.sh` — the full phase gate. Paste its actual output.

## Non-negotiable rules (each with its reason)

1. READ BEFORE WRITING. Before touching a file, read it and the files it
   depends on. Before adding a function, search the codebase for one that
   already does the same thing. (Counters rebuild-instead-of-reuse.)
2. REUSE FIRST, with named pieces. The feature spec names the existing code to
   reuse (file + function/class). Use exactly those pieces. If a listed piece
   cannot be reused, stop and explain why — do not silently rebuild it.
3. NEVER REWRITE a working feature. Do not refactor, rename, or "improve" code
   outside the feature's stated scope. Do not change a function signature, a
   table, a column, or an API payload without updating the spec/contract/ADR
   first and getting it approved.
4. NEVER GUESS. If an API, table, column, or behaviour is not in `docs/` or
   the code, STOP and ask, or look it up in official docs and cite the page.
   Never invent a column, table, endpoint, or SDK call. Never use a placeholder
   key/secret, fake data, or a hardcoded response to make a feature "work".
5. VERIFY BEFORE CLAIMING DONE. Run `./scripts/verify-phase.sh` and paste the
   actual output. "Tests pass" without output is not evidence. A claim without
   pasted evidence is not done.
6. NEVER EDIT A TEST TO MAKE IT PASS. It is unacceptable to remove or edit
   tests because this could lead to missing or buggy functionality. Never
   weaken an assertion to get green.
7. NEVER SWALLOW ERRORS. Every error path must surface a user-visible message
   or a logged error with context. Empty catch blocks are forbidden.
8. STOP AFTER 2 FAILED FIXES, then restart fresh. If you corrected the same
   thing twice and it is still wrong, stop: write a handoff note (what was
   tried, exact errors) and do not try a third fix in this conversation.
   A fresh session reads the handoff + the failing test, not the failed chat.

## Workflow

- ONE FEATURE AT A TIME. Implement exactly the feature in
  `docs/features/<id>-<slug>.md`. Do not add out-of-scope features.
- Fresh session per feature. Session start: read PROGRESS.md, last 20 git log
  entries, features.json; run `./init.sh`; report state in bullets only.
- Plan mode first (prompts/01-plan.md), human approves the plan, then
  implement (prompts/02-implement.md). A fresh verifier checks the work
  (prompts/03-verify.md) — the builder never grades its own work.
- GIT COMMIT per verified feature: `feat(<scope>): <what> — <feature id>`.
  Never force-push, never rewrite shared history.
- STATE: at the end of every session, update PROGRESS.md + features.json
  (flip ONLY `"passes"` for verified features) + write the handoff
  (prompts/05-handoff.md). Then stop. Do not start the next feature.

## Security — no exceptions

- RLS on 100% of tables; one policy per operation; never `using (true)` on
  private data; never authorise from `user_metadata`; service_role key never
  leaves the server. Only the publishable key ships in the app.
- NEVER COMMIT secrets: no `.env`, no keystores, no `google-services.json`,
  no `sb_secret_` / FCM JSON / `pg_dump` files. Backups go to the owner's
  private Google Drive, never into the repo. The repo is PUBLIC.
- Google sign-in only. Exactly two roles: owner and user — no admin.
- PIN is available in-session only from the user — never write a PIN value
  into memory or files.

## Binding product decisions (from docs/prd.md — do not re-litigate)

- No 60 s sleep heartbeat: 15–30 min WorkManager check-ins in sleep;
  30 s heartbeat only while AWAKE_LIVE.
- Lease-backed wake: a controller opening a tracker takes a renewable 60 s
  viewer lease; the tracker auto-sleeps when all controllers close. Owner may
  take a 15-min "Keep Awake" hold. 15-min local hard wake-ceiling — the
  tracker can never stay awake forever.
- No fleet-data prefetch before PIN: only non-PII warmup before unlock.
  All fleet data loads after PIN/biometric. FLAG_SECURE masks Recents.
- STUN-only WebRTC (free): 8–25% of mobile sessions may fail video on
  double-symmetric CGNAT — fallback is an encrypted periodic JPEG snapshot.
  Max 2 concurrent video viewers at 480p / 4 audio-only.
- Tracker: NO account system, NO pairing, NO UI at all. Headless — after
  install and permissions it connects immediately and starts working.
  Zero notifications on the tracker. Controller notifications are allowed.
- Never show false OFFLINE: loading means "waiting for live data";
  OFFLINE_UNKNOWN means "no signal within threshold". Never show OFFLINE
  while still waiting. On resume, hydrate from Room first and show a
  "Syncing…" chip for up to 5 s before any Offline transition is allowed.
- Health states: 4 named DeviceHealthState values — ONLINE_LIVE,
  IDLE_HEALTHY, DEGRADED, OFFLINE_UNKNOWN — decoupled from the 3-state
  TrackerPowerState (SLEEP_STANDBY / AWAKE_LIVE / MEDIA_ACTIVE).
- Retention: 30 days, no permanent archive. Rooted Pixel 6 Pro runs BOTH
  apps (testing phone AND primary owner phone — accepted risk).

## Architecture (pointer)

Clean Architecture, feature modules. Domain = pure Kotlin, never imports
Android/Room/Compose. Data implements domain interfaces. UI calls use cases,
never the DB/client directly. A feature NEVER depends on another feature or
on `:app:*`. Full rules + module graph + reuse registry:
`docs/architecture.md`. Decisions: `docs/adr/`. If a decision contradicts
the PRD, the ADR wins — and you must say so.

## Subsystem rules (path + the one rule you need even if you never open the file)

- `supabase/` → `docs/database-schema.md`; the RLS matrix is law.
- `core/data-supabase/` → the ONE SupabaseClient lives here, nowhere else.
- `core/data-local/` → Room Outbox + DataStore; the offline queue is law.
- `feature/*/` → one module per feature; reuse registry in `docs/architecture.md`.
- `docs/features/` → the feature spec is the unit of build; read it fully first.
- `docs/checklists/` → Definition of Done is the phase gate; no box ticked
  without pasted evidence.

## When compacting, keep

Every decision and its reason, the files changed, the failing test names,
the current feature id and its acceptance checklist state. Drop exploration
that led nowhere.
