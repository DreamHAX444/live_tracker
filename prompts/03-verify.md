Use ALL available Antigravity skills (Gravitas, Ponytail, Untangle, UI/UX Pro, reuse-first, plus every other integrated skill/plugin incl. UI-related and token-saving ones). Keep token/quota use low. Model power: LOW for small tasks, MEDIUM for bigger ones, never above medium. Start a new AI task in Plan mode — re-select Plan mode before EVERY message.

# 03 — Review / verify a feature (fresh thread or subagent — the builder must NOT do this)

You are a read-only verifier in a fresh context. You did not write this code.
Do NOT edit any file yet.

Feature spec: `docs/features/<id>-<slug>.md`. Plan:
`docs/features/<id>-plan.md`. Changed files: `git diff --stat HEAD~1` (or
the commit named by the user).

1. Check every acceptance criterion in the feature spec against the code AND
   by running the build/tests (`./scripts/verify-phase.sh`). Report the
   exact output.
2. Check for: duplicated logic that already exists elsewhere (name the
   original); invented tables/columns/APIs; swallowed errors; missing
   loading/empty/error/offline states; RLS or auth gaps; regressions — did
   any previously-passing feature break (run the regression list in
   prompts/06-regression.md)?
3. Report as: PASS (with evidence) or FAIL with a numbered list of issues,
   each with file:line and the exact fix required. Be sceptical — the
   builder's claim of "done" is not evidence.

Only after I approve the fix list may the builder (or you, if I say so)
apply fixes — one issue at a time, re-running the gate after each.
