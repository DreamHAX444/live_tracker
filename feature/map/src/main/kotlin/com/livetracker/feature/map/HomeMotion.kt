package com.livetracker.feature.map

import android.content.Context
import android.database.ContentObserver
import android.graphics.Path
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.animation.PathInterpolator
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.Easing
import androidx.compose.animation.core.SpringSpec
import androidx.compose.animation.core.TweenSpec
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext

/**
 * Shared Material 3 + M3 Expressive motion tokens for the Trace Controller home screen.
 * One shared language across every transition, press, drag, morph, and dialog.
 */
internal object HomeMotion {
    // M3 Easing tokens (m3.material.io — Easing and duration)
    val EmphasizedDecelerate: Easing = CubicBezierEasing(0.05f, 0.7f, 0.1f, 1.0f)
    val EmphasizedAccelerate: Easing = CubicBezierEasing(0.3f, 0.0f, 0.8f, 0.15f)
    val Standard: Easing = CubicBezierEasing(0.2f, 0.0f, 0.0f, 1.0f)
    val StandardDecelerate: Easing = CubicBezierEasing(0.0f, 0.0f, 0.0f, 1.0f)
    val StandardAccelerate: Easing = CubicBezierEasing(0.3f, 0.0f, 1.0f, 1.0f)

    /**
     * Exact two-segment Material 3 Emphasized path via platform PathInterpolator (never single-bezier approximated).
     */
    val Emphasized: Easing =
        run {
            val path =
                Path().apply {
                    moveTo(0f, 0f)
                    cubicTo(0.05f, 0f, 0.133333f, 0.06f, 0.166666f, 0.4f)
                    cubicTo(0.208333f, 0.82f, 0.25f, 1f, 1f, 1f)
                }
            val interpolator = PathInterpolator(path)
            Easing { fraction -> interpolator.getInterpolation(fraction) }
        }

    // M3 Duration tokens (ms)
    const val DUR_SHORT_1: Int = 50
    const val DUR_SHORT_2: Int = 100
    const val DUR_SHORT_3: Int = 150
    const val DUR_SHORT_4: Int = 200
    const val DUR_MEDIUM_1: Int = 250
    const val DUR_MEDIUM_2: Int = 300
    const val DUR_MEDIUM_3: Int = 350
    const val DUR_MEDIUM_4: Int = 400
    const val DUR_LONG_1: Int = 450
    const val DUR_LONG_2: Int = 500
    const val DUR_LONG_3: Int = 550
    const val DUR_LONG_4: Int = 600

    // Named semantic durations
    const val DUR_EMPHASIZED: Int = DUR_LONG_2
    const val DUR_EMPHASIZED_DECEL: Int = DUR_MEDIUM_4
    const val DUR_EMPHASIZED_ACCEL: Int = DUR_SHORT_4
    const val DUR_STANDARD: Int = DUR_MEDIUM_2
    const val DUR_STANDARD_DECEL: Int = DUR_MEDIUM_1
    const val DUR_STANDARD_ACCEL: Int = DUR_SHORT_4

    // Live-dot pulse cycle (the ONLY infinite animation on this screen)
    const val DUR_LIVE_DOT_PULSE: Int = 1_600

    // Map animation durations (bounded <= 800ms except marker glide ~900ms)
    const val DUR_MARKER_GLIDE_MS: Long = 900L
    const val DUR_CAMERA_FOLLOW_MS: Int = 600
    const val DUR_CAMERA_FLY_MIN_MS: Int = 600
    const val DUR_CAMERA_FLY_MAX_MS: Int = 800
    const val DUR_CAMERA_ZOOM_MS: Int = 300

    // Reduced-motion crossfade ceiling (<= 100ms)
    const val DUR_REDUCED_CROSSFADE: Int = 80

    // M3 Expressive spring physics for interactive component states
    val PressSpring: SpringSpec<Float> = spring(stiffness = 600f, dampingRatio = 0.72f)
    val MorphSpring: SpringSpec<Float> = spring(stiffness = 400f, dampingRatio = 0.78f)
    val SheetSpatialSpring: SpringSpec<Float> = spring(stiffness = 380f, dampingRatio = 0.78f)
    val SheetDismissSpring: SpringSpec<Float> = spring(stiffness = 520f, dampingRatio = 1.0f)
    val SheetEffectsSpring: SpringSpec<Float> = spring(stiffness = 380f, dampingRatio = 1.0f)

