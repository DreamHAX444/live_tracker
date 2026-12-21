package com.livetracker.tracker.bg

import android.content.Context
import android.content.SharedPreferences
import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Log
import com.livetracker.core.common.AppError
import com.livetracker.core.common.AppResult
import com.livetracker.core.common.Clock
import com.livetracker.core.common.DefaultDispatcherProvider
import com.livetracker.core.common.DispatcherProvider
import com.livetracker.core.common.SystemClock
import com.livetracker.core.datalocal.crypto.TinkAeadProvider
import com.livetracker.core.datalocal.datastore.EncryptedSessionStore
import com.livetracker.core.datalocal.db.TraceDatabase
import com.livetracker.core.datalocal.db.TraceDatabaseFactory
import com.livetracker.core.datalocal.repository.RoomLocationOutboxRepository
import com.livetracker.core.datasupabase.SupabaseClientFactory
import com.livetracker.core.datasupabase.SupabaseConfig
import com.livetracker.core.datasupabase.auth.AuthSessionManager
import com.livetracker.core.datasupabase.repository.SupabaseDeviceRepository
import com.livetracker.core.datasupabase.repository.SupabaseEnrollmentRepository
import com.livetracker.core.datasupabase.repository.SupabaseEphemeralTransferClient
import com.livetracker.core.datasupabase.repository.SupabaseHealthSnapshotRepository
import com.livetracker.core.datasupabase.repository.SupabaseLeaseRepository
import com.livetracker.core.datasupabase.repository.SupabaseMediaSessionRepository
import com.livetracker.core.domain.model.EnrollmentStatus
import com.livetracker.core.domain.model.TrackerPowerState
import com.livetracker.core.domain.repository.RefreshOutcome
import com.livetracker.core.domain.statemachine.TrackerStateMachine
import com.livetracker.core.domain.update.ReleaseVerifier
import com.livetracker.tracker.BuildConfig
import com.livetracker.tracker.bg.forensics.ExitReasonCollector
import com.livetracker.tracker.bg.oem.OemPostureDetector
import com.livetracker.tracker.bg.telemetry.HeartbeatScheduler
import io.github.jan.supabase.SupabaseClient
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.Json
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.MessageDigest

sealed interface EnrollmentBootstrapOutcome {
    data class Enrolled(
        val deviceId: String,
    ) : EnrollmentBootstrapOutcome

    data class Pending(
        val shortCode: String?,
        val requestId: String?,
    ) : EnrollmentBootstrapOutcome

    data class Halted(
        val reason: String,
    ) : EnrollmentBootstrapOutcome

    data class ConfigMissing(
        val missingKeys: List<String>,
    ) : EnrollmentBootstrapOutcome
}

/**
 * Manual DI container for the tracker :bg process (B1, B8, B6, B9).
 * - Zero Hilt, zero Compose, zero :core:design-system.
 * - Reads SupabaseConfig from BuildConfig (sourced from local.properties).
 * - If SUPABASE_URL or SUPABASE_PUBLISHABLE_KEY is missing, logs the missing keys and stops
 *   without inventing values or creating a SupabaseClient.
 * - Uses isBackgroundProcess = true so enableLifecycleCallbacks = false in :bg (B8).
 * - Session JWTs live strictly inside Tink-encrypted EncryptedSessionStore.
 */
