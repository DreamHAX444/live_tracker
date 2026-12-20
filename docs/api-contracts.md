# API Contracts — Trace

**Status:** Phase 2 contract sync (audit facts only — **zero invented fields**).
Authoritative source: [audit-part2-schema-source.md](file:///c:/Users/ZNS/Music/Live_Tracker/docs/audit-part2-schema-source.md) (Gemini audit PDF Part 2).
Where the audit is silent, shapes are marked **OPEN QUESTION** — never guessed.

## 1. Conventions

- Auth: Supabase Auth. Controller = Google sign-in (Credential Manager). Tracker = Anonymous Auth (`signInAnonymously`, auto-refreshed in `:bg`).
- Client ships `sb_publishable_` key only. `sb_secret_` / `service_role` never leaves the server.
- Errors use the typed error taxonomy (`docs/technical-design.md` §6).

## 2. Realtime — Private Broadcast

- **Channel:** `fleet:live:<device_id>`, `persist=false`, RLS-gated.
- **Payload shape:** **OPEN QUESTION** (not enumerated in audit Part 2).
- **Disconnect/reconnect:** reconnect re-subscribes; missed ticks are not replayed (outbox sync covers gaps); controller shows "Syncing…" until first live frame resolves.

## 3. Outbox Sync RPC

- **Purpose:** tracker uploads queued location/event rows in 50-row batches.
- **Conflict target (authoritative):** `ON CONFLICT (device_id, recorded_at, seq) DO NOTHING` on `location_points`.
- **Function name / request / response shapes:** **OPEN QUESTION**.

## 4. FCM Wake (HTTP v1 only)

- Legacy FCM is dead; Device Groups / InstanceId dead Sep 29, 2027.
- **Collapse keys (4 exact names only):** `"wake"`, `"media"`, `"probe"`, `"cmd"`.
- **Data payload limits:** `4096` bytes (`2048` bytes for topics).
- **TTLs:** `60s` for wakes/probes; `30s` for media offers.
- **Token table:** `device_push_tokens`.
  - Stale after `30` days.
  - Expire after `270` days inactivity.
  - Purge `UNREGISTERED` (HTTP `404`) immediately on send failure.
- Visible notification on every wake; log priority downgrades (`priority` vs `originalPriority`); monthly token refresh; 15 min WorkManager fallback.
- **Exact JSON key/value body inside the data payload:** **OPEN QUESTION**.

## 5. Viewer Leases (C3 / D1)

- **Table:** `viewer_leases(controller_id uuid, device_id uuid, user_id uuid, lease_type text, seq bigint, acquired_at timestamptz, last_seen_at timestamptz, lease_expires_at timestamptz, closed_at timestamptz, PRIMARY KEY (controller_id, device_id, lease_type))`.
- **RPCs (`SECURITY DEFINER`, server `now()` only):**
  - `acquire_or_renew_lease` — exact params & return shape: **OPEN QUESTION**.
  - `release_lease` — exact params & return shape: **OPEN QUESTION**.
- **Timing:** TTL `60s`, renew every `20s`, `onStop` `10s` debounced release, `pg_cron` `30s` reaper.
- **Awake predicate:** `EXISTS (SELECT 1 FROM viewer_leases WHERE device_id = d.id AND closed_at IS NULL AND lease_expires_at > now())`.

## 6. Device Commands (`device_commands`)

- **States:** `PENDING`, `ACKED`, `EXECUTING`, `COMPLETED`, `FAILED`, `EXPIRED`.
- **Ordering/fencing:** monotonic `state_seq`; tracker ignores `state_seq <= last_applied`.
- **Exact insert/update RPC or REST payload:** **OPEN QUESTION**.

## 7. Update System (B15 / C8)

- **Tables:** `app_releases`, `device_update_status`.
- APKs hosted on GitHub Releases (≤2 GB/asset); SHA-256 + signing-cert verify; 3-tier install (silent self-update Android 12–17 / `STATUS_PENDING_USER_ACTION` fallback / rooted `pm install -r`).
- **Exact manifest fields and status payload shapes:** **OPEN QUESTION**.

## 8. File Transfer (C6)

- **3-tier transport:** (1) LAN HTTP Range, (2) WebRTC DataChannel + free STUN, (3) ≤45 MB ephemeral Supabase Storage (`exp` claim) / >45 MB owner's Google Drive (`In Production`, `drive.file`).
- **Ephemeral URL:** issued via `create-ephemeral-transfer-url` Edge Function (§10).
- **Drive relay (locked design #4):** Controller opens resumable upload session, passes only Location URI to Tracker (PUT needs no Bearer); Controller→Tracker via client-side AES-256-GCM + temp anyone-reader link + key over Supabase.

## 9. WebRTC Media (C4 / C5 / B13 / D2)

- **Table:** `media_sessions`.
- STUN-only (free). Max 2 concurrent video viewers at 480p / 4 audio-only. Encrypted periodic JPEG snapshot fallback on double-symmetric CGNAT.
- Teardown order: capturer → audio → tracks → PeerConnection → EglBase → AudioManager → stopForeground.
- **Signalling channel, ICE payload shapes, snapshot encryption envelope:** **OPEN QUESTION**.

## 10. Edge Functions (D4, ~900 invocations/month)

| Function | Auth / Flags | Trigger | Contract | Errors / Failure mode |
|---|---|---|---|---|
| `dispatch-fcm` | `--no-verify-jwt` (`pg_net` does not forward user JWTs); shared webhook secret header | Database Webhooks on `device_commands` INSERT and `geofence_events` INSERT | Sends FCM HTTP v1 message with collapse key in `{"wake","media","probe","cmd"}`, TTL `60s` (wakes/probes) or `30s` (media offers), data ≤4096 B. Purges `device_push_tokens` row immediately on HTTP `404` `UNREGISTERED`. | Invalid/missing webhook secret → `401`. Exact request/response JSON: **OPEN QUESTION**. |
| `create-ephemeral-transfer-url` | Caller JWT required + `can_files` RLS check | Controller/tracker HTTP request | Validates caller JWT and `can_files` permission via RLS; signs a **10-min** Storage URL for objects **≤45 MB** with mandatory numeric `exp` claim. | Unauthorized / missing `can_files` → `401`/`403`. Size >45 MB → typed error (`413` / **OPEN QUESTION**). Exact request/response JSON: **OPEN QUESTION**. |

## 11. Keep-Alive

- **Endpoint:** `GET /rest/v1/keep_alive?select=id&limit=1`
- **Schedule:** every `6h` (external cron).
- **Auth:** `sb_publishable_` key ONLY (never `sb_secret_` / `service_role`).
- **Expected result:** 1-row read-only response containing `id`.

## 12. Versioning & Backward Compatibility

- Contracts are frozen before feature code. Any contract change requires an ADR + approval. Old tracker versions remain compatible until an `app_releases` entry supersedes them.
