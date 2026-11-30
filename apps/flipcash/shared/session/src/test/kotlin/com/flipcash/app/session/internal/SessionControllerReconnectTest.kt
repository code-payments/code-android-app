package com.flipcash.app.session.internal

import com.flipcash.app.appsettings.AppSettingsCoordinator
import com.flipcash.app.blocklist.BlocklistCoordinator
import com.flipcash.app.core.MainCoroutineRule
import com.flipcash.app.core.internal.bill.BillController
import com.flipcash.app.featureflags.FeatureFlagController
import com.flipcash.app.tokens.TokenCoordinator
import com.flipcash.libs.coroutines.TestDispatcherProvider
import com.flipcash.services.controllers.AccountController
import com.flipcash.services.controllers.SettingsController
import com.flipcash.services.user.AuthState
import com.flipcash.services.user.UserManager
import com.getcode.utils.network.ConnectionType
import com.getcode.utils.network.NetworkConnectivityListener
import com.getcode.utils.network.NetworkState
import com.getcode.utils.network.SignalStrength
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Before
import org.junit.Rule
import org.junit.Test

/**
 * Every unary call now fails at its 30 second deadline instead of waiting for a channel. A
 * foreground pass made while offline therefore fails outright, and the gate keeps it from running
 * again until the app leaves the foreground and comes back. The network coming back is the other
 * point at which those fetches can succeed.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class SessionControllerReconnectTest {

    @get:Rule
    var mainCoroutineRule = MainCoroutineRule()

    private val dispatchers = TestDispatcherProvider(UnconfinedTestDispatcher())

    // Unknown in the observed state so the collector's own `Ready -> onAppInForeground()` never
    // fires; the direct getter, which the foreground pass reads, answers Ready.
    private val userManager = mockk<UserManager>(relaxed = true) {
        every { state } returns MutableStateFlow(UserManager.State(authState = AuthState.Unknown))
        every { authState } returns AuthState.Ready
    }

    private val featureFlagController = mockk<FeatureFlagController>(relaxed = true) {
        every { observe(any()) } returns MutableStateFlow(false)
    }

    private val appSettingsCoordinator = mockk<AppSettingsCoordinator>(relaxed = true) {
        every { observeValue(any()) } returns flowOf(false)
    }

    private val tokenCoordinator = mockk<TokenCoordinator>(relaxed = true) {
        every { tokenBalances } returns flowOf(emptyList())
        every { tokens } returns flowOf(emptyList())
    }

    private val network = MutableStateFlow(networkState(connected = false))

    private val networkObserver = mockk<NetworkConnectivityListener>(relaxed = true) {
        every { state } returns network
    }

    private val accountController = mockk<AccountController>(relaxed = true) {
        coEvery { getUserFlags() } returns Result.failure(IllegalStateException("not under test"))
    }

    private val settingsController = mockk<SettingsController>(relaxed = true)
    private val blocklistCoordinator = mockk<BlocklistCoordinator>(relaxed = true)
    private val billController = mockk<BillController>(relaxed = true)

    @Before
    fun setUp() {
        every { billController.state } returns MutableStateFlow(mockk(relaxed = true))
    }

    @Test
    fun `the network coming back during a stay in the foreground reruns its fetches`() = runTest {
        val controller = createController()

        controller.onAppInForeground()
        network.value = networkState(connected = true)
        advanceUntilIdle()

        coVerify(exactly = 2) { settingsController.update() }
        coVerify(exactly = 2) { blocklistCoordinator.refresh() }
    }

    @Test
    fun `the network coming back in the background leaves the fetches to the next foreground`() = runTest {
        val controller = createController()

        controller.onAppInForeground()
        controller.onAppInBackground()
        network.value = networkState(connected = true)
        advanceUntilIdle()

        coVerify(exactly = 1) { settingsController.update() }
        coVerify(exactly = 1) { blocklistCoordinator.refresh() }
    }

    private fun networkState(connected: Boolean) = NetworkState(
        connected = connected,
        signalStrength = SignalStrength.Unknown,
        type = ConnectionType.Unknown,
    )

    private fun createController(): RealSessionController = RealSessionController(
        billDelegate = mockk(relaxed = true) {
            every { events } returns flowOf()
            every { billState } returns mockk(relaxed = true) {
                every { value } returns mockk(relaxed = true)
            }
        },
        scanDelegate = mockk(relaxed = true) { every { events } returns flowOf() },
        cashLinkDelegate = mockk(relaxed = true) { every { events } returns flowOf() },
        depositDelegate = mockk(relaxed = true),
        giftCardDelegate = mockk(relaxed = true) { every { events } returns flowOf() },
        tippingDelegate = mockk(relaxed = true),
        stateHolder = SessionStateHolder(),
        billController = billController,
        userManager = userManager,
        accountController = accountController,
        settingsController = settingsController,
        feedCoordinator = mockk(relaxed = true),
        networkObserver = networkObserver,
        tokenUpdater = mockk(relaxed = true),
        activityFeedUpdater = mockk(relaxed = true),
        profileUpdater = mockk(relaxed = true),
        shareSheetController = mockk(relaxed = true),
        toastController = mockk(relaxed = true),
        billingClient = mockk(relaxed = true),
        tokenCoordinator = tokenCoordinator,
        contactCoordinator = mockk(relaxed = true),
        chatCoordinator = mockk(relaxed = true),
        featuredGroupsStore = mockk(relaxed = true),
        blocklistCoordinator = blocklistCoordinator,
        blobStorageCoordinator = mockk(relaxed = true),
        mediaUrlResolver = mockk(relaxed = true),
        hostLobbies = mockk(relaxed = true),
        featureFlagController = featureFlagController,
        appSettingsCoordinator = appSettingsCoordinator,
        dispatchers = dispatchers,
    )
}
