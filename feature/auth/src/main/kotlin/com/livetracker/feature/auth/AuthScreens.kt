@file:Suppress("MatchingDeclarationName")

package com.livetracker.feature.auth

import androidx.compose.foundation.background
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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import com.livetracker.core.designsystem.component.PostPinLoadingView
import com.livetracker.core.designsystem.theme.TraceTokens
import com.livetracker.core.domain.model.UserRole
import com.livetracker.core.domain.security.PinPolicy

@Suppress("FunctionNaming")
@Composable
fun AuthGateHost(
    state: AuthGateState,
    canUseBiometric: Boolean,
    onGoogleSignInClick: () -> Unit,
    onPinSetupSubmit: (String) -> Unit,
    onPinVerifySubmit: (String) -> Unit,
    onBiometricClick: () -> Unit,
    onRetryPostPin: () -> Unit,
    modifier: Modifier = Modifier,
    unlockedContent: @Composable (AuthGateState.Unlocked) -> Unit = { UnlockedAuthPlaceholder(state = it) },
) {
    Surface(
        modifier = modifier.fillMaxSize(),
        color = MaterialTheme.colorScheme.background,
    ) {
        when (state) {
            AuthGateState.Initializing ->
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(color = TraceTokens.Syncing)
                }

            is AuthGateState.SignedOut ->
                GoogleSignInScreen(
                    state = state,
                    onGoogleSignInClick = onGoogleSignInClick,
                )

            is AuthGateState.PinSetup ->
                PinEntryScreen(
                    title = if (state.isConfirming) "Confirm 4-digit PIN" else "Create 4-digit PIN",
                    subtitle = "Protects fleet data on this controller",
                    errorMessage = state.errorMessage,
                    isBusy = false,
                    remainingLockoutMillis = 0L,
                    showBiometric = false,
                    onBiometricClick = {},
                    onPinComplete = onPinSetupSubmit,
                )

            is AuthGateState.Locked ->
                PinEntryScreen(
                    title = "Enter PIN",
                    subtitle = "Fleet data stays hidden until unlocked",
                    errorMessage = state.errorMessage,
                    isBusy = state.isVerifying,
                    remainingLockoutMillis = state.remainingLockoutMillis,
                    showBiometric = canUseBiometric && state.remainingLockoutMillis <= 0L,
                    onBiometricClick = onBiometricClick,
                    onPinComplete = onPinVerifySubmit,
                )

            is AuthGateState.PostPinLoading ->
                PostPinLoadingContent(
                    state = state,
                    onRetryPostPin = onRetryPostPin,
                )

            is AuthGateState.Unlocked ->
                unlockedContent(state)
        }
    }
}

@Suppress("FunctionNaming")
@Composable
private fun PostPinLoadingContent(
    state: AuthGateState.PostPinLoading,
    onRetryPostPin: () -> Unit,
) {
    Column(
        modifier =
            Modifier
                .fillMaxSize()
                .padding(TraceTokens.SpaceLg),
        verticalArrangement = Arrangement.Center,
    ) {
        PostPinLoadingView(stage = state.stage)
        if (state.errorMessage != null) {
            Spacer(modifier = Modifier.height(TraceTokens.SpaceMd))
            Text(
                text = state.errorMessage,
                style = MaterialTheme.typography.bodyMedium,
                color = TraceTokens.OfflineUnknown,
            )
            Spacer(modifier = Modifier.height(TraceTokens.SpaceSm))
            Button(
                onClick = onRetryPostPin,
                modifier = Modifier.heightIn(min = TraceTokens.MinTouchTarget),
            ) {
                Text(text = "Retry")
            }
        }
    }
}

@Suppress("FunctionNaming")
@Composable
private fun GoogleSignInScreen(
    state: AuthGateState.SignedOut,
    onGoogleSignInClick: () -> Unit,
) {
    Column(
        modifier =
            Modifier
                .fillMaxSize()
                .padding(TraceTokens.SpaceXl),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(
            text = "Trace Controller",
            style = MaterialTheme.typography.headlineMedium,
            color = MaterialTheme.colorScheme.onBackground,
        )
        Spacer(modifier = Modifier.height(TraceTokens.SpaceSm))
        Text(
            text = "Sign in with Google to continue",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.78f),
        )
        Spacer(modifier = Modifier.height(TraceTokens.SpaceXl))
        Button(
            onClick = onGoogleSignInClick,
            enabled = !state.isLoading,
            modifier =
                Modifier
                    .fillMaxWidth()
                    .heightIn(min = TraceTokens.MinTouchTarget),
        ) {
            if (state.isLoading) {
                CircularProgressIndicator(
                    modifier = Modifier.size(20.dp),
                    color = MaterialTheme.colorScheme.onPrimary,
                    strokeWidth = 2.dp,
                )
            } else {
                Text(text = "Continue with Google")
            }
        }
        if (state.errorMessage != null) {
            Spacer(modifier = Modifier.height(TraceTokens.SpaceMd))
            Text(
                text = state.errorMessage,
                style = MaterialTheme.typography.bodySmall,
                color = TraceTokens.OfflineUnknown,
            )
        }
    }
}

