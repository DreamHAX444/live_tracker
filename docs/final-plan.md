# FINAL PLAN — Live Tracker: Tracker App + Controller App (Build-Ready)

**Status: FINAL — approved by the user 2026-12-20 00:46.**
**Sources:** `ultimate-plan-report.md` (original merged plan) + `gemini-recreated-ultimate-plan-audit.pdf` (Gemini's audit, 2026-12-20).
**Rule:** this file is the single source of truth for building. The full engineering spec lives in Gemini's audit (Part 2). Where this file and the audit disagree, **this file wins** — it carries the user's approvals and the gap-fills below.

## Binding decisions (user-approved — override anything conflicting)

1. **No 60 s sleep heartbeat.** Sleep uses FLP hardware batching + WorkManager check-ins every 15–30 min. A 30 s heartbeat runs only while AWAKE_LIVE.
2. **Lease-backed wake, not 100% manual.** Opening a controller on a tracker acquires a renewable 60 s viewer lease; when all controllers close, the tracker auto-sleeps. Owner may take an explicit 15-min "Keep Awake" hold. The tracker also has an independent 15-min local hard wake-ceiling — it can never stay awake forever.
3. **No fleet-data prefetch before PIN.** Before PIN/biometric unlock, only non-PII warmup (MapLibre engine, blank tiles, JWT refresh). All fleet data loads after unlock. FLAG_SECURE masks Recents.
4. **STUN-only WebRTC (free).** No paid TURN/SFU. 8–25% of mobile sessions may fail video on double-symmetric CGNAT — fallback is an encrypted periodic JPEG snapshot. Max 2 concurrent video viewers (480p) / 4 audio-only.
5. **Totally free — no premium/paid anything.** Supabase Free, FCM Spark, GitHub Releases, OpenFreeMap/VersaTiles, free STUN, owner's free 15 GB Google Drive. If a design needs a paid tier, it must be replaced with a free alternative.
6. **Google sign-in only. Exactly two roles: owner and user — no admin.** PIN system in the controller. All settings live inside User Details.

## User sign-off decisions (2026-12-20 08:50 — sent to Gemini, binding)

1. **Tracker: no account system, no pairing, no UI.** The tracker app is installed on a phone; once all permissions are granted it connects immediately and starts working — no login, no pairing code, no setup screen, no UI of any kind. Fully headless. Only the controller has accounts (Google sign-in). This OVERRIDES Gemini's Task 4e fix (dedicated user-role Google account per tracker) and rules out any pairing flow. OPEN DESIGN QUESTION for Gemini: how does the headless tracker bind itself to the owner's fleet on first launch (e.g. auto-registration + controller claims it from the Users page)?
2. **Stock Android limitations accepted, but zero notifications on the tracker.** Background camera/mic on stock unrooted phones is limited by Android 14–17 (tap-to-accept) — accepted. The tracker shows no notification at all (silent, as in the old app).
3. **GitHub repo stays PUBLIC.** Keep-alive ping via a free external cron service (e.g. cron-job.org) is fine.
4. **Google Drive consent screen: approved.** OAuth Consent Screen set to "In Production" (unverified, $0); one-time "App isn't verified → Advanced → Continue" click on first Owner login is accepted.
5. **Rooted Pixel 6 Pro runs BOTH apps.** It is the testing phone (everything is tested with it) AND the primary owner phone. This OVERRIDES Gemini's recommendation (Tracker only on rooted Pixel): Owner credentials on the rooted phone is an accepted risk.

## Section map — verdict + design (full spec in Gemini audit Part 2)

| Section | Verdict | Design (one line) |
|---|---|---|
| 0 Baselines | FIX | Locked Dec 2026: Gradle 9.9.4, AGP 9.5.x, Kotlin 2.5.0, supabase-kt 3.9.0, API 34–37.2. All 5 verified corrections applied (~3,000 Postgres Changes threshold, no invented MemoryLimiter MB caps, CVE-2025-48757 = Lovable's, no binary Broadcast in Kotlin client, 10 s refresh reuse window + :bg Mutex). |
| A1 Monorepo | FIX | Single Gradle 9.9.4 monorepo, build-logic included build (no buildSrc), AGP built-in Kotlin, ParallelGC, arm64-v8a ABI split. |
| A2 Process split | FIX | Tracker = UI process (setup only) + lean UI-free `:bg` (service, auth, outbox, sync, WebRTC). Hilt for Controller UI, manual DI in `:bg`. No Rust. |
| A3 Storage & crypto | REPLACE | Room 2.8.5 WAL + stable DataStore 1.2.1 + custom Tink Aead serializer (catches GeneralSecurityException → CorruptionException; avoids datastore-tink 1.3.0-alpha09 crash). No EncryptedSharedPreferences (deprecated Jul 2025). |
| A4 Networking | FIX | Ktor OkHttp engine, sb_publishable_/sb_secret_ keys, compact JSON over Private Broadcast, cleartext off, Certificate Transparency + ECH. |
| A5 Quality & CI | KEEP + FIX | Testing pyramid + Konsist, Detekt, Spotless, LeakCanary, StrictMode, 16 KB ELF gate, verification-metadata.xml, concise AGENTS.md. |
| B1 Wake-up & :bg | FIX | All background receivers bound to `:bg`; Application.onCreate branches on process name; no UI init in `:bg`. |
| B2 Live-send rule | FIX | Decoupled from pairing via RLS-gated Private Broadcast (`fleet:live:<device_id>`, persist=false). Adaptive 3 s / 15 s / 60 s. Spatio-temporal dedupe (≥20 m / ≥15° / ≥15 min) before Room Outbox. FLP batching + WorkManager when asleep. |
| B3 Location engine | KEEP + FIX | Three FLP tiers: Sleep Standby (balanced, 10 min sample, 30–60 min batch, PendingIntent, zero FGS), Awake Live (high accuracy, 3 s/15 s, location FGS), One-Shot Probe. |
| B4 FCM wake | FIX | FCM HTTP v1 only (legacy dead; Device Groups/InstanceId dead Sep 29, 2027). Visible notification on every wake. Log downgrades (priority vs originalPriority). 4 collapse keys, short TTL, monthly token refresh, 15 min WorkManager fallback. |
| B5 OEM whitelist | FIX | Manufacturer-aware Survival Wizard: Infinix/XOS (Phone Master, Battery Lab, Freezer, Sleep Mode Optimization), Xiaomi (autostart + No restrictions + recents lock + OTA-reset alert), Samsung (Never Sleeping Apps, ~3 d / ~16 d sleep). |
| B6 State machine | REPLACE | Deterministic 3-state machine: SLEEP_STANDBY / AWAKE_LIVE / MEDIA_ACTIVE, fenced by monotonic state_seq. Zero 60 s sleep heartbeats. Manual wake = renewable lease or bounded 15 min hold. |
| B7 Heartbeat telemetry | FIX | Compact typed payload: bearer, signal 0–4 + dBm, battery, location_enabled, bg permission, state_seq, fcm_deprioritized, outbox depth, server-stamped received_at = now(). |
| B8 Token refresh | FIX | enableLifecycleCallbacks=false in `:bg` only; Mutex-serialized refresh; Json encodeDefaults=true; refresh at ≥80% JWT age (~48 min); offline RefreshFailure = paused, never logout; Tink DataStore excluded from both backup rules files. |
| B9 FGS types | REPLACE | Zero FGS in SLEEP_STANDBY. Location FGS only in AWAKE_LIVE after PermissionChecker passes (permission + master toggle). Respect API 34/35 BOOT_COMPLETED FGS bans + Android 17 audio hardening. |
| B10 Boot & force-stop | FIX | LOCKED_BOOT_COMPLETED (DE markers only) + BOOT_COMPLETED + MY_PACKAGE_REPLACED; distinguish real reboot from post-force-stop via wasForceStopped(); idempotent re-registration, no banned FGS. |
| B11 Kill paths | FIX | 10-vector survival matrix: force-stop, Restricted bucket, LMK, Android 17 MemoryLimiter, Doze, Data Saver, Android 16 job quotas, network handoff, rooted-Pixel Keystore/Frida threat model. |
| B12 Outbox & sync | KEEP + FIX | Transactional Room Outbox, 50-row batches via idempotent RPC, ON CONFLICT (device_id, recorded_at, seq) DO NOTHING. |
| B13 Media capture | FIX | Camera2 single shared VideoTrack/AudioTrack fanned out to per-viewer PeerConnections; max 2 video / 4 audio viewers; Device Owner or tap-to-accept for stock WIU limits. |
| B14 Location detect + on | REPLACE | Detect via LocationManagerCompat.isLocationEnabled() + PermissionChecker + FLP LocationAvailability. Silent location-on ONLY on rooted Pixel 6 Pro (`su -c cmd location set-location-enabled true`) or Device Owner. Stock phones: high-priority notification → tap → system Location dialog. |
| B15 + C8 Update system | REPLACE | APKs hosted free on GitHub Releases (≤2 GB/asset); signed manifest in Postgres app_releases; SHA-256 + signing-cert verify; 3-tier install (silent self-update Android 12–17 / STATUS_PENDING_USER_ACTION fallback / rooted `pm install -r`). Both apps. |
| C1 UI/UX [DEEP x3] | REPLACE | MapLibre Native + OpenFreeMap/VersaTiles (no card, no key). One persistent full-screen map canvas. State dot = color + shape (Okabe-Ito). Connection icon = transport badge + 5-level signal color scale. Location-cross icon + map marker + banner when location off. Mic/camera/files buttons in device details. 3-dot drawer → Users → User Details holds ALL settings. |
| C2 Startup & PIN | REPLACE | Pre-PIN warmup = non-PII only. All queries/Realtime/Room reads gated behind PIN/biometric. FLAG_SECURE on lock screen. |
| C3 + D1 Watchdog [DEEP x3] | REPLACE | Postgres viewer_leases, server now() only, logical OR across controllers, 20 s renewal / 60 s TTL / 10 s debounced onStop release, 30 s pg_cron reaper + daily cron.job_run_details pruner, monotonic state_seq fencing, 15 min local tracker ceiling. Zero false-sleeps while active, zero forever-awake. |
| C4 + C5 Live + media | FIX | Marker interpolation between ticks, EglBase in remember, restartIce debounced 2–5 s, typed error taxonomy, encrypted JPEG snapshot fallback on symmetric CGNAT. |
| C6 File system | REPLACE | Recent-first paginated MediaStore (50/page, DATE_MODIFIED DESC) off main thread. UIDT jobs, 64 KB streaming .part + SHA-256 atomic commit. 3-tier transport: (1) LAN HTTP Range, (2) WebRTC DataChannel + free STUN, (3) ≤45 MB ephemeral Supabase Storage (exp claim) / >45 MB owner's Google Drive (In Production, drive.file). Send-to-device + remote delete included. |
| C7 Auth, roles, PIN | KEEP + FIX | Google Sign-In via Credential Manager only. Exactly owner + user (DB CHECK, trigger blocks client role edits). PIN = Argon2id or PBKDF2-HMAC-SHA256 600k iter + salt + Keystore pepper + progressive lockout. Dynamic permission-gated UI — hidden controls leave zero empty space. |
| C9 Diagnostics [DEEP x3] | REPLACE | Owner-only (RLS is_owner() + UI gating). Per-device health matrix (connectivity, OS/OEM/permission posture, FCM/auth/outbox, crash/kill/command forensics incl. MemoryLimiter:AnonSwap, wasForceStopped). 5 probe buttons with typed errors. Controller installations inventory + remote revoke. Saved/active media sessions + Owner Join (max 2 video @480p). |
| C10 Geofence | REPLACE | Zero FGS. ≥3 vertices enforced in UI + domain + Postgres CHECK (kills Bug #4). Bounding-circle GeofencingClient + exact ray-casting + accuracy hysteresis + dwell debounce. Crossing stamped with real crossed_at; controller open = silent baseline, alarms only for fresh events past the ack watermark (kills Bug #5). |
| C11 Trail [DEEP x3] | REPLACE | pg_partman daily partitions, 30-day drop. Controller Room past-day cache (−93% egress). Okabe-Ito palette + shapes/dashes. On-device crossings (spatial ≤25 m, spatio-temporal ≤35 m / ≤5 min) + 30 m directional-grid common roads. Douglas-Peucker zoom-adaptive simplification, 60 fps scrubber, gaps never interpolated. |
| D2 Auto-off / farewell | FIX | 4 layers: explicit close + 15 s media lease + 30 s pg_cron reaper + tracker ICE/local timeout. NonCancellable sequential teardown (capturer → audio → tracks → PeerConnection → EglBase → AudioManager → stopForeground). |
| D3–D5 Backend | FIX | RLS on 100% of tables + auto-RLS event trigger + (select auth.uid()) initPlan caching + indexed RLS columns + daily cron pruner + 6 h GitHub Actions keep-alive ping + weekly encrypted pg_dump. |
| D4 Loading screens | MERGED | 3-axis state model (Network × DataLoad × Health), warm/cold open, 5 s resume grace, post-PIN handoff, per-screen progress — merged spec below (Gemini diff 2026-12-20). |
| D5 Camera cache | MERGED | Encrypted Room+disk cache, SWR hash check (5-min debounce), 6 invalidation triggers + immediate security purge, snapshot fallback gated by wiu_bg_capable — merged spec below (Gemini diff 2026-12-20). |
| E Verification | FIX | 16 KB ELF gate (check_elf_alignment.sh + zipalign), apksigner verify, scripted ADB kill/Doze/MemoryLimiter/FGS drills, overnight soak, battery audit. |
| F 9 old bugs | REPLACE | Binding prevention rule + automated test for every bug #1–#9 (see Gemini audit Section F). |
| G Future expansion | — | Hot tables keyed by device_id; scale = Supabase Pro only if free ceilings are crossed. IceServerProvider / MapStyleProvider abstracted for later self-hosted/paid swaps. supabase-kt 4.0 upgrade preserves sessions. |

## D4 & D5 — final merged specifications (Gemini point-by-point diff, 2026-12-20)

Gemini designed full D4/D5 specs in its verification round, then diffed them point-by-point against the gap-fills in this file. The merged text below is the binding version. Two critical catches from the diff are baked in: (1) the pre-PIN wording trap — no fleet recovery may be implied before PIN; (2) on stock unrooted trackers in background (wiu_bg_capable == false), Android blocks background Camera2, so no snapshot fallback loop there.

### D4. Personalized loading screens (final merged specification)
- **Universal invariant (Loading ≠ Offline):** Every screen waiting on network/server displays an informative, named loading state — never a blank screen, never a bare spinner, never a false OFFLINE_UNKNOWN. State is modeled across three orthogonal axes: ControllerNetworkState (ONLINE / CONNECTING / NO_INTERNET), DataLoadState (INITIAL_LOADING / SYNCING_WITH_CACHE / FRESH / STALE_RETRYING / TERMINAL_ERROR), and DeviceHealthState (ONLINE_LIVE / IDLE_HEALTHY / DEGRADED / OFFLINE_UNKNOWN). OFFLINE_UNKNOWN is strictly forbidden while ControllerNetworkState != ONLINE or during any loading/grace window.
- **Controller on open:** Warm Room cache renders pins, chips, and last-signal time on frame 1; cold empty cache renders structured skeletons over the map naming exactly what is loading ("Loading devices & live status…"). Per-device rows show the state dot with a sky-blue (#56B4E9) pulsing "Syncing" ring until the first live frame or server lease/heartbeat check resolves. Slow-network escalation: 0–1.5 s "Syncing…" → 1.5–5 s "Slow connection — syncing fleet…" → 5–12 s "Still connecting — showing saved view from <time>" + Retry → !NET_CAPABILITY_VALIDATED top banner "No internet on this phone · Showing saved data from <time>" (never marking trackers red).
- **Resume grace (Bug #2 rule):** On resume or process-death recreation, hydrate from Room + SavedStateHandle (selected device + viewport) on frame 1, renew viewer_leases inside repeatOnLifecycle(STARTED), and display a non-destructive "Syncing…" chip for up to 5 seconds before any OFFLINE_UNKNOWN transition is permitted.
- **Post-PIN handoff (zero pre-PIN PII):** Pre-PIN warmup touches only non-PII tasks (MapLibre engine, blank tiles, Google/Supabase JWT check); PIN unlocks offline via local PBKDF2 + Keystore. If the non-PII session check is still running when PIN succeeds — or while post-PIN fleet sync is slow — the personalized loading UI takes over cleanly ("Restoring session…" → "Loading devices…"), never showing a blank screen.
- **Per-screen progress states:** Wake ("Sending wake…" → "Waiting for <Name>…" → after 25 s on stock zero-notification trackers: "Device may be in Doze — next check-in within ~15–30m" + Retry); Trail (cached past days instant, "Updating Today's trail…", non-blocking "Analyzing <N> points…"); Camera (cached D5 preview behind 3-step WebRTC stepper); Files (recent-first shimmer list + pagination footer); Diagnostics (cached snapshots instant + inline per-probe progress and typed error cards).

### D5. Camera cache (final merged specification)
- **Full local storage schema (encrypted & backup-excluded):** On first load for a device, Controller downloads and saves ALL camera information locally across Room + encrypted disk storage:
  - camera_capabilities_cache (Room): capabilities_hash, tracker_version_code, lens list (camera_id, lens_facing, flash, 480p15 support), max_hw_encoder_instances, mic/camera permission flags, wiu_bg_capable, updated_at, synced_at.
  - camera_prefs_cache (Room + SavedStateHandle): selected lens, flash, video/audio mode, and force_access_enabled (Bug #9).
  - camera_session_meta_cache (Room): last 5 media_sessions records for instant history/active-session display.
  - Encrypted preview & snapshot store (filesDir/camera_cache/<device_id>/, Tink-AEAD encrypted at rest): last_preview.enc (≤120 KB, 640×480) + 5-frame LRU ring (~2.5 MB fleet cap), decoded off the main thread. Both Room camera caches and filesDir/camera_cache/ are explicitly excluded from backup_rules.xml and both <cloud-backup> and <device-transfer> in data_extraction_rules.xml.
- **Instant display & debounced SWR refresh:** Subsequent opens render cached capabilities, prefs, session metadata, and last_preview.enc on frame 1 (<20 ms). Background metadata refresh checks Postgres (capabilities_hash + tracker_version_code, ~200 B) even while Tracker is asleep — debounced to once per 5 minutes to protect Supabase Free Logs Ingest — and updates live frames/session state as soon as WebRTC connects.
- **Invalidation & non-blocking stale rule:**
  - Soft invalidation (non-blocking): triggered by tracker_version_code change, capabilities_hash change (permission/hardware change), 24 h metadata age, or explicit pull-to-refresh. A stale cache never blocks or blanks the camera screen — it keeps showing the cached frame and controls with a "Syncing…" badge while refreshing or negotiating live.
  - Hard security purge (immediate wipe): triggered by can_camera permission revocation, user removal in controller_installations, logout, or 10-fail PIN wipe — immediately deletes Room camera rows and all encrypted disk previews. Fallback snapshots older than 7 days auto-prune daily.
- **WebRTC & CGNAT snapshot fallback integration:** last_preview.enc is always the first frame rendered behind the "Syncing…" / WebRTC progress overlay (updating on clean WebRTC session end). If STUN-only ICE fails under symmetric CGNAT (8–25% of mobile sessions) AND wiu_bg_capable == true (rooted Pixel 6 Pro or foregrounded stock Tracker), Controller offers encrypted JPEG Snapshot Fallback (AES-256-GCM, ≤120 KB via ephemeral Supabase Storage with mandatory numeric exp claim on Storage v1.104.1+, deleted on ACK + 15 m cron sweep, manual tap default + 15-frame auto-cap to protect the 5 GB egress ceiling). If wiu_bg_capable == false (TrackerBgWiuRestricted on backgrounded stock trackers), Controller keeps last_preview.enc visible with a clear status note instead of firing failing Camera2 snapshot requests.

## Free-tier sizing (Gemini's model — estimates, not measurements)
- Database ~90.2 MB of 500 MB (18%) under heavy 8 h/day movement. Realtime ~388.8k of 2M messages/month (19.4%) under adaptive broadcasts. Egress ≤231 MB of 5 GB (4.5%). Edge Functions ~900 of 500k (0.18%). Real usage will differ — verify against the Supabase dashboard in the first month of use.

## Coverage check — did Gemini research everything the user asked for?

| What the user asked Gemini to research | Covered? | Where |
|---|---|---|
| Live-send rule (immediate, no pairing dependency, dedupe) | ✅ Yes | B2 |
| First-launch whitelist onboarding | ✅ Yes | B5 |
| Token-refresh detail (1 h, automatic in :bg) | ✅ Yes | B8 |
| Camera/audio auto-off design | ✅ Yes | D2 |
| Controller-open detection system | ✅ Yes | C3 & D1 |
| Heartbeat location detection + location-on command | ✅ Yes | B14 |
| Tracker-side update system as explicit step | ✅ Yes | B15 & C8 |
| C1 UI structure + UX structure [DEEP x3] | ✅ Yes | C1 + Appendix 1 |
| C3 orphaned-wake watchdog [DEEP x3] | ✅ Yes | C3 & D1 + Appendix 2 |
| C9 diagnostics page, all details [DEEP x3] | ✅ Yes | C9 + Appendix 3 |
| C11 Trail system + UI/UX [DEEP x3] | ✅ Yes | C11 + Appendix 4 |
| Per-device OEM handling + all kill/disconnect ways | ✅ Yes | B5 & B11 + 10-vector matrix |
| Auth / roles / permission-gated UI, whole system | ✅ Yes | C2, C7 & G |
| Update system, both apps | ✅ Yes | B15 & C8 |
| File system — all slow/break risks | ✅ Yes | C6 |
| Geofence, whole plan + false-alarm fix | ✅ Yes | C10 |
| FCM wake — pros, cons, 2024–2026 changes, downgrade risk | ✅ Yes | B4 |
| All 9 old-app bugs, each with a prevention rule | ✅ Yes | Section F |
| Future expansion (user + auth + permission, device assignment) not blocked | ✅ Yes | Section G |
| Totally free, no premium/paid anything | ✅ Yes | Throughout + trade-off ledger |
| The 5 corrections to Gemini's first review | ✅ Yes | Section 0 + applied in text |
| Bangla summary at the end | ✅ Yes | End of the audit |
| Source list, grouped by section | ✅ Yes | Grouped Source List + Works cited |
| Per-section KEEP / FIX / REPLACE | ✅ Yes | Part 1 matrix |
| "What I changed and why" summary | ✅ Yes | Part 1 |
| 10,000–50,000 sources checked | ⚠️ **No — not literally.** No single research pass can inspect that many pages. What Gemini delivered instead: a comprehensive audit with 100+ cited sources (grouped by section). The depth is real; the literal count was never achievable. |
| D4 personalized loading screens | ✅ Yes — full design in verification round + point-by-point diff vs this file's prose, merged below | Merged D4 spec in this file (2026-12-20) |
| D5 camera cache (first load saves all camera info) | ✅ Yes — full design in verification round + point-by-point diff vs this file's prose, merged below | Merged D5 spec in this file (2026-12-20) |
| 4 health states (ONLINE_LIVE, IDLE_HEALTHY, DEGRADED, OFFLINE_UNKNOWN) | ✅ **Restored (binding, Gemini verification round 2026-12-20 ~01:44, accepted by user).** The 4 named DeviceHealthState values are back, decoupled from the 3-state TrackerPowerState (SLEEP_STANDBY / AWAKE_LIVE / MEDIA_ACTIVE). The core rule — never show false OFFLINE — is preserved (Bug #1). |

## Verdict on coverage
**Almost everything — yes.** Every EXTRA item, every DEEP item, all four DEEP x3 focuses, all 9 bugs, the free-only constraint, the 5 corrections, the Bangla summary and the source list are in the audit. Two gaps (D4 loading screens, D5 camera cache) were first filled in this file, then Gemini designed full specs for both and diffed them point-by-point against this file's prose — the merged versions are the binding specs below. One honest limit: the 10,000–50,000 source count was never literal — the audit cites 100+ sources. The health-state divergence is now resolved: Gemini's verification round restored all 4 original named states as binding (see the table above).

## Next step — building
When the user says go, the next step is a build prompt for Antigravity (user's workflow: Muse writes the prompt, user pastes it into Antigravity themself, Muse reviews output, user approves each gate). Suggested first build phase: monorepo + Supabase schema/RLS + auth, then tracker `:bg` + Outbox, then controller shell. Building has NOT started — PLAN-ONLY phase is complete, build starts only on the user's go-ahead.
