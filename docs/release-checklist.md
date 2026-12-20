# Release Checklist — Trace

Ticked by a human before every release. A phase is not done until every
applicable box is ticked with evidence.

- [ ] Definition of Done (`docs/checklists/phase-definition-of-done.md`)
      fully ticked.
- [ ] `./gradlew clean` + full build succeeds for BOTH apps
      (`assembleDebug`, and `assembleRelease`/`bundleRelease` at milestones).
- [ ] `apksigner verify` passes; 16 KB ELF gate passes.
- [ ] Manual QA checklists ticked on a real device (Pixel 6 Pro, both apps).
- [ ] Installed from an internal/closed test track — NOT from `adb`.
- [ ] First-launch flow, permissions, offline/online transitions,
      background/kill/reopen, both apps talking to each other — all checked.
- [ ] Release build tested with no debug libraries; `targetSdk` meets the
      current Play requirement (API 36 since 31 Aug 2026 — re-check at
      release time, the requirement moves).
- [ ] RLS checklist re-run after any migration; Supabase Security Advisor run.
- [ ] No secrets committed; repo history checked; `versionCode` bumped.
- [ ] Verifier (fresh context) reports PASS; the user has read the report
      and approved.
