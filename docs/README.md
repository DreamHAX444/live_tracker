# Docs map

| File | What it is | Who reads it |
|---|---|---|
| `constitution.md` | Non-negotiable principles, pinned stack, testing/security bar | Everyone, every session |
| `prd.md` | Product requirements FR-1… with acceptance checks + non-goals | Everyone, before building |
| `technical-design.md` | How the PRD will be built | Agent (plan mode), user approves |
| `architecture.md` | Module graph, dependency rules, reuse registry | Agent, before touching modules |
| `database-schema.md` | SQL-first schema + RLS direction (TBDs marked) | Agent, before any migration |
| `api-contracts.md` | RPC / Edge Function / realtime contracts (TBDs marked) | Agent, before any client call |
| `ui-ux.md` | Design tokens, per-screen states, loading/offline rules | Agent, before any screen |
| `glossary.md` | One definition per term | Everyone, when a word is unclear |
| `testing-strategy.md` | Test layers, coverage bar, device matrix, drills | Agent + verifier |
| `release-checklist.md` | Pre-release gate, ticked by a human | User, before release |
| `adr/` | One ADR per major decision | Agent, when a decision is questioned |
| `features/` | One spec per feature (B1–B15, C1–C11, D1–D5) | Agent, the unit of build |
| `checklists/` | Definition of Done, manual QA, RLS checklist | Agent + verifier + user |
| `handoff/` | Session handoff notes, one per phase/session | Next session |

Source of truth order: `final-plan.md` (user-approved) → this PRD →
constitution → ADRs → feature specs. Where they disagree, the higher one
wins — and the agent must say so.