@Suppress("FunctionNaming")
@Composable
private fun PinEntryScreen(
    title: String,
    subtitle: String,
    errorMessage: String?,
    isBusy: Boolean,
    remainingLockoutMillis: Long,
    showBiometric: Boolean,
    onBiometricClick: () -> Unit,
    onPinComplete: (String) -> Unit,
) {
    var digits by remember(title) { mutableStateOf("") }
    val isLocked = remainingLockoutMillis > 0L
    val keypadEnabled = !isBusy && !isLocked

    Column(
        modifier =
            Modifier
                .fillMaxSize()
                .padding(TraceTokens.SpaceXl),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.headlineSmall,
            color = MaterialTheme.colorScheme.onBackground,
        )
        Spacer(modifier = Modifier.height(TraceTokens.SpaceXs))
        Text(
            text = subtitle,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.75f),
        )
        Spacer(modifier = Modifier.height(TraceTokens.SpaceLg))
        PinDotsRow(filledCount = digits.length)
        PinStatusMessages(
            remainingLockoutMillis = remainingLockoutMillis,
            errorMessage = errorMessage,
        )
        Spacer(modifier = Modifier.height(TraceTokens.SpaceLg))
        PinKeypad(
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
            Spacer(modifier = Modifier.height(TraceTokens.SpaceMd))
            OutlinedButton(
                onClick = onBiometricClick,
                modifier = Modifier.heightIn(min = TraceTokens.MinTouchTarget),
            ) {
                Text(text = "Use Biometric")
            }
        }
    }
}

@Suppress("FunctionNaming")
@Composable
private fun PinStatusMessages(
    remainingLockoutMillis: Long,
    errorMessage: String?,
) {
    if (remainingLockoutMillis > 0L) {
        val seconds = (remainingLockoutMillis / 1_000L).coerceAtLeast(1L)
        Spacer(modifier = Modifier.height(TraceTokens.SpaceMd))
        Text(
            text = "Locked — try again in ${seconds}s",
            style = MaterialTheme.typography.bodySmall,
            color = TraceTokens.Degraded,
        )
    }
    if (errorMessage != null) {
        Spacer(modifier = Modifier.height(TraceTokens.SpaceSm))
        Text(
            text = errorMessage,
            style = MaterialTheme.typography.bodySmall,
            color = TraceTokens.OfflineUnknown,
        )
    }
}

@Suppress("FunctionNaming")
@Composable
private fun PinDotsRow(filledCount: Int) {
    Row(horizontalArrangement = Arrangement.spacedBy(TraceTokens.SpaceMd)) {
        repeat(PinPolicy.PIN_LENGTH) { index ->
            val color =
                if (index < filledCount) {
                    TraceTokens.Syncing
                } else {
                    MaterialTheme.colorScheme.onBackground.copy(alpha = 0.25f)
                }
            Box(
                modifier =
                    Modifier
                        .size(16.dp)
                        .clip(CircleShape)
                        .background(color),
            )
        }
    }
}

@Suppress("FunctionNaming")
@Composable
private fun PinKeypad(
    enabled: Boolean,
    onDigit: (String) -> Unit,
    onBackspace: () -> Unit,
) {
    val rows =
        listOf(
            listOf("1", "2", "3"),
            listOf("4", "5", "6"),
            listOf("7", "8", "9"),
            listOf("", "0", "<"),
        )
    Column(verticalArrangement = Arrangement.spacedBy(TraceTokens.SpaceSm)) {
        rows.forEach { row ->
            Row(horizontalArrangement = Arrangement.spacedBy(TraceTokens.SpaceSm)) {
                row.forEach { key ->
                    when (key) {
                        "" -> Spacer(modifier = Modifier.size(72.dp))
                        "<" ->
                            OutlinedButton(
                                onClick = onBackspace,
                                enabled = enabled,
                                modifier = Modifier.size(width = 72.dp, height = 56.dp),
                            ) {
                                Text(text = "Del")
                            }
                        else ->
                            OutlinedButton(
                                onClick = { onDigit(key) },
                                enabled = enabled,
                                modifier = Modifier.size(width = 72.dp, height = 56.dp),
                            ) {
                                Text(text = key, style = MaterialTheme.typography.titleMedium)
                            }
                    }
                }
            }
        }
    }
}

/**
 * Minimal post-unlock shell until Phase 5b MapShell replaces it.
 * Owner-only section is NOT composed (zero empty space) when signed in as user.
 */
@Suppress("FunctionNaming")
@Composable
private fun UnlockedAuthPlaceholder(state: AuthGateState.Unlocked) {
    Column(
        modifier =
            Modifier
                .fillMaxSize()
                .padding(TraceTokens.SpaceXl),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(
            text = "Unlocked",
            style = MaterialTheme.typography.headlineSmall,
            color = MaterialTheme.colorScheme.onBackground,
        )
        Spacer(modifier = Modifier.height(TraceTokens.SpaceSm))
        Text(
            text = "Role: ${state.profile.role.wireValue}",
            style = MaterialTheme.typography.bodyLarge,
            color = TraceTokens.OnlineLive,
        )
        if (state.profile.role == UserRole.OWNER) {
            Spacer(modifier = Modifier.height(TraceTokens.SpaceMd))
            Text(
                text = "Owner controls enabled (Diagnostics & enrollment arriving in Phase 5d).",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.8f),
            )
        }
    }
}
