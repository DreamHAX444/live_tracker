package com.livetracker.core.designsystem.theme

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * Controller-only local theme choice (persisted in Tink-encrypted DataStore, never synced).
 * Read and applied before the first frame so there is zero startup theme flash.
 *
 * Hoisted from `:feature:map` to `:core:design-system` so Sign-in, PIN, Loading, Map,
 * Profile, and Updates all share this single canonical token source with zero forks.
 */
enum class AppThemeMode(
    val displayName: String,
    val subtitle: String,
) {
    DARK(
        displayName = "Dark",
        subtitle = "Approved professional charcoal theme",
    ),
    LIGHT(
        displayName = "Light",
        subtitle = "Crisp white surfaces with high-contrast text",
    ),
    PITCH_BLACK(
        displayName = "Pitch Black",
        subtitle = "Pure #000000 OLED surfaces with hairline borders",
    ),
}

/**
 * Single source of truth for ALL controller surfaces (Sign-in, PIN, Loading, Map,
 * User Settings / Profile / Theme / Updates / Users). Zero hard-coded colors anywhere else.
 */
@Immutable
data class TraceSettingsColors(
    val background: Color,
    val surface: Color,
    val surfaceTranslucent: Color,
    val surfaceElevated: Color,
    val surfaceSelectedRow: Color,
    val surfaceFlashRow: Color,
    val hairlineBorder: Color,
    val divider: Color,
    val outlineNeutral: Color,
    val outlineIcon: Color,
    val textPrimary: Color,
    val textSecondary: Color,
    val textTertiary: Color,
    val accent: Color,
    val onAccent: Color,
    val statusPositive: Color,
    val statusWarning: Color,
    val statusMuted: Color,
    val destructive: Color,
    val destructiveTint: Color,
    val destructiveCircleBg: Color,
    val buttonDisabledBg: Color,
    val buttonDisabledText: Color,
    val ripple: Color,
    val scrim: Color,
    val sessionVideoBackground: Color,
    val overlayIconButtonBackground: Color,
    val overlayIconButtonContent: Color,
    val applyingStateText: Color,
    val appliedStateText: Color,
    val spamGuardDisabledBackground: Color,
    val isDark: Boolean,
    val isPitchBlack: Boolean,
)

private val DarkSettingsColors =
    TraceSettingsColors(
        background = Color(0xFF14181F),
        surface = Color(0xFF1E1E22),
        surfaceTranslucent = Color(0xF01E1E22),
        surfaceElevated = Color(0xFF26262B),
        surfaceSelectedRow = Color(0x18FFFFFF),
        surfaceFlashRow = Color(0x2EFFFFFF),
        hairlineBorder = Color(0x1FFFFFFF),
        divider = Color(0x16FFFFFF),
        outlineNeutral = Color(0xFF6B7280),
        outlineIcon = Color(0xFF4B5563),
        textPrimary = Color(0xFFFFFFFF),
        textSecondary = Color(0xFF9AA0A6),
        textTertiary = Color(0xFF7B8189),
        accent = Color(0xFF5B7A99),
        onAccent = Color(0xFFFFFFFF),
        statusPositive = Color(0xFF43A673),
        statusWarning = Color(0xFFE08A3C),
        statusMuted = Color(0xFF6B7280),
        destructive = Color(0xFFD9534F),
        destructiveTint = Color(0x26D9534F),
        destructiveCircleBg = Color(0x33D9534F),
        buttonDisabledBg = Color(0xFF2B2B31),
        buttonDisabledText = Color(0xFF6B7280),
        ripple = Color(0x26FFFFFF),
        scrim = Color(0x66000000),
        sessionVideoBackground = Color(0xFF0B0D12),
        overlayIconButtonBackground = Color(0x9914181F),
        overlayIconButtonContent = Color(0xFFFFFFFF),
        applyingStateText = Color(0xFFE08A3C),
        appliedStateText = Color(0xFF43A673),
        spamGuardDisabledBackground = Color(0xFF23262C),
        isDark = true,
        isPitchBlack = false,
    )

