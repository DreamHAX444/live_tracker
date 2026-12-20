package com.livetracker.feature.auth

import com.livetracker.core.common.AppResult
import com.livetracker.core.domain.model.UserProfile
import com.livetracker.core.domain.model.UserRole
import com.livetracker.core.domain.repository.AuthSessionRepository
import com.livetracker.core.domain.repository.ProfileRepository
import com.livetracker.core.domain.repository.RefreshOutcome
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

private class FakeAuthSessionRepository(
    var userId: String? = "user-1",
) : AuthSessionRepository {
    var refreshCalls: Int = 0

    override suspend fun ensureAnonymousSession(): AppResult<String> = AppResult.Success(userId ?: "anon")

    override suspend fun signInWithGoogleIdToken(
        idToken: String,
        rawNonce: String?,
    ): AppResult<String> = AppResult.Success(userId ?: "user-1")

    override suspend fun refreshIfDue(): AppResult<RefreshOutcome> {
        refreshCalls++
        return AppResult.Success(RefreshOutcome.FRESH)
    }

    override suspend fun currentAccessToken(): String? = "token"

    override suspend fun currentUserId(): String? = userId
}

private class FakeProfileRepository(
    var profile: UserProfile? = UserProfile(id = "user-1", role = UserRole.USER),
) : ProfileRepository {
    var calls: Int = 0

    override suspend fun getCurrentProfile(userId: String): AppResult<UserProfile?> {
        calls++
        return AppResult.Success(profile)
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
class AuthViewModelTest {
    private val testDispatcher = StandardTestDispatcher()

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun `pre-PIN warmup refreshes token and never calls profileRepository`() =
        runTest(testDispatcher) {
            val store = PinStore(FakePinDataStore())
            val clock = FakeClock(nowMillis = 1_000L)
            val pinManager = PinLockManager(store, FakeAead(), FakeCameraCacheRepository(), clock)
            pinManager.setupPin("1234")

            val authRepo = FakeAuthSessionRepository()
            val profileRepo = FakeProfileRepository()

            val viewModel = AuthViewModel(authRepo, profileRepo, pinManager)
            runCurrent()

            assertEquals(1, authRepo.refreshCalls)
            assertEquals(0, profileRepo.calls)
            assertTrue(viewModel.state.value is AuthGateState.Locked)
        }

    @Test
    fun `lockout countdown ticks down every second until zero`() =
        runTest(testDispatcher) {
            val store = PinStore(FakePinDataStore())
            val clock = FakeClock(nowMillis = 1_000L)
            val pinManager = PinLockManager(store, FakeAead(), FakeCameraCacheRepository(), clock)
            pinManager.setupPin("1234")
            repeat(5) { pinManager.verifyPin("9999") }

            val viewModel = AuthViewModel(FakeAuthSessionRepository(), FakeProfileRepository(), pinManager)
            runCurrent()

            val initial = viewModel.state.value as AuthGateState.Locked
            assertEquals(30_000L, initial.remainingLockoutMillis)

            clock.nowMillis += 1_000L
            advanceTimeBy(1_000L)
            runCurrent()
            assertEquals(29_000L, (viewModel.state.value as AuthGateState.Locked).remainingLockoutMillis)

            clock.nowMillis += 29_000L
            advanceTimeBy(1_000L)
            runCurrent()
            assertEquals(0L, (viewModel.state.value as AuthGateState.Locked).remainingLockoutMillis)
        }

    @Test
    fun `unlocked state exposes isOwner strictly from profiles role`() =
        runTest(testDispatcher) {
            val store = PinStore(FakePinDataStore())
            val clock = FakeClock(nowMillis = 1_000L)
            val pinManager = PinLockManager(store, FakeAead(), FakeCameraCacheRepository(), clock)
            pinManager.setupPin("1234")

            val userVm =
                AuthViewModel(
                    FakeAuthSessionRepository("u-user"),
                    FakeProfileRepository(UserProfile(id = "u-user", role = UserRole.USER)),
                    pinManager,
                )
            runCurrent()
            userVm.onBiometricAuthenticated()
            advanceUntilIdle()
            val userUnlocked = userVm.state.value as AuthGateState.Unlocked
            assertFalse(userUnlocked.isOwner)

            val ownerVm =
                AuthViewModel(
                    FakeAuthSessionRepository("u-owner"),
                    FakeProfileRepository(UserProfile(id = "u-owner", role = UserRole.OWNER)),
                    pinManager,
                )
            runCurrent()
            ownerVm.onBiometricAuthenticated()
            advanceUntilIdle()
            val ownerUnlocked = ownerVm.state.value as AuthGateState.Unlocked
            assertTrue(ownerUnlocked.isOwner)
        }
}
