Use ALL available Antigravity skills (Gravitas, Ponytail, Untangle, UI/UX Pro, reuse-first, plus every other integrated skill/plugin incl. UI-related and token-saving ones). Keep token/quota use low. Model power: LOW for small tasks, MEDIUM for bigger ones, never above medium. Start a new AI task in Plan mode — re-select Plan mode before EVERY message.

# 02 — Implement a feature (after the plan is approved)

Implement the approved plan in `docs/features/<id>-plan.md` for feature
`docs/features/<id>-<slug>.md`. Rules (from AGENTS.md, restated — they apply
here):

- Read each file before editing it. Reuse the pieces listed in the plan —
  do not rebuild them. If a listed piece cannot be reused, stop and explain
  why.
- Do not touch any file not listed in the plan. Do not change any function
  signature, table, column, or API payload without updating the contract
  first.
- Never guess: if something is not in docs/ or the code, stop and ask. Never
  use placeholder keys, fake data, or hardcoded responses.
- After each logical step, run the relevant check
  (`./gradlew :<module>:testDebugUnitTest`, then the full
  `./scripts/verify-phase.sh` at the end). Paste the actual output.
- Do not edit or delete any test to make it pass. Do not add empty catch
  blocks or swallow errors.
- When the feature's acceptance checklist is fully ticked (build green,
  tests green, manual checks on device/emulator), update `features.json`
  (flip ONLY this feature's `"passes"` to true), update `PROGRESS.md`, and
  commit with a descriptive message: `feat(<scope>): <what> — <feature id>`.
- If you cannot complete the feature in this session, stop cleanly: commit
  what is verified, update PROGRESS.md with exactly what is done and what
  remains, and do NOT mark the feature as passing.
