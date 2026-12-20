# Phase 3 — Shared Core Plan (`:core:*` + Konsist + Spotless)

**Status:** Approved with §4 decisions applied (implementing sub-phases `3a` + `3b` only in this session).
**Build order ([constitution.md](file:///c:/Users/ZNS/Music/Live_Tracker/docs/constitution.md) §8):** Phase 1 Foundation (`d9d6270`) → Phase 2 Backend (`dd54f8f`, `8ef4ea1`) → **Phase 3 Shared core** → Phase 4 Tracker → Phase 5 Controller.
**Authoritative contract sources:** [api-contracts.md](file:///c:/Users/ZNS/Music/Live_Tracker/docs/api-contracts.md), [database-schema.md](file:///c:/Users/ZNS/Music/Live_Tracker/docs/database-schema.md), [gemini-phase2-verification.md](file:///c:/Users/ZNS/Music/Live_Tracker/docs/gemini-phase2-verification.md) §1–§8, [architecture.md](file:///c:/Users/ZNS/Music/Live_Tracker/docs/architecture.md) §5 (reuse registry).

> **Hard rules for Phase 3:**
> - **Zero feature UI screens, zero `Service`/`Receiver`/`WorkManager` implementations, zero WebRTC/Camera2/FLP.**
> - **No Hilt inside `:core:data-supabase` or `:core:data-local`** (Tracker `:bg` uses manual DI; Controller wires Hilt in `:app-controller` — [architecture.md](file:///c:/Users/ZNS/Music/Live_Tracker/docs/architecture.md) §7).
> - **ONE `SupabaseClient`** lives in `:core:data-supabase`, nowhere else.
> - **All versions pinned in [gradle/libs.versions.toml](file:///c:/Users/ZNS/Music/Live_Tracker/gradle/libs.versions.toml) only.**
> - **Zero `features.json` `"passes"` edits** in Phase 3 (all 31 features require Phase 4/5 + real-device verification to flip).

---

## 1. Sub-Phase Breakdown (Dependency Order)

```
3a Cleanup (docs + rls_smoke.sql)
  └─► 3b :core:common + :core:domain (pure Kotlin JVM)
        ├─► 3c :core:data-supabase (ONE SupabaseClient, auth, safe-call, Realtime, refresh)
        ├─► 3d :core:data-local (Room WAL + Outbox, Tink Aead DataStore, D5 camera cache schema)
        └─► 3e :core:design-system (Okabe-Ito tokens, state dot, D4 loading/syncing components)
              └─► 3f Quality gates (Spotless + Konsist architectural tests + verify-phase.sh)
```

---

### Sub-phase 3a — Phase 2 Cleanup (Docs + `rls_smoke.sql`)

**Goal:** Reconcile stale docs and add the 2 missing read/write assertions to `supabase/tests/rls_smoke.sql` before any Phase 3 code depends on frozen docs.

**Files to modify (exact paths):**
1. [docs/database-schema.md](file:///c:/Users/ZNS/Music/Live_Tracker/docs/database-schema.md)
   - Append `+ 0008` to Migration column for:
     - `user_device_permissions` (`0002 + 0008` — `created_at` lock)
     - `device_commands` (`0003 + 0008` — full terminal immutability)
     - `media_sessions` (`0004 + 0008` — `BEFORE UPDATE` auto-stamp trigger + `renew_media_session`)
     - `enrollment_windows` (`0002 + 0008` — consistent lock ordering)
     - `enrollment_requests` (`0002 + 0008` — `REJECTED`/revoked guards + lock ordering)
2. [docs/phase-2-backend-plan.md](file:///c:/Users/ZNS/Music/Live_Tracker/docs/phase-2-backend-plan.md)
   - L3: replace `awaiting user commit` with `committed as 8ef4ea1`.
   - L43: remove `updated_at` from the `device_update_status` tracker column-level `UPDATE` grant note (actual grant is `installed_version_code, status, error_detail` only).
3. [PROGRESS.md](file:///c:/Users/ZNS/Music/Live_Tracker/PROGRESS.md)
   - L3 & L67: update Phase 2b status from `(NOT committed yet)` / `Not committed` → committed as `8ef4ea1`.
   - L69 & L86: update Phase 2a status from `(NOT committed yet)` / `Migrations 2–6 await Gemini verification` → committed as `dd54f8f` (Migrations 2–8 subsequently applied in `8ef4ea1`).
   - L129: note Phase 0 commit `785ea9e`.
   - L147: update stale `"Next step: fresh verifier checks Phase 1 diff"` note to historical committed state (`d9d6270`).
   - Record stale `features.json` text corrections (do **not** edit `features.json` `"passes"`):
     - **`B4`:** `"Visible notification on every wake"` is **superseded** — binding decision (§8 #1) is tracker FCM **DATA-ONLY**, zero notifications on tracker.
     - **`D3`:** `"6 h GitHub Actions keep-alive ping"` is **superseded** — keep-alive uses **`cron-job.org`** 6h ping on `GET /rest/v1/keep_alive?select=id&limit=1` (`sb_publishable_` key only).
4. `supabase/tests/rls_smoke.sql`
   - Add rolled-back smoke assertions for verifier finding **#4** (`media_sessions` `BEFORE UPDATE` auto-stamp trigger + `renew_media_session(p_session_id)` extends `lease_expires_at`).
   - Add rolled-back smoke assertions for verifier finding **#9** (enrollment `REJECTED` re-request behavior + revoked device re-enrollment guard).

**Phase 2 contracts used:** `media_sessions`, `renew_media_session`, `enrollment_windows`, `enrollment_requests`, `device_update_status`, `device_commands`, `user_device_permissions` (`api-contracts.md` §3, §6; `gemini-phase2-verification.md` §1–§2, §8).

**Supports:** `D1`, `D3` (hygiene).

**Verify gate:**
- `supabase/tests/rls_smoke.sql` passes with `ALL_RLS_SMOKE_CHECKS_PASSED` (0 residual rows).
- `./scripts/verify-phase.sh` (docs + unchanged baseline).

**NOT in 3a:** No new migrations, no Edge Function redeploys, no edits to `features.json`.

---

### Sub-phase 3b — `:core:common` + `:core:domain` (Pure Kotlin JVM)

**Goal:** Establish shared primitives (`AppResult`, typed errors, clock/dispatcher abstractions) and pure-Kotlin domain models/enums/repository interfaces matching the frozen Phase 2 schema — zero Android/Room/Compose/Supabase imports.

**Files to create:**
- `core/common/src/main/kotlin/com/livetracker/core/common/`
  - `AppResult.kt`
  - `AppError.kt`
  - `Clock.kt`
  - `DispatcherProvider.kt`
  - `BuildInfo.kt`
- `core/common/src/test/kotlin/com/livetracker/core/common/`
  - `AppResultTest.kt`
- `core/domain/src/main/kotlin/com/livetracker/core/domain/model/`
  - `DeviceState.kt` (`TrackerPowerState`, `DeviceHealthState`, `BearerType`, `ControllerNetworkState`, `DataLoadState`)
  - `Device.kt`
  - `UserProfile.kt` (`UserRole`, `UserProfile`, `DevicePermissions`)
  - `ViewerLease.kt` (`LeaseType`, `ViewerLeaseResult`, `ReleaseLeaseResult`, `ReleaseReason`)
  - `LocationPoint.kt` (`LocationPoint`, `LocationSyncResult`, `RejectedLocationPoint`, `LocationRejectReason`)
  - `DeviceCommand.kt` (`CommandType`, `CollapseKey`, `CommandState`, `DeviceCommand`)
  - `Enrollment.kt` (`EnrollmentStatus`, `EnrollmentRequestResult`, `EnrollmentStatusResult`)
  - `MediaSession.kt` (`MediaSessionType`, `MediaSessionStatus`, `MediaSession`)
  - `DeviceHealthSnapshot.kt` (`DeviceHealthSnapshot`)
  - `Geofence.kt` (`GeoVertex`, `Geofence`, `GeofenceTransition`, `GeofenceEvent`)
  - `AppRelease.kt` (`AppId`, `UpdateStatus`, `AppRelease`, `DeviceUpdateStatus`)
  - `CameraCache.kt` (`CameraCapabilitiesCache`, `CameraPrefsCache`, `CameraSessionMetaCache`)
- `core/domain/src/main/kotlin/com/livetracker/core/domain/repository/`
  - `AuthSessionRepository.kt`
  - `LeaseRepository.kt`
  - `LocationOutboxRepository.kt`
  - `LocationSyncRepository.kt`
  - `CommandRepository.kt`
  - `EnrollmentRepository.kt`
  - `MediaSessionRepository.kt`
  - `HealthSnapshotRepository.kt`
  - `CameraCacheRepository.kt`
  - `RealtimeBroadcastRepository.kt`
  - `DeviceRepository.kt`
  - `TokenStore.kt`
- `core/domain/src/main/kotlin/com/livetracker/core/domain/validation/`
  - `GeofenceValidator.kt` (≥3..100 finite `{lat, lng}` vertices — mirrors `private.is_valid_geofence_vertices`)
  - `LocationPointValidator.kt` (client-side bounds matching `sync_location_batch`)
  - `WakeCeilingPolicy.kt` (pure helper: `maxAwakeDuration = 15.minutes`; enforcement stays in `B6` / `C3`)
- `core/domain/src/test/kotlin/com/livetracker/core/domain/`
  - `GeofenceValidatorTest.kt`
  - `LocationPointValidatorTest.kt`
  - `DeviceCommandTest.kt`
  - `WakeCeilingPolicyTest.kt`

**Public API surface (key signatures):**
```kotlin
// :core:common
sealed interface AppResult<out T> {
    data class Success<T>(val value: T) : AppResult<T>
    data class Failure(val error: AppError) : AppResult<Nothing>
}
sealed interface AppError {
    data class Unauthenticated(val message: String? = null) : AppError
    data class Forbidden(val code: String, val message: String? = null) : AppError
    data class DomainConflict(val code: String, val message: String? = null) : AppError
    data class Network(val cause: Throwable? = null) : AppError
    data class Validation(val field: String, val reason: String) : AppError
    data class RateLimited(val code: String) : AppError
    data class Storage(val message: String? = null) : AppError
    data class Unknown(val cause: Throwable? = null) : AppError
}
interface Clock { fun nowEpochMillis(): Long }
interface DispatcherProvider { val io: CoroutineDispatcher; val default: CoroutineDispatcher; val main: CoroutineDispatcher }

// :core:domain enums (exact Phase 2 values)
enum class TrackerPowerState { SLEEP_STANDBY, AWAKE_LIVE, MEDIA_ACTIVE }
enum class DeviceHealthState { ONLINE_LIVE, IDLE_HEALTHY, DEGRADED, OFFLINE_UNKNOWN }
enum class BearerType { WIFI, `5G`, `4G`, `3G`, `2G` }
enum class ControllerNetworkState { ONLINE, SLOW, OFFLINE }
enum class DataLoadState { COLD_LOADING, WARM_SYNCING, READY, STALE, ERROR }
enum class UserRole { OWNER, USER }
enum class LeaseType { LIVE, MEDIA_VIDEO, MEDIA_AUDIO }
enum class CommandType { WAKE, SLEEP, PROBE, MEDIA_START, MEDIA_STOP, SNAPSHOT, UPDATE, LOCATION_ON, DELETE_FILE }
enum class CollapseKey { WAKE, MEDIA, PROBE, CMD }
enum class CommandState { PENDING, ACKED, EXECUTING, COMPLETED, FAILED, EXPIRED }
enum class EnrollmentStatus { NOT_REQUESTED, PENDING, APPROVED, REJECTED, EXPIRED, ALREADY_ENROLLED }
enum class GeofenceTransition { ENTER, EXIT, DWELL }
enum class MediaSessionType { VIDEO, AUDIO, SNAPSHOT }
enum class MediaSessionStatus { NEGOTIATING, ACTIVE, FALLBACK_SNAPSHOT, ENDED, FAILED }
enum class AppId { TRACKER, CONTROLLER }
enum class UpdateStatus { PENDING, DOWNLOADING, VERIFIED, INSTALLED, FAILED }
```

**Phase 2 contracts mirrored:**
- `devices.power_state`, `state_seq`, `command_seq`, `last_bearer`, `last_signal_level`, `last_signal_dbm`, `last_battery_pct`, `last_is_charging`, `last_location_enabled`, `location_disabled_since`, `bg_location_granted`, `fcm_deprioritized`, `outbox_backlog_count`, `last_heartbeat_at`, `revoked_at` (`gemini-phase2-verification.md` §1.3, §8 #2).
- `profiles.role IN ('owner','user')`, `owner_geofence_ack_watermark` (`§1.2`, `§8 #4`).
- `user_device_permissions` 7 flags + `geofence_ack_watermark` (`§1.4`).
- `viewer_leases` `lease_type IN ('live','media_video','media_audio')` (`§1.1`, `§8 #11`).
- `device_commands` 9 `command_type` values + 4 `collapse_key` values + 6 `state` values (`§1.5`, `§8 #8`).
- `location_points` bounds (`lat ∈ [-90,90]`, `lng ∈ [-180,180]`, `seq >= 0`, `battery_pct ∈ [0,100]`) (`§1.6`, `§3.3`).
- `geofences` 3..100 vertices (`§1.7`).
- `geofence_events` `transition IN ('ENTER','EXIT','DWELL')` (`§1.9`).
- `media_sessions` `session_type`, `status`, `lease_expires_at` (`§1.13`).
- `app_releases` / `device_update_status` (`§1.14`, `§1.15`).
- `enrollment_requests` `status` + `short_code` (`§2`).
- `camera_*_cache` models from [D5-camera-cache.md](file:///c:/Users/ZNS/Music/Live_Tracker/docs/features/D5-camera-cache.md).

**Supports:** `B1`–`B15`, `C1`–`C11`, `D1`–`D5` (shared types/contracts).

**Verify gate:**
- `:core:common:test`, `:core:domain:test` (pure JVM tests: `AppResultTest`, `GeofenceValidatorTest`, `LocationPointValidatorTest`, `DeviceCommandTest`).
- `./scripts/verify-phase.sh`.

**NOT in 3b:** No Supabase DTOs/serialization annotations, no Room `@Entity`, no Compose `@Immutable`/`Color`, no Android imports, no state-machine runner (`B6`), no FLP dedupe engine (`B2`), no PBKDF2/PIN hashing (`C7`).

---

### Sub-phase 3c — `:core:data-supabase` (Single `SupabaseClient` + Contracts)

**Goal:** Build the **only** `SupabaseClient` in the monorepo, typed safe-call wrapper mapping Phase 2 `{ "ok": false, "error_code": "..." }` JSONB and raised `401`/`403` errors, auth session helper (`enableLifecycleCallbacks = false` option for `:bg`, mutex-serialized refresh at ≥80% JWT age, offline failure = paused not logout), Private Broadcast Realtime helper (`persist = false`, zero `postgres_changes` on `location_points`), and RPC repository implementations.

**Catalog additions needed in `gradle/libs.versions.toml`:** `supabase-bom` / `supabase-auth` / `supabase-postgrest` / `supabase-realtime` / `supabase-storage` / `supabase-functions` (`3.9.0`), `kotlinx-serialization-json`, `kotlinx-coroutines-core`, `kotlinx-coroutines-test` (test). Ktor OkHttp (`3.6.3`) is already cataloged.

**Files to create:**
- `core/data-supabase/src/main/kotlin/com/livetracker/core/datasupabase/`
  - `SupabaseConfig.kt` (URL + `sb_publishable_` key only — rejects blank/secret-prefixed `sb_secret_`!)
  - `SupabaseClientFactory.kt` (THE ONE `createSupabaseClient(...)` builder; `Json { encodeDefaults = true; ignoreUnknownKeys = true }`; Ktor `OkHttp` engine; `enableLifecycleCallbacks` param so `:bg` passes `false`)
  - `SafeSupabaseCall.kt` (maps HTTP `401`/`403` → `AppError.Unauthenticated`/`Forbidden`, network/IO → `AppError.Network`, JSON `{ ok: false, error_code }` → `AppError.DomainConflict`)
  - `auth/AuthSessionManager.kt` (mutex-serialized `refreshIfNeeded(thresholdFraction = 0.80)`, offline `RefreshFailure` → `Paused`, never calls `signOut()`; wraps `signInAnonymously()` & Google ID-token sign-in entry point)
  - `auth/DataStoreSessionManager.kt` (adapts `:core:domain` `TokenStore` for `supabase-kt` `SessionManager` — zero plain SharedPreferences)
  - `realtime/PrivateBroadcastClient.kt` (`fleet:live:<device_id>`, `persist = false`, typed send/subscribe `Flow`, zero `postgres_changes`)
  - `dto/` (`LeaseDtos.kt`, `LocationSyncDtos.kt`, `CommandDtos.kt`, `EnrollmentDtos.kt`, `MediaSessionDtos.kt`, `HealthSnapshotDtos.kt`, `EphemeralTransferDtos.kt`)
  - `repository/`
    - `SupabaseLeaseRepository.kt`
    - `SupabaseLocationSyncRepository.kt`
    - `SupabaseCommandRepository.kt`
    - `SupabaseEnrollmentRepository.kt`
    - `SupabaseMediaSessionRepository.kt`
    - `SupabaseHealthSnapshotRepository.kt`
    - `SupabaseDeviceRepository.kt`
    - `SupabaseEphemeralTransferClient.kt` (invokes `create-ephemeral-transfer-url`)
  - *(Note: 8 repository/client classes across 8 files. Verifier fixes applied in `3c` follow-up: `MediaSession.deviceId`/`sessionType`/`startedAtIso`/`lastSeenAtIso` and `EnrollmentWindow.openedBy` are nullable because `start_media_session`/`renew_media_session`/`open_enrollment_window` do not return those fields.)*
- `core/data-supabase/src/test/kotlin/com/livetracker/core/datasupabase/`
  - `SafeSupabaseCallTest.kt`
  - `AuthSessionManagerTest.kt` (mutex serialization, 80% threshold, offline = paused not logout)
  - `DtoSerializationTest.kt` (round-trip JSON for every RPC payload + `{ ok: false, error_code }`)
  - `SupabaseConfigTest.kt` (rejects `sb_secret_` prefix)

**Public API surface (key signatures):**
```kotlin
data class SupabaseConfig(val url: String, val publishableKey: String, val isBackgroundProcess: Boolean)
object SupabaseClientFactory {
    fun create(config: SupabaseConfig, sessionStore: TokenStore): SupabaseClient
}
suspend fun <T> safeSupabaseCall(block: suspend () -> T): AppResult<T>
class AuthSessionManager(
    private val client: SupabaseClient,
    private val clock: Clock,
    private val refreshThresholdFraction: Double = 0.80,
) {
    suspend fun ensureAnonymousSession(): AppResult<String>
    suspend fun signInWithGoogleIdToken(idToken: String, rawNonce: String? = null): AppResult<String>
    suspend fun refreshIfDue(): AppResult<RefreshOutcome> // FRESH | REFRESHED | PAUSED_OFFLINE
    suspend fun currentAccessToken(): String?
}
class PrivateBroadcastClient(private val client: SupabaseClient) {
    fun liveChannelName(deviceId: String): String = "fleet:live:$deviceId"
    fun observe(deviceId: String, event: String): Flow<String>
    suspend fun broadcast(deviceId: String, event: String, jsonPayload: String): AppResult<Unit>
}
```

**Phase 2 contracts used (exact names from [api-contracts.md](file:///c:/Users/ZNS/Music/Live_Tracker/docs/api-contracts.md) §2–§8):**
- Realtime: `fleet:live:<device_id>`, `persist=false` on `realtime.messages`.
- Lease RPCs: `acquire_or_renew_lease(p_controller_id, p_device_id, p_lease_type)`, `release_lease(p_controller_id, p_device_id, p_lease_type, p_expected_seq)`.
- Outbox RPC: `sync_location_batch(p_points)` (1–50 items, `ON CONFLICT (device_id, recorded_at, seq) DO NOTHING`).
- Command/Token/Posture RPCs: `issue_device_command(p_device_id, p_command_type, p_payload)`, `register_device_push_token(p_fcm_token)`, `register_controller_push_token(p_controller_id, p_fcm_token)`, `update_device_posture(p_manufacturer, p_model, p_os_version, p_app_version_code)`.
- Media RPCs: `start_media_session(p_device_id, p_controller_id, p_session_type)`, `renew_media_session(p_session_id)`, `end_media_session(p_session_id, p_end_reason)`.
- Enrollment RPCs: `open_enrollment_window`, `close_enrollment_window`, `request_device_enrollment`, `get_my_enrollment_status`, `approve_enrollment_request`, `reject_enrollment_request`.
- Tables: `device_health_snapshots` (INSERT only; `received_at` server-stamped), `devices`, `viewer_leases`, `device_commands`, `geofences`, `geofence_events`, `app_releases`, `device_update_status`.
- Edge Function: `create-ephemeral-transfer-url` (`device_id`, `transfer_id`, `filename`, `mode`, `content_length_bytes`, decimal `45_000_000` B cap).

**Supports:** `B1`, `B7`, `B8`, `B12`, `C2`, `C3`, `C6` (URL client), `D1` (client RPCs), `D2` (media RPCs).

**Verify gate:**
- `:core:data-supabase:testDebugUnitTest` (`SafeSupabaseCallTest`, `AuthSessionManagerTest`, `DtoSerializationTest`, `SupabaseConfigTest`).
- `./scripts/verify-phase.sh`.

**NOT in 3c:** No Credential Manager UI picker (`C7`), no `WorkManager` retry loop (`B8`/`B12`), no FCM receiver (`B4`), no `dispatch-fcm` client call (server-triggered only), no 20s lease renewal coroutine loop (`C3`), no 10s debounced `onStop` release (`C3`).

---

### Sub-phase 3d — `:core:data-local` (Room WAL + Outbox + Tink Aead DataStore + D5 Cache Schema)

**Goal:** Build the single Room WAL database (transactional Outbox for `location_points`, past-day trail cache stub, D5 camera cache tables), Tink-AEAD-encrypted DataStore implementing `TokenStore`, and backup exclusion XML templates for both apps to reuse.

**Catalog additions needed in `gradle/libs.versions.toml`:** `room-runtime`, `room-ktx`, `room-compiler` (KSP), `room-testing` (test), `datastore` (`1.2.1`), `kotlinx-serialization-json`. `tink-android` (`1.24.0`) and `ksp` (`2.3.15`) are already cataloged.

**Files to create:**
- `core/data-local/src/main/kotlin/com/livetracker/core/datalocal/`
  - `db/TraceDatabase.kt` (`@Database` with `JournalMode.WRITE_AHEAD_LOGGING`, `version = 1`, `exportSchema = true`)
  - `db/entity/LocationOutboxEntity.kt` (PK `(recorded_at, seq)` local; status `PENDING | SYNCING | QUARANTINED`)
  - `db/entity/CameraCapabilitiesCacheEntity.kt` (`device_id: String` PK, `capabilities_hash: String`, `tracker_version_code: Long`, `lenses_json: String` typed `{camera_id, lens_facing, flash, supports_480p15}`, `max_hw_encoder_instances: Int?`, `permission_flags_json: String` typed `{camera_granted, mic_granted}`, `wiu_bg_capable: Boolean`, `updated_at: Long`, `synced_at: Long`)
  - `db/entity/CameraPrefsCacheEntity.kt` (`device_id: String` PK, `lens: String`, `flash: Boolean`, `mode: String`, `force_access_enabled: Boolean`)
  - `db/entity/CameraSessionMetaCacheEntity.kt` (`session_id: String` PK, `device_id: String` indexed, `session_type: String`, `status: String`, `started_at: Long`, `ended_at: Long?`, `end_reason: String?`)
  - *(Note: `TrailPointCacheEntity` and `TrailCacheDao` are deferred from `3d` to `C11` Phase 5 per review decision.)*
  - `db/dao/LocationOutboxDao.kt` (transactional `enqueue`, `dequeueBatch(limit = 50)`, `deleteByKeys`, `markQuarantined`, `countPending`)
  - `db/dao/CameraCacheDao.kt` (upsert/read/invalidate per device, keep last 5 `media_sessions`, **hard security purge** by `device_id` or `clearAll()`)
  - `repository/RoomLocationOutboxRepository.kt`
  - `repository/RoomCameraCacheRepository.kt`
  - `crypto/TinkAeadProvider.kt` (Android Keystore master key + AES256-GCM AEAD — no `EncryptedSharedPreferences`)
  - `crypto/EncryptedPreviewStore.kt` (`filesDir/camera_cache/<device_id>/last_preview.enc` + 5-frame LRU, ≤120 KB cap, Tink-AEAD, 7-day prune helper — D5)
  - `datastore/TinkAeadSerializer.kt` (`androidx.datastore.core.Serializer<T>` backed by `TinkAeadProvider`)
  - `datastore/EncryptedSessionStore.kt` (implements `:core:domain` `TokenStore`, `ReplaceFileCorruptionHandler`)
  - `src/main/res/xml/trace_backup_rules_hint.xml` (documentation/template for apps' `backup_rules.xml` & `data_extraction_rules.xml` excluding Tink DataStore + `camera_cache/`)
- `core/data-local/src/test/kotlin/com/livetracker/core/datalocal/`
  - `TinkAeadSerializerTest.kt` (round-trip + tampered ciphertext rejection)
  - `LocationOutboxModelTest.kt` (50-row batch ceiling, quarantine state)
  - `CameraCachePolicyTest.kt` (soft invalidation vs hard purge, 5-session cap, 5-min SWR debounce)

**Public API surface (key signatures):**
```kotlin
object TraceDatabaseFactory {
    fun build(context: Context, name: String = "trace.db"): TraceDatabase
}
class RoomLocationOutboxRepository(private val dao: LocationOutboxDao) : LocationOutboxRepository {
    suspend fun enqueue(point: LocationPoint): AppResult<Unit>
    suspend fun nextBatch(limit: Int = 50): List<LocationPoint>
    suspend fun acknowledgeSynced(keys: List<Pair<Long, Long>>)
    suspend fun quarantine(keys: List<Pair<Long, Long>>, reason: String)
    fun observePendingCount(): Flow<Int>
}
class RoomCameraCacheRepository(
    private val dao: CameraCacheDao,
    private val previewStore: EncryptedPreviewStore,
) : CameraCacheRepository {
    suspend fun getCached(deviceId: String): CameraCacheBundle?
    suspend fun saveCapabilities(entry: CameraCapabilitiesCache)
    suspend fun savePrefs(entry: CameraPrefsCache)
    suspend fun saveSessionMeta(deviceId: String, sessions: List<CameraSessionMetaCache>)
    suspend fun savePreviewBytes(deviceId: String, frameId: String, jpegBytes: ByteArray): AppResult<Unit>
    suspend fun purgeDevice(deviceId: String) // hard security purge (D5)
    suspend fun purgeAll() // logout / 10-fail PIN wipe (D5)
}
```

**Phase 2 contracts aligned:** `location_points` `(device_id, recorded_at, seq)` & `sync_location_batch` 50-row cap / `rejected[].reason` quarantine (`api-contracts.md` §5); `media_sessions` metadata (`gemini-phase2-verification.md` §1.13); D5 tables & preview store (`D5-camera-cache.md`).

**Supports:** `B8` (Tink DataStore), `B12` (Room Outbox), `C11` (trail cache entity), `D5` (camera cache Room + encrypted preview store).

**Verify gate:**
- `:core:data-local:testDebugUnitTest` (`TinkAeadSerializerTest`, `LocationOutboxModelTest`, `CameraCachePolicyTest`).
- `./scripts/verify-phase.sh` (note: Room instrumented tests deferred until device/emulator attached).

**NOT in 3d:** No `WorkManager` outbox drainer (`B12`), no FLP pre-outbox dedupe (`B2`), no backup XML wiring in `:app-tracker`/`:app-controller` manifests (done in Phase 4/5), no real Android Keystore instrumented test without a device, no C5 snapshot upload/download orchestration.

---

### Sub-phase 3e — `:core:design-system` (Tokens, State Dot, D4 Loading/Syncing Components)

**Goal:** Build the reusable Compose design-system primitives used across Controller screens — Okabe-Ito tokens (colour + shape, never colour alone), 48dp minimum touch target constants, `DeviceStateDot` (4 health states + sky-blue `#56B4E9` pulsing `Syncing` ring), `TransportSignalBadge` (transport + 5-level scale), and D4 loading/syncing components (escalation ladder + non-destructive `SyncingChip` + cold skeleton + post-PIN handoff progress).

**Note:** Tracker has NO UI and does **not** depend on `:core:design-system`.

**Files to modify:**
- `core/design-system/build.gradle.kts` (apply `trace.android.compose` convention plugin; add `compose-material3` alias to `gradle/libs.versions.toml` if needed)

**Files to create:**
- `core/design-system/src/main/kotlin/com/livetracker/core/designsystem/theme/`
  - `TraceTokens.kt` (Okabe-Ito palette constants incl. `#56B4E9` sky-blue Syncing, `#0072B2` `IDLE_HEALTHY` with `1.5.dp` light stroke `#F0F4F8` on dark map tiles / dark mode — verified WCAG 2.1 non-text contrast: `#0072B2` vs `#FFFFFF` = **5.19:1**, vs `#F8FAFC` = **4.96:1**, vs `#1C1B1F` = **3.30:1**, vs `#0B1117` = **3.66:1**; `#F0F4F8` stroke vs `#1C1B1F` = **15.50:1**, vs `#0B1117` = **17.17:1**, `#0072B2` fill vs `#F0F4F8` stroke = **4.69:1**, all ≥3:1; 48dp min touch target, spacing scale, corner radii)
  - `TraceTheme.kt` (Material 3 light/dark scheme wrapper)
- `core/design-system/src/main/kotlin/com/livetracker/core/designsystem/component/`
  - `DeviceStateDot.kt` (colour + distinct shape per `DeviceHealthState` + animated `Syncing` ring)
  - `TransportSignalBadge.kt` (transport label + 5-level signal bars + colour scale)
  - `SyncingChip.kt` (non-destructive resume-grace chip for D4)
  - `LoadingEscalationBanner.kt` (0–1.5s / 1.5–5s / 5–12s / offline copy ladder with Retry callback — D4)
  - `NamedLoadingSkeleton.kt` (structured placeholder naming what is loading + optional last-signal timestamp — D4)
  - `PostPinLoadingView.kt` (`"Restoring session…" → "Loading devices…"` — D4)
- `core/design-system/src/test/kotlin/com/livetracker/core/designsystem/`
  - `LoadingEscalationPolicyTest.kt` (pure threshold mapping: elapsed ms + `ControllerNetworkState` → exact copy/tier; guarantees `OFFLINE_UNKNOWN` is never emitted while loading/offline)

**Phase 2 contracts used:** `BearerType` (`WIFI|5G|4G|3G|2G`), `signal_level` (`0..4`), `last_heartbeat_at` (`gemini-phase2-verification.md` §1.3).

**Supports:** `C1` (tokens, state dot, transport badge), `D4` (loading/syncing components, escalation ladder, zero false `OFFLINE`).

**Verify gate:**
- `:core:design-system:testDebugUnitTest` (`LoadingEscalationPolicyTest`).
- `./scripts/verify-phase.sh`.

**NOT in 3e:** No MapLibre map canvas (`C1`), no floating navigation (`C1`), no PIN lock screen (`C2`/`C7`), no Camera/Files/Geofence/Trail/Diagnostics screens (`C5`–`C11`), no Compose UI screenshot tests (needs device/emulator or Paparazzi — not in catalog).

---

### Sub-phase 3f — Quality Gates (Konsist Only — Spotless Dropped)

**Decision (2026-12-20):** **Spotless is dropped** — keep `ktlint-gradle` (`15.0.1`) only because it is already wired and `verify-phase.sh` runs `ktlintCheck` (Spotless would duplicate the same ktlint engine). This deviates from `constitution.md` §5 (`Detekt, Spotless`), where `ktlint-gradle` serves the formatter role.

**Goal:** Close the Phase 1 deferral ([PROGRESS.md](file:///c:/Users/ZNS/Music/Live_Tracker/PROGRESS.md) L116) by adding Konsist architecture tests enforcing [architecture.md](file:///c:/Users/ZNS/Music/Live_Tracker/docs/architecture.md) §2 & §8.

**Files to create:**
- `core/domain/src/test/kotlin/com/livetracker/core/domain/architecture/ArchitectureRulesTest.kt` (Konsist `0.18.1` — already cataloged in `gradle/libs.versions.toml`!)
  - Rule 1: `core:domain` & `core:common` never import `android.*`, `androidx.*`, `io.github.jan.supabase.*`, or `androidx.room.*`.
  - Rule 2: No file outside `:core:data-supabase` calls `createSupabaseClient(`.
  - Rule 3: No `feature/*` imports another `feature/*` or `app-*`.
  - Rule 4: No empty `catch` blocks (enforces AGENTS.md Rule #7).
  - Rule 5: No `EncryptedSharedPreferences` anywhere.

**Supports:** All features (enforced architectural guardrails).

**Verify gate:**
- `./gradlew :core:domain:test` (runs Konsist rules).
- `./scripts/verify-phase.sh` full gate green (paste actual output).

**Known limitation (recorded 2026-12-20, 3f verifier finding #1):**
- Phase 5 follow-up: extract the current feature's slug from `file.path` and allow `com.livetracker.feature.<ownSlug>.` while forbidding all other `feature.*`/`tracker.*`/`controller.*` imports.

**NOT in 3f:** No `verification-metadata.xml` (deferred to Phase 7 per `PROGRESS.md` L116), no LeakCanary/StrictMode app wiring (Phase 4/5/7).

---

## 2. Explicit Summary — What Is NOT Phase 3

| Sub-phase | Explicitly deferred to Phase 4 (Tracker) / Phase 5 (Controller) / Phase 6–7 |
|---|---|
| **3a** | New SQL migrations, Edge Function redeploys, editing `features.json` `"passes"`, manual Owner SQL / Vault / `cron-job.org` setup |
| **3b** | 3-state machine runtime (`B6`), FLP dedupe engine (`B2`), ray-casting geofence evaluator (`C10`), Douglas-Peucker trail simplifier (`C11`), PBKDF2/PIN hashing (`C7`) |
| **3c** | Anonymous sign-in boot trigger (`B1`), `WorkManager` token refresh (`B8`), 20s lease renewal / 10s debounced `onStop` release (`C3`), Credential Manager Google Sign-In UI (`C7`), FCM receiver (`B4`), `dispatch-fcm` (server-triggered) |
| **3d** | `WorkManager` 50-row outbox drainer (`B12`), `backup_rules.xml`/`data_extraction_rules.xml` wiring into app manifests (Phase 4/5), instrumented Keystore & Room WAL tests (needs device) |
| **3e** | MapLibre map canvas (`C1`), floating nav (`C1`), Device Details / Camera / Audio / Files / Diagnostics / Geofence / Trail / Users / PIN screens (`C1`–`C11`), Compose UI tests |
| **3f** | `verification-metadata.xml`, LeakCanary, StrictMode, 16 KB ELF gate (Phase 7) |

---

## 3. Cleanup Checklist (Executed in Sub-phase 3a)

- **(a) Phase 2b verifier non-blocking notes:**
  - `docs/database-schema.md`: add `+ 0008` to `user_device_permissions`, `device_commands`, `media_sessions`, `enrollment_windows`, `enrollment_requests`.
  - `docs/phase-2-backend-plan.md:43`: remove `updated_at` from `device_update_status` tracker grant note.
  - `supabase/tests/rls_smoke.sql`: add assertions for verifier finding #4 (`media_sessions` trigger / `renew_media_session`) and #9 (enrollment `REJECTED` re-request / revoked re-enrollment).
  - `PROGRESS.md:69`: update stale Phase 2a line.
- **(b) Prompt 00 stale commit notes:**
  - `PROGRESS.md` L3 & L67 → committed `8ef4ea1`.
  - `PROGRESS.md` L69 & L86 → committed `dd54f8f`, Migrations 2–8 applied in `8ef4ea1`.
  - `PROGRESS.md` L129 → Phase 0 commit `785ea9e`.
  - `PROGRESS.md` L147 → update stale Phase 1 uncommitted note.
  - `docs/phase-2-backend-plan.md` L3 → committed `8ef4ea1`.
- **(c) Stale `features.json` text (record in plan + `PROGRESS.md`; do NOT edit `features.json` `"passes"`):**
  - `B4`: `"Visible notification on every wake"` → superseded by **DATA-ONLY** tracker FCM (§8 #1).
  - `D3`: `"6 h GitHub Actions keep-alive ping"` → superseded by **`cron-job.org`** 6h ping.

---

## 4. Open Questions (Please Answer Before Sub-phase 3b)

1. **How much of `:core:design-system` belongs in Phase 3 vs Phase 5?**
   - *Recommended:* Keep Phase 3 (`3e`) to tokens (`TraceTokens` + `TraceTheme`), `DeviceStateDot`, `TransportSignalBadge`, `SyncingChip`, `LoadingEscalationBanner`, `NamedLoadingSkeleton`, and `PostPinLoadingView`. Defer all screen-specific layouts (map overlays, sheets, drawers, camera stepper overlay, file rows) to Phase 5.
2. **Exact Okabe-Ito hex palette, typography, and spacing tokens** ([docs/ui-ux.md](file:///c:/Users/ZNS/Music/Live_Tracker/docs/ui-ux.md) §1 says "TBD — do not invent values"):
   - *Recommended:* Use the standard Okabe-Ito colourblind-safe palette (`#009E73` bluish green = `ONLINE_LIVE`, `#56B4E9` sky blue = `Syncing` [already pinned in `D4`], `#0072B2` blue = `IDLE_HEALTHY`, `#E69F00` orange = `DEGRADED`, `#D55E00` vermilion = `OFFLINE_UNKNOWN`) with distinct shapes (solid circle, hollow circle, triangle, square/cross, pulsing ring) — confirm before `3e`.
3. **Scope of `:core:domain` contracts in Phase 3:**
   - *Recommended:* Define models + repository interfaces for **all** core cross-app entities (`Device`, `ViewerLease`, `LocationPoint`, `DeviceCommand`, `Enrollment`, `MediaSession`, `HealthSnapshot`, `CameraCache`, `Geofence`, `AppRelease`, `UserProfile`) in `3b`, while implementing only the **shared** RPC/data repos in `3c`/`3d` (leaving `Geofence`, `Trail`, `AppRelease`, `Users` remote repos to Phases 4/5 when their features are built).
4. **Spotless vs `ktlint-gradle` (`15.0.1` already wired):**
   - *Recommended:* Adding Spotless on top of `ktlint-gradle` duplicates formatting checks and slows `verify-phase.sh`. Either drop Spotless and document `ktlint-gradle` as the formatter, OR add Spotless with `ktlint()` and remove `ktlint-gradle`. Confirm which you prefer.
5. **Where does the 15-min local hard wake-ceiling & kill-controller logic live (`D1` client side)?**
   - *Recommended:* Pure ceiling calculation helper (e.g., `WakeCeilingPolicy` — `maxAwakeDuration = 15.minutes`) can live in `:core:domain` if both apps display/enforce it, while the actual enforcement timer/auto-sleep transition lives in **Tracker `B6`** (phase 4) and the 20s renewal / 10s debounced `onStop` release lives in **Controller `C3`** (phase 5). Confirm whether to keep `WakeCeilingPolicy` in `3b` or defer entirely to `B6`/`C3`.
6. **Confirm KSP `2.3.15` + Room `2.8.5` + Kotlin `2.5.0` wiring:**
   - `libs.versions.toml` notes compatibility will be proven when Room/Hilt apply KSP in Phase 3. If KSP fails to compile with Kotlin `2.5.0` during `3d`, we will stop and report (per rule #8) rather than bumping versions unilaterally.

---

## 5. Flagged for Gemini Verification

Items in this plan that extend beyond the Gemini Phase 2 plan / `final-plan.md` (listed only — **not implemented here**):

1. **Standard Okabe-Ito hex mapping** for the 4 `DeviceHealthState` values (Open Question #2) — only `#56B4E9` (Syncing) was explicitly pinned in `D4-loading-screens.md`.
2. **`TrailPointCacheEntity` / `TrailCacheDao` — DEFERRED to `C11` (Phase 5):** confirmed NOT a Phase 3 addition (see `3d` note above).
3. **Splitting `CameraCache` Room entities across `3d`** — mirrors `D5-camera-cache.md` (`camera_capabilities_cache`, `camera_prefs_cache`, `camera_session_meta_cache`), but exact column names (`lenses_json`, `permission_flags_json`) are proposed here and not yet frozen in `database-schema.md`.
4. **Adding `kotlinx-serialization-json`, `kotlinx-coroutines-core/test`, `room-*`, `datastore`, `supabase-*`, and `compose-material3` library entries** to `gradle/libs.versions.toml` (not yet declared; `supabase-kt`/`room`/`datastore` currently exist only as `[versions]`).
5. **Keeping `:core:data-supabase` and `:core:data-local` Hilt-free** — matches `architecture.md` §7, but needs confirmation that Controller DI modules will live strictly in `:app-controller`.
6. **`Spotless` vs `ktlint-gradle` consolidation** (Open Question #4) — `constitution.md` §5 lists both `Detekt` and `Spotless`; Phase 1 wired `ktlint-gradle` instead.

---

*End of plan. No code was written; no migrations, deploys, or builds were run. Awaiting your review and answers to §4 before starting Sub-phase 3a.*
