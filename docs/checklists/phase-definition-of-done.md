# Definition of Done — per phase

A phase is done **only when ALL of these are true**. The agent may not tick
a box it has not evidenced.

- [ ] Every feature in the phase is `"passes": true` in `features.json`, with
      the verification output pasted in PROGRESS.md or the handoff note.
- [ ] `./gradlew clean` + full build succeeds for **both** apps
      (`assembleDebug`, and `assembleRelease`/`bundleRelease` at milestone
      gates — R8/ProGuard can break what debug passes).
- [ ] `./gradlew testDebugUnitTest` green; `./gradlew lintDebug` green (zero
      new warnings); detekt/ktlint green.
- [ ] Instrumented tests green on an emulator or real device
      (`connectedDebugAndroidTest`) — or explicitly recorded as blocked with
      device/emulator details and a follow-up issue.
- [ ] Manual acceptance checklist for every feature in the phase ticked
      **on a real device** (not only emulator) for both apps, including the
      tracker↔controller interaction end-to-end.
- [ ] No regressions: all previously-passing features re-verified
      (prompts/06-regression.md).
- [ ] RLS checklist re-run after any migration (see `rls-checklist.md`).
- [ ] PROGRESS.md + handoff note updated; atomic git commit(s) with
      descriptive messages; no secrets committed.
- [ ] Verifier (prompts/03-verify.md, fresh context) reports PASS.
- [ ] Human review: the user has read the diff (or at least the verifier's
      report) and approved.