class BgGraph(
    context: Context,
    val clock: Clock = SystemClock,
    val dispatchers: DispatcherProvider = DefaultDispatcherProvider,
) {
    private val appContext: Context = context.applicationContext
    private val enrollmentMutex = Mutex()

    // Non-secret enrollment metadata only (device_id / request_id / short_code).
    private val enrollmentMetaPrefs: SharedPreferences by lazy {
        appContext.getSharedPreferences(ENROLLMENT_META_PREFS, Context.MODE_PRIVATE)
    }

    val database: TraceDatabase by lazy {
        TraceDatabaseFactory.build(appContext)
    }

    val sessionStore: EncryptedSessionStore by lazy {
        val aead = TinkAeadProvider.getOrCreate(appContext)
        EncryptedSessionStore.create(appContext, aead)
    }

    val stateMachine: TrackerStateMachine by lazy {
        TrackerStateMachine(
            clock = clock,
            onLog = { message -> Log.i(TAG_STATE, message) },
            onStateApplied = { snapshot -> syncHeartbeatLoop(snapshot.powerState) },
        )
    }

    private val outboxRepository: RoomLocationOutboxRepository by lazy {
        RoomLocationOutboxRepository(database.locationOutboxDao())
    }

    private fun syncHeartbeatLoop(state: TrackerPowerState) {
        heartbeatScheduler.onPowerStateChanged(
            state = state,
            deviceIdProvider = ::persistedEnrolledDeviceId,
            healthRepoProvider = { healthSnapshotRepository },
            outboxRepoProvider = { outboxRepository },
        )
    }

    val permissionChecker: PermissionChecker by lazy {
        PermissionChecker(appContext)
    }

    val fgsController: FgsController by lazy {
        FgsController(permissionChecker)
    }

    val missingConfigKeys: List<String> = findMissingConfigKeys()

    val supabaseConfig: SupabaseConfig? by lazy {
        buildSupabaseConfigFromBuildConfig()
    }

    val supabaseClient: SupabaseClient? by lazy {
        val config = supabaseConfig ?: return@lazy null
        SupabaseClientFactory.create(config = config, sessionStore = sessionStore)
    }

    val authSessionManager: AuthSessionManager? by lazy {
        val client = supabaseClient ?: return@lazy null
        AuthSessionManager(client = client, clock = clock)
    }

    val enrollmentRepository: SupabaseEnrollmentRepository? by lazy {
        val client = supabaseClient ?: return@lazy null
        SupabaseEnrollmentRepository(client)
    }

    val deviceRepository: SupabaseDeviceRepository? by lazy {
        val client = supabaseClient ?: return@lazy null
        SupabaseDeviceRepository(client)
    }

    val healthSnapshotRepository: SupabaseHealthSnapshotRepository? by lazy {
        val client = supabaseClient ?: return@lazy null
        SupabaseHealthSnapshotRepository(client = client, json = Json { ignoreUnknownKeys = true })
    }

    val mediaSessionRepository: SupabaseMediaSessionRepository? by lazy {
        val client = supabaseClient ?: return@lazy null
        SupabaseMediaSessionRepository(client)
    }

    val leaseRepository: SupabaseLeaseRepository? by lazy {
        val client = supabaseClient ?: return@lazy null
        SupabaseLeaseRepository(client)
    }

    val ephemeralTransferClient: SupabaseEphemeralTransferClient? by lazy {
        val client = supabaseClient ?: return@lazy null
        SupabaseEphemeralTransferClient(client)
    }

    val releaseVerifier: ReleaseVerifier by lazy {
        ReleaseVerifier()
    }

    val oemPostureDetector: OemPostureDetector by lazy {
        OemPostureDetector()
    }

    val exitReasonCollector: ExitReasonCollector by lazy {
        ExitReasonCollector(appContext)
    }

    val heartbeatScheduler: HeartbeatScheduler by lazy {
        HeartbeatScheduler(
            context = appContext,
            permissionChecker = permissionChecker,
            stateMachine = stateMachine,
            oemPostureDetector = oemPostureDetector,
            exitReasonCollector = exitReasonCollector,
            dispatchers = dispatchers,
        )
    }

    fun persistedEnrolledDeviceId(): String? = enrollmentMetaPrefs.getString(KEY_ENROLLED_DEVICE_ID, null)

    /**
     * Returns the lowercase hex SHA-256 digest of the device's hardware-backed AndroidKeyStore
     * EC public key (created once on first call). Zero private key material ever leaves KeyStore.
     */
    fun devicePubkeySha256(): String {
        val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        val existingCert = keyStore.getCertificate(ENROLLMENT_KEY_ALIAS)
        val publicKeyBytes =
            if (existingCert != null) {
                existingCert.publicKey.encoded
            } else {
                val generator =
                    KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC, ANDROID_KEYSTORE)
                generator.initialize(
                    KeyGenParameterSpec
                        .Builder(
                            ENROLLMENT_KEY_ALIAS,
                            KeyProperties.PURPOSE_SIGN or KeyProperties.PURPOSE_VERIFY,
                        ).setDigests(KeyProperties.DIGEST_SHA256)
                        .build(),
                )
                generator.generateKeyPair().public.encoded
            }
        val digest = MessageDigest.getInstance("SHA-256").digest(publicKeyBytes)
        return digest.joinToString(separator = "") { byte -> "%02x".format(byte) }
    }

    /**
     * Sub-Phase 4a §2 headless enrollment bootstrap:
     * 1. Fails fast if BuildConfig SUPABASE_URL / SUPABASE_PUBLISHABLE_KEY are missing.
     * 2. If enrolled_device_id is already persisted locally, refreshes JWT if due (offline never logs out).
     * 3. Otherwise ensures an anonymous session (single-flight Mutex), checks getMyStatus(),
     *    registers FCM token on APPROVED, or requests enrollment on NOT_REQUESTED / EXPIRED.
     */
    suspend fun bootstrapEnrollment(
        pubkeySha256: String,
        fcmToken: String? = null,
    ): EnrollmentBootstrapOutcome =
        enrollmentMutex.withLock {
            if (missingConfigKeys.isNotEmpty()) {
                Log.e(
                    TAG,
                    "Cannot initialize Supabase in :bg — missing local.properties keys: " +
                        missingConfigKeys.joinToString(", "),
                )
                return@withLock EnrollmentBootstrapOutcome.ConfigMissing(missingConfigKeys)
            }

            val auth =
                authSessionManager
                    ?: return@withLock EnrollmentBootstrapOutcome.Halted("SUPABASE_CONFIG_INVALID")
            val enrollmentRepo =
                enrollmentRepository
                    ?: return@withLock EnrollmentBootstrapOutcome.Halted("SUPABASE_CONFIG_INVALID")

            val existingDeviceId = persistedEnrolledDeviceId()
            if (existingDeviceId != null) {
                refreshSessionQuietly(auth)
                recordLastBootstrap("ENROLLED", existingDeviceId)
                return@withLock EnrollmentBootstrapOutcome.Enrolled(existingDeviceId)
            }

            recordLastBootstrap("ANON_START", "calling ensureAnonymousSession")
            when (val anonResult = auth.ensureAnonymousSession()) {
                is AppResult.Failure -> {
                    val detail = errorReason(anonResult.error)
                    Log.w(TAG, "ensureAnonymousSession failed: $detail")
                    recordLastBootstrap("ANON_SIGN_IN_FAILED", detail)
                    return@withLock EnrollmentBootstrapOutcome.Halted("ANON_SIGN_IN_FAILED")
                }

                is AppResult.Success -> {
                    Log.i(TAG, "Anonymous session ready for enrollment bootstrap")
                }
            }

            handleEnrollmentStatus(
                enrollmentRepo = enrollmentRepo,
                pubkeySha256 = pubkeySha256,
                fcmToken = fcmToken,
            )
        }

    private suspend fun refreshSessionQuietly(auth: AuthSessionManager) {
        when (val refresh = auth.refreshIfDue()) {
            is AppResult.Success -> {
                if (refresh.value == RefreshOutcome.PAUSED_OFFLINE) {
                    Log.i(TAG, "JWT refresh paused offline; keeping session intact")
                }
            }

            is AppResult.Failure -> {
                Log.w(TAG, "JWT refresh failed (session preserved): ${refresh.error}")
            }
        }
    }

    private suspend fun handleEnrollmentStatus(
        enrollmentRepo: SupabaseEnrollmentRepository,
        pubkeySha256: String,
        fcmToken: String?,
    ): EnrollmentBootstrapOutcome {
        val statusResult =
            when (val res = enrollmentRepo.getMyStatus()) {
                is AppResult.Success -> res.value
                is AppResult.Failure -> {
                    val detail = errorReason(res.error)
                    Log.w(TAG, "getMyStatus failed: $detail")
                    recordLastBootstrap("STATUS_CHECK_FAILED", detail)
                    return EnrollmentBootstrapOutcome.Halted("STATUS_CHECK_FAILED")
                }
            }

        return when (statusResult.status) {
            EnrollmentStatus.APPROVED,
            EnrollmentStatus.ALREADY_ENROLLED,
            -> completeEnrollment(statusResult.deviceId, fcmToken)

            EnrollmentStatus.PENDING -> {
                Log.i(TAG, "Enrollment PENDING; staying silent")
                EnrollmentBootstrapOutcome.Pending(
                    shortCode = statusResult.shortCode,
                    requestId = enrollmentMetaPrefs.getString(KEY_REQUEST_ID, null),
                )
            }

            EnrollmentStatus.REJECTED -> {
                Log.w(TAG, "Enrollment REJECTED for current window; staying silent")
                EnrollmentBootstrapOutcome.Halted("REJECTED")
            }

            EnrollmentStatus.NOT_REQUESTED,
            EnrollmentStatus.EXPIRED,
            -> submitEnrollmentRequest(enrollmentRepo, pubkeySha256, fcmToken)
        }
    }

    private suspend fun submitEnrollmentRequest(
        enrollmentRepo: SupabaseEnrollmentRepository,
        pubkeySha256: String,
        fcmToken: String?,
    ): EnrollmentBootstrapOutcome {
        val requestResult =
            enrollmentRepo.requestEnrollment(
                pubkeySha256 = pubkeySha256,
                manufacturer = Build.MANUFACTURER.take(MAX_DEVICE_META_LEN),
                model = Build.MODEL.take(MAX_DEVICE_META_LEN),
                osVersion = Build.VERSION.RELEASE.take(MAX_OS_VERSION_LEN),
                appVersionCode = BuildConfig.VERSION_CODE,
            )

        return when (requestResult) {
            is AppResult.Failure -> {
                val reason = errorReason(requestResult.error)
                Log.w(TAG, "requestEnrollment failed: $reason")
                recordLastBootstrap("REQUEST_FAILED", reason)
                EnrollmentBootstrapOutcome.Halted(reason)
            }

            is AppResult.Success -> {
                val value = requestResult.value
                if (value.status == EnrollmentStatus.ALREADY_ENROLLED || value.status == EnrollmentStatus.APPROVED) {
                    completeEnrollment(value.deviceId, fcmToken)
                } else {
                    persistPendingMeta(requestId = value.requestId, shortCode = value.shortCode)
                    EnrollmentBootstrapOutcome.Pending(
                        shortCode = value.shortCode,
                        requestId = value.requestId,
                    )
                }
            }
        }
    }

    private suspend fun completeEnrollment(
        deviceId: String?,
        fcmToken: String?,
    ): EnrollmentBootstrapOutcome {
        if (deviceId.isNullOrBlank()) {
            Log.e(TAG, "Enrollment APPROVED without device_id; refusing to mark enrolled")
            return EnrollmentBootstrapOutcome.Halted("MISSING_DEVICE_ID")
        }

        enrollmentMetaPrefs.edit().putString(KEY_ENROLLED_DEVICE_ID, deviceId).apply()
        if (!fcmToken.isNullOrBlank()) {
            val deviceRepo = deviceRepository
            if (deviceRepo != null) {
                when (val tokenRes = deviceRepo.registerDevicePushToken(fcmToken)) {
                    is AppResult.Success -> Log.i(TAG, "Registered FCM push token after approval")
                    is AppResult.Failure -> Log.w(TAG, "registerDevicePushToken failed: ${tokenRes.error}")
                }
            }
        }
        return EnrollmentBootstrapOutcome.Enrolled(deviceId)
    }

    private fun errorReason(error: AppError): String =
        when (error) {
            is AppError.DomainConflict -> error.code
            is AppError.Forbidden -> error.code
            is AppError.RateLimited -> error.code
            is AppError.Unauthenticated -> error.message ?: "UNAUTHENTICATED"
            is AppError.Validation -> "${error.field}: ${error.reason}"
            is AppError.Storage -> error.message ?: "STORAGE_ERROR"
            is AppError.Network ->
                "NETWORK_ERROR:${error.cause?.javaClass?.simpleName}:${error.cause?.message.orEmpty()}"
            is AppError.Unknown ->
                "${error.cause?.javaClass?.simpleName}:${error.cause?.message ?: "UNKNOWN_ERROR"}"
        }

    internal fun recordLastBootstrap(
        outcome: String,
        detail: String?,
    ) {
        enrollmentMetaPrefs
            .edit()
            .putString(KEY_LAST_OUTCOME, outcome)
            .putString(KEY_LAST_DETAIL, detail?.take(MAX_DETAIL_LEN).orEmpty())
            .putLong(KEY_LAST_AT_MS, clock.nowEpochMillis())
            .apply()
    }

    private fun persistPendingMeta(
        requestId: String?,
        shortCode: String?,
    ) {
        enrollmentMetaPrefs
            .edit()
            .apply {
                if (requestId != null) putString(KEY_REQUEST_ID, requestId)
                if (shortCode != null) putString(KEY_SHORT_CODE, shortCode)
            }.apply()
    }

    private fun findMissingConfigKeys(): List<String> =
        buildList {
            if (BuildConfig.SUPABASE_URL.isBlank()) add(PROP_SUPABASE_URL)
            if (BuildConfig.SUPABASE_PUBLISHABLE_KEY.isBlank()) add(PROP_SUPABASE_PUBLISHABLE_KEY)
        }

    private fun buildSupabaseConfigFromBuildConfig(): SupabaseConfig? {
        if (missingConfigKeys.isNotEmpty()) {
            Log.e(
                TAG,
                "Missing required local.properties keys for tracker SupabaseConfig: " +
                    missingConfigKeys.joinToString(", "),
            )
            return null
        }

        return try {
            SupabaseConfig(
                url = BuildConfig.SUPABASE_URL,
                publishableKey = BuildConfig.SUPABASE_PUBLISHABLE_KEY,
                isBackgroundProcess = true,
            )
        } catch (e: IllegalArgumentException) {
            Log.e(TAG, "Invalid SupabaseConfig in BuildConfig: ${e.message}", e)
            null
        }
    }

    companion object {
        private const val TAG = "BgGraph"
        private const val TAG_STATE = "TrackerStateMachine"
        private const val ENROLLMENT_META_PREFS = "trace_enrollment_meta"
        private const val ANDROID_KEYSTORE = "AndroidKeyStore"
        private const val ENROLLMENT_KEY_ALIAS = "trace_enrollment_pubkey"
        private const val KEY_ENROLLED_DEVICE_ID = "enrolled_device_id"
        private const val KEY_REQUEST_ID = "pending_request_id"
        private const val KEY_SHORT_CODE = "pending_short_code"
        private const val KEY_LAST_OUTCOME = "last_bootstrap_outcome"
        private const val KEY_LAST_DETAIL = "last_bootstrap_detail"
        private const val KEY_LAST_AT_MS = "last_bootstrap_at_ms"
        private const val MAX_DETAIL_LEN = 200
        private const val MAX_DEVICE_META_LEN = 64
        private const val MAX_OS_VERSION_LEN = 32
        const val PROP_SUPABASE_URL = "SUPABASE_URL"
        const val PROP_SUPABASE_PUBLISHABLE_KEY = "SUPABASE_PUBLISHABLE_KEY"
    }
}