    fun enterTween(
        durationMs: Int = DUR_EMPHASIZED_DECEL,
        reducedMotion: Boolean = false,
        delayMs: Int = 0,
    ): TweenSpec<Float> =
        if (reducedMotion) {
            tween(durationMillis = DUR_REDUCED_CROSSFADE, easing = StandardDecelerate)
        } else {
            tween(durationMillis = durationMs, delayMillis = delayMs, easing = EmphasizedDecelerate)
        }

    fun exitTween(
        durationMs: Int = DUR_EMPHASIZED_ACCEL,
        reducedMotion: Boolean = false,
    ): TweenSpec<Float> =
        if (reducedMotion) {
            tween(durationMillis = DUR_REDUCED_CROSSFADE, easing = StandardAccelerate)
        } else {
            tween(durationMillis = durationMs, easing = EmphasizedAccelerate)
        }

    fun standardTween(
        durationMs: Int = DUR_STANDARD,
        reducedMotion: Boolean = false,
        delayMs: Int = 0,
    ): TweenSpec<Float> =
        if (reducedMotion) {
            tween(durationMillis = DUR_REDUCED_CROSSFADE, easing = Standard)
        } else {
            tween(durationMillis = durationMs, delayMillis = delayMs, easing = Standard)
        }

    fun standardDecelTween(
        durationMs: Int = DUR_STANDARD_DECEL,
        reducedMotion: Boolean = false,
        delayMs: Int = 0,
    ): TweenSpec<Float> =
        if (reducedMotion) {
            tween(durationMillis = DUR_REDUCED_CROSSFADE, easing = StandardDecelerate)
        } else {
            tween(durationMillis = durationMs, delayMillis = delayMs, easing = StandardDecelerate)
        }

    fun <T> morphOrSnap(
        reducedMotion: Boolean,
        spec: SpringSpec<T>,
    ): androidx.compose.animation.core.FiniteAnimationSpec<T> = if (reducedMotion) snap() else spec
}

@Immutable
internal data class MotionPrefs(
    val reducedMotion: Boolean = false,
)

internal val LocalMotionPrefs = staticCompositionLocalOf { MotionPrefs() }

/**
 * Observes Android's system animator duration scale so reduced motion updates live.
 */
@Composable
internal fun rememberReducedMotionState(): State<Boolean> {
    val context = LocalContext.current
    val state = remember { mutableStateOf(isReducedMotionEnabled(context)) }
    DisposableEffect(context) {
        val resolver = context.contentResolver
        val uri = Settings.Global.getUriFor(Settings.Global.ANIMATOR_DURATION_SCALE)
        val observer =
            object : ContentObserver(Handler(Looper.getMainLooper())) {
                override fun onChange(selfChange: Boolean) {
                    state.value = isReducedMotionEnabled(context)
                }
            }
        runCatching { resolver.registerContentObserver(uri, false, observer) }
        onDispose { runCatching { resolver.unregisterContentObserver(observer) } }
    }
    return state
}

private fun isReducedMotionEnabled(context: Context): Boolean =
    runCatching {
        Settings.Global.getFloat(
            context.contentResolver,
            Settings.Global.ANIMATOR_DURATION_SCALE,
            1f,
        ) <= 0f
    }.getOrDefault(false)

/**
 * Tactile transform-only press scale using M3 Expressive spring physics (zero layout churn).
 */
internal fun Modifier.homePressScale(
    interactionSource: InteractionSource,
    pressedScale: Float = 0.94f,
    enabled: Boolean = true,
): Modifier =
    composed {
        val reducedMotion = LocalMotionPrefs.current.reducedMotion
        val isPressed by interactionSource.collectIsPressedAsState()
        val target = if (enabled && isPressed && !reducedMotion) pressedScale else 1f
        val scale by animateFloatAsState(
            targetValue = target,
            animationSpec = HomeMotion.morphOrSnap(reducedMotion, HomeMotion.PressSpring),
            label = "home_press_scale",
        )
        graphicsLayer {
            scaleX = scale
            scaleY = scale
        }
    }
