# ADR-0002 — Stack / toolchain

- **Status:** Accepted
- **Date:** 2026-12-20
- **Deciders:** user (approved in final-plan.md 2026-12-20 00:46)

## Context

The stack must be locked before any code, be free, and match the Gemini
audit's verified corrections (Dec 2026 baselines).

## Decision

Gradle 9.9.4, AGP 9.5.x, Kotlin 2.5.0, supabase-kt 3.9.0, API 34–37.2.
Room 2.8.5 WAL + stable DataStore 1.2.1 + custom Tink Aead serializer.
Ktor OkHttp engine. MapLibre Native + OpenFreeMap/VersaTiles. Hilt for
Controller UI, manual DI in tracker `:bg`. No Rust. All versions pinned in
`gradle/libs.versions.toml` only.

## Considered options

1. **Locked Dec 2026 baselines (chosen)** — verified corrections applied
   (~3,000 Postgres Changes threshold, no invented MemoryLimiter caps,
   CVE-2025-48757 = Lovable's, no binary Broadcast in Kotlin client, 10 s
   refresh reuse window + `:bg` Mutex).
2. EncryptedSharedPreferences — rejected: deprecated Jul 2025.
3. datastore-tink 1.3.0-alpha09 — rejected: crash; custom Tink Aead
   serializer instead.

## Consequences

- `targetSdk` must be re-checked against the Play requirement at release
  time (API 36 since 31 Aug 2026 — the requirement moves).
- supabase-kt 4.0 upgrade later must preserve sessions (see final-plan §G).
