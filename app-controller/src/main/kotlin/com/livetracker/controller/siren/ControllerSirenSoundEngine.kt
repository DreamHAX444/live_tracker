package com.livetracker.controller.siren

import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaPlayer
import android.os.Handler
import android.os.Looper
import com.livetracker.controller.R
import com.livetracker.core.domain.policy.SirenPlayRequest
import com.livetracker.core.domain.policy.SirenSoundEngine
import com.livetracker.core.domain.policy.SirenVolumePolicy
import java.util.logging.Level
import java.util.logging.Logger

/**
 * Single controller-process siren sound engine (Phase 2 + Phase 3 FGS integration).
 *
 * Design (locked Decisions 1–5 & 8):
 * - Stream: `STREAM_MUSIC` (`AudioAttributes.USAGE_MEDIA`, `CONTENT_TYPE_SONIFICATION`), confirmed
 *   by Phase 0.7 empirical matrix on Pixel 6 Pro (Android 16).
 * - Volume: if below 80%, synchronously persist pre-siren volume BEFORE raising to 80%, and
 *   restore on stop (plus recovery on init if killed mid-siren).
 * - Routing: prefers `TYPE_BUILTIN_SPEAKER` when available.
 * - Audio focus: `AUDIOFOCUS_GAIN_TRANSIENT` (never ducks the siren; stops on permanent loss).
 * - Loop + configurable hard cap (default 30 s; Diagnostics "Test siren" uses 3 s).
 * - Single instance: overlapping `start()` calls are suppressed with `reason=already_playing`.
 * - Coordinates with [ControllerSirenForegroundService] so playback survives screen lock / backgrounding.
 */
