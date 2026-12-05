package com.flipcash.app.login.router

import androidx.arch.core.executor.testing.InstantTaskExecutorRule
import com.flipcash.analytics.Button
import com.flipcash.analytics.events.AccountEvents
import com.flipcash.analytics.events.ButtonEvents
import com.flipcash.app.analytics.RecordingAnalytics
import com.flipcash.app.auth.AuthManager
import com.flipcash.app.auth.internal.accounts.AccountStore
import com.flipcash.app.core.MainCoroutineRule
import com.flipcash.app.core.dispatchers.TestDispatchers
import com.flipcash.services.controllers.AccountController
import com.getcode.manager.BottomBarManager
import com.getcode.util.resources.FakeResourceHelper
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Covers the Create Account button loading/lifecycle (the "tapped, nothing happened,
 * tapped again" fix). The disabled-while-loading behaviour is verified at the UI
 * layer in [com.flipcash.app.login.internal.screens.LoginScreenContentTest].
 */
@OptIn(ExperimentalCoroutinesApi::class)
class LoginViewModelCreateAccountTest {

    @get:Rule
    val instantExecutorRule = InstantTaskExecutorRule()

    @get:Rule
    var mainCoroutineRule = MainCoroutineRule(UnconfinedTestDispatcher())

    private val authManager: AuthManager = mock()
    private val accounts: AccountController = mock()
    private val accountStore: AccountStore = mockk(relaxed = true)
    private val resources = FakeResourceHelper()
    private val analytics = RecordingAnalytics()

    private lateinit var dispatchers: TestDispatchers

    @Before
    fun setUp() {
        BottomBarManager.clear()
        mockkStatic(android.util.Base64::class)
        every { android.util.Base64.encodeToString(any(), any()) } answers { java.util.Base64.getEncoder().encodeToString(firstArg()) }
        every { android.util.Base64.encode(any<ByteArray>(), any()) } answers { java.util.Base64.getEncoder().encode(firstArg<ByteArray>()) }
        // LoginViewModel.init checks the stored account list on construction.
        whenever(authManager.accounts).thenReturn(accountStore)
    }

    @After
    fun tearDown() {
        BottomBarManager.clear()
        unmockkStatic(android.util.Base64::class)
    }

    private fun createViewModel() = LoginViewModel(
        authManager = authManager,
        accounts = accounts,
        resources = resources,
        analytics = analytics,
        dispatchers = dispatchers,
    )

    @Test
    fun `CreateAccount immediately shows loading so the button disables`() = runTest(mainCoroutineRule.dispatcher) {
        dispatchers = TestDispatchers(testScheduler)
        whenever(authManager.createAccount(groupMoney = true)).thenReturn(Result.success(Unit))
        whenever(authManager.completeAccessKeyStep()).thenReturn(Result.success(false))
        val viewModel = createViewModel()

        viewModel.dispatchEvent(LoginViewModel.Event.CreateAccount)
        // No advanceUntilIdle: the reducer runs synchronously inside dispatchEvent,
        // so loading is set before the async createAccount() call is dispatched.

        assertTrue(viewModel.stateFlow.value.creatingAccount.loading)

        // The tap is tracked off the eventFlow pipeline, which runs on `dispatchers.Default`
        // rather than inline with dispatchEvent, so it needs a pump to have landed.
        runCurrent()
        assertEquals(
            listOf(ButtonEvents.tapped(Button.CREATE_ACCOUNT), AccountEvents.createAccount()),
            analytics.events,
        )
    }

    @Test
    fun `CreateAccount success shows success then settles to idle after a delay`() = runTest(mainCoroutineRule.dispatcher) {
        dispatchers = TestDispatchers(testScheduler)
        whenever(authManager.createAccount(groupMoney = true)).thenReturn(Result.success(Unit))
        whenever(authManager.completeAccessKeyStep()).thenReturn(Result.success(false))
        val viewModel = createViewModel()

        viewModel.dispatchEvent(LoginViewModel.Event.CreateAccount)
        advanceTimeBy(500) // within the 1s success window
        runCurrent()

        assertTrue(viewModel.stateFlow.value.creatingAccount.success)

        advanceUntilIdle() // elapse the settle delay

        val settled = viewModel.stateFlow.value.creatingAccount
        assertFalse(settled.success)
        assertFalse(settled.loading)
    }

    @Test
    fun `CreateAccount failure resets loading so the button is tappable again`() = runTest(mainCoroutineRule.dispatcher) {
        dispatchers = TestDispatchers(testScheduler)
        whenever(authManager.createAccount(groupMoney = true)).thenReturn(Result.failure(RuntimeException("boom")))
        val viewModel = createViewModel()

        viewModel.dispatchEvent(LoginViewModel.Event.CreateAccount)
        advanceUntilIdle()

        assertFalse(viewModel.stateFlow.value.creatingAccount.loading)
    }
}
