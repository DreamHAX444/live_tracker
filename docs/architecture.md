# Architecture — Trace (Tracker + Controller)

## 1. Module dependency graph (ASCII)

```
:app-tracker ──────────┐
                       ├──► :feature:* ──► :core:domain ──► :core:common
:app-controller ───────┘              │            │
                                      ├──► :core:data-supabase
                                      ├──► :core:data-local
                                      ├──► :core:design-system
                                      └──► :core:navigation
:core:data-supabase ──► :core:domain
:core:data-local ──────► :core:domain
:core:design-system ───► :core:common
build-logic/ — convention plugins applied to every module (no per-module drift)
```

## 2. Dependency rules (enforced by Gradle, not prose)

| Rule | Enforced by |
|---|---|
| `domain` = pure Kotlin; never imports Android/Room/Compose | Module config + lint |
| `data-*` implements domain interfaces; UI never touches DB/client directly | Code review + Konsist |
| A feature NEVER depends on another feature or on `:app:*` | Gradle dependency rules |
| Features communicate only via `:core:*` / shared interfaces (`:contracts:`) | Gradle dependency rules |
| The ONE SupabaseClient lives in `:core:data-supabase`, nowhere else | Verifier duplicate check |
| Shared code has exactly one home (`:core:*` / `:feature:*`); if both apps need it, it does not live in either app | Reuse registry below |

## 3. Layer rules

- **UI** (Compose screens, ViewModels): calls use cases, holds one UI state
  per screen, enumerates loading / empty / error / offline states.
- **Domain** (pure Kotlin): models, repository interfaces, use cases.
- **Data**: Room/DataStore (local), Supabase client (remote), mappers.
- **App** (`:app-tracker`, `:app-controller`): composition root only.

## 4. Cross-feature communication

Features never depend on each other. Shared behaviour goes to `:core:*`
or to a shared interface module. If feature B needs 40% of feature A, B's
spec lists A's reusable pieces by file and function name, and B extends
them — it never rebuilds them.

## 5. Reuse registry (seeded from the final plan — extend in Phase 8)

| Capability | Reuse this (exact location) | Do NOT create |
|---|---|---|
| Supabase client + config | `:core:data-supabase` — the one SupabaseClient | A second client in any feature/app |
| Auth session (anon tracker / Google controller) | `:core:data-supabase` auth session helper (Phase 3) | A per-app auth helper |
| Safe-call wrapper (typed errors) | `:core:data-supabase` safe-call wrapper (Phase 3) | Ad-hoc try/catch around Supabase calls |
| Realtime subscription helper | `:core:data-supabase` realtime helper (Phase 3) | A per-feature Realtime channel setup |
| Offline queue / Room Outbox | `:core:data-local` outbox (Phase 3, feature B12) | A second queue table |
| Location engine (FLP tiers) | `:feature:` location engine (B3) | A second FLP wrapper |
| Token refresh | `:core:data-supabase` refresh (B8) | A per-process refresh |
| Viewer lease client | `:feature:` lease client (C3) | A second lease implementation |
| Design tokens / components | `:core:design-system` | Duplicated colours, buttons, dots |
| State dot (colour + shape, Okabe-Ito) | `:core:design-system` state-dot component (C1) | A per-screen dot |
| Loading / Syncing states (D4) | `:core:design-system` loading components (D4) | A bare spinner anywhere |
| Camera cache (D5) | `:core:data-local` camera cache (D5) | A second camera-info store |
| File transport (3-tier) | `:feature:` file transport (C6) | A per-screen uploader |
| PIN hashing / lockout | `:feature:` auth (C7) | A second PIN implementation |

> Note: paths above name the module + the feature that builds the piece.
> Exact file/class names are filled in when the piece is built (Phase 3–5)
> and recorded here in Phase 8. Never invent a file path that does not exist.

## 6. Navigation graph

- Controller: Map (home, full-screen) → Device details → Camera / Audio /
  Files / Diagnostics / Geofence / Trail; 3-dot drawer → Users → User
  Details (ALL settings). No bottom nav on the map.
- Tracker: no navigation (no UI).

## 7. DI wiring

- Hilt for Controller UI. Manual DI in tracker `:bg` (no Hilt there).
- Tracker UI process: setup/permissions only.

## 8. Forbidden imports (spot-check in review)

- `domain` importing `android.*`, Room, or Compose.
- Any module importing another `:feature:*` module or an `:app:*` module.
- Any file creating a second SupabaseClient.
