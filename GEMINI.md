# GEMINI.md — Antigravity / Gemini notes

**All coding rules live in `AGENTS.md`. Read it first; it is the canonical
file. This file adds only Antigravity-specific notes — it never restates rules.**

- Plan mode first, always: use `/plan [task]` (or `/grill-me [task]`) for
  every feature, before any code. Re-select Plan mode before EVERY message —
  it resets to Default after each send.
- Model power: LOW for small tasks, MEDIUM for bigger ones, never above medium.
- Use ALL available Antigravity skills (Gravitas, Ponytail, Untangle, UI/UX
  Pro, reuse-first, plus every other integrated skill/plugin incl. UI-related
  and token-saving ones). Keep token/quota use low.
- Use a fresh verifier for every feature: a read-only verifier subagent, or
  Antigravity's `/swarm` verifier — never let the builder grade its own work.
- `/goal <feature acceptance criteria>` may be used per feature only, never
  for the whole app. `/swarm` only for non-overlapping parallel pieces.
- `/compact` at phase boundaries only, with a focus (see AGENTS.md).
- `/learn [instruction]` the moment a mistake repeats — the correction belongs
  in `AGENTS.md` or a rule file, not in chat.
- Spec-Kit / BMAD / GSD are NOT natively integrated in Antigravity (unverified
  at pack time). This pack uses their document structure and gates manually —
  do not assume `/speckit-*` or `/gsd-*` commands exist; verify in-app first.
- Model/profile names and plan entitlements change often — verify in the model
  selector of the installed Antigravity version; do not quote them from docs.
