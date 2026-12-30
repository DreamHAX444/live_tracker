@file:Suppress("MatchingDeclarationName")

package com.livetracker.feature.auth

import android.provider.Settings
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.livetracker.core.designsystem.component.PostPinLoadingView
import com.livetracker.core.designsystem.component.PostPinStage
import com.livetracker.core.designsystem.theme.LocalSettingsColors
import com.livetracker.core.designsystem.theme.SettingsTokens
import com.livetracker.core.designsystem.theme.TraceTokens
import com.livetracker.core.domain.security.PinPolicy
import java.util.Locale

private val EmphasizedDecelerate = CubicBezierEasing(0.05f, 0.7f, 0.1f, 1.0f)
private val EmphasizedAccelerate = CubicBezierEasing(0.3f, 0.0f, 0.8f, 0.15f)
private const val ENTER_MS = 400
private const val EXIT_MS = 200
private const val REDUCED_MS = 80

@Composable
private fun rememberReducedMotion(): Boolean {
    val context = LocalContext.current
    return remember(context) {
        val scale =
            runCatching {
                Settings.Global.getFloat(
                    context.contentResolver,
                    Settings.Global.ANIMATOR_DURATION_SCALE,
                    1.0f,
                )
            }.getOrDefault(1.0f)
        scale <= 0f
    }
}

internal fun classifySignInError(raw: String): String {
    val lower = raw.lowercase(Locale.US)
    return when {
        "cancel" in lower -> "Sign-in cancelled. Tap Continue with Google to try again."
        "no credential" in lower || "no account" in lower || "nocredential" in lower ->
            "No Google account found on this device. Add one in Android Settings and retry."
        "access_denied" in lower || "not approved" in lower || "test user" in lower ||
            "developer" in lower || "unauthorized" in lower ->
            "This Google account isn't authorized for Trace (only approved test users can sign in)."
        "unable to resolve" in lower || "timeout" in lower || "network" in lower ||
            "offline" in lower || "connect" in lower ->
            "No internet connection. Check your network and retry."
        "supabase" in lower || "jwt" in lower || "auth" in lower || "token" in lower ->
            "Authentication failed: $raw"
        else -> raw
    }
}

private fun formatLockoutCountdown(millis: Long): String {
    val totalSec = ((millis + 999L) / 1_000L).coerceAtLeast(1L)
    val mins = totalSec / 60L
    val secs = totalSec % 60L
    return if (mins > 0L) {
        String.format(Locale.US, "%dm %02ds", mins, secs)
    } else {
        "${secs}s"
    }
}

/**
 * Rebuilt auth gate entry host (Sign-in, PIN Setup, PIN Entry, PIN-Verify Loading).
 * Uses ONLY [LocalSettingsColors] / [SettingsTokens] (canonical theme source) — zero hard-coded
 * hex colors, zero vivid sky-blue buttons. Status dots stay on frozen [TraceTokens].
 */
