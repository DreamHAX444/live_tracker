package com.livetracker.core.designsystem.theme

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

/**
 * Frozen Okabe-Ito colourblind-safe tokens, geometry, and WCAG 2.1 contrast helpers.
 * Never hardcode health colors in feature modules — import from [TraceTokens].
 */
object TraceTokens {
    // Frozen Okabe-Ito hex constants (plan §1 3e + Q2 + Gemini §5)
    const val HEX_ONLINE_LIVE: Long = 0xFF009E73
    const val HEX_SYNCING: Long = 0xFF56B4E9
    const val HEX_IDLE_HEALTHY: Long = 0xFF0072B2
    const val HEX_DEGRADED: Long = 0xFFE69F00
    const val HEX_OFFLINE_UNKNOWN: Long = 0xFFD55E00

    // Surface and stroke constants
    const val HEX_SURFACE_LIGHT: Long = 0xFFFFFFFF
    const val HEX_SURFACE_LIGHT_VARIANT: Long = 0xFFF8FAFC
    const val HEX_SURFACE_DARK: Long = 0xFF1C1B1F
    const val HEX_SURFACE_DARK_MAP: Long = 0xFF0B1117
    const val HEX_IDLE_HEALTHY_STROKE_LIGHT: Long = 0xFFF0F4F8

    // Semantic Compose colors
    val OnlineLive: Color = Color(HEX_ONLINE_LIVE)
    val Syncing: Color = Color(HEX_SYNCING)
    val IdleHealthy: Color = Color(HEX_IDLE_HEALTHY)
    val Degraded: Color = Color(HEX_DEGRADED)
    val OfflineUnknown: Color = Color(HEX_OFFLINE_UNKNOWN)

    // Light/surface stroke for #0072B2 IDLE_HEALTHY on dark surfaces / dark map tiles
    val IdleHealthyStrokeLight: Color = Color(HEX_IDLE_HEALTHY_STROKE_LIGHT)
    val DarkSurfaceStroke: Color = Color(HEX_SURFACE_DARK)

    // Neutral surfaces
    val SurfaceLight: Color = Color(HEX_SURFACE_LIGHT)
    val SurfaceLightVariant: Color = Color(HEX_SURFACE_LIGHT_VARIANT)
    val SurfaceDark: Color = Color(HEX_SURFACE_DARK)
    val SurfaceDarkMap: Color = Color(HEX_SURFACE_DARK_MAP)

    // Touch targets (WCAG / Material 3 minimum)
    val MinTouchTarget: Dp = 48.dp

    // Strokes and sizing
    val IdleHealthyStrokeWidth: Dp = 1.5.dp
    val StateDotSize: Dp = 14.dp
    val StateDotStrokeWidth: Dp = 1.5.dp

    // Spacing scale
    val SpaceXs: Dp = 4.dp
    val SpaceSm: Dp = 8.dp
    val SpaceMd: Dp = 12.dp
    val SpaceLg: Dp = 16.dp
    val SpaceXl: Dp = 24.dp

    // Corner radii
    val RadiusSm: Dp = 6.dp
    val RadiusMd: Dp = 12.dp
    val RadiusLg: Dp = 16.dp
    val RadiusPill: Dp = 999.dp

    // D4 timing thresholds (ms)
    const val D4_SYNCING_MS: Long = 1_500L
    const val D4_SLOW_MS: Long = 5_000L
    const val D4_STILL_CONNECTING_MS: Long = 12_000L
    const val D4_RESUME_GRACE_MS: Long = 5_000L

    // WCAG 2.1 sRGB luminance / contrast constants
    private const val CHANNEL_MAX = 255.0
    private const val SRGB_RED_WEIGHT = 0.2126
    private const val SRGB_GREEN_WEIGHT = 0.7152
    private const val SRGB_BLUE_WEIGHT = 0.0722
    private const val SRGB_LINEAR_THRESHOLD = 0.03928
    private const val SRGB_LINEAR_DIVISOR = 12.92
    private const val SRGB_GAMMA_OFFSET = 0.055
    private const val SRGB_GAMMA_DIVISOR = 1.055
    private const val SRGB_GAMMA_EXPONENT = 2.4
    private const val WCAG_LUMINANCE_OFFSET = 0.05

    /**
     * WCAG 2.1 relative luminance for an ARGB hex color (0xAARRGGBB).
     */
    fun relativeLuminance(argb: Long): Double {
        val r = linearize(((argb shr 16) and 0xFF) / CHANNEL_MAX)
        val g = linearize(((argb shr 8) and 0xFF) / CHANNEL_MAX)
        val b = linearize((argb and 0xFF) / CHANNEL_MAX)
        return SRGB_RED_WEIGHT * r + SRGB_GREEN_WEIGHT * g + SRGB_BLUE_WEIGHT * b
    }

    /**
     * WCAG 2.1 contrast ratio between two ARGB hex colors (returns 1.0..21.0).
     */
    fun contrastRatio(
        foregroundArgb: Long,
        backgroundArgb: Long,
    ): Double {
        val l1 = relativeLuminance(foregroundArgb)
        val l2 = relativeLuminance(backgroundArgb)
        val lighter = max(l1, l2)
        val darker = min(l1, l2)
        return (lighter + WCAG_LUMINANCE_OFFSET) / (darker + WCAG_LUMINANCE_OFFSET)
    }

    private fun linearize(channel: Double): Double =
        if (channel <= SRGB_LINEAR_THRESHOLD) {
            channel / SRGB_LINEAR_DIVISOR
        } else {
            ((channel + SRGB_GAMMA_OFFSET) / SRGB_GAMMA_DIVISOR).pow(SRGB_GAMMA_EXPONENT)
        }
}
