package com.livetracker.controller

import android.os.Bundle
import android.view.WindowManager
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.fragment.app.FragmentActivity
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.lifecycleScope
import com.livetracker.core.common.AppResult
import com.livetracker.core.common.toUserMessage
import com.livetracker.core.designsystem.theme.TraceTheme
import com.livetracker.feature.auth.AuthGateHost
import com.livetracker.feature.auth.AuthViewModel
import com.livetracker.feature.auth.BiometricUnlockHelper
import com.livetracker.feature.auth.GoogleCredentialSignIn
import com.livetracker.feature.map.MapShellHost
import com.livetracker.feature.map.MapViewModel
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.launch

/**
 * Controller main activity (C2/C7).
 * Enforces FLAG_SECURE on lock/PIN-setup/post-PIN-loading states so Recents stays masked.
 */
@AndroidEntryPoint
class MainActivity : FragmentActivity() {
    private val googleSignIn = GoogleCredentialSignIn()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        // Apply FLAG_SECURE before first frame so cold start into lock/setup never leaks to Recents.
        window.setFlags(
            WindowManager.LayoutParams.FLAG_SECURE,
            WindowManager.LayoutParams.FLAG_SECURE,
        )
        setContent {
            val viewModel: AuthViewModel = hiltViewModel()
            val authState by viewModel.state.collectAsState()

            LaunchedEffect(authState.requiresFlagSecure) {
                if (authState.requiresFlagSecure) {
                    window.setFlags(
                        WindowManager.LayoutParams.FLAG_SECURE,
                        WindowManager.LayoutParams.FLAG_SECURE,
                    )
                } else {
                    window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
                }
            }

            TraceTheme {
                val canUseBiometric = remember { BiometricUnlockHelper.canAuthenticate(this@MainActivity) }
                AuthGateHost(
                    state = authState,
                    canUseBiometric = canUseBiometric,
                    onGoogleSignInClick = { launchGoogleSignIn(viewModel) },
                    onPinSetupSubmit = viewModel::onPinSetupSubmitted,
                    onPinVerifySubmit = viewModel::onPinVerifySubmitted,
                    onBiometricClick = {
                        BiometricUnlockHelper.showPrompt(
                            activity = this@MainActivity,
                            onAuthenticated = viewModel::onBiometricAuthenticated,
                            onError = viewModel::onBiometricError,
                        )
                    },
                    onRetryPostPin = viewModel::retryPostPinLoad,
                    unlockedContent = { unlocked ->
                        UnlockedMapRoute(profile = unlocked.profile)
                    },
                )
            }
        }
    }

    private fun launchGoogleSignIn(viewModel: AuthViewModel) {
        lifecycleScope.launch {
            when (
                val result =
                    googleSignIn.requestGoogleIdToken(
                        activity = this@MainActivity,
                        webClientId = BuildConfig.GOOGLE_WEB_CLIENT_ID,
                    )
            ) {
                is AppResult.Success ->
                    viewModel.onGoogleTokenReceived(
                        idToken = result.value.idToken,
                        rawNonce = result.value.rawNonce,
                    )
                is AppResult.Failure ->
                    viewModel.onSignInError(result.error.toUserMessage())
            }
        }
    }
}

@Suppress("FunctionNaming")
@androidx.compose.runtime.Composable
private fun UnlockedMapRoute(profile: com.livetracker.core.domain.model.UserProfile) {
    val mapViewModel: MapViewModel = hiltViewModel()
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner, mapViewModel) {
        val observer =
            LifecycleEventObserver { _, event ->
                when (event) {
                    Lifecycle.Event.ON_START -> mapViewModel.onHostStart()
                    Lifecycle.Event.ON_STOP -> mapViewModel.onHostStop()
                    else -> Unit
                }
            }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    MapShellHost(
        viewModel = mapViewModel,
        activeUser = profile,
    )
}
