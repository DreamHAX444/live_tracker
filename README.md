# Phase 0 Starter Pack — Trace (Tracker + Controller)

Build-ready starter pack for the new Tracker + Controller project. Prepared
2026-12-20. **Docs + skeleton only — no feature implementation code.**

## What this pack is

The frozen spec pack for a private live-tracker fleet app: a headless Tracker
app and a Controller app in one Gradle monorepo, Supabase backend, totally
free (no premium/paid anything). Derived from the approved final plan
(`final-plan.md`, approved by the user 2026-12-20 00:46) plus the build-workflow
research (Spec-Kit document structure + GSD fresh-context + Anthropic harness,
hand-rolled for Antigravity — no framework install).

Contents:

| Path | What it is |
|---|---|
| `AGENTS.md` | Canonical agent rules (<200 lines). The single source of truth. |
| `GEMINI.md` | Thin pointer to AGENTS.md + Antigravity-only notes. |
| `docs/constitution.md` | Non-negotiable principles, pinned stack, testing/security bar. |
| `docs/prd.md` | Product requirements FR-1… with testable acceptance checks + non-goals. |
| `docs/technical-design.md` | How the PRD will be built. |
| `docs/architecture.md` | Module graph, dependency rules, reuse registry. |
| `docs/database-schema.md` | SQL-first schema + RLS direction (TBDs marked where the plan is silent). |
| `docs/api-contracts.md` | RPC / Edge Function / realtime contracts (TBDs marked). |
| `docs/ui-ux.md` | Design tokens, per-screen states, loading/offline rules. |
| `docs/adr/` | One ADR per major decision (monorepo, stack, offline/sync, contract, auth, wake). |
| `docs/features/` | One spec per feature (B1–B15, C1–C11, D1–D5 — 31 files). |
| `features.json` | All 31 features with test steps, all `"passes": false`. |
| `PROGRESS.md` | Running log, newest at top. |
| `prompts/` | Templates 00–06: session start, plan, implement, verify, fix, handoff, regression. |
| `init.sh`, `settings.gradle.kts`, `gradle/libs.versions.toml`, `.gitignore`, `scripts/verify-phase.sh` | Skeleton / placeholder only. |

## How to copy it onto the PC

1. On the PC, create the new public GitHub repo and clone it (empty).
2. Copy this whole pack into the repo root, preserving the folder structure.
3. Run `bash init.sh` — it must pass on the empty skeleton (it only checks
   the toolchain and prints the next step until modules exist).
4. Read `docs/prd.md` and `docs/constitution.md` once, end to end.
5. Start Phase 0 gate work (below) — **no feature code until the gate passes.**

## Phase 0 gate checklist

- [ ] Every document in `docs/` read and approved by the user.
- [ ] All Phase 0 open questions resolved or explicitly deferred with an owner
      (see "Phase 0 open questions" in `docs/database-schema.md`,
      `docs/api-contracts.md`, and `PROGRESS.md`).
- [ ] D4/D5 diff from Gemini received (verification continuation, Tasks 4b–8)
      and merged into `docs/ui-ux.md` / feature specs D4, D5.
- [ ] Exact table/column names taken from Gemini's audit PDF Part 2 into
      `docs/database-schema.md` (no invented names).
- [ ] `features.json` reviewed: all 31 features present, all `"passes": false`.
- [ ] Initial git commit on `main` (docs + skeleton only).

## After the gate — the build order

Phase 1 Foundation (module skeleton, all compiling, all empty) → Phase 2
Backend first (Supabase migrations + RLS) → Phase 3 Shared core → Phase 4
Tracker app → Phase 5 Controller app → Phase 6 Integration → Phase 7
Hardening & release → Phase 8 Learn & maintain. One feature at a time, fresh
session per feature, plan approved before code, fresh verifier per feature,
git commit per verified feature. See `docs/constitution.md` for the full
phase list and `prompts/` for the exact prompts.

## Standing rules (do not break)

- Totally free — no premium/paid anything. Google sign-in only, exactly two
  roles (owner, user). PIN in the controller only, never written to files.
- Never commit secrets, keystores, `google-services.json`, `sb_secret_` keys,
  FCM JSON, or `pg_dump` files. The repo is PUBLIC.
- Building starts only on the user's go-ahead.