@Suppress("FunctionNaming", "LongParameterList")
@Composable
fun AuthGateHostV2(
    state: AuthGateState,
    canUseBiometric: Boolean,
    onGoogleSignInClick: () -> Unit,
    onPinSetupSubmit: (String) -> Unit,
    onPinVerifySubmit: (String) -> Unit,
    onBiometricClick: () -> Unit,
    onRetryPostPin: () -> Unit,
    onCancelPostPin: () -> Unit = {},
    onSignOutClick: () -> Unit = {},
    modifier: Modifier = Modifier,
    unlockedContent: @Composable (AuthGateState.Unlocked) -> Unit = {},
) {
    val colors = LocalSettingsColors.current
    val reducedMotion = rememberReducedMotion()

    Surface(
        modifier = modifier.fillMaxSize(),
        color = colors.background,
    ) {
        AnimatedContent(
            targetState = state,
            contentKey = { it::class },
            transitionSpec = {
                val enterSpec =
                    if (reducedMotion) {
                        tween<Float>(REDUCED_MS)
                    } else {
                        tween<Float>(ENTER_MS, easing = EmphasizedDecelerate)
                    }
                val exitSpec =
                    if (reducedMotion) {
                        tween<Float>(REDUCED_MS)
                    } else {
                        tween<Float>(EXIT_MS, easing = EmphasizedAccelerate)
                    }
                fadeIn(enterSpec) togetherWith fadeOut(exitSpec)
            },
            label = "AuthGateTransition",
        ) { target ->
            when (target) {
                AuthGateState.Initializing ->
                    Box(
                        modifier =
                            Modifier
                                .fillMaxSize()
                                .safeDrawingPadding()
                                .semantics { contentDescription = "Preparing Trace Controller" },
                        contentAlignment = Alignment.Center,
                    ) {
                        CircularProgressIndicator(
                            color = colors.accent,
                            strokeWidth = 2.5.dp,
                        )
                    }

                is AuthGateState.SignedOut ->
                    GoogleSignInScreenV2(
                        state = target,
                        onGoogleSignInClick = onGoogleSignInClick,
                    )

                is AuthGateState.PinSetup ->
                    PinEntryScreenV2(
                        title = if (target.isConfirming) "Confirm 4-digit PIN" else "Create 4-digit PIN",
                        subtitle =
                            if (target.isConfirming) {
                                "Re-enter the same PIN to confirm"
                            } else {
                                "Protects fleet data on this controller"
                            },
                        errorMessage = target.errorMessage,
                        attemptsHint = null,
                        cameraCacheWiped = false,
                        isBusy = false,
                        remainingLockoutMillis = 0L,
                        showBiometric = false,
                        showSignOut = true,
                        onBiometricClick = {},
                        onSignOutClick = onSignOutClick,
                        onPinComplete = onPinSetupSubmit,
                    )

                is AuthGateState.Locked ->
                    if (target.isVerifying && target.remainingLockoutMillis <= 0L) {
                        Box(
                            modifier =
                                Modifier
                                    .fillMaxSize()
                                    .safeDrawingPadding()
                                    .padding(SettingsTokens.SpaceXl),
                            contentAlignment = Alignment.Center,
                        ) {
                            PostPinLoadingView(stage = PostPinStage.VERIFYING_PIN)
                        }
                    } else {
                        val remainingAttempts =
                            (PinPolicy.LOCKOUT_TRIGGER_ATTEMPTS - target.failedAttempts).coerceAtLeast(0)
                        val attemptsHint =
                            when {
                                target.remainingLockoutMillis > 0L -> null
                                target.failedAttempts in 1 until PinPolicy.LOCKOUT_TRIGGER_ATTEMPTS ->
                                    "$remainingAttempts ${if (remainingAttempts == 1) "attempt" else "attempts"} before lockout"
                                target.failedAttempts in PinPolicy.LOCKOUT_TRIGGER_ATTEMPTS until PinPolicy.CAMERA_CACHE_WIPE_ATTEMPTS ->
                                    "${PinPolicy.CAMERA_CACHE_WIPE_ATTEMPTS - target.failedAttempts} attempts before local camera cache purge"
                                else -> null
                            }
                        PinEntryScreenV2(
                            title = "Enter PIN",
                            subtitle = "Fleet data stays hidden until unlocked",
                            errorMessage = target.errorMessage,
                            attemptsHint = attemptsHint,
                            cameraCacheWiped = target.cameraCacheWiped,
                            isBusy = target.isVerifying,
                            remainingLockoutMillis = target.remainingLockoutMillis,
                            showBiometric = canUseBiometric && target.remainingLockoutMillis <= 0L,
                            showSignOut = true,
                            onBiometricClick = onBiometricClick,
                            onSignOutClick = onSignOutClick,
                            onPinComplete = onPinVerifySubmit,
                        )
                    }

                is AuthGateState.PostPinLoading ->
                    PostPinLoadingScreenV2(
                        state = target,
                        onRetry = onRetryPostPin,
                        onCancel = onCancelPostPin,
                    )

                is AuthGateState.Unlocked ->
                    unlockedContent(target)
            }
        }
    }
}

