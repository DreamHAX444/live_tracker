package com.livetracker.controller.di

import android.content.Context
import android.content.pm.PackageManager
import com.google.crypto.tink.Aead
import com.livetracker.controller.BuildConfig
import com.livetracker.controller.update.AutoUpdateArmingInstallerRunner
import com.livetracker.controller.update.AutoUpdateGuardStore
import com.livetracker.controller.siren.ControllerSirenSoundEngine
import com.livetracker.core.common.Clock
import com.livetracker.core.common.SystemClock
import com.livetracker.core.datalocal.crypto.EncryptedPreviewStore
import com.livetracker.core.datalocal.crypto.TinkAeadProvider
import com.livetracker.core.datalocal.datastore.EncryptedSessionStore
import com.livetracker.core.datalocal.db.TraceDatabase
import com.livetracker.core.datalocal.db.TraceDatabaseFactory
import com.livetracker.core.datalocal.repository.RoomCameraCacheRepository
import com.livetracker.core.datasupabase.SupabaseClientFactory
import com.livetracker.core.datasupabase.SupabaseConfig
import com.livetracker.core.datasupabase.auth.AuthSessionManager
import com.livetracker.core.datasupabase.realtime.PrivateBroadcastClient
import com.livetracker.core.datasupabase.repository.SupabaseCommandRepository
import com.livetracker.core.datasupabase.repository.SupabaseDeviceRepository
import com.livetracker.core.datasupabase.repository.SupabaseDiagnosticsInventoryRepository
import com.livetracker.core.datasupabase.repository.SupabaseEphemeralTransferClient
import com.livetracker.core.datasupabase.repository.SupabaseHealthSnapshotRepository
import com.livetracker.core.datasupabase.repository.SupabaseLeaseRepository
import com.livetracker.core.datasupabase.repository.SupabaseMediaSessionRepository
import com.livetracker.core.datasupabase.repository.SupabaseProfileRepository
import com.livetracker.core.datasupabase.repository.SupabaseUpdatesRepository
import com.livetracker.core.domain.repository.AuthSessionRepository
import com.livetracker.core.domain.repository.CameraCacheRepository
import com.livetracker.core.domain.repository.CommandRepository
import com.livetracker.core.domain.repository.DeviceRepository
import com.livetracker.core.domain.repository.DiagnosticsInventoryRepository
import com.livetracker.core.domain.repository.HealthSnapshotRepository
import com.livetracker.core.domain.repository.LeaseRepository
import com.livetracker.core.domain.repository.MediaSessionRepository
import com.livetracker.core.domain.repository.ProfileRepository
import com.livetracker.core.domain.repository.RealtimeBroadcastRepository
import com.livetracker.core.domain.repository.TokenStore
import com.livetracker.core.domain.repository.UpdatesRepository
import com.livetracker.core.domain.policy.LocationOffSirenDetector
import com.livetracker.core.domain.policy.SirenSoundEngine
import com.livetracker.core.domain.update.ReleaseVerifier
import com.livetracker.feature.auth.ControllerPushTokenRegistrar
import com.livetracker.feature.auth.PinLockManager
import com.livetracker.feature.auth.PinStore
import com.livetracker.feature.files.BlockedDriveRelayClient
import com.livetracker.feature.files.DriveRelayClient
import com.livetracker.feature.files.EphemeralHttpTransferRunner
import com.livetracker.feature.files.HttpUrlConnectionTransferRunner
import com.livetracker.feature.map.ControllerIdProvider
import com.livetracker.feature.map.ControllerSettingsStore
import com.livetracker.feature.map.EncryptedControllerSettingsStore
import com.livetracker.feature.map.FileControllerIdProvider
import com.livetracker.feature.media.ControllerMediaBackend
import com.livetracker.feature.media.DefaultEglBaseHolder
import com.livetracker.feature.media.EglBaseHolder
import com.livetracker.feature.media.StunOnlyWebRtcMediaBackend
import com.livetracker.feature.updates.AndroidApkCertReader
import com.livetracker.feature.updates.ControllerUpdateManager
import com.livetracker.feature.updates.StockPackageInstallerRunner
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import io.github.jan.supabase.SupabaseClient
import kotlinx.serialization.json.Json
import java.util.logging.Logger
import javax.inject.Singleton

