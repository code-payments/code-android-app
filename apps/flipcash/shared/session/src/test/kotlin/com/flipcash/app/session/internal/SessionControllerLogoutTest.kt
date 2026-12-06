package com.flipcash.app.session.internal

import com.flipcash.app.appsettings.AppSettingsCoordinator
import com.flipcash.app.core.MainCoroutineRule
import com.flipcash.app.core.internal.bill.BillController
import com.flipcash.app.featureflags.FeatureFlagController
import com.flipcash.app.session.internal.delegates.DepositDelegate
import com.flipcash.app.tokens.TokenCoordinator
import com.flipcash.libs.coroutines.TestDispatcherProvider
import com.flipcash.services.user.AuthState
import com.flipcash.services.user.UserManager
import com.getcode.utils.network.ConnectionType
import com.getcode.utils.network.NetworkConnectivityListener
import com.getcode.utils.network.NetworkState
import com.getcode.utils.network.SignalStrength
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test

/** What the session tears down when the account signs out, or switches to another. */
@OptIn(ExperimentalCoroutinesApi::class)
class SessionControllerLogoutTest {

    @get:Rule
    var mainCoroutineRule = MainCoroutineRule()

    private val dispatchers = TestDispatcherProvider(UnconfinedTestDispatcher())

    private val userState = MutableStateFlow(UserManager.State(authState = AuthState.Unknown))
    private val userManager = mockk<UserManager>(relaxed = true) {
        every { state } returns userState
    }

    private val depositDelegate = mockk<DepositDelegate>(relaxed = true)

    @Test
    fun `logging out ends the deposit wait and its bill, not just the sweep`() = runTest {
        createController()

        userState.value = UserManager.State(authState = AuthState.LoggedOut)
        advanceUntilIdle()

        verify(exactly = 1) { depositDelegate.endSession() }
    }

    @Test
    fun `a signed-in session leaves the deposit wait alone`() = runTest {
        createController()
        advanceUntilIdle()

        verify(exactly = 0) { depositDelegate.endSession() }
    }

    private fun createController(): RealSessionController = RealSessionController(
        billDelegate = mockk(relaxed = true) {
            every { events } returns flowOf()
            every { billState } returns mockk(relaxed = true) {
                every { value } returns mockk(relaxed = true)
            }
        },
        scanDelegate = mockk(relaxed = true) { every { events } returns flowOf() },
        cashLinkDelegate = mockk(relaxed = true) { every { events } returns flowOf() },
        depositDelegate = depositDelegate,
        giftCardDelegate = mockk(relaxed = true) { every { events } returns flowOf() },
        tippingDelegate = mockk(relaxed = true),
        stateHolder = SessionStateHolder(),
        billController = mockk<BillController>(relaxed = true) {
            every { state } returns MutableStateFlow(mockk(relaxed = true))
        },
        userManager = userManager,
        accountController = mockk(relaxed = true),
        settingsController = mockk(relaxed = true),
        feedCoordinator = mockk(relaxed = true),
        networkObserver = mockk<NetworkConnectivityListener>(relaxed = true) {
            every { state } returns MutableStateFlow(
                NetworkState(
                    connected = false,
                    signalStrength = SignalStrength.Unknown,
                    type = ConnectionType.Unknown,
                )
            )
        },
        tokenUpdater = mockk(relaxed = true),
        activityFeedUpdater = mockk(relaxed = true),
        profileUpdater = mockk(relaxed = true),
        shareSheetController = mockk(relaxed = true),
        toastController = mockk(relaxed = true),
        billingClient = mockk(relaxed = true),
        tokenCoordinator = mockk<TokenCoordinator>(relaxed = true) {
            every { tokenBalances } returns flowOf(emptyList())
            every { tokens } returns flowOf(emptyList())
        },
        contactCoordinator = mockk(relaxed = true),
        chatCoordinator = mockk(relaxed = true),
        featuredGroupsStore = mockk(relaxed = true),
        blocklistCoordinator = mockk(relaxed = true),
        blobStorageCoordinator = mockk(relaxed = true),
        mediaUrlResolver = mockk(relaxed = true),
        hostLobbies = mockk(relaxed = true),
        featureFlagController = mockk<FeatureFlagController>(relaxed = true) {
            every { observe(any()) } returns MutableStateFlow(false)
        },
        appSettingsCoordinator = mockk<AppSettingsCoordinator>(relaxed = true) {
            every { observeValue(any()) } returns flowOf(false)
        },
        dispatchers = dispatchers,
    )
}
