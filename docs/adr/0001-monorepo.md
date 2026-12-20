# ADR-0001 — Single Gradle monorepo for both apps

- **Status:** Accepted
- **Date:** 2026-12-20
- **Deciders:** user (approved in final-plan.md 2026-12-20 00:46)

## Context

Two connected Android apps (Tracker + Controller) share most of their
foundation: auth session, Supabase client, offline queue, realtime helper,
design system, domain models. Two separate repos would duplicate that
foundation or force a published shared library.

## Decision

One Gradle 9.9.4 monorepo, build-logic included build (no buildSrc), AGP
built-in Kotlin, ParallelGC, arm64-v8a ABI split. Shared code lives in
`:core:*` and `:feature:*`; the two apps are composition roots only.

## Considered options

1. **Monorepo (chosen)** — one checkout, one build, shared modules by
   construction; reuse is structural, not a promise.
2. Two repos + a shared library — extra publishing/versioning friction for a
   solo developer; drift between the apps' copies of the library.
3. Two repos, duplicated code — the exact rebuild-instead-of-reuse failure
   this project is designed to prevent.

## Consequences

- A change to `:core:*` affects both apps — the regression gate
  (prompts/06) must run both apps together.
- The repo is PUBLIC — no secrets may ever be committed (see AGENTS.md).
- One `features.json`, one `PROGRESS.md`, one Definition of Done.