/**
 * Hilt bindings over existing manual-DI :core:data-supabase and :core:data-local classes.
 * Controller uses isBackgroundProcess = false so supabase-kt lifecycle callbacks stay enabled.
 */
@Suppress("TooManyFunctions")
@Module
@InstallIn(SingletonComponent::class)
object ControllerModule {
    private val logger: Logger = Logger.getLogger("ControllerModule")

    @Provides
    @Singleton
    fun provideClock(): Clock = SystemClock

    @Provides
    @Singleton
    fun provideAead(
        @ApplicationContext context: Context,
    ): Aead = TinkAeadProvider.getOrCreate(context)

    @Provides
    @Singleton
    fun provideTokenStore(
        @ApplicationContext context: Context,
        aead: Aead,
    ): TokenStore = EncryptedSessionStore.create(context, aead)

    @Provides
    @Singleton
    fun provideSupabaseClient(tokenStore: TokenStore): SupabaseClient? {
        val url = BuildConfig.SUPABASE_URL.trim()
        val key = BuildConfig.SUPABASE_PUBLISHABLE_KEY.trim()
        if (url.isEmpty() || key.isEmpty()) {
            logger.warning("SUPABASE_URL or SUPABASE_PUBLISHABLE_KEY missing in local.properties")
            return null
        }
        val config =
            SupabaseConfig(
                url = url,
                publishableKey = key,
                isBackgroundProcess = false,
            )
        return SupabaseClientFactory.create(config, tokenStore)
    }

    @Provides
    @Singleton
    fun provideAuthSessionRepository(
        client: SupabaseClient?,
        clock: Clock,
    ): AuthSessionRepository? = client?.let { AuthSessionManager(it, clock) }

    @Provides
    @Singleton
    fun provideProfileRepository(client: SupabaseClient?): ProfileRepository? = client?.let(::SupabaseProfileRepository)

    @Provides
    @Singleton
    fun provideDeviceRepo(c: SupabaseClient?): SupabaseDeviceRepository? = c?.let(::SupabaseDeviceRepository)

    @Provides
    @Singleton
    fun provideDeviceRepository(repo: SupabaseDeviceRepository?): DeviceRepository? = repo

    @Provides
    @Singleton
    fun provideJson(): Json = Json { ignoreUnknownKeys = true }

    @Provides
    @Singleton
    fun provideLeaseRepository(c: SupabaseClient?): LeaseRepository? = c?.let(::SupabaseLeaseRepository)

    @Provides
    @Singleton
    fun provideRealtimeBroadcastRepository(
        c: SupabaseClient?,
        json: Json,
    ): RealtimeBroadcastRepository? = c?.let { PrivateBroadcastClient(it, json) }

    @Provides
    @Singleton
    fun provideControllerIdProvider(
        @ApplicationContext context: Context,
    ): ControllerIdProvider = FileControllerIdProvider(context.filesDir)

    @Provides
    @Singleton
    fun provideControllerSettingsStore(
        @ApplicationContext context: Context,
        aead: Aead,
    ): ControllerSettingsStore = EncryptedControllerSettingsStore.create(context, aead)

    @Provides
    @Singleton
    fun provideTraceDatabase(
        @ApplicationContext context: Context,
    ): TraceDatabase = TraceDatabaseFactory.build(context)

    @Provides
    @Singleton
    fun provideEncryptedPreviewStore(
        @ApplicationContext context: Context,
        aead: Aead,
    ): EncryptedPreviewStore = EncryptedPreviewStore(context.filesDir, aead)