@Suppress("FunctionNaming")
@Composable
private fun GoogleSignInScreenV2(
    state: AuthGateState.SignedOut,
    onGoogleSignInClick: () -> Unit,
) {
    val colors = LocalSettingsColors.current
    Column(
        modifier =
            Modifier
                .fillMaxSize()
                .safeDrawingPadding()
                .padding(horizontal = SettingsTokens.Space2xl),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(
            text = "Trace Controller",
            style = SettingsTokens.TitleLarge.copy(fontSize = 28.sp, letterSpacing = (-0.5).sp),
            color = colors.textPrimary,
            textAlign = TextAlign.Center,
        )
        Spacer(modifier = Modifier.height(SettingsTokens.SpaceSm))
        Text(
            text = "Sign in with Google to continue",
            style = SettingsTokens.BodyMedium,
            color = colors.textSecondary,
            textAlign = TextAlign.Center,
        )
        Spacer(modifier = Modifier.height(32.dp))
        Button(
            onClick = onGoogleSignInClick,
            enabled = !state.isLoading,
            shape = RoundedCornerShape(SettingsTokens.RadiusPill),
            colors =
                ButtonDefaults.buttonColors(
                    containerColor = colors.accent,
                    contentColor = colors.onAccent,
                    disabledContainerColor = colors.buttonDisabledBg,
                    disabledContentColor = colors.buttonDisabledText,
                ),
            modifier =
                Modifier
                    .fillMaxWidth()
                    .heightIn(min = 52.dp)
                    .semantics {
                        contentDescription =
                            if (state.isLoading) "Signing in with Google" else "Continue with Google"
                    },
        ) {
            if (state.isLoading) {
                CircularProgressIndicator(
                    modifier = Modifier.size(18.dp),
                    color = colors.onAccent,
                    strokeWidth = 2.dp,
                )
                Spacer(modifier = Modifier.size(SettingsTokens.SpaceSm))
                Text(
                    text = "Signing in…",
                    style = SettingsTokens.TitleSmall,
                )
            } else {
                Text(
                    text = "Continue with Google",
                    style = SettingsTokens.TitleSmall,
                )
            }
        }
        if (state.errorMessage != null) {
            val friendly = classifySignInError(state.errorMessage)
            Spacer(modifier = Modifier.height(SettingsTokens.SpaceLg))
            Column(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .background(colors.destructiveTint, RoundedCornerShape(SettingsTokens.RadiusMd))
                        .border(
                            SettingsTokens.HairlineWidth,
                            colors.destructive.copy(alpha = 0.4f),
                            RoundedCornerShape(SettingsTokens.RadiusMd),
                        ).padding(SettingsTokens.SpaceMd)
                        .semantics(mergeDescendants = true) {},
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(SettingsTokens.SpaceXs),
            ) {
                Text(
                    text = friendly,
                    style = SettingsTokens.BodySmall,
                    color = colors.textPrimary,
                    textAlign = TextAlign.Center,
                )
                TextButton(
                    onClick = onGoogleSignInClick,
                    enabled = !state.isLoading,
                    modifier = Modifier.heightIn(min = SettingsTokens.MinTouchTarget),
                ) {
                    Text(
                        text = "Try again",
                        color = colors.accent,
                        style = SettingsTokens.TitleSmall,
                    )
                }
            }
        }
    }
}

@Suppress("FunctionNaming", "LongParameterList")
@Composable
private fun PinEntryScreenV2(
    title: String,
    subtitle: String,
    errorMessage: String?,
    attemptsHint: String?,
    cameraCacheWiped: Boolean,
    isBusy: Boolean,
    remainingLockoutMillis: Long,
    showBiometric: Boolean,
    showSignOut: Boolean,
    onBiometricClick: () -> Unit,
    onSignOutClick: () -> Unit,
    onPinComplete: (String) -> Unit,
) {
    val colors = LocalSettingsColors.current
    var digits by remember(title) { mutableStateOf("") }
    val isLocked = remainingLockoutMillis > 0L
    val keypadEnabled = !isBusy && !isLocked

    Column(
        modifier =
            Modifier
                .fillMaxSize()
                .safeDrawingPadding()
                .padding(horizontal = SettingsTokens.SpaceXl, vertical = SettingsTokens.SpaceLg),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(
            text = title,
            style = SettingsTokens.TitleLarge,
            color = colors.textPrimary,
            textAlign = TextAlign.Center,
        )
        Spacer(modifier = Modifier.height(SettingsTokens.SpaceXs))
        Text(
            text = subtitle,
            style = SettingsTokens.BodyMedium,
            color = colors.textSecondary,
            textAlign = TextAlign.Center,
        )
        Spacer(modifier = Modifier.height(SettingsTokens.Space2xl))
        PinDotsRowV2(
            filledCount = digits.length,
            isError = errorMessage != null && !isLocked,
        )
        Spacer(modifier = Modifier.height(SettingsTokens.SpaceLg))
        PinStatusBlockV2(
            remainingLockoutMillis = remainingLockoutMillis,
            errorMessage = errorMessage,
            attemptsHint = attemptsHint,
            cameraCacheWiped = cameraCacheWiped,
        )
        Spacer(modifier = Modifier.height(SettingsTokens.SpaceLg))
        PinKeypadV2(
            enabled = keypadEnabled,
            onDigit = { digit ->
                if (digits.length < PinPolicy.PIN_LENGTH) {
                    val next = digits + digit
                    if (next.length == PinPolicy.PIN_LENGTH) {
                        digits = ""
                        onPinComplete(next)
                    } else {
                        digits = next
                    }
                }
            },
            onBackspace = {
                if (digits.isNotEmpty()) {
                    digits = digits.dropLast(1)
                }
            },
        )
        if (showBiometric) {
            Spacer(modifier = Modifier.height(SettingsTokens.SpaceMd))
            OutlinedButton(
                onClick = onBiometricClick,
                shape = RoundedCornerShape(SettingsTokens.RadiusPill),
                colors = ButtonDefaults.outlinedButtonColors(contentColor = colors.accent),
                modifier =
                    Modifier
                        .heightIn(min = SettingsTokens.MinTouchTarget)
                        .semantics { contentDescription = "Unlock with biometric" },
            ) {
                Text(text = "Use Biometric", style = SettingsTokens.TitleSmall)
            }
        }
        if (showSignOut) {
            Spacer(modifier = Modifier.height(SettingsTokens.SpaceSm))
            TextButton(
                onClick = onSignOutClick,
                modifier = Modifier.heightIn(min = SettingsTokens.MinTouchTarget),
            ) {
                Text(
                    text = "Sign out",
                    color = colors.textTertiary,
                    style = SettingsTokens.BodySmall,
                )
            }
        }
    }
}

