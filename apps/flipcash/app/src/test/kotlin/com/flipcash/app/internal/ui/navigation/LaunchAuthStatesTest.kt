package com.flipcash.app.internal.ui.navigation

import com.flipcash.services.user.AuthState
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Every login passes through Authenticating before Ready. The spinner's delay for Authenticating
 * must not hold up routing the Ready that follows it.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class LaunchAuthStatesTest {

    @Test
    fun `ready right after authenticating routes without waiting for the spinner delay`() = runTest {
        val states = MutableStateFlow<AuthState>(AuthState.Authenticating)
        var readyAt: Long? = null
        val job = launch {
            handleLaunchAuthStates(
                authStates = states,
                onReady = { readyAt = currentTime },
                onShowLoading = {},
                onOther = { false },
            )
        }
        runCurrent()

        advanceTimeBy(100)
        states.value = AuthState.Ready
        runCurrent()

        assertEquals(100L, readyAt)
        job.cancel()
    }

    @Test
    fun `authenticating shows the spinner only after the delay`() = runTest {
        val states = MutableStateFlow<AuthState>(AuthState.Authenticating)
        var shown = false
        val job = launch {
            handleLaunchAuthStates(
                authStates = states,
                onReady = {},
                onShowLoading = { shown = true },
                onOther = { false },
            )
        }
        runCurrent()

        advanceTimeBy(LaunchLoadingDelay.inWholeMilliseconds - 1)
        assertFalse(shown)
        advanceTimeBy(2)
        assertTrue(shown)
        job.cancel()
    }

    @Test
    fun `spinner still shows while ready waits past the delay`() = runTest {
        val states = MutableStateFlow<AuthState>(AuthState.Authenticating)
        val shellReady = CompletableDeferred<Unit>()
        var shown = false
        val job = launch {
            handleLaunchAuthStates(
                authStates = states,
                onReady = { shellReady.await() },
                onShowLoading = { shown = true },
                onOther = { false },
            )
        }
        runCurrent()

        advanceTimeBy(100)
        states.value = AuthState.Ready
        runCurrent()
        advanceTimeBy(LaunchLoadingDelay.inWholeMilliseconds)

        assertTrue(shown)
        shellReady.complete(Unit)
        job.cancel()
    }

    @Test
    fun `spinner does not show after ready has been routed`() = runTest {
        val states = MutableStateFlow<AuthState>(AuthState.Authenticating)
        var shown = false
        val job = launch {
            handleLaunchAuthStates(
                authStates = states,
                onReady = {},
                onShowLoading = { shown = true },
                onOther = { false },
            )
        }
        runCurrent()

        advanceTimeBy(100)
        states.value = AuthState.Ready
        runCurrent()
        advanceTimeBy(LaunchLoadingDelay.inWholeMilliseconds)

        assertFalse(shown)
        job.cancel()
    }

    @Test
    fun `spinner does not show after logged out has been routed`() = runTest {
        val states = MutableStateFlow<AuthState>(AuthState.Authenticating)
        var shown = false
        var other: AuthState? = null
        val job = launch {
            handleLaunchAuthStates(
                authStates = states,
                onReady = {},
                onShowLoading = { shown = true },
                onOther = { other = it; true },
            )
        }
        runCurrent()

        advanceTimeBy(100)
        states.value = AuthState.LoggedOut
        runCurrent()
        advanceTimeBy(LaunchLoadingDelay.inWholeMilliseconds)

        assertEquals(AuthState.LoggedOut, other)
        assertFalse(shown)
        job.cancel()
    }

    @Test
    fun `logged out is handed to onOther and not routed as ready`() = runTest {
        val states = MutableStateFlow<AuthState>(AuthState.LoggedOut)
        var other: AuthState? = null
        var readyAt: Long? = null
        val job = launch {
            handleLaunchAuthStates(
                authStates = states,
                onReady = { readyAt = currentTime },
                onShowLoading = {},
                onOther = { other = it; true },
            )
        }
        runCurrent()

        assertEquals(AuthState.LoggedOut, other)
        assertNull(readyAt)
        job.cancel()
    }

    @Test
    fun `spinner still shows when a state after authenticating routes nothing`() = runTest {
        val states = MutableStateFlow<AuthState>(AuthState.Authenticating)
        var shown = false
        val job = launch {
            handleLaunchAuthStates(
                authStates = states,
                onReady = {},
                onShowLoading = { shown = true },
                onOther = { false },
            )
        }
        runCurrent()

        advanceTimeBy(100)
        states.value = AuthState.Unknown
        runCurrent()
        advanceTimeBy(LaunchLoadingDelay.inWholeMilliseconds)

        assertTrue(shown)
        job.cancel()
    }
}