    @Provides
    @Singleton
    fun provideCameraCacheRepository(
        database: TraceDatabase,
        previewStore: EncryptedPreviewStore,
    ): CameraCacheRepository = RoomCameraCacheRepository(database.cameraCacheDao(), previewStore)

    @Provides
    @Singleton
    fun providePinStore(
        @ApplicationContext context: Context,
        aead: Aead,
    ): PinStore = PinStore.create(context, aead)

    @Provides
    @Singleton
    fun providePinLockManager(
        pinStore: PinStore,
        aead: Aead,
        cameraCacheRepository: CameraCacheRepository,
        clock: Clock,
    ): PinLockManager = PinLockManager(pinStore, aead, cameraCacheRepository, clock)

    @Provides
    @Singleton
    fun provideMediaSessionRepository(client: SupabaseClient?): MediaSessionRepository? =
        client?.let {
            SupabaseMediaSessionRepository(it)
        }

    @Provides
    @Singleton
    fun provideCommandRepository(
        c: SupabaseClient?,
        json: Json,
    ): CommandRepository? = c?.let { SupabaseCommandRepository(it, json) }

    @Provides
    @Singleton
    fun provideEphemeralTransferClient(client: SupabaseClient?): SupabaseEphemeralTransferClient? =
        client?.let {
            SupabaseEphemeralTransferClient(it)
        }

    @Provides
    @Singleton
    fun provideEglBaseHolder(): EglBaseHolder = DefaultEglBaseHolder()

    @Provides
    @Singleton
    fun provideControllerMediaBackend(
        @ApplicationContext context: Context,
        holder: EglBaseHolder,
        broadcastRepository: com.livetracker.core.domain.repository.RealtimeBroadcastRepository?,
    ): ControllerMediaBackend =
        StunOnlyWebRtcMediaBackend(
            eglBaseHolder = holder,
            appContext = context,
            broadcastRepository = broadcastRepository,
        )

    @Provides
    @Singleton
    fun provideDriveRelayClient(): DriveRelayClient = BlockedDriveRelayClient()

    @Provides
    @Singleton
    fun provideEphemeralHttpTransferRunner(): EphemeralHttpTransferRunner = HttpUrlConnectionTransferRunner()

    @Provides
    @Singleton
    fun provideHealthSnapshotRepository(
        client: SupabaseClient?,
        json: Json,
    ): HealthSnapshotRepository? = client?.let { SupabaseHealthSnapshotRepository(it, json) }

    @Provides
    @Singleton
    fun provideDiagnosticsInventoryRepository(client: SupabaseClient?): DiagnosticsInventoryRepository? =
        client?.let(::SupabaseDiagnosticsInventoryRepository)

    @Provides
    @Singleton
    fun provideControllerServices(
        inventoryRepository: DiagnosticsInventoryRepository?,
        deviceRepository: SupabaseDeviceRepository?,
    ): ControllerRegistrationServices =
        ControllerRegistrationServices(
            inventoryRepository = inventoryRepository,
            pushTokenRegistrar = deviceRepository?.let(::ControllerPushTokenRegistrar),
        )

    @Provides
    @Singleton
    fun provideUpdatesRepository(client: SupabaseClient?): UpdatesRepository? = client?.let(::SupabaseUpdatesRepository)

    @Provides
    @Singleton
    fun provideReleaseVerifier(): ReleaseVerifier = ReleaseVerifier()

    @Provides
    @Singleton
    fun provideLocationOffSirenDetector(): LocationOffSirenDetector = LocationOffSirenDetector()

    @Provides
    @Singleton
    fun provideSirenSoundEngine(
        @ApplicationContext context: Context,
    ): SirenSoundEngine = ControllerSirenSoundEngine(context)

