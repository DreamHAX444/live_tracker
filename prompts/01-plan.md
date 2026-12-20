Use ALL available Antigravity skills (Gravitas, Ponytail, Untangle, UI/UX Pro, reuse-first, plus every other integrated skill/plugin incl. UI-related and token-saving ones). Keep token/quota use low. Model power: LOW for small tasks, MEDIUM for bigger ones, never above medium. Start a new AI task in Plan mode — re-select Plan mode before EVERY message.

# 01 — Plan a feature (plan mode, NO code)

You are in plan mode. Do NOT write or edit any code.

Feature: `docs/features/<id>-<slug>.md` — read it fully, plus
`docs/architecture.md`, `docs/database-schema.md`, `docs/api-contracts.md`,
and the ADRs.

1. Explore: read every file the feature will touch, and search the codebase
   for existing code that already implements part of this feature. List each
   reusable piece by exact file path and function/class name, and what part
   of the feature it covers. Consult the reuse registry in
   `docs/architecture.md` first.
2. Ask: list every ambiguity or missing decision as a numbered question.
   Do not guess an answer.
3. Plan: write `docs/features/<id>-plan.md` with: goal in 2 sentences;
   files to create (with purpose); files to modify (with exactly what
   changes); files to reuse (from step 1); files you will NOT touch;
   verification steps (exact commands + manual checks from the feature
   spec); and risks.
4. Stop. Wait for my approval of the plan before implementing.
