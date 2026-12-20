# Manual QA — Tracker app

Run on a real device (Pixel 6 Pro) for every tracker feature, and again at
every phase close (regression). Tick only with evidence (screenshot / log).

- [ ] Fresh install → grant permissions → tracker connects and appears in the
      controller with no login, no code, no setup screen (FR-16).
- [ ] Tracker shows ZERO notifications while running (FR-18).
- [ ] Kill the UI process → `:bg` keeps running (FR-1).
- [ ] Move the phone → live points arrive; stand still 15 min → no duplicate
      upload (FR-2).
- [ ] Sleep: no foreground service listed; awake: exactly one location
      service (FR-9).
- [ ] Wake from controller → tracker wakes, shows wake notification (FR-4).
- [ ] Close all controllers → tracker auto-sleeps within the lease window;
      never stays awake past the 15-min ceiling (FR-22, ADR-0006).
- [ ] Reboot → tracker reconnects with no user action (FR-10).
- [ ] Force-stop → re-registers idempotently on next launch (FR-10).
- [ ] Offline → move → online: all points arrive exactly once, in order
      (FR-12).
- [ ] Offline past token expiry → online: session resumes, no login prompt
      (FR-8).
- [ ] Location off → controller shows banner/cross; rooted Pixel remote
      location-on works; stock phone opens the system dialog (FR-14).
- [ ] Camera from two controllers → both see video; third video viewer
      refused (FR-13).
- [ ] Scripted kill/Doze/MemoryLimiter/FGS drills — tracker recovers each
      time (FR-11).
- [ ] Overnight soak: battery drain recorded; no forever-awake.
