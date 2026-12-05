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
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class LoginViewModelErrorTest {

    @get:Rule
    val instantExecutorRule = InstantTaskExecutorRule()

    @get:Rule
    var mainCoroutineRule = MainCoroutineRule(UnconfinedTestDispatcher())

    // Mockito for Result-returning methods (MockK double-boxes Result inline class)
    private val authManager: AuthManager = mock()
    private val accounts: AccountController = mock()
    private val accountStore: AccountStore = mockk(relaxed = true)

    // MockK for everything else
    private val resources = FakeResourceHelper()
    private val analytics = RecordingAnalytics()

    private lateinit var dispatchers: TestDispatchers

    @Before
    fun setUp() {
        BottomBarManager.clear()
        // android.util.Base64 is stubbed in unit tests; mock it so encodeBase64() doesn't NPE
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

    private fun createViewModel(): LoginViewModel {
        return LoginViewModel(
            authManager = authManager,
            accounts = accounts,
            resources = resources,
            analytics = analytics,
            dispatchers = dispatchers,
        )
    }

    @Test
    fun `create account failure shows createAccountFailed error`() = runTest(mainCoroutineRule.dispatcher) {
        dispatchers = TestDispatchers(testScheduler)
        whenever(authManager.createAccount(groupMoney = true)).thenReturn(Result.failure(RuntimeException()))
        val viewModel = createViewModel()

        viewModel.dispatchEvent(LoginViewModel.Event.CreateAccount)
        advanceUntilIdle()

        assertTrue(BottomBarManager.messages.value.any { it.title == "error_title_createAccountFailed" })
        assertEquals(
            listOf(ButtonEvents.tapped(Button.CREATE_ACCOUNT), AccountEvents.createAccount()),
            analytics.events,
        )
    }

    @Test
    fun `deeplink login with bad base58 shows loginFailed error`() = runTest(mainCoroutineRule.dispatcher) {
        dispatchers = TestDispatchers(testScheduler)
        val viewModel = createViewModel()

        viewModel.dispatchEvent(LoginViewModel.Event.LogIn(seed = "!!!", fromDeeplink = true))
        advanceUntilIdle()

        assertTrue(BottomBarManager.messages.value.any { it.title == "error_title_loginFailed" })
    }

    @Test
    fun `deeplink login with wrong entropy size shows loginFailed error`() = runTest(mainCoroutineRule.dispatcher) {
        dispatchers = TestDispatchers(testScheduler)
        val shortEntropy = "3yZe7d" // valid base58 but decodes to < 16 bytes
        val viewModel = createViewModel()

        viewModel.dispatchEvent(LoginViewModel.Event.LogIn(seed = shortEntropy, fromDeeplink = true))
        advanceUntilIdle()

        assertTrue(BottomBarManager.messages.value.any { it.title == "error_title_loginFailed" })
    }

    @Test
    fun `login failure shows loginFailed error`() = runTest(mainCoroutineRule.dispatcher) {
        dispatchers = TestDispatchers(testScheduler)
        whenever(authManager.login(
            entropyB64 = org.mockito.kotlin.any(),
            isSoftLogin = org.mockito.kotlin.any(),
            isFromSelection = org.mockito.kotlin.any(),
            rollbackOnError = org.mockito.kotlin.any(),
        )).thenReturn(Result.failure(RuntimeException("auth error")))
        val viewModel = createViewModel()

        viewModel.dispatchEvent(LoginViewModel.Event.FacilitateLogin(entropyB64 = "dGVzdGVudHJvcHkxMjM0NQ=="))
        advanceUntilIdle()

        assertTrue(BottomBarManager.messages.value.any { it.title == "error_title_loginFailed" })
    }
}