@Suppress("FunctionNaming")
@Composable
private fun PinStatusBlockV2(
    remainingLockoutMillis: Long,
    errorMessage: String?,
    attemptsHint: String?,
    cameraCacheWiped: Boolean,
) {
    val colors = LocalSettingsColors.current
    Column(
        modifier = Modifier.fillMaxWidth().heightIn(min = 44.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(SettingsTokens.SpaceXs),
    ) {
        if (remainingLockoutMillis > 0L) {
            val formatted = formatLockoutCountdown(remainingLockoutMillis)
            Row(
                modifier =
                    Modifier
                        .background(
                            TraceTokens.Degraded.copy(alpha = 0.14f),
                            RoundedCornerShape(SettingsTokens.RadiusPill),
                        ).padding(horizontal = SettingsTokens.SpaceMd, vertical = 6.dp)
                        .semantics(mergeDescendants = true) {
                            contentDescription = "PIN locked. Try again in $formatted"
                        },
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "Locked — try again in $formatted",
                    style = SettingsTokens.BodySmall.copy(fontWeight = FontWeight.Medium),
                    color = colors.statusWarning,
                )
            }
        }
        if (cameraCacheWiped) {
            Text(
                text = "10 failed attempts — local camera cache purged (session preserved).",
                style = SettingsTokens.BodySmall,
                color = colors.destructive,
                textAlign = TextAlign.Center,
            )
        } else if (errorMessage != null) {
            Text(
                text = errorMessage,
                style = SettingsTokens.BodySmall,
                color = colors.destructive,
                textAlign = TextAlign.Center,
            )
        }
        if (attemptsHint != null) {
            Text(
                text = attemptsHint,
                style = SettingsTokens.BodySmall,
                color = colors.textTertiary,
                textAlign = TextAlign.Center,
            )
        }
    }
}

@Suppress("FunctionNaming")
@Composable
private fun PinDotsRowV2(
    filledCount: Int,
    isError: Boolean,
) {
    val colors = LocalSettingsColors.current
    Row(
        horizontalArrangement = Arrangement.spacedBy(SettingsTokens.SpaceLg),
        modifier =
            Modifier.semantics {
                contentDescription = "$filledCount of ${PinPolicy.PIN_LENGTH} digits entered"
            },
    ) {
        repeat(PinPolicy.PIN_LENGTH) { index ->
            val filled = index < filledCount
            val fillColor =
                when {
                    filled && isError -> colors.destructive
                    filled -> colors.accent
                    else -> colors.surfaceElevated
                }
            val borderColor = if (filled) fillColor else colors.outlineNeutral
            Box(
                modifier =
                    Modifier
                        .size(16.dp)
                        .clip(CircleShape)
                        .background(fillColor)
                        .border(1.5.dp, borderColor, CircleShape),
            )
        }
    }
}

