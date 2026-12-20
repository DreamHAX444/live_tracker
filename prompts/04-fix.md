Use ALL available Antigravity skills (Gravitas, Ponytail, Untangle, UI/UX Pro, reuse-first, plus every other integrated skill/plugin incl. UI-related and token-saving ones). Keep token/quota use low. Model power: LOW for small tasks, MEDIUM for bigger ones, never above medium. Start a new AI task in Plan mode — re-select Plan mode before EVERY message.

# 04 — Fix prompt (the fix loop)

Reproduce the failure first. State the exact reproduction steps and the
exact error output.

Fix ONLY the root cause, in the smallest change that fixes it. Do not
refactor surrounding code. Do not change the feature spec or any contract to
fit the bug — if the spec is wrong, say so and stop.

After the fix, re-run the FULL verification gate
(`./scripts/verify-phase.sh`) plus the regression list, and paste the
output. If the same issue fails twice, STOP — do not try a third fix in this
conversation. Write a handoff note (what was tried, exact errors) and I will
restart in a fresh session.
