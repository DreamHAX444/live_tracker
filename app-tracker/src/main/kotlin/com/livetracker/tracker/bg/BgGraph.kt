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
import com.livetracker.core.datalocal.crypto.EncryptedPreviewStore
import com.livetracker.core.datalocal.crypto.TinkAeadProvider
import com.livetracker.core.datalocal.datastore.EncryptedSessionStore
import com.livetracker.core.datalocal.db.TraceDatabase
import com.livetracker.core.datalocal.db.TraceDatabaseFactory
import com.livetracker.core.datalocal.repository.RoomCameraCacheRepository
import com.livetracker.core.datalocal.repository.RoomLocationOutboxRepository
import com.livetracker.core.datasupabase.SupabaseClientFactory
import com.livetracker.core.datasupabase.SupabaseConfig
import com.livetracker.core.datasupabase.auth.AuthSessionManager
import com.livetracker.core.datasupabase.realtime.PrivateBroadcastClient
import com.livetracker.core.datasupabase.repository.SupabaseCommandRepository
import com.livetracker.core.datasupabase.repository.SupabaseDeviceRepository
import com.livetracker.core.datasupabase.repository.SupabaseEphemeralTransferClient
import com.livetracker.core.datasupabase.repository.SupabaseHealthSnapshotRepository
import com.livetracker.core.datasupabase.repository.SupabaseLeaseRepository
import com.livetracker.core.datasupabase.repository.SupabaseLocationSyncRepository
import com.livetracker.core.datasupabase.repository.SupabaseMediaSessionRepository
import com.livetracker.core.domain.media.CameraContractErrors
import com.livetracker.core.domain.media.MediaHardCaps
import com.livetracker.core.domain.model.CommandState
import com.livetracker.core.domain.model.LeaseType
import com.livetracker.core.domain.model.MediaSessionStatus
import com.livetracker.core.domain.model.MediaSessionType
import com.livetracker.core.domain.repository.RefreshOutcome
import com.livetracker.core.domain.statemachine.TrackerStateMachine
import com.livetracker.core.domain.statemachine.TrackerStateSnapshot
import com.livetracker.core.domain.update.ReleaseVerifier
import com.livetracker.tracker.BuildConfig
import com.livetracker.tracker.bg.command.TrackerCommandConsumer
import com.livetracker.tracker.bg.forensics.ExitReasonCollector
import com.livetracker.tracker.bg.location.FlpLocationEngine
import com.livetracker.tracker.bg.location.LiveLocationBroadcaster
import com.livetracker.tracker.bg.location.LiveLocationCoordinator
import com.livetracker.tracker.bg.location.LocationAvailabilityMonitor
import com.livetracker.tracker.bg.media.Camera2CapabilitiesEnumerator
import com.livetracker.tracker.bg.media.Camera2SnapshotCapturer
import com.livetracker.tracker.bg.media.CaptureMode
import com.livetracker.tracker.bg.media.MediaTeardownCoordinator
import com.livetracker.tracker.bg.media.SharedMediaCapturer
import com.livetracker.tracker.bg.media.SnapshotFallbackUploader
import com.livetracker.tracker.bg.media.StreamWebRtcMediaBackend
import com.livetracker.tracker.bg.media.TeardownReason
import com.livetracker.tracker.bg.media.TrackerCameraCacheCoordinator
import com.livetracker.tracker.bg.media.TrackerMediaFgs
import com.livetracker.tracker.bg.oem.OemPostureDetector
import com.livetracker.tracker.bg.telemetry.HeartbeatScheduler
import io.github.jan.supabase.SupabaseClient
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.Json
import org.json.JSONObject
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.MessageDigest

sealed interface EnrollmentBootstrapOutcome {
    data class Enrolled(
        val deviceId: String,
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
@Suppress("TooManyFunctions")
class BgGraph(
    context: Context,
    val clock: Clock = SystemClock,
    val dispatchers: DispatcherProvider = DefaultDispatcherProvider,
) {
    private val appContext: Context = context.applicationContext
    private val enrollmentMutex = Mutex()
    private val mediaScope = CoroutineScope(SupervisorJob() + dispatchers.io)
    private var mediaDiscoveryJob: Job? = null
    private var webrtcSignalJob: Job? = null
    private var leaseWatchdogJob: Job? = null
    private var activeSnapshotJob: Job? = null
    @Volatile private var activeMediaSessionId: String? = null
    @Volatile private var activeMediaDeviceId: String? = null
    private val viewerToSessionId = java.util.concurrent.ConcurrentHashMap<String, String>()
    private val viewerHeartbeatsMs = java.util.concurrent.ConcurrentHashMap<String, Long>()
    @Volatile private var activeMediaControllerId: String? = null
    @Volatile private var lastMediaLeaseHeartbeatMs: Long = 0L
    private val mediaTeardownMutex = Mutex()
    private var observingMediaForDeviceId: String? = null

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
            onStateApplied = { snapshot -> syncHeartbeatLoop(snapshot) },
        )
    }

    private val outboxRepository: RoomLocationOutboxRepository by lazy {
        RoomLocationOutboxRepository(database.locationOutboxDao())
    }

