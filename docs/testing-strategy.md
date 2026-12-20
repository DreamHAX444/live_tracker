# Testing Strategy — Trace

## 1. Layers (testing pyramid)

| Layer | What | Where it runs |
|---|---|---|
| Unit | Pure-Kotlin domain / use-cases / repositories, business rules with concrete examples (amounts, roles, boundaries) | JVM, milliseconds — the fast-feedback core |
| Integration | Room, DataStore, Supabase safe-call wrapper, outbox sync | JVM / emulator |
| Instrumented / UI | Compose UI tests for critical journeys, smoke test `appLaunches_doesNotCrash` per app | Emulator or real device |
| Manual device QA | Feature acceptance checklist + `docs/checklists/manual-qa-*.md` | Real device (Pixel 6 Pro) — emulator is NOT sufficient for sensors, GPS, background behaviour, battery, permissions |
| Release | `assembleRelease` + `bundleRelease`, `apksigner verify`, smoke tests against the release build (R8 can break what debug passes) | Milestone gates |

## 2. Coverage bar

New code needs tests. Target: 100% of new code / critical paths (a target
to set in Phase 1, not a law of nature). Every business rule gets a unit
test; every old-app bug (#1–#9) gets an automated regression test.

## 3. How to run each suite

- `./scripts/verify-phase.sh` — the full gate (build + unit + lint +
  instrumented-if-device). Paste its output; a claim without output is not done.
- `./gradlew testDebugUnitTest` — unit only.
- `./gradlew connectedDebugAndroidTest` — instrumented (needs device/emulator).
- RLS tests live in `supabase/tests/` (pgTAP / `supabase test db`) — two-user
  + logged-out tests, run after every migration.

## 4. Device matrix

- Primary: rooted Pixel 6 Pro (runs BOTH apps — testing phone AND primary
  owner phone). Android 16.
- Secondary (Phase 6): at least one stock unrooted phone (Infinix/XOS,
  Xiaomi, or Samsung) for OEM-whitelist and stock-limitation checks.

## 5. Verification ladder (every phase, in order)

1. Compile → 2. Static analysis (lint, detekt/ktlint) → 3. Unit tests →
4. Instrumented/UI tests → 5. Release build → 6. Manual device QA →
7. Independent verification (fresh verifier) → 8. Regression (Template 06).
A regression fails the phase even if the new feature works.

## 6. Drills (scripted, Phase 4–6)

ADB kill / Doze / MemoryLimiter / FGS drills, overnight soak, battery
audit, 16 KB ELF gate (`check_elf_alignment.sh` + `zipalign`), kill-and-
reopen both apps, permission revoked, network drop mid-sync.
