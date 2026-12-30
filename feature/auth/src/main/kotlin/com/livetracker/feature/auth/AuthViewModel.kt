package com.livetracker.feature.auth

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.livetracker.core.common.AppError
import com.livetracker.core.common.AppResult
import com.livetracker.core.common.toUserMessage
import com.livetracker.core.designsystem.component.PostPinStage
import com.livetracker.core.domain.repository.AuthSessionRepository
import com.livetracker.core.domain.repository.ProfileRepository
import com.livetracker.core.domain.security.PinPolicy
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.logging.Logger
import javax.inject.Inject

/**
 * Orchestrates C7 (Google Sign-In, roles, PIN setup/verify/lockout) and C2
 * (pre-PIN non-PII warmup only; zero fleet queries/Realtime/Room fleet reads before unlock).
 */
@Suppress("TooManyFunctions")
@HiltViewModel
class AuthViewModel
    @Inject
    constructor(
        private val authSessionRepository: AuthSessionRepository?,
        private val profileRepository: ProfileRepository?,
        private val pinLockManager: PinLockManager,
    ) : ViewModel() {
        private val _state = MutableStateFlow<AuthGateState>(AuthGateState.Initializing)
        val state: StateFlow<AuthGateState> = _state.asStateFlow()
        private var lockoutTickerJob: Job? = null
        private var postPinLoadJob: Job? = null

        init {
            viewModelScope.launch {
                bootstrap()
            }
        }

        private suspend fun bootstrap() {
            val authRepo = authSessionRepository
            if (authRepo == null) {
                _state.value =
                    AuthGateState.SignedOut(
                        errorMessage =
                            "Supabase is not configured " +
                                "(set SUPABASE_URL and SUPABASE_PUBLISHABLE_KEY in local.properties).",
                    )
                return
            }

            val userId = authRepo.currentUserId()
            if (userId == null) {
                _state.value = AuthGateState.SignedOut()
                return
            }

            // Pre-PIN warmup: non-PII JWT refresh ONLY. Zero fleet reads before unlock.
            when (val refresh = authRepo.refreshIfDue()) {
                is AppResult.Failure ->
                    logger.warning("Pre-PIN JWT warmup failed: ${refresh.error.toUserMessage()}")
                is AppResult.Success -> Unit
            }

            when (val status = pinLockManager.readStatus()) {
                is PinStatus.Configured -> {
                    _state.value = AuthGateState.Locked(remainingLockoutMillis = status.remainingLockoutMillis)
                    startLockoutTickerIfNeeded(status.remainingLockoutMillis)
                }
                PinStatus.NotConfigured -> _state.value = AuthGateState.PinSetup()
                is PinStatus.Corrupted -> onSignInError(status.message)
            }
        }

        fun onGoogleTokenReceived(
            idToken: String,
            rawNonce: String,
        ) {
            val authRepo = authSessionRepository
            if (authRepo == null) {
                _state.value = AuthGateState.SignedOut(errorMessage = "Supabase is not configured.")
                return
            }
            viewModelScope.launch {
                _state.value = AuthGateState.SignedOut(isLoading = true)
                when (val result = authRepo.signInWithGoogleIdToken(idToken, rawNonce)) {
                    is AppResult.Failure ->
                        _state.value = AuthGateState.SignedOut(errorMessage = result.error.toUserMessage())
                    is AppResult.Success ->
                        when (val status = pinLockManager.readStatus()) {
                            is PinStatus.Configured -> {
                                _state.value =
                                    AuthGateState.Locked(remainingLockoutMillis = status.remainingLockoutMillis)
                                startLockoutTickerIfNeeded(status.remainingLockoutMillis)
                            }
                            PinStatus.NotConfigured -> _state.value = AuthGateState.PinSetup()
                            is PinStatus.Corrupted -> onSignInError(status.message)
                        }
                }
            }
        }

        fun onSignInError(message: String) {
            cancelLockoutTicker()
            _state.value = AuthGateState.SignedOut(errorMessage = message)
        }

        fun onPinSetupSubmitted(pin: String) {
            val current = _state.value as? AuthGateState.PinSetup ?: return
            when {
                !PinPolicy.isValidPinFormat(pin) ->
                    _state.value = current.copy(errorMessage = "Enter exactly ${PinPolicy.PIN_LENGTH} digits")
                !current.isConfirming ->
                    _state.value = AuthGateState.PinSetup(isConfirming = true, firstEntry = pin)
                pin != current.firstEntry ->
                    _state.value = AuthGateState.PinSetup(errorMessage = "PINs did not match. Try again.")
                else ->
                    viewModelScope.launch {
                        val saved =
                            withContext(Dispatchers.Default) {
                                pinLockManager.setupPin(pin)
                            }
                        if (saved) {
                            beginPostPinLoad()
                        } else {
                            _state.value = AuthGateState.PinSetup(errorMessage = "Could not save PIN.")
                        }
                    }
            }
        }

        fun onPinVerifySubmitted(pin: String) {
            val current = _state.value as? AuthGateState.Locked ?: return
            if (current.isVerifying) return
            viewModelScope.launch {
                val startedAt = System.currentTimeMillis()
                _state.value = current.copy(isVerifying = true, errorMessage = null)
                val outcome =
                    withContext(Dispatchers.Default) {
                        pinLockManager.verifyPin(pin)
                    }
                val verifyElapsedMs = (System.currentTimeMillis() - startedAt).coerceAtLeast(0L)
                when (outcome) {
                    PinVerifyOutcome.Unlocked -> beginPostPinLoad(initialElapsedMs = verifyElapsedMs)
                    PinVerifyOutcome.NotConfigured -> _state.value = AuthGateState.PinSetup()
                    is PinVerifyOutcome.StorageError ->
                        _state.value = current.copy(isVerifying = false, errorMessage = outcome.message)
                    is PinVerifyOutcome.InvalidFormat ->
                        _state.value = current.copy(isVerifying = false, errorMessage = outcome.message)
                    is PinVerifyOutcome.LockedOut -> {
                        _state.value =
                            current.copy(
                                isVerifying = false,
                                remainingLockoutMillis = outcome.remainingLockoutMillis,
                                errorMessage = "Too many attempts. Try again shortly.",
                            )
                        startLockoutTickerIfNeeded(outcome.remainingLockoutMillis)
                    }
                    is PinVerifyOutcome.WrongPin -> {
                        _state.value =
                            AuthGateState.Locked(
                                remainingLockoutMillis = outcome.remainingLockoutMillis,
                                failedAttempts = outcome.failedAttempts,
                                cameraCacheWiped = outcome.cameraCacheWiped,
                                errorMessage =
                                    if (outcome.cameraCacheWiped) {
                                        "10 failed attempts — local camera cache cleared."
                                    } else {
                                        "Wrong PIN (${outcome.failedAttempts} attempts)."
                                    },
                                isVerifying = false,
                            )
                        startLockoutTickerIfNeeded(outcome.remainingLockoutMillis)
                    }
                }
            }
        }

        fun onBiometricAuthenticated() {
            val current = _state.value as? AuthGateState.Locked ?: return
            if (current.remainingLockoutMillis > 0L) return
            viewModelScope.launch {
                val remaining = pinLockManager.currentRemainingLockoutMillis()
                if (remaining > 0L) {
                    _state.value = current.copy(remainingLockoutMillis = remaining)
                    startLockoutTickerIfNeeded(remaining)
                    return@launch
                }
                pinLockManager.recordBiometricSuccess()
                beginPostPinLoad()
            }
        }

        fun onBiometricError(message: String) {
            val current = _state.value as? AuthGateState.Locked ?: return
            _state.value = current.copy(errorMessage = message)
        }

        fun retryPostPinLoad() {
            postPinLoadJob?.cancel()
            postPinLoadJob =
                viewModelScope.launch {
                    beginPostPinLoad()
                }
        }

        fun cancelPostPinLoad() {
            postPinLoadJob?.cancel()
            postPinLoadJob = null
            viewModelScope.launch {
                when (val status = pinLockManager.readStatus()) {
                    is PinStatus.Configured -> {
                        _state.value = AuthGateState.Locked(remainingLockoutMillis = status.remainingLockoutMillis)
                        startLockoutTickerIfNeeded(status.remainingLockoutMillis)
                    }
                    PinStatus.NotConfigured -> _state.value = AuthGateState.PinSetup()
                    is PinStatus.Corrupted -> onSignInError(status.message)
                }
            }
        }

        fun signOut() {
            cancelLockoutTicker()
            postPinLoadJob?.cancel()
            postPinLoadJob = null
            viewModelScope.launch {
                runCatching { authSessionRepository?.signOut() }
                    .onFailure { err -> logger.warning("Sign-out call failed: ${err.message}") }
                runCatching { pinLockManager.clearForLogout() }
                    .onFailure { err -> logger.warning("PIN/cache clear during logout failed: ${err.message}") }
                _state.value = AuthGateState.SignedOut()
            }
        }

        private suspend fun beginPostPinLoad(initialElapsedMs: Long = 0L) {
            cancelLockoutTicker()
            val authRepo = authSessionRepository
            val profRepo = profileRepository
            if (authRepo == null || profRepo == null) {
                _state.value = AuthGateState.SignedOut(errorMessage = "Supabase is not configured.")
                return
            }

            val startMs = System.currentTimeMillis() - initialElapsedMs.coerceAtLeast(0L)
            _state.value =
                AuthGateState.PostPinLoading(
                    stage = PostPinStage.RESTORING_SESSION,
                    elapsedMillis = initialElapsedMs.coerceAtLeast(0L),
                )
            val userId = authRepo.currentUserId()
            if (userId == null) {
                _state.value = AuthGateState.SignedOut(errorMessage = "Session expired. Sign in again.")
                return
            }

            _state.value =
                AuthGateState.PostPinLoading(
                    stage = PostPinStage.LOADING_DEVICES,
                    elapsedMillis = (System.currentTimeMillis() - startMs).coerceAtLeast(0L),
                )
            val timedResult =
                withTimeoutOrNull(POST_PIN_TIMEOUT_MS) {
                    profRepo.getCurrentProfile(userId)
                }
            val elapsedMs = (System.currentTimeMillis() - startMs).coerceAtLeast(0L)
            if (timedResult == null) {
                _state.value =
                    AuthGateState.PostPinLoading(
                        stage = PostPinStage.LOADING_DEVICES,
                        errorMessage = "Connection timed out after 10s. Check your network and retry.",
                        elapsedMillis = elapsedMs,
                        isTimedOut = true,
                    )
                return
            }
            when (timedResult) {
                is AppResult.Failure -> {
                    val isOffline = timedResult.error is AppError.Network
                    _state.value =
                        AuthGateState.PostPinLoading(
                            stage = PostPinStage.LOADING_DEVICES,
                            errorMessage =
                                if (isOffline) {
                                    "No internet on this phone — couldn't load your account. Check connection and retry."
                                } else {
                                    timedResult.error.toUserMessage()
                                },
                            elapsedMillis = elapsedMs,
                            isOfflineError = isOffline,
                        )
                }
                is AppResult.Success -> {
                    val profile = timedResult.value
                    if (profile == null) {
                        _state.value =
                            AuthGateState.PostPinLoading(
                                stage = PostPinStage.LOADING_DEVICES,
                                errorMessage = "Profile row not found. Contact the owner to confirm account setup.",
                                elapsedMillis = elapsedMs,
                            )
                    } else {
                        _state.value = AuthGateState.Unlocked(profile = profile)
                    }
                }
            }
        }

        private fun startLockoutTickerIfNeeded(remainingMillis: Long) {
            lockoutTickerJob?.cancel()
            lockoutTickerJob = null
            if (remainingMillis <= 0L) return
            lockoutTickerJob =
                viewModelScope.launch {
                    var keepTicking = true
                    while (isActive && keepTicking) {
                        delay(LOCKOUT_TICK_MILLIS)
                        val remaining = pinLockManager.currentRemainingLockoutMillis()
                        val current = _state.value
                        if (current is AuthGateState.Locked) {
                            _state.value = current.copy(remainingLockoutMillis = remaining)
                            keepTicking = remaining > 0L
                        } else {
                            keepTicking = false
                        }
                    }
                }
        }

        private fun cancelLockoutTicker() {
            lockoutTickerJob?.cancel()
            lockoutTickerJob = null
        }

        override fun onCleared() {
            cancelLockoutTicker()
            super.onCleared()
        }

        companion object {
            const val LOCKOUT_TICK_MILLIS: Long = 1_000L
            const val POST_PIN_TIMEOUT_MS: Long = 10_000L
            private val logger: Logger = Logger.getLogger("AuthViewModel")
        }
    }