    private fun syncHeartbeatLoop(snapshot: TrackerStateSnapshot) {
        heartbeatScheduler.onPowerStateChanged(
            state = snapshot.powerState,
            deviceIdProvider = ::persistedEnrolledDeviceId,
            healthRepoProvider = { healthSnapshotRepository },
            outboxRepoProvider = { outboxRepository },
        )
        liveLocationCoordinator?.onPowerStateChanged(snapshot)
        if (snapshot.powerState == com.livetracker.core.domain.model.TrackerPowerState.AWAKE_LIVE ||
            snapshot.powerState == com.livetracker.core.domain.model.TrackerPowerState.MEDIA_ACTIVE
        ) {
            persistedEnrolledDeviceId()?.let { deviceId ->
                ensureMediaBroadcastListenersStarted(deviceId)
            }
        }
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

    val deviceRepository: SupabaseDeviceRepository? by lazy {
        val client = supabaseClient ?: return@lazy null
        SupabaseDeviceRepository(client)
    }

    val commandRepository: SupabaseCommandRepository? by lazy {
        val client = supabaseClient ?: return@lazy null
        SupabaseCommandRepository(client = client, json = Json { ignoreUnknownKeys = true })
    }

    val locationAvailabilityMonitor: LocationAvailabilityMonitor by lazy {
        LocationAvailabilityMonitor(context = appContext, permissionChecker = permissionChecker)
    }

    val flpLocationEngine: FlpLocationEngine by lazy {
        FlpLocationEngine(context = appContext, permissionChecker = permissionChecker)
    }

    val privateBroadcastClient: PrivateBroadcastClient? by lazy {
        val client = supabaseClient ?: return@lazy null
        PrivateBroadcastClient(client = client, json = Json { ignoreUnknownKeys = true })
    }

    val tinkAead by lazy {
        TinkAeadProvider.getOrCreate(appContext)
    }

    val cameraCacheRepository: RoomCameraCacheRepository by lazy {
        RoomCameraCacheRepository(
            dao = database.cameraCacheDao(),
            previewStore =
                EncryptedPreviewStore(
                    baseDir = appContext.filesDir,
                    aead = tinkAead,
                    clockMillis = { clock.nowEpochMillis() },
                ),
        )
    }

    val camera2CapabilitiesEnumerator: Camera2CapabilitiesEnumerator by lazy {
        Camera2CapabilitiesEnumerator(
            context = appContext,
            permissionChecker = permissionChecker,
            clock = clock,
        )
    }

    val cameraCacheCoordinator: TrackerCameraCacheCoordinator by lazy {
        TrackerCameraCacheCoordinator(
            cacheRepository = cameraCacheRepository,
            enumerator = camera2CapabilitiesEnumerator,
            clock = clock,
        )
    }

    val streamWebRtcMediaBackend: StreamWebRtcMediaBackend by lazy {
        StreamWebRtcMediaBackend(
            context = appContext,
            broadcastRepository = privateBroadcastClient,
            deviceIdProvider = ::persistedEnrolledDeviceId,
        ).also { backend ->
            backend.onMediaActivity = { viewerId ->
                val now = clock.nowEpochMillis()
                lastMediaLeaseHeartbeatMs = now
                if (viewerId.isNotBlank()) {
                    viewerHeartbeatsMs[viewerId] = now
                    viewerToSessionId[viewerId]?.let { sid -> viewerHeartbeatsMs[sid] = now }
                }
            }
            backend.onSetViewerMode = { viewerId, newMode ->
                val sid =
                    viewerToSessionId[viewerId]
                        ?: backend.resolveSessionKeyForViewer(viewerId)
                        ?: activeMediaSessionId
                if (sid != null) {
                    val res = sharedMediaCapturer.setViewerMode(sid, newMode, wiuBgCapable = true)
                    res is AppResult.Success
                } else {
                    false
                }
            }
            backend.onStopRequested = { viewerId, sid, gen ->
                val devId = activeMediaDeviceId ?: persistedEnrolledDeviceId()
                if (!devId.isNullOrBlank()) {
                    performMediaStop(
                        deviceId = devId,
                        viewerId = viewerId,
                        sessionId = sid,
                        generation = gen,
                        reason = TeardownReason.EXPLICIT_CLOSE,
                    )
                }
            }
        }
    }

    val sharedMediaCapturer: SharedMediaCapturer by lazy {
        SharedMediaCapturer(
            backend = streamWebRtcMediaBackend,
            videoWidthPx = MediaHardCaps.DEFAULT_VIDEO_WIDTH,
            videoHeightPx = MediaHardCaps.DEFAULT_VIDEO_HEIGHT,
            videoFps = MediaHardCaps.DEFAULT_VIDEO_FPS,
            onAvSyncAlert = { viewerId, stats, action ->
                Log.w(TAG, "BT.1359 sync alert viewer=$viewerId offsetMs=${stats.avOffsetMs} action=$action")
            },
        )
    }

    val mediaTeardownCoordinator: MediaTeardownCoordinator by lazy {
        MediaTeardownCoordinator(
            hooks = streamWebRtcMediaBackend,
            mediaSessionRepository = mediaSessionRepository,
            leaseRepository = leaseRepository,
            onLog = { msg -> Log.i(TAG, msg) },
        )
    }

    val camera2SnapshotCapturer: Camera2SnapshotCapturer by lazy {
        Camera2SnapshotCapturer(appContext)
    }

    val snapshotFallbackUploader: SnapshotFallbackUploader? by lazy {
        val transferClient = ephemeralTransferClient ?: return@lazy null
        SnapshotFallbackUploader(
            aead = tinkAead,
            ephemeralTransferClient = transferClient,
            clock = clock,
            uploadBytes = { signedUrl, encryptedBytes ->
                kotlinx.coroutines.withContext(dispatchers.io) {
                    var conn: java.net.HttpURLConnection? = null
                    try {
                        conn = (java.net.URI.create(signedUrl).toURL().openConnection() as java.net.HttpURLConnection).apply {
                            requestMethod = "PUT"
                            doOutput = true
                            connectTimeout = 15_000
                            readTimeout = 30_000
                            setRequestProperty("Content-Type", "application/octet-stream")
                            setFixedLengthStreamingMode(encryptedBytes.size)
                        }
                        conn.outputStream.use { it.write(encryptedBytes) }
                        if (conn.responseCode in 200..299) {
                            AppResult.Success(Unit)
                        } else {
                            AppResult.Failure(
                                AppError.Storage(message = "Snapshot upload HTTP ${conn.responseCode}"),
                            )
                        }
                    } catch (io: java.io.IOException) {
                        AppResult.Failure(AppError.Network(cause = io))
                    } finally {
                        conn?.disconnect()
                    }
                }
            },
        )
    }

    val liveLocationCoordinator: LiveLocationCoordinator? by lazy {
        val client = supabaseClient ?: return@lazy null
        val broadcast = privateBroadcastClient ?: return@lazy null
        val broadcaster = LiveLocationBroadcaster(broadcastRepository = broadcast, clock = clock)
        val locationSyncRepo = SupabaseLocationSyncRepository(client)
        LiveLocationCoordinator(
            context = appContext,
            clock = clock,
            dispatchers = dispatchers,
            flpLocationEngine = flpLocationEngine,
            fgsController = fgsController,
            outboxRepository = outboxRepository,
            locationSyncRepository = locationSyncRepo,
            liveLocationBroadcaster = broadcaster,
            stateSnapshotProvider = { stateMachine.snapshot },
            deviceIdProvider = ::persistedEnrolledDeviceId,
            telemetryProvider = { heartbeatScheduler.captureLiveTelemetry() },
            onLocationEnabledChanged = { deviceId, _ ->
                healthSnapshotRepository?.let { repo ->
                    heartbeatScheduler.sendOneHeartbeat(deviceId, repo, outboxRepository, force = true)
                }
            },
            onLocationToggleWhileSleeping = {
                com.livetracker.tracker.bg.telemetry.HeartbeatCheckInWorker.enqueueOneTime(appContext)
            },
            onWakeCeilingExpired = {
                val nextSeq = stateMachine.snapshot.stateSeq + 1L
                stateMachine.transition(
                    com.livetracker.core.domain.model.TrackerPowerState.SLEEP_STANDBY,
                    nextSeq,
                    "local_15m_wake_ceiling",
                )
            },
        )
    }

    val updatesRepository: com.livetracker.core.datasupabase.repository.SupabaseUpdatesRepository? by lazy {
        val client = supabaseClient ?: return@lazy null
        com.livetracker.core.datasupabase.repository.SupabaseUpdatesRepository(client)
    }

    val trackerUpdateManager: com.livetracker.tracker.bg.update.TrackerUpdateManager? by lazy {
        val updatesRepo = updatesRepository ?: return@lazy null
        com.livetracker.tracker.bg.update.TrackerUpdateManager(
            context = appContext,
            releaseVerifier = releaseVerifier,
            apkDownloader = { apkUrl, destFile ->
                kotlinx.coroutines.withContext(dispatchers.io) {
                    if (!apkUrl.startsWith("https://", ignoreCase = true)) {
                        return@withContext AppResult.Failure(
                            AppError.DomainConflict("UPDATE_INSECURE_URL", "Release APK URL must use HTTPS."),
                        )
                    }
                    var conn: java.net.HttpURLConnection? = null
                    try {
                        conn = (java.net.URI.create(apkUrl).toURL().openConnection() as java.net.HttpURLConnection).apply {
                            connectTimeout = 15_000
                            readTimeout = 60_000
                            instanceFollowRedirects = true
                        }
                        if (conn.responseCode !in 200..299) {
                            return@withContext AppResult.Failure(
                                AppError.DomainConflict("UPDATE_DOWNLOAD_HTTP_${conn.responseCode}", "HTTP ${conn.responseCode}"),
                            )
                        }
                        conn.inputStream.use { input -> destFile.outputStream().use { out -> input.copyTo(out) } }
                        AppResult.Success(Unit)
                    } catch (io: java.io.IOException) {
                        AppResult.Failure(AppError.Network(cause = io))
                    } finally {
                        conn?.disconnect()
                    }
                }
            },
            apkCertSha256Reader = { apkFile ->
                val pkgInfo =
                    appContext.packageManager.getPackageArchiveInfo(
                        apkFile.absolutePath,
                        android.content.pm.PackageManager.PackageInfoFlags.of(
                            android.content.pm.PackageManager.GET_SIGNING_CERTIFICATES.toLong(),
                        ),
                    )
                val signer =
                    pkgInfo?.signingInfo?.apkContentsSigners?.firstOrNull()
                        ?: pkgInfo?.signingInfo?.signingCertificateHistory?.firstOrNull()
                if (signer == null) {
                    AppResult.Failure(AppError.DomainConflict("UPDATE_MISSING_CERT", "APK has no readable signing cert."))
                } else {
                    AppResult.Success(ReleaseVerifier.sha256Hex(signer.toByteArray()))
                }
            },
            statusReporter = { status ->
                updatesRepo.reportTrackerUpdateStatus(
                    status.copy(installedVersionCode = BuildConfig.VERSION_CODE),
                )
            },
        )
    }

    val commandConsumer: TrackerCommandConsumer? by lazy {
        val cmdRepo = commandRepository ?: return@lazy null
        val devRepo = deviceRepository ?: return@lazy null
        val healthRepo = healthSnapshotRepository ?: return@lazy null
        TrackerCommandConsumer(
            context = appContext,
            clock = clock,
            stateMachine = stateMachine,
            commandRepository = cmdRepo,
            deviceRepository = devRepo,
            healthSnapshotRepository = healthRepo,
            heartbeatScheduler = heartbeatScheduler,
            oemPostureDetector = oemPostureDetector,
            locationAvailabilityMonitor = locationAvailabilityMonitor,
            outboxRepository = outboxRepository,
            trackerUpdateManager = trackerUpdateManager,
            updatesRepository = updatesRepository,
            onMediaStart = { deviceId, payloadJson ->
                handleMediaStartCommand(deviceId, payloadJson)
            },
            onMediaStopWithPayload = { deviceId, payloadJson ->
                handleMediaStopCommand(deviceId, payloadJson)
            },
            onSnapshot = { deviceId, payloadJson ->
                handleSnapshotCommand(deviceId, payloadJson)
            },
        )
    }

    private suspend fun handleMediaStartCommand(
        deviceId: String,
        payloadJson: String,
    ): Triple<CommandState, String?, String?> {
        val json = runCatching { JSONObject(payloadJson) }.getOrNull() ?: JSONObject()
        val rawMode = json.optString("mode", "video").lowercase()
        val captureMode =
            when (rawMode) {
                "audio", "mic" -> CaptureMode.AUDIO_ONLY
                "video", "camera" -> CaptureMode.CAMERA_ONLY
                "audio_and_video" -> CaptureMode.AUDIO_AND_VIDEO
                else ->
                    return Triple(
                        CommandState.FAILED,
                        CameraContractErrors.INVALID_MEDIA_MODE,
                        "Unrecognized media mode '$rawMode'. Expected audio, video, or audio_and_video.",
                    )
            }
        // Ensure broadcast listeners are running (do NOT force-cancel an active listener,
        // otherwise an in-flight SDP offer is dropped during MEDIA_START!).
        ensureMediaBroadcastListenersStarted(deviceId, forceRestart = false)
        val earlyCaps = cameraCacheCoordinator.getOrRefreshCapabilities(deviceId, forceRefresh = false)

        val perms = permissionChecker.evaluate()
        if (captureMode.wantsVideo && !perms.cameraGranted) {
            val detail = "CAMERA runtime permission denied on tracker."
            streamWebRtcMediaBackend.broadcastError(CameraContractErrors.MEDIA_PERMISSION_DENIED, detail)
            return Triple(
                CommandState.FAILED,
                CameraContractErrors.MEDIA_PERMISSION_DENIED,
                detail,
            )
        }
        if (captureMode.wantsAudio && !perms.micGranted) {
            val detail = "RECORD_AUDIO runtime permission denied on tracker."
            streamWebRtcMediaBackend.broadcastError(CameraContractErrors.MEDIA_PERMISSION_DENIED, detail)
            return Triple(
                CommandState.FAILED,
                CameraContractErrors.MEDIA_PERMISSION_DENIED,
                detail,
            )
        }
        val fgsLatched =
            (!captureMode.wantsVideo || TrackerMediaFgs.isCameraLatched) &&
                (!captureMode.wantsAudio || TrackerMediaFgs.isMicLatched)
        if (!fgsLatched) {
            val detail =
                "TrackerMediaFgs not latched. Run one-time adb setup: " +
                    CameraContractErrors.MEDIA_SETUP_ADB_COMMAND
            streamWebRtcMediaBackend.broadcastError(CameraContractErrors.MEDIA_WIU_BG_NOT_CAPABLE, detail)
            return Triple(
                CommandState.FAILED,
                CameraContractErrors.MEDIA_WIU_BG_NOT_CAPABLE,
                detail,
            )
        }
        if (!streamWebRtcMediaBackend.isLiveWebRtcAvailable) {
            val detail = "WebRTC PeerConnectionFactory unavailable on this device."
            streamWebRtcMediaBackend.broadcastError(CameraContractErrors.MEDIA_ICE_FAILED, detail)
            return Triple(
                CommandState.FAILED,
                CameraContractErrors.MEDIA_ICE_FAILED,
                detail,
            )
        }

        val sessionId = json.optString("session_id").ifBlank { "local-$deviceId" }
        val payloadViewerId = json.optString("viewer_id").takeIf { it.isNotBlank() && it != "null" }
        val requestGen = json.optLong("generation", 0L)
        val effectiveViewerKey = payloadViewerId ?: sessionId
        if (requestGen > 0L && streamWebRtcMediaBackend.isGenerationStopped(effectiveViewerKey, requestGen)) {
            Log.i(TAG, "Ignoring stale MEDIA_START for $effectiveViewerKey gen=$requestGen (already stopped)")
            return Triple(CommandState.FAILED, CameraContractErrors.MEDIA_VIEWER_NOT_FOUND, "Stale generation ignored")
        }
        streamWebRtcMediaBackend.clearStoppedGenerationForNewSession(effectiveViewerKey, requestGen)
        val cameraId = json.optString("camera_id").takeIf { it.isNotBlank() && it != "null" }
        val flash = json.optBoolean("flash", false)
        val videoObj = json.optJSONObject("video")
        val requestedW = videoObj?.optInt("width", 0) ?: 0
        val requestedH = videoObj?.optInt("height", 0) ?: 0
        val requestedFps =
            (videoObj?.optInt("fps", MediaHardCaps.DEFAULT_VIDEO_FPS) ?: MediaHardCaps.DEFAULT_VIDEO_FPS)
                .coerceIn(1, MediaHardCaps.MAX_HARDWARE_FPS_SANITY)
        val caps = earlyCaps
        val chosenLens =
            caps.lenses.firstOrNull { it.cameraId == cameraId }
                ?: caps.lenses.firstOrNull { it.lensFacing == "BACK" }
                ?: caps.lenses.firstOrNull()
        val ratioLocked =
            com.livetracker.core.domain.media.CameraResolutionFilter.filterByMaxAspectRatio(
                chosenLens?.supportedResolutions.orEmpty(),
            )
        val validatedRes =
            chosenLens
                ?.supportedResolutions
                ?.firstOrNull { it.width == requestedW && it.height == requestedH }
                ?: ratioLocked.maxResolution
        val targetW = validatedRes?.width ?: MediaHardCaps.DEFAULT_VIDEO_WIDTH
        val targetH = validatedRes?.height ?: MediaHardCaps.DEFAULT_VIDEO_HEIGHT
        val resolvedFps =
            MediaHardCaps.resolveHardwareFps(
                fps = requestedFps,
                supportedFpsOptions = validatedRes?.availableFpsValues.orEmpty(),
            )
        val estimatedMaxBps = MediaHardCaps.estimateMaxBitrateBps(targetW, targetH, resolvedFps)
        val requestedBps = videoObj?.optInt("bitrate_bps", 0) ?: 0
        val targetBps =
            if (requestedBps >= MediaHardCaps.MIN_VIDEO_BITRATE_BPS) {
                requestedBps.coerceAtMost(estimatedMaxBps)
            } else {
                estimatedMaxBps
            }

        streamWebRtcMediaBackend.setPreferredCameraId(chosenLens?.cameraId ?: cameraId)
        streamWebRtcMediaBackend.setPreferredVideoFormat(targetW, targetH, resolvedFps)
        streamWebRtcMediaBackend.setLastRequestedMode(captureMode)
        streamWebRtcMediaBackend.setPreferredMaxBitrateBps(targetBps)
        sharedMediaCapturer.updateVideoConfig(
            widthPx = targetW,
            heightPx = targetH,
            fps = resolvedFps,
            bitrateCapBps = estimatedMaxBps,
        )

        val joinResult =
            sharedMediaCapturer.joinViewer(
                viewerId = sessionId,
                mode = captureMode,
                wiuBgCapable = true,
            )
        return when (joinResult) {
            is AppResult.Failure -> {
                val code =
                    (joinResult.error as? AppError.DomainConflict)?.code
                        ?: CameraContractErrors.MEDIA_CAMERA_IN_USE
                Triple(CommandState.FAILED, code, joinResult.error.toString())
            }
            is AppResult.Success -> {
                activeMediaSessionId = sessionId
                activeMediaDeviceId = deviceId
                activeMediaControllerId = json.optString("controller_id").takeIf { it.isNotBlank() && it != "null" }
                val nowMs = clock.nowEpochMillis()
                lastMediaLeaseHeartbeatMs = nowMs
                viewerHeartbeatsMs[sessionId] = nowMs
                if (!payloadViewerId.isNullOrBlank()) {
                    viewerToSessionId[payloadViewerId] = sessionId
                    viewerHeartbeatsMs[payloadViewerId] = nowMs
                }
                startMediaLeaseWatchdog(deviceId)
                cameraCacheCoordinator.savePrefs(
                    deviceId = deviceId,
                    lens = cameraId ?: "back",
                    flash = flash,
                    mode = rawMode,
                )
                cameraCacheCoordinator.recordSessionMeta(
                    deviceId = deviceId,
                    sessionId = sessionId,
                    sessionType = if (captureMode.wantsVideo) MediaSessionType.VIDEO else MediaSessionType.AUDIO,
                    status = MediaSessionStatus.ACTIVE,
                )
                // Immediately emit tracker_ready (so controller re-sends its SDP offer without delay)
                // and push camera_capabilities_v1 once on a separate coroutine.
                val effectiveViewerId = payloadViewerId ?: sessionId
                if (effectiveViewerId != sessionId) {
                    streamWebRtcMediaBackend.aliasViewer(fromViewerId = sessionId, toViewerId = effectiveViewerId)
                }
                mediaScope.launch {
                    streamWebRtcMediaBackend.sendTrackerReady(viewerId = effectiveViewerId, sessionId = sessionId)
                }
                privateBroadcastClient?.let { broadcast ->
                    val capsJson = Camera2CapabilitiesEnumerator.toPayloadJson(caps)
                    mediaScope.launch {
                        broadcast.broadcast(deviceId, EVENT_CAMERA_CAPABILITIES_V1, capsJson)
                    }
                }
                Triple(CommandState.COMPLETED, null, "Started media session $sessionId ($rawMode)")
            }
        }
    }

    private fun startMediaLeaseWatchdog(deviceId: String) {
        leaseWatchdogJob?.cancel()
        leaseWatchdogJob =
            mediaScope.launch {
                while (kotlinx.coroutines.currentCoroutineContext().let { true }) {
                    kotlinx.coroutines.delay(LEASE_WATCHDOG_POLL_MS)
                    val viewers = sharedMediaCapturer.viewerCount()
                    if (viewers == 0 && activeMediaSessionId == null) {
                        return@launch
                    }
                    val lastHb = lastMediaLeaseHeartbeatMs
                    if (lastHb > 0L && clock.nowEpochMillis() - lastHb >= MediaTeardownCoordinator.MEDIA_LEASE_TTL_MS) {
                        Log.w(TAG, "Media lease expired (${MediaTeardownCoordinator.MEDIA_LEASE_TTL_MS}ms); auto-stopping all media")
                        performMediaStop(
                            deviceId = deviceId,
                            viewerId = "",
                            sessionId = activeMediaSessionId,
                            generation = 0L,
                            reason = TeardownReason.LEASE_EXPIRED,
                        )
                        return@launch
                    }
                }
            }
    }

    private suspend fun handleMediaStopCommand(
        deviceId: String,
        payloadJson: String,
    ): Boolean {
        val json = runCatching { JSONObject(payloadJson) }.getOrNull() ?: JSONObject()
        val viewerId = json.optString("viewer_id").takeIf { it.isNotBlank() && it != "null" }.orEmpty()
        val sessionId = json.optString("session_id").takeIf { it.isNotBlank() && it != "null" }
        val generation = json.optLong("generation", 0L)
        return performMediaStop(
            deviceId = deviceId,
            viewerId = viewerId,
            sessionId = sessionId,
            generation = generation,
            reason = TeardownReason.EXPLICIT_CLOSE,
        )
    }

    /**
     * Verified media-only teardown with per-viewer refcounting:
     * - Removes ONLY the departing viewer; stops hardware/FGS/snapshot/lease only when count hits 0.
     * - Always measures actual hardware state and sends `media_stop_ack`.
     * - Never touches wake/location leases.
     */
    private suspend fun performMediaStop(
        deviceId: String,
        viewerId: String,
        sessionId: String?,
        generation: Long,
        reason: TeardownReason,
    ): Boolean =
        mediaTeardownMutex.withLock {
            if (viewerId.isNotBlank() && generation > 0L) {
                streamWebRtcMediaBackend.markGenerationStopped(viewerId, generation)
            }
            if (!sessionId.isNullOrBlank() && generation > 0L) {
                streamWebRtcMediaBackend.markGenerationStopped(sessionId, generation)
            }

            // Per-viewer refcount: map controller viewerId -> tracker sessionId key cleanly.
            val mappedSessionId =
                sessionId?.takeIf { it.isNotBlank() }
                    ?: viewerToSessionId[viewerId]
                    ?: streamWebRtcMediaBackend.resolveSessionKeyForViewer(viewerId)
            val targetKey =
                when {
                    !mappedSessionId.isNullOrBlank() -> mappedSessionId
                    sharedMediaCapturer.viewerCount() == 1 -> activeMediaSessionId ?: viewerId
                    else -> viewerId
                }
            val remaining =
                if (targetKey.isNotBlank() && reason == TeardownReason.EXPLICIT_CLOSE) {
                    val count = sharedMediaCapturer.removeViewerAndCount(targetKey)
                    if (count > 0 && viewerId.isNotBlank() && viewerId != targetKey) {
                        sharedMediaCapturer.removeViewerAndCount(viewerId)
                    } else {
                        count
                    }
                } else {
                    sharedMediaCapturer.stopAll()
                    0
                }
            viewerToSessionId.remove(viewerId)
            viewerHeartbeatsMs.remove(viewerId)
            viewerHeartbeatsMs.remove(targetKey)
            // If another viewer is still active, leave shared hardware & FGS untouched and ACK honestly.
            if (remaining > 0 && reason == TeardownReason.EXPLICIT_CLOSE) {
                if (viewerId.isNotBlank()) {
                    streamWebRtcMediaBackend.detachViewer(viewerId)
                }
                val camOff = !streamWebRtcMediaBackend.isCameraOpen
                val micOff = !streamWebRtcMediaBackend.isMicOpen
                val snapOff = activeSnapshotJob?.isActive != true
                streamWebRtcMediaBackend.sendMediaStopAck(
                    viewerId = viewerId.ifBlank { targetKey },
                    sessionId = mappedSessionId,
                    generation = generation,
                    cameraOff = camOff,
                    micOff = micOff,
                    snapshotOff = snapOff,
                    fgsMediaStopped = false,
                    remainingViewers = remaining,
                    leaseReleased = false,
                )
                return@withLock false
            }

            // Last viewer out (or lease expired): cancel & await snapshot, stop hardware/PCs, keep FGS latched, release lease.
            val resolvedSessionId = mappedSessionId ?: activeMediaSessionId
            val resolvedControllerId = activeMediaControllerId
            activeMediaSessionId = null
            activeMediaDeviceId = null
            activeMediaControllerId = null
            viewerToSessionId.clear()
            viewerHeartbeatsMs.clear()
            leaseWatchdogJob?.cancel()
            leaseWatchdogJob = null
            val snapJob = activeSnapshotJob
            activeSnapshotJob = null
            snapJob?.cancel()
            if (snapJob != null) {
                runCatching {
                    kotlinx.coroutines.withTimeoutOrNull(300L) { snapJob.join() }
                }
            }
            sharedMediaCapturer.stopAll()
            val report =
                mediaTeardownCoordinator.teardown(
                    reason = reason,
                    sessionId = resolvedSessionId,
                    controllerId = resolvedControllerId,
                    deviceId = deviceId,
                    leaseType = LeaseType.MEDIA_VIDEO,
                )
            // TrackerMediaFgs stays latched across disconnects/lease expiry so the next session
            // reuses camera|microphone|location without manual adb re-setup.
            if (stateMachine.snapshot.powerState == com.livetracker.core.domain.model.TrackerPowerState.MEDIA_ACTIVE) {
                val seq = stateMachine.snapshot.stateSeq + 1L
                stateMachine.transition(com.livetracker.core.domain.model.TrackerPowerState.AWAKE_LIVE, seq, "media_stop_${reason.wireValue}")
            }
            if (resolvedSessionId != null) {
                cameraCacheCoordinator.recordSessionMeta(
                    deviceId = deviceId,
                    sessionId = resolvedSessionId,
                    sessionType = MediaSessionType.VIDEO,
                    status = MediaSessionStatus.ENDED,
                    endedAtEpochMillis = clock.nowEpochMillis(),
                    endReason = reason.wireValue,
                )
            }
            val camOff = !streamWebRtcMediaBackend.isCameraOpen
            val micOff = !streamWebRtcMediaBackend.isMicOpen
            val snapOff = snapJob?.isActive != true
            val fgsStopped = camOff && micOff
            val leaseOk = resolvedControllerId != null && "release_media_lease" !in report.failedSteps
            if (viewerId.isNotBlank() || resolvedSessionId != null) {
                streamWebRtcMediaBackend.sendMediaStopAck(
                    viewerId = viewerId.ifBlank { resolvedSessionId.orEmpty() },
                    sessionId = resolvedSessionId,
                    generation = generation,
                    cameraOff = camOff,
                    micOff = micOff,
                    snapshotOff = snapOff,
                    fgsMediaStopped = fgsStopped,
                    remainingViewers = 0,
                    leaseReleased = leaseOk,
                )
            }
            true
        }

    private suspend fun handleSnapshotCommand(
        deviceId: String,
        payloadJson: String,
    ): Triple<CommandState, String?, String?> {
        val perms = permissionChecker.evaluate()
        if (!perms.cameraGranted) {
            return Triple(
                CommandState.FAILED,
                CameraContractErrors.MEDIA_PERMISSION_DENIED,
                "CAMERA runtime permission denied on tracker.",
            )
        }
        if (!TrackerMediaFgs.isCameraLatched) {
            return Triple(
                CommandState.FAILED,
                CameraContractErrors.MEDIA_WIU_BG_NOT_CAPABLE,
                "TrackerMediaFgs camera not latched. Run one-time adb setup.",
            )
        }
        val uploader =
            snapshotFallbackUploader
                ?: return Triple(
                    CommandState.FAILED,
                    CameraContractErrors.MEDIA_TRACKER_FROZEN,
                    "SnapshotFallbackUploader unavailable (missing Supabase config).",
                )
        val json = runCatching { JSONObject(payloadJson) }.getOrNull() ?: JSONObject()
        val cameraId = json.optString("camera_id").takeIf { it.isNotBlank() && it != "null" }
        val width = json.optInt("width", MediaHardCaps.DEFAULT_VIDEO_WIDTH).coerceIn(160, MediaHardCaps.DEFAULT_VIDEO_WIDTH)
        val height = json.optInt("height", MediaHardCaps.DEFAULT_VIDEO_HEIGHT).coerceIn(120, MediaHardCaps.DEFAULT_VIDEO_HEIGHT)
        val flash = json.optBoolean("flash", false)
        val maxBytes = json.optInt("max_bytes", MediaHardCaps.SNAPSHOT_MAX_BYTES).coerceIn(10_240, MediaHardCaps.SNAPSHOT_MAX_BYTES)

        activeSnapshotJob = kotlinx.coroutines.currentCoroutineContext()[Job]
        val captureRes =
            try {
                camera2SnapshotCapturer.captureJpeg(
                    preferredCameraId = cameraId,
                    widthPx = width,
                    heightPx = height,
                    flash = flash,
                    maxBytes = maxBytes,
                )
            } finally {
                if (activeSnapshotJob === kotlinx.coroutines.currentCoroutineContext()[Job]) {
                    activeSnapshotJob = null
                }
            }
        val jpegBytes =
            when (captureRes) {
                is AppResult.Failure -> {
                    val code =
                        (captureRes.error as? AppError.DomainConflict)?.code
                            ?: CameraContractErrors.MEDIA_CAMERA_IN_USE
                    return Triple(CommandState.FAILED, code, captureRes.error.toString())
                }
                is AppResult.Success -> captureRes.value
            }

        cameraCacheCoordinator.savePreviewBytes(
            deviceId = deviceId,
            frameId = "snap-${clock.nowEpochMillis()}",
            jpegBytes = jpegBytes,
        )

        return when (
            val uploadRes =
                uploader.captureAndUpload(
                    deviceId = deviceId,
                    jpegBytes = jpegBytes,
                    wiuBgCapable = true,
                )
        ) {
            is AppResult.Failure -> Triple(CommandState.FAILED, "SNAPSHOT_UPLOAD_FAILED", uploadRes.error.toString())
            is AppResult.Success ->
                Triple(
                    CommandState.COMPLETED,
                    null,
                    "Snapshot seq=${uploadRes.value.sequenceNumber} encryptedSize=${uploadRes.value.encryptedSizeBytes}",
                )
        }
    }

    /**
     * Subscribes to `camera_discovery` and `webrtc_signal` on `fleet:live:<deviceId>` while awake.
     * Answers `camera_discovery` with `camera_capabilities_v1` JSON (contract v1).
     */
    fun ensureMediaBroadcastListenersStarted(
        deviceId: String,
        forceRestart: Boolean = false,
    ) {
        val broadcast = privateBroadcastClient ?: return
        if (!forceRestart &&
            observingMediaForDeviceId == deviceId &&
            mediaDiscoveryJob?.isActive == true &&
            webrtcSignalJob?.isActive == true
        ) {
            return
        }
        observingMediaForDeviceId = deviceId
        mediaDiscoveryJob?.cancel()
        webrtcSignalJob?.cancel()

        mediaDiscoveryJob =
            mediaScope.launch {
                while (kotlinx.coroutines.currentCoroutineContext().let { true }) {
                    var failed = false
                    broadcast
                        .observe(deviceId, EVENT_CAMERA_DISCOVERY)
                        .catch { err ->
                            failed = true
                            Log.w(TAG, "camera_discovery observe failed for $deviceId: ${err.message}")
                        }
                        .collect { payload ->
                            val force = runCatching { JSONObject(payload).optBoolean("force_refresh", false) }.getOrDefault(false)
                            val caps = cameraCacheCoordinator.getOrRefreshCapabilities(deviceId, forceRefresh = force)
                            val responseJson = Camera2CapabilitiesEnumerator.toPayloadJson(caps)
                            when (val sendRes = broadcast.broadcast(deviceId, EVENT_CAMERA_CAPABILITIES_V1, responseJson)) {
                                is AppResult.Success -> Log.i(TAG, "Answered camera_discovery for $deviceId (${caps.lenses.size} lenses)")
                                is AppResult.Failure -> Log.w(TAG, "Failed to send camera_capabilities_v1: ${sendRes.error}")
                            }
                        }
                    if (!failed) break
                    kotlinx.coroutines.delay(LISTENER_RETRY_DELAY_MS)
                }
            }

        webrtcSignalJob =
            mediaScope.launch {
                while (kotlinx.coroutines.currentCoroutineContext().let { true }) {
                    var failed = false
                    broadcast
                        .observe(deviceId, StreamWebRtcMediaBackend.EVENT_WEBRTC_SIGNAL)
                        .catch { err ->
                            failed = true
                            runCatching {
                                java.io.File(appContext.filesDir, "webrtc-trace.txt")
                                    .appendText("BG_OBS_ERR ${err.javaClass.simpleName}: ${err.message} (retrying)\n")
                            }
                            Log.w(TAG, "webrtc_signal observe failed for $deviceId: ${err.message}")
                        }
                        .collect { payload ->
                            val viewerId =
                                runCatching { JSONObject(payload).optString("viewer_id") }
                                    .getOrDefault("")
                                    .ifBlank { activeMediaSessionId.orEmpty() }
                            val type = runCatching { JSONObject(payload).optString("type") }.getOrDefault("")
                            val sessionId = activeMediaSessionId
                            if (type == "offer" && !sessionId.isNullOrBlank() && viewerId.isNotBlank() && viewerId != sessionId) {
                                // Alias the session PeerConnection (with attached tracks) to the controller's signaling viewer_id.
                                streamWebRtcMediaBackend.aliasViewer(fromViewerId = sessionId, toViewerId = viewerId)
                            }
                            if (viewerId.isNotBlank()) {
                                streamWebRtcMediaBackend.handleRemoteSignal(viewerId, payload)
                            }
                        }
                    if (!failed) break
                    kotlinx.coroutines.delay(LISTENER_RETRY_DELAY_MS)
                }
            }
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
        val cmdPrefs = appContext.getSharedPreferences(COMMAND_META_PREFS, Context.MODE_PRIVATE)
        HeartbeatScheduler(
            context = appContext,
            permissionChecker = permissionChecker,
            stateMachine = stateMachine,
            oemPostureDetector = oemPostureDetector,
            exitReasonCollector = exitReasonCollector,
            dispatchers = dispatchers,
            persistedStateSeqProvider = { deviceId ->
                cmdPrefs.getLong("$KEY_LAST_STATE_SEQ_PREFIX$deviceId", 0L)
            },
            cameraCapabilitiesJsonProvider = { deviceId ->
                val caps = camera2CapabilitiesEnumerator.enumerate(deviceId)
                Camera2CapabilitiesEnumerator.toPayloadJson(caps)
            },
        )
    }

    fun persistedEnrolledDeviceId(): String? = enrollmentMetaPrefs.getString(KEY_ENROLLED_DEVICE_ID, null)

    fun clearPersistedDeviceId() {
        enrollmentMetaPrefs.edit().remove(KEY_ENROLLED_DEVICE_ID).apply()
    }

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
            val deviceRepo =
                deviceRepository
                    ?: return@withLock EnrollmentBootstrapOutcome.Halted("SUPABASE_CONFIG_INVALID")

            val existingDeviceId = persistedEnrolledDeviceId()
            if (existingDeviceId != null) {
                refreshSessionQuietly(auth)
                // Reconcile persisted device_id against live public.devices so deleted/missing rows
                // (e.g. Pixel 6 Pro stale 2e0d3a0c-... id) automatically re-register via auto_register_tracker.
                when (val check = deviceRepo.getDevice(existingDeviceId)) {
                    is AppResult.Success -> {
                        if (check.value != null && check.value?.revokedAtIso == null) {
                            recordLastBootstrap("ENROLLED", existingDeviceId)
                            return@withLock EnrollmentBootstrapOutcome.Enrolled(existingDeviceId)
                        }
                        Log.w(
                            TAG,
                            "Persisted device_id $existingDeviceId missing or revoked on server; clearing and re-registering",
                        )
                        clearPersistedDeviceId()
                        cameraCacheCoordinator.invalidateOnReassignment(existingDeviceId)
                    }
                    is AppResult.Failure -> {
                        if (shouldClearStaleDeviceId(check.error)) {
                            Log.w(
                                TAG,
                                "Persisted device_id $existingDeviceId rejected (${errorReason(check.error)}); clearing and re-registering",
                            )
                            clearPersistedDeviceId()
                            cameraCacheCoordinator.invalidateOnReassignment(existingDeviceId)
                            if (check.error is AppError.Unauthenticated) {
                                signOutQuietly(auth)
                            }
                        } else {
                            // Offline / transient network error: preserve existing enrollment locally.
                            recordLastBootstrap("ENROLLED", existingDeviceId)
                            return@withLock EnrollmentBootstrapOutcome.Enrolled(existingDeviceId)
                        }
                    }
                }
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
                    Log.i(TAG, "Anonymous session ready for auto-registration")
                }
            }

