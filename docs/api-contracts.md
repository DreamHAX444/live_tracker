# API Contracts — Trace

**Status:** Phase 0 draft. One block per endpoint/function: method+path,
who may call it, request, response, errors. **No prose-only response shapes.**
Where the final plan is silent, the contract is marked TBD — never guessed.

## 1. Conventions

- Auth: Supabase Auth. Controller = Google sign-in (Credential Manager).
  Tracker = Anonymous Auth (`signInAnonymously`, auto-refreshed in `:bg`).
- Only the publishable key ships in the app. Service_role key never leaves
  the server. Keys are named `sb_publishable_` / `sb_secret_` in the plan;
  exact values live in the owner's vault, never in the repo.
- Errors use the typed error taxonomy (see `docs/technical-design.md` §6).
  Every error case lists its code, meaning, when it fires, and whether it
  is retry-safe.

## 2. Realtime — Private Broadcast (named in final-plan.md)

- **Channel:** `fleet:live:<device_id>`, `persist=false`, RLS-gated.
- **Payload shape:** TBD — take exact fields from Gemini audit PDF Part 2.
  (Conceptually: live location ticks at adaptive 3 s / 15 s / 60 s +
  heartbeat telemetry — confirm field names against the audit.)
- **Disconnect/reconnect:** TBD — reconnect re-subscribes; missed ticks are
  not replayed (outbox sync covers gaps); the controller shows "Syncing…"
  until the first live frame resolves.

## 3. Outbox sync RPC (named in final-plan.md)

- **Purpose:** tracker uploads queued location/event rows in 50-row batches.
- **Conflict rule (named):** `ON CONFLICT (device_id, recorded_at, seq)
  DO NOTHING` — re-delivery never duplicates.
- **Function name / request / response shapes:** TBD — from audit PDF Part 2.

## 4. FCM wake (HTTP v1 only)

- Legacy FCM is dead; Device Groups / InstanceId dead Sep 29, 2027.
- Visible notification on every wake. Downgrades logged (priority vs
  originalPriority). 4 collapse keys, short TTL, monthly token refresh,
  15 min WorkManager fallback.
- **Collapse-key names, exact payload, endpoint details:** TBD — from audit
  PDF Part 2.

## 5. Viewer leases (C3/D1)

- **Table:** `viewer_leases` (see `docs/database-schema.md` §1).
- Renewal 20 s / TTL 60 s / debounced `onStop` release 10 s; 30 s pg_cron
  reaper. Server `now()` only.
- **Exact RPC/function names and payloads:** TBD — from audit PDF Part 2.

## 6. Update system (B15/C8)

- **Manifest table:** `app_releases` (see `docs/database-schema.md` §1).
- APKs hosted on GitHub Releases (≤2 GB/asset); SHA-256 + signing-cert
  verify; 3-tier install (silent self-update Android 12–17 /
  `STATUS_PENDING_USER_ACTION` fallback / rooted `pm install -r`).
- **Exact manifest fields and install-call shapes:** TBD — from audit
  PDF Part 2.

## 7. File transfer (C6)

- **3-tier transport:** (1) LAN HTTP Range, (2) WebRTC DataChannel + free
  STUN, (3) ≤45 MB ephemeral Supabase Storage (`exp` claim) / >45 MB
  owner's Google Drive (`In Production`, `drive.file` scope).
- **Drive relay (locked design #4):** Controller opens the resumable upload
  session, passes only the Location URI to Tracker (PUT needs no Bearer);
  Controller→Tracker via client-side AES-256-GCM + temp anyone-reader link
  + key over Supabase.
- **Exact endpoint / bucket / claim details:** TBD — from audit PDF Part 2.

## 8. WebRTC media (C4/C5, B13, D2)

- STUN-only (free). Max 2 concurrent video viewers at 480p / 4 audio-only.
  Encrypted periodic JPEG snapshot fallback on double-symmetric CGNAT.
- Camera2 single shared VideoTrack/AudioTrack fanned out to per-viewer
  PeerConnections. Teardown order: capturer → audio → tracks →
  PeerConnection → EglBase → AudioManager → stopForeground.
- **Signalling channel, ICE payload shapes, snapshot encryption details:**
  TBD — from audit PDF Part 2.

## 9. Edge Functions

- **Named in the plan:** none by name. The old app had a `commands` Edge
  Function — that is old-app history, NOT this project's contract.
- **Functions needed (if any):** TBD — from audit PDF Part 2. Each one
  gets: name, trigger, request, response, error cases, failure mode.

## 10. Versioning & backward compatibility

- Contracts are frozen before feature code (Phase 0 gate). A contract
  changes only via ADR + approval. Old tracker versions keep working
  against the frozen contract until an `app_releases` entry supersedes them.