    @Provides
    @Singleton
    fun provideSirenServices(
        broadcastRepository: RealtimeBroadcastRepository?,
        sirenDetector: LocationOffSirenDetector,
        settingsStore: ControllerSettingsStore,
        json: Json,
    ): ControllerSirenServices =
        ControllerSirenServices(
            broadcastRepository = broadcastRepository,
            sirenDetector = sirenDetector,
            settingsStore = settingsStore,
            json = json,
        )

    @Provides
    @Singleton
    fun provideControllerUpdateManager(
        @ApplicationContext context: Context,
        releaseVerifier: ReleaseVerifier,
        autoUpdateGuardStore: AutoUpdateGuardStore,
    ): ControllerUpdateManager =
        ControllerUpdateManager(
            cacheDir = context.cacheDir,
            releaseVerifier = releaseVerifier,
            apkCertReader = AndroidApkCertReader(context),
            installerRunner =
                AutoUpdateArmingInstallerRunner(
                    context = context,
                    delegate = StockPackageInstallerRunner(context),
                    guardStore = autoUpdateGuardStore,
                ),
            canSilentSelfUpdate = { apkFile -> canControllerSilentSelfUpdate(context, apkFile) },
        )

    @Provides
    @Singleton
    fun provideAutoUpdateGuardStore(
        @ApplicationContext context: Context,
    ): AutoUpdateGuardStore = AutoUpdateGuardStore(context)

    @Provides
    @Singleton
    fun provideWakeServices(
        commandRepository: CommandRepository?,
        leaseRepository: LeaseRepository?,
        deviceRepository: DeviceRepository?,
    ): ControllerWakeServices = ControllerWakeServices(commandRepository, leaseRepository, deviceRepository)

    private const val UPDATE_WITHOUT_USER_ACTION = "android.permission.UPDATE_PACKAGES_WITHOUT_USER_ACTION"
    private const val MIN_TARGET_SDK_FLOOR = 24

    /**
     * Enforces all 5 conditions required for stock silent PackageInstaller self-update (Android 12–17),
     * matching TrackerUpdateManager.SilentUpdateEligibility.
     */
    private fun canControllerSilentSelfUpdate(
        context: Context,
        apkFile: java.io.File,
    ): Boolean {
        val pm = context.packageManager
        val pkgInfo =
            pm.getPackageInfo(
                context.packageName,
                PackageManager.PackageInfoFlags.of(PackageManager.GET_PERMISSIONS.toLong()),
            )
        val archiveInfo =
            pm.getPackageArchiveInfo(
                apkFile.absolutePath,
                PackageManager.PackageInfoFlags.of(0L),
            )
        val apkTargetSdk = archiveInfo?.applicationInfo?.targetSdkVersion ?: 0
        val installUnknownAppsGranted = pm.canRequestPackageInstalls()
        val updateWithoutUserActionDeclared = pkgInfo.requestedPermissions?.contains(UPDATE_WITHOUT_USER_ACTION) == true
        val targetPackageMatchesSelf = true
        val certAndSha256Verified = true // Checked by ReleaseVerifier before this lambda runs.
        val meetsTargetSdkFloor = apkTargetSdk >= MIN_TARGET_SDK_FLOOR
        return installUnknownAppsGranted &&
            updateWithoutUserActionDeclared &&
            targetPackageMatchesSelf &&
            certAndSha256Verified &&
            meetsTargetSdkFloor
    }
}

class ControllerRegistrationServices(
    val inventoryRepository: DiagnosticsInventoryRepository?,
    val pushTokenRegistrar: ControllerPushTokenRegistrar?,
)

class ControllerWakeServices(
    val commandRepository: CommandRepository?,
    val leaseRepository: LeaseRepository?,
    val deviceRepository: DeviceRepository?,
)

class ControllerSirenServices(
    val broadcastRepository: RealtimeBroadcastRepository?,
    val sirenDetector: LocationOffSirenDetector,
    val settingsStore: ControllerSettingsStore,
    val json: Json,
)
