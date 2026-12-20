Use ALL available Antigravity skills (Gravitas, Ponytail, Untangle, UI/UX Pro, reuse-first, plus every other integrated skill/plugin incl. UI-related and token-saving ones). Keep token/quota use low. Model power: LOW for small tasks, MEDIUM for bigger ones, never above medium. Start a new AI task in Plan mode — re-select Plan mode before EVERY message.

# 06 — Regression check (run before every phase close and before every release)

Run the full suite (`./scripts/verify-phase.sh`) and then the manual
regression list in `docs/checklists/manual-qa-tracker.md` +
`manual-qa-controller.md` for the features in `features.json` marked
`"passes": true`. Report ONLY failures, each with reproduction steps. A
regression means the phase is not done, even if the new feature works.