            autoRegisterDevice(
                deviceRepo = deviceRepo,
                pubkeySha256 = pubkeySha256,
                fcmToken = fcmToken,
            )
        }

    internal suspend fun signOutQuietly(auth: AuthSessionManager? = authSessionManager) {
        val manager = auth ?: return
        when (val res = manager.signOut()) {
            is AppResult.Success -> Log.i(TAG, "Cleared stale auth session before re-registering")
            is AppResult.Failure -> Log.w(TAG, "signOut before re-register failed: ${res.error}")
        }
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

    private suspend fun autoRegisterDevice(
        deviceRepo: SupabaseDeviceRepository,
        pubkeySha256: String,
        fcmToken: String?,
    ): EnrollmentBootstrapOutcome =
        when (
            val reg =
                deviceRepo.autoRegisterTracker(
                    pubkeySha256 = pubkeySha256,
                    manufacturer = Build.MANUFACTURER.take(MAX_DEVICE_META_LEN),
                    model = Build.MODEL.take(MAX_DEVICE_META_LEN),
                    osVersion = Build.VERSION.RELEASE.take(MAX_OS_VERSION_LEN),
                    appVersionCode = BuildConfig.VERSION_CODE,
                )
        ) {
            is AppResult.Failure -> {
                val reason = errorReason(reg.error)
                Log.w(TAG, "auto_register_tracker failed: $reason")
                recordLastBootstrap("AUTO_REGISTER_FAILED", reason)
                EnrollmentBootstrapOutcome.Halted(reason)
            }

            is AppResult.Success -> completeEnrollment(reg.value, fcmToken)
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
        private const val COMMAND_META_PREFS = "trace_command_meta"
        private const val KEY_LAST_STATE_SEQ_PREFIX = "last_state_seq_"
        private const val ANDROID_KEYSTORE = "AndroidKeyStore"
        private const val ENROLLMENT_KEY_ALIAS = "trace_enrollment_pubkey"
        private const val KEY_ENROLLED_DEVICE_ID = "enrolled_device_id"
        private const val KEY_LAST_OUTCOME = "last_bootstrap_outcome"
        private const val KEY_LAST_DETAIL = "last_bootstrap_detail"
        private const val KEY_LAST_AT_MS = "last_bootstrap_at_ms"
        private const val MAX_DETAIL_LEN = 200
        private const val MAX_DEVICE_META_LEN = 64
        private const val MAX_OS_VERSION_LEN = 32
        const val PROP_SUPABASE_URL = "SUPABASE_URL"
        const val PROP_SUPABASE_PUBLISHABLE_KEY = "SUPABASE_PUBLISHABLE_KEY"
        const val EVENT_CAMERA_DISCOVERY = "camera_discovery"
        const val EVENT_CAMERA_CAPABILITIES_V1 = "camera_capabilities_v1"
        private const val MEDIA_READY_SETTLE_MS = 250L
        private const val LISTENER_RETRY_DELAY_MS = 2_000L
        private const val LEASE_WATCHDOG_POLL_MS = 2_000L

        internal fun shouldClearStaleDeviceId(error: AppError): Boolean {
            if (error is AppError.Forbidden || error is AppError.Unauthenticated) {
                return true
            }
            val text = error.toString()
            return text.contains("23503") ||
                text.contains("23505") ||
                text.contains("42501") ||
                text.contains("foreign key", ignoreCase = true) ||
                text.contains("row-level security", ignoreCase = true) ||
                text.contains("DEVICE_NOT_FOUND", ignoreCase = true) ||
                text.contains("DEVICE_REVOKED", ignoreCase = true)
        }
    }
}
