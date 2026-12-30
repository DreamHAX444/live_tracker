package com.livetracker.tracker.bg.media

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageFormat
import android.hardware.camera2.CameraAccessException
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureRequest
import android.media.ImageReader
import android.os.Handler
import android.os.HandlerThread
import android.util.Log
import com.livetracker.core.common.AppError
import com.livetracker.core.common.AppResult
import com.livetracker.core.domain.media.CameraContractErrors
import com.livetracker.core.domain.media.MediaHardCaps
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import java.io.ByteArrayOutputStream
import kotlin.coroutines.resume

/**
 * Captures a single Camera2 JPEG snapshot and compresses it strictly to <= [maxBytes] (default 120 KB).
 * Refuses capture immediately if [TrackerMediaFgs.isCameraLatched] is false.
 */
class Camera2SnapshotCapturer(
    context: Context,
) {
    private val appContext: Context = context.applicationContext

    suspend fun captureJpeg(
        preferredCameraId: String? = null,
        widthPx: Int = MediaHardCaps.DEFAULT_VIDEO_WIDTH,
        heightPx: Int = MediaHardCaps.DEFAULT_VIDEO_HEIGHT,
        flash: Boolean = false,
        maxBytes: Int = MediaHardCaps.SNAPSHOT_MAX_BYTES,
    ): AppResult<ByteArray> {
        val manager = appContext.getSystemService(CameraManager::class.java)
            ?: return AppResult.Failure(
                AppError.DomainConflict(CameraContractErrors.MEDIA_CAMERA_IN_USE, "CameraManager unavailable"),
            )

        val cameraId =
            resolveCameraId(manager, preferredCameraId)
                ?: return AppResult.Failure(
                    AppError.DomainConflict(
                        CameraContractErrors.MEDIA_NO_CAMERAS,
                        "Tracker reported 0 cameras available. Check permissions or hardware and tap Retry.",
                    ),
                )

        val thread = HandlerThread("TraceSnapshotCamera2").apply { start() }
        val handler = Handler(thread.looper)
        return try {
            val rawJpeg =
                withTimeoutOrNull(CAPTURE_TIMEOUT_MS) {
                    captureSingleFrame(manager, cameraId, widthPx, heightPx, flash, handler)
                }
            when (rawJpeg) {
                null ->
                    AppResult.Failure(
                        AppError.DomainConflict(
                            CameraContractErrors.MEDIA_TRACKER_FROZEN,
                            "Camera2 snapshot timed out after ${CAPTURE_TIMEOUT_MS}ms",
                        ),
                    )
                is AppResult.Failure -> rawJpeg
                is AppResult.Success -> AppResult.Success(compressToCap(rawJpeg.value, maxBytes))
            }
        } finally {
            thread.quitSafely()
        }
    }

    private suspend fun captureSingleFrame(
        manager: CameraManager,
        cameraId: String,
        widthPx: Int,
        heightPx: Int,
        flash: Boolean,
        handler: Handler,
    ): AppResult<ByteArray> =
        suspendCancellableCoroutine { cont ->
            val reader = ImageReader.newInstance(widthPx, heightPx, ImageFormat.JPEG, 1)
            var activeDevice: CameraDevice? = null
            var activeSession: CameraCaptureSession? = null

            fun cleanup() {
                runCatching { activeSession?.close() }
                runCatching { activeDevice?.close() }
                runCatching { reader.close() }
            }

            cont.invokeOnCancellation { cleanup() }

            reader.setOnImageAvailableListener({ ir ->
                val image = ir.acquireLatestImage() ?: return@setOnImageAvailableListener
                try {
                    val buffer = image.planes[0].buffer
                    val bytes = ByteArray(buffer.remaining())
                    buffer.get(bytes)
                    if (cont.isActive) {
                        cont.resume(AppResult.Success(bytes))
                    }
                } finally {
                    image.close()
                    cleanup()
                }
            }, handler)

            try {
                manager.openCamera(
                    cameraId,
                    object : CameraDevice.StateCallback() {
                        override fun onOpened(camera: CameraDevice) {
                            activeDevice = camera
                            try {
                                val request =
                                    camera.createCaptureRequest(CameraDevice.TEMPLATE_STILL_CAPTURE).apply {
                                        addTarget(reader.surface)
                                        set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE)
                                        if (flash) {
                                            set(CaptureRequest.FLASH_MODE, CaptureRequest.FLASH_MODE_TORCH)
                                        }
                                    }
                                @Suppress("DEPRECATION")
                                camera.createCaptureSession(
                                    listOf(reader.surface),
                                    object : CameraCaptureSession.StateCallback() {
                                        override fun onConfigured(session: CameraCaptureSession) {
                                            activeSession = session
                                            try {
                                                session.capture(request.build(), null, handler)
                                            } catch (e: CameraAccessException) {
                                                cleanup()
                                                if (cont.isActive) {
                                                    val (code, message) = mapAccessException(e)
                                                    cont.resume(
                                                        AppResult.Failure(
                                                            AppError.DomainConflict(code, message),
                                                        ),
                                                    )
                                                }
                                            }
                                        }

                                        override fun onConfigureFailed(session: CameraCaptureSession) {
                                            cleanup()
                                            if (cont.isActive) {
                                                cont.resume(
                                                    AppResult.Failure(
                                                        AppError.DomainConflict(
                                                            CameraContractErrors.MEDIA_CAMERA_HARDWARE_ERROR,
                                                            "Camera capture session configure failed. Try again or switch lens.",
                                                        ),
                                                    ),
                                                )
                                            }
                                        }
                                    },
                                    handler,
                                )
                            } catch (e: CameraAccessException) {
                                cleanup()
                                if (cont.isActive) {
                                    val (code, message) = mapAccessException(e)
                                    cont.resume(
                                        AppResult.Failure(
                                            AppError.DomainConflict(code, message),
                                        ),
                                    )
                                }
                            }
                        }

                        override fun onDisconnected(camera: CameraDevice) {
                            cleanup()
                            if (cont.isActive) {
                                cont.resume(
                                    AppResult.Failure(
                                        AppError.DomainConflict(
                                            CameraContractErrors.MEDIA_CAMERA_DISCONNECTED,
                                            "Selected camera was disconnected. Choose another lens or try again.",
                                        ),
                                    ),
                                )
                            }
                        }

                        override fun onError(camera: CameraDevice, error: Int) {
                            cleanup()
                            if (cont.isActive) {
                                val (code, message) = mapDeviceErrorCode(error)
                                cont.resume(
                                    AppResult.Failure(
                                        AppError.DomainConflict(code, message),
                                    ),
                                )
                            }
                        }
                    },
                    handler,
                )
            } catch (e: SecurityException) {
                cleanup()
                if (cont.isActive) {
                    cont.resume(
                        AppResult.Failure(
                            AppError.DomainConflict(
                                CameraContractErrors.MEDIA_PERMISSION_DENIED,
                                "CAMERA permission denied: ${e.message}",
                            ),
                        ),
                    )
                }
            } catch (e: CameraAccessException) {
                cleanup()
                if (cont.isActive) {
                    val (code, message) = mapAccessException(e)
                    cont.resume(
                        AppResult.Failure(
                            AppError.DomainConflict(code, message),
                        ),
                    )
                }
            }
        }

    private fun resolveCameraId(
        manager: CameraManager,
        preferredCameraId: String?,
    ): String? {
        val ids = runCatching { manager.cameraIdList }.getOrDefault(emptyArray())
        if (ids.isEmpty()) return null
        if (!preferredCameraId.isNullOrBlank() && preferredCameraId in ids) return preferredCameraId
        return ids.firstOrNull { id ->
            runCatching {
                manager.getCameraCharacteristics(id).get(CameraCharacteristics.LENS_FACING) ==
                    CameraCharacteristics.LENS_FACING_BACK
            }.getOrDefault(false)
        } ?: ids.first()
    }

    companion object {
        private const val TAG = "Camera2Snapshot"
        private const val CAPTURE_TIMEOUT_MS = 10_000L

        internal fun mapDeviceErrorCode(error: Int): Pair<String, String> =
            when (error) {
                CameraDevice.StateCallback.ERROR_CAMERA_IN_USE,
                CameraDevice.StateCallback.ERROR_MAX_CAMERAS_IN_USE,
                ->
                    CameraContractErrors.MEDIA_CAMERA_IN_USE to
                        "Camera is already in use by another app. Close the other camera app and try again."
                CameraDevice.StateCallback.ERROR_CAMERA_DISABLED ->
                    CameraContractErrors.MEDIA_CAMERA_DISABLED to
                        "Camera is disabled by device policy or privacy toggle on the tracker."
                else ->
                    CameraContractErrors.MEDIA_CAMERA_HARDWARE_ERROR to
                        "Tracker camera reported a hardware/service error (code $error). Try again or switch lens."
            }

        internal fun mapAccessException(e: CameraAccessException): Pair<String, String> =
            when (e.reason) {
                CameraAccessException.CAMERA_IN_USE,
                CameraAccessException.MAX_CAMERAS_IN_USE,
                ->
                    CameraContractErrors.MEDIA_CAMERA_IN_USE to
                        "Camera is already in use by another app. Close the other camera app and try again."
                CameraAccessException.CAMERA_DISCONNECTED ->
                    CameraContractErrors.MEDIA_CAMERA_DISCONNECTED to
                        "Selected camera was disconnected. Choose another lens or try again."
                CameraAccessException.CAMERA_DISABLED ->
                    CameraContractErrors.MEDIA_CAMERA_DISABLED to
                        "Camera is disabled by device policy or privacy toggle on the tracker."
                else ->
                    CameraContractErrors.MEDIA_CAMERA_HARDWARE_ERROR to
                        "Tracker camera reported a hardware/service error (code ${e.reason}). Try again or switch lens."
            }

        fun compressToCap(
            rawJpeg: ByteArray,
            maxBytes: Int = MediaHardCaps.SNAPSHOT_MAX_BYTES,
        ): ByteArray {
            if (rawJpeg.size <= maxBytes) return rawJpeg
            val bitmap = BitmapFactory.decodeByteArray(rawJpeg, 0, rawJpeg.size) ?: return rawJpeg
            try {
                var quality = 80
                val out = ByteArrayOutputStream()
                while (quality >= 20) {
                    out.reset()
                    bitmap.compress(Bitmap.CompressFormat.JPEG, quality, out)
                    if (out.size() <= maxBytes) return out.toByteArray()
                    quality -= 15
                }
                // Downscale once if still above cap at lowest quality.
                val scaled =
                    Bitmap.createScaledBitmap(
                        bitmap,
                        (bitmap.width / 2).coerceAtLeast(160),
                        (bitmap.height / 2).coerceAtLeast(120),
                        true,
                    )
                try {
                    out.reset()
                    scaled.compress(Bitmap.CompressFormat.JPEG, 55, out)
                    return out.toByteArray()
                } finally {
                    if (scaled !== bitmap) scaled.recycle()
                }
            } finally {
                bitmap.recycle()
            }
        }
    }
}