private val LightSettingsColors =
    TraceSettingsColors(
        background = Color(0xFFF6F7F9),
        surface = Color(0xFFFFFFFF),
        surfaceTranslucent = Color(0xF2FFFFFF),
        surfaceElevated = Color(0xFFF0F2F5),
        surfaceSelectedRow = Color(0x12000000),
        surfaceFlashRow = Color(0x1F000000),
        hairlineBorder = Color(0x1F000000),
        divider = Color(0x14000000),
        outlineNeutral = Color(0xFF9CA3AF),
        outlineIcon = Color(0xFFD1D5DB),
        textPrimary = Color(0xFF111318),
        textSecondary = Color(0xFF525866),
        textTertiary = Color(0xFF707784),
        accent = Color(0xFF3E5E7C),
        onAccent = Color(0xFFFFFFFF),
        statusPositive = Color(0xFF2A7D54),
        statusWarning = Color(0xFFB5661C),
        statusMuted = Color(0xFF6B7280),
        destructive = Color(0xFFC0392B),
        destructiveTint = Color(0x1AC0392B),
        destructiveCircleBg = Color(0x22C0392B),
        buttonDisabledBg = Color(0xFFE5E7EB),
        buttonDisabledText = Color(0xFF8A919E),
        ripple = Color(0x1A000000),
        scrim = Color(0x52000000),
        sessionVideoBackground = Color(0xFF0F1218),
        overlayIconButtonBackground = Color(0xB3111318),
        overlayIconButtonContent = Color(0xFFFFFFFF),
        applyingStateText = Color(0xFFB5661C),
        appliedStateText = Color(0xFF2A7D54),
        spamGuardDisabledBackground = Color(0xFFE2E5EB),
        isDark = false,
        isPitchBlack = false,
    )

private val PitchBlackSettingsColors =
    TraceSettingsColors(
        background = Color(0xFF000000),
        surface = Color(0xFF000000),
        surfaceTranslucent = Color(0xF2000000),
        surfaceElevated = Color(0xFF000000),
        surfaceSelectedRow = Color(0x1AFFFFFF),
        surfaceFlashRow = Color(0x33FFFFFF),
        hairlineBorder = Color(0x33FFFFFF),
        divider = Color(0x24FFFFFF),
        outlineNeutral = Color(0xFF666666),
        outlineIcon = Color(0xFF3A3A3A),
        textPrimary = Color(0xFFFFFFFF),
        textSecondary = Color(0xFFA0A6AD),
        textTertiary = Color(0xFF7A8088),
        accent = Color(0xFF5B7A99),
        onAccent = Color(0xFFFFFFFF),
        statusPositive = Color(0xFF43A673),
        statusWarning = Color(0xFFE08A3C),
        statusMuted = Color(0xFF6B7280),
        destructive = Color(0xFFD9534F),
        destructiveTint = Color(0x26D9534F),
        destructiveCircleBg = Color(0x33D9534F),
        buttonDisabledBg = Color(0xFF141414),
        buttonDisabledText = Color(0xFF666666),
        ripple = Color(0x33FFFFFF),
        scrim = Color(0x99000000),
        sessionVideoBackground = Color(0xFF000000),
        overlayIconButtonBackground = Color(0xB3000000),
        overlayIconButtonContent = Color(0xFFFFFFFF),
        applyingStateText = Color(0xFFE08A3C),
        appliedStateText = Color(0xFF43A673),
        spamGuardDisabledBackground = Color(0xFF141414),
        isDark = true,
        isPitchBlack = true,
    )

object SettingsTokens {
    val SpaceXs: Dp = 4.dp
    val SpaceSm: Dp = 8.dp
    val SpaceMd: Dp = 12.dp
    val SpaceLg: Dp = 16.dp
    val SpaceXl: Dp = 20.dp
    val Space2xl: Dp = 24.dp

    val RadiusSm: Dp = 10.dp
    val RadiusMd: Dp = 12.dp
    val RadiusLg: Dp = 16.dp
    val RadiusXl: Dp = 24.dp
    val RadiusPill: Dp = 999.dp

    val RowMinHeight: Dp = 52.dp
    val MinTouchTarget: Dp = 48.dp
    val AvatarSmall: Dp = 36.dp
    val AvatarLarge: Dp = 64.dp
    val HairlineWidth: Dp = 1.dp

    val TitleLarge: TextStyle = TextStyle(fontSize = 22.sp, fontWeight = FontWeight.Bold)
    val TitleMedium: TextStyle = TextStyle(fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
    val TitleSmall: TextStyle = TextStyle(fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
    val BodyMedium: TextStyle = TextStyle(fontSize = 14.sp, fontWeight = FontWeight.Normal)
    val BodySmall: TextStyle = TextStyle(fontSize = 12.sp, fontWeight = FontWeight.Normal)
    val LabelSmall: TextStyle = TextStyle(fontSize = 11.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 0.8.sp)

    fun colorsFor(mode: AppThemeMode): TraceSettingsColors =
        when (mode) {
            AppThemeMode.DARK -> DarkSettingsColors
            AppThemeMode.LIGHT -> LightSettingsColors
            AppThemeMode.PITCH_BLACK -> PitchBlackSettingsColors
        }
}

val LocalSettingsColors = staticCompositionLocalOf { DarkSettingsColors }
val LocalAppThemeMode = staticCompositionLocalOf { AppThemeMode.DARK }

@Suppress("FunctionNaming")
@Composable
fun ProvideSettingsTheme(
    themeMode: AppThemeMode,
    content: @Composable () -> Unit,
) {
    val palette = SettingsTokens.colorsFor(themeMode)
    CompositionLocalProvider(
        LocalSettingsColors provides palette,
        LocalAppThemeMode provides themeMode,
        content = content,
    )
}
