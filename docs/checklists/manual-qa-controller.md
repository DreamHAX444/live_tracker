# Manual QA — Controller app

Run on a real device (Pixel 6 Pro) for every controller feature, and again
at every phase close (regression). Tick only with evidence (screenshot /
screen recording for UI changes).

- [ ] Open the controller → personalized loading names what is loading, shows
      last-signal time; zero Offline flash on frame 1 (FR-34, FR-19).
- [ ] Resume → Room hydrates first, "Syncing…" chip up to 5 s before any
      Offline transition (FR-34).
- [ ] Locked (pre-PIN) → no fleet data in memory or on screen; Recents
      masked (FR-21).
- [ ] Map: full-screen canvas, no bottom nav, floating nav works; state dots
      (colour + shape) and transport badges render correctly (FR-19).
- [ ] Open a tracker → it wakes; close → it sleeps (FR-22).
- [ ] Moving tracker animates smoothly between ticks (FR-23).
- [ ] Camera: cached frame shows instantly on second open; live negotiates
      behind a "Syncing…" state (FR-35).
- [ ] Force CGNAT failure → encrypted JPEG snapshot fallback appears with a
      clear state (FR-24).
- [ ] Files: browse 100+ files, pages load off the main thread; download over
      LAN, then over relay; send a file to the device; delete remotely (FR-25).
- [ ] Large file transfer → tracker never sees a Google login (FR-26).
- [ ] Sign in as a user → owner-only controls are absent, not blank (FR-27).
- [ ] Five wrong PINs → lockout triggers (FR-27).
- [ ] Diagnostics as a user → unreachable; as owner → every probe returns
      data or a typed error, never blank (FR-29).
- [ ] Geofence: 2-point fence cannot be saved; cross a fence → one alarm
      with the real time; reopen → no repeat alarm (FR-30).
- [ ] Trail: scrub a day — smooth 60 fps, gaps shown as gaps; data older
      than 30 days is gone (FR-31).
- [ ] Close mid-stream → no camera/mic stays on; no orphaned session on the
      server (FR-32).
- [ ] All settings reachable from User Details (3-dot drawer → Users →
      User Details) (FR-19).