@Suppress("FunctionNaming")
@Composable
private fun PinKeypadV2(
    enabled: Boolean,
    onDigit: (String) -> Unit,
    onBackspace: () -> Unit,
) {
    val colors = LocalSettingsColors.current
    val rows =
        listOf(
            listOf("1", "2", "3"),
            listOf("4", "5", "6"),
            listOf("7", "8", "9"),
            listOf("", "0", "<"),
        )
    Column(verticalArrangement = Arrangement.spacedBy(SettingsTokens.SpaceMd)) {
        rows.forEach { row ->
            Row(horizontalArrangement = Arrangement.spacedBy(SettingsTokens.SpaceLg)) {
                row.forEach { key ->
                    when (key) {
                        "" -> Spacer(modifier = Modifier.size(72.dp))
                        "<" ->
                            Box(
                                modifier =
                                    Modifier
                                        .size(72.dp)
                                        .clip(CircleShape)
                                        .clickable(enabled = enabled, onClick = onBackspace)
                                        .semantics {
                                            role = Role.Button
                                            contentDescription = "Delete last digit"
                                        },
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(
                                    text = "Del",
                                    style = SettingsTokens.BodyMedium.copy(fontWeight = FontWeight.Medium),
                                    color = if (enabled) colors.textSecondary else colors.buttonDisabledText,
                                )
                            }
                        else ->
                            Box(
                                modifier =
                                    Modifier
                                        .size(72.dp)
                                        .clip(CircleShape)
                                        .background(if (enabled) colors.surface else colors.buttonDisabledBg)
                                        .border(SettingsTokens.HairlineWidth, colors.hairlineBorder, CircleShape)
                                        .clickable(enabled = enabled, onClick = { onDigit(key) })
                                        .semantics {
                                            role = Role.Button
                                            contentDescription = "Digit $key"
                                        },
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(
                                    text = key,
                                    style = SettingsTokens.TitleLarge.copy(fontWeight = FontWeight.Medium),
                                    color = if (enabled) colors.textPrimary else colors.buttonDisabledText,
                                )
                            }
                    }
                }
            }
        }
    }
}

@Suppress("FunctionNaming")
@Composable
private fun PostPinLoadingScreenV2(
    state: AuthGateState.PostPinLoading,
    onRetry: () -> Unit,
    onCancel: () -> Unit,
) {
    val colors = LocalSettingsColors.current
    Column(
        modifier =
            Modifier
                .fillMaxSize()
                .safeDrawingPadding()
                .padding(SettingsTokens.SpaceXl),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        if (state.errorMessage == null) {
            PostPinLoadingView(
                stage = state.stage,
                elapsedMillis = state.elapsedMillis,
            )
            Spacer(modifier = Modifier.height(SettingsTokens.SpaceLg))
            TextButton(
                onClick = onCancel,
                modifier = Modifier.heightIn(min = SettingsTokens.MinTouchTarget),
            ) {
                Text(text = "Cancel", color = colors.textSecondary, style = SettingsTokens.BodyMedium)
            }
        } else {
            val badgeText =
                when {
                    state.isOfflineError -> "No internet connection"
                    state.isTimedOut -> "Timed out"
                    else -> "Couldn't finish unlocking"
                }
            Column(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .background(colors.surface, RoundedCornerShape(SettingsTokens.RadiusLg))
                        .border(
                            SettingsTokens.HairlineWidth,
                            colors.hairlineBorder,
                            RoundedCornerShape(SettingsTokens.RadiusLg),
                        ).padding(SettingsTokens.SpaceXl),
                verticalArrangement = Arrangement.spacedBy(SettingsTokens.SpaceMd),
            ) {
                Text(
                    text = badgeText,
                    style = SettingsTokens.TitleMedium,
                    color = if (state.isOfflineError || state.isTimedOut) colors.statusWarning else colors.destructive,
                )
                Text(
                    text = state.errorMessage,
                    style = SettingsTokens.BodyMedium,
                    color = colors.textSecondary,
                )
                if (state.elapsedMillis > 0L) {
                    Text(
                        text = String.format(Locale.US, "Elapsed: %.1fs", state.elapsedMillis / 1_000f),
                        style = SettingsTokens.BodySmall,
                        color = colors.textTertiary,
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(SettingsTokens.SpaceSm),
                ) {
                    Button(
                        onClick = onRetry,
                        shape = RoundedCornerShape(SettingsTokens.RadiusPill),
                        colors =
                            ButtonDefaults.buttonColors(
                                containerColor = colors.accent,
                                contentColor = colors.onAccent,
                            ),
                        modifier = Modifier.weight(1f).heightIn(min = SettingsTokens.MinTouchTarget),
                    ) {
                        Text(text = "Retry", style = SettingsTokens.TitleSmall)
                    }
                    OutlinedButton(
                        onClick = onCancel,
                        shape = RoundedCornerShape(SettingsTokens.RadiusPill),
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = colors.textSecondary),
                        modifier = Modifier.heightIn(min = SettingsTokens.MinTouchTarget),
                    ) {
                        Text(text = "Back", style = SettingsTokens.TitleSmall)
                    }
                }
            }
        }
    }
}
