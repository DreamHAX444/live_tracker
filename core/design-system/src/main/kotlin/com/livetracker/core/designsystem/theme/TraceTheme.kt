@file:Suppress("MatchingDeclarationName")

package com.livetracker.core.designsystem.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color

@Immutable
data class TraceExtendedColors(
    val onlineLive: Color,
    val syncing: Color,
    val idleHealthy: Color,
    val idleHealthyStroke: Color,
    val degraded: Color,
    val offlineUnknown: Color,
    val isDark: Boolean,
)

private val LightExtendedColors =
    TraceExtendedColors(
        onlineLive = TraceTokens.OnlineLive,
        syncing = TraceTokens.Syncing,
        idleHealthy = TraceTokens.IdleHealthy,
        idleHealthyStroke = TraceTokens.SurfaceLight,
        degraded = TraceTokens.Degraded,
        offlineUnknown = TraceTokens.OfflineUnknown,
        isDark = false,
    )

private val DarkExtendedColors =
    TraceExtendedColors(
        onlineLive = TraceTokens.OnlineLive,
        syncing = TraceTokens.Syncing,
        idleHealthy = TraceTokens.IdleHealthy,
        idleHealthyStroke = TraceTokens.IdleHealthyStrokeLight,
        degraded = TraceTokens.Degraded,
        offlineUnknown = TraceTokens.OfflineUnknown,
        isDark = true,
    )

private val TraceLightColorScheme =
    lightColorScheme(
        primary = TraceTokens.IdleHealthy,
        secondary = TraceTokens.Syncing,
        tertiary = TraceTokens.OnlineLive,
        error = TraceTokens.OfflineUnknown,
        background = TraceTokens.SurfaceLight,
        surface = TraceTokens.SurfaceLight,
        surfaceVariant = TraceTokens.SurfaceLightVariant,
        onPrimary = Color.White,
        onSecondary = TraceTokens.SurfaceDark,
        onBackground = TraceTokens.SurfaceDark,
        onSurface = TraceTokens.SurfaceDark,
    )

private val TraceDarkColorScheme =
    darkColorScheme(
        primary = TraceTokens.Syncing,
        secondary = TraceTokens.IdleHealthy,
        tertiary = TraceTokens.OnlineLive,
        error = TraceTokens.OfflineUnknown,
        background = TraceTokens.SurfaceDarkMap,
        surface = TraceTokens.SurfaceDark,
        surfaceVariant = TraceTokens.SurfaceDarkMap,
        onPrimary = TraceTokens.SurfaceDark,
        onSecondary = TraceTokens.IdleHealthyStrokeLight,
        onBackground = TraceTokens.IdleHealthyStrokeLight,
        onSurface = TraceTokens.IdleHealthyStrokeLight,
    )

val LocalTraceColors = staticCompositionLocalOf { LightExtendedColors }

@Suppress("FunctionNaming")
@Composable
fun TraceTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit,
) {
    val colorScheme = if (darkTheme) TraceDarkColorScheme else TraceLightColorScheme
    val extendedColors = if (darkTheme) DarkExtendedColors else LightExtendedColors
    CompositionLocalProvider(LocalTraceColors provides extendedColors) {
        MaterialTheme(
            colorScheme = colorScheme,
            content = content,
        )
    }
}