class ControllerSirenSoundEngine(
    private val context: Context,
) : SirenSoundEngine {
    private val logger: Logger = Logger.getLogger("SirenSoundEngine")
    private val audioManager: AudioManager =
        context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val prefs: SharedPreferences =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val mainHandler: Handler = Handler(Looper.getMainLooper())
    private val lock = Any()

    private var mediaPlayer: MediaPlayer? = null
    private var focusRequest: AudioFocusRequest? = null
    private var currentDeviceId: String? = null
    private var currentDeviceName: String? = null
    private var hardCapRunnable: Runnable? = null

    private val audioAttributes: AudioAttributes =
        AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_MEDIA)
            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
            .build()

    private val focusChangeListener =
        AudioManager.OnAudioFocusChangeListener { change ->
            when (change) {
                AudioManager.AUDIOFOCUS_LOSS -> stop("audio_focus_lost")
                AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> {
                    // Locked decision: never duck the siren.
                    logger.info("siren_focus_duck_ignored device=${currentDeviceId ?: "unknown"}")
                }
                else -> Unit
            }
        }

    init {
        restoreSavedVolumeIfPending("startup_recovery")
    }

    override val isPlaying: Boolean
        get() = synchronized(lock) { mediaPlayer != null }

    override val activeDeviceId: String?
        get() = synchronized(lock) { currentDeviceId }

    val activeDeviceName: String?
        get() = synchronized(lock) { currentDeviceName }

    override fun start(
        request: SirenPlayRequest,
        durationCapMs: Long,
    ): Boolean {
        synchronized(lock) {
            if (mediaPlayer != null) {
                logger.info(
                    "siren_suppressed device=${request.deviceId} reason=already_playing active_device=${currentDeviceId ?: "unknown"}",
                )
                return false
            }

            val effectiveCapMs = durationCapMs.coerceIn(MIN_CAP_MS, SirenVolumePolicy.HARD_CAP_DURATION_MS)
            var outputLabel = "default"
            try {
                // 1. Volume check + synchronous persistence BEFORE raising.
                val prevVolume = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC)
                val maxVolume = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
                val targetVolume = SirenVolumePolicy.computeTargetVolume(prevVolume, maxVolume)
                if (targetVolume != null) {
                    val persisted =
                        prefs.edit()
                            .putBoolean(KEY_VOLUME_SAVED, true)
                            .putInt(KEY_PREV_VOLUME, prevVolume)
                            .commit()
                    if (!persisted) {
                        logger.warning("siren_volume_persist_failed device=${request.deviceId}")
                    }
                    runCatching {
                        audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, targetVolume, 0)
                    }.onFailure { err ->
                        logger.log(
                            Level.WARNING,
                            "siren_playback_failed device=${request.deviceId} reason=set_volume_failed:${err.javaClass.simpleName}:${err.message}",
                        )
                        clearSavedVolumeFlag()
                    }
                }

                // 2. Transient audio focus (no ducking of siren).
                val req =
                    AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
                        .setAudioAttributes(audioAttributes)
                        .setAcceptsDelayedFocusGain(false)
                        .setOnAudioFocusChangeListener(focusChangeListener, mainHandler)
                        .build()
                val focusResult = audioManager.requestAudioFocus(req)
                focusRequest = req
                if (focusResult != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) {
                    logger.warning("siren_focus_not_granted device=${request.deviceId} result=$focusResult")
                }

                // 3. Prepare looping MediaPlayer from bundled raw resource.
                val afd = context.resources.openRawResourceFd(R.raw.siren_location_off)
                val player =
                    MediaPlayer().apply {
                        setAudioAttributes(audioAttributes)
                        setDataSource(afd.fileDescriptor, afd.startOffset, afd.length)
                        afd.close()
                        isLooping = true
                        setOnErrorListener { _, what, extra ->
                            logger.warning(
                                "siren_playback_failed device=${request.deviceId} reason=media_player_error_${what}_$extra",
                            )
                            stop("media_player_error")
                            true
                        }
                        val speaker =
                            audioManager
                                .getDevices(AudioManager.GET_DEVICES_OUTPUTS)
                                .firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER }
                        if (speaker != null) {
                            val routed = setPreferredDevice(speaker)
                            outputLabel = if (routed) "builtin_speaker" else "default_speaker_refused"
                        }
                        prepare()
                        start()
                    }

                mediaPlayer = player
                currentDeviceId = request.deviceId
                currentDeviceName = request.deviceName

                // 4. Hard cap timer (30 s normal, 3 s Diagnostics test).
                val capReason = if (effectiveCapMs <= SirenVolumePolicy.TEST_DURATION_MS) "test_cap_3s" else "hard_cap_30s"
                val cap = Runnable { stop(capReason) }
                hardCapRunnable = cap
                mainHandler.postDelayed(cap, effectiveCapMs)

                // 5. Promote / update mediaPlayback FGS + siren notification with Stop action.
                notifyServiceSirenActive(request.deviceId, request.deviceName)

                val appliedVol = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC)
                logger.warning(
                    "siren_fired device=${request.deviceId} tick_ts=${request.flagTimestampMs} " +
                        "flag_age_ms=${request.flagAgeMs} lease_id=${request.leaseId} " +
                        "stream=STREAM_MUSIC prev_vol=$prevVolume target_vol=${targetVolume ?: prevVolume} " +
                        "applied_vol=$appliedVol max_vol=$maxVolume cap_ms=$effectiveCapMs output=$outputLabel",
                )
                return true
            } catch (t: Throwable) {
                logger.log(
                    Level.WARNING,
                    "siren_playback_failed device=${request.deviceId} reason=${t.javaClass.simpleName}:${t.message}",
                    t,
                )
                cleanupLocked("playback_failed")
                return false
            }
        }
    }

    override fun stop(reason: String) {
        synchronized(lock) {
            val hadActive = mediaPlayer != null || currentDeviceId != null
            val dev = currentDeviceId ?: "none"
            cleanupLocked(reason)
            if (hadActive) {
                logger.info("siren_stopped device=$dev reason=$reason")
                notifyServiceSirenStopped()
            }
        }
    }

    private fun notifyServiceSirenActive(
        deviceId: String,
        deviceName: String,
    ) {
        val intent =
            Intent(context, ControllerSirenForegroundService::class.java)
                .setAction(ControllerSirenForegroundService.ACTION_SIREN_ACTIVE)
                .putExtra(ControllerSirenForegroundService.EXTRA_DEVICE_ID, deviceId)
                .putExtra(ControllerSirenForegroundService.EXTRA_DEVICE_NAME, deviceName)
        runCatching {
            if (ControllerSirenForegroundService.isRunning) {
                context.startService(intent)
            } else {
                context.startForegroundService(intent)
            }
        }.onFailure { err ->
            logger.log(Level.WARNING, "siren_fgs_start_failed device=$deviceId reason=${err.javaClass.simpleName}:${err.message}")
        }
    }

    private fun notifyServiceSirenStopped() {
        if (!ControllerSirenForegroundService.isRunning) return
        val intent =
            Intent(context, ControllerSirenForegroundService::class.java)
                .setAction(ControllerSirenForegroundService.ACTION_SIREN_STOPPED)
        runCatching {
            context.startService(intent)
        }.onFailure { err ->
            logger.log(Level.WARNING, "siren_fgs_stop_notify_failed reason=${err.message}")
        }
    }

    private fun cleanupLocked(reason: String) {
        hardCapRunnable?.let(mainHandler::removeCallbacks)
        hardCapRunnable = null

        mediaPlayer?.let { player ->
            runCatching {
                if (player.isPlaying) {
                    player.stop()
                }
            }.onFailure { err ->
                logger.log(Level.WARNING, "siren_stop_error reason=$reason err=${err.message}")
            }
            runCatching { player.release() }
                .onFailure { err ->
                    logger.log(Level.WARNING, "siren_release_error reason=$reason err=${err.message}")
                }
        }
        mediaPlayer = null

        focusRequest?.let { req ->
            runCatching { audioManager.abandonAudioFocusRequest(req) }
                .onFailure { err ->
                    logger.log(Level.WARNING, "siren_abandon_focus_error reason=$reason err=${err.message}")
                }
        }
        focusRequest = null

        currentDeviceId = null
        currentDeviceName = null
        restoreSavedVolumeIfPending(reason)
    }

    private fun restoreSavedVolumeIfPending(reason: String) {
        if (!prefs.getBoolean(KEY_VOLUME_SAVED, false)) return
        val prevVol = prefs.getInt(KEY_PREV_VOLUME, -1)
        val maxVol = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
        if (prevVol in 0..maxVol) {
            runCatching {
                audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, prevVol, 0)
                logger.info("siren_volume_restored prev_vol=$prevVol reason=$reason")
            }.onFailure { err ->
                logger.log(
                    Level.WARNING,
                    "siren_volume_restore_failed prev_vol=$prevVol reason=$reason err=${err.message}",
                )
            }
        }
        clearSavedVolumeFlag()
    }

    private fun clearSavedVolumeFlag() {
        prefs.edit()
            .putBoolean(KEY_VOLUME_SAVED, false)
            .remove(KEY_PREV_VOLUME)
            .commit()
    }

    companion object {
        private const val PREFS_NAME = "trace_siren_volume_state"
        private const val KEY_VOLUME_SAVED = "volume_saved"
        private const val KEY_PREV_VOLUME = "prev_music_volume"
        private const val MIN_CAP_MS = 500L
    }
}
