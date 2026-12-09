package com.flipcash.app.balance.internal

import androidx.arch.core.executor.testing.InstantTaskExecutorRule
import com.flipcash.analytics.AddMoneySource
import com.flipcash.analytics.events.AddMoneyEvents
import com.flipcash.app.analytics.RecordingAnalytics
import com.flipcash.app.core.AppRoute
import com.flipcash.app.core.MainCoroutineRule
import com.flipcash.app.core.deposit.DepositUsdcPurpose
import com.flipcash.app.core.dispatchers.TestDispatchers
import com.flipcash.shared.transactionhistory.ActivityFeedCoordinator
import com.flipcash.app.funding.PurchaseMethodController
import com.flipcash.app.funding.PurchaseMethodState
import com.flipcash.app.tokens.TokenCoordinator
import com.flipcash.app.tokens.toMoneyPurpose
import com.flipcash.app.tokens.WalletRevealCoordinator
import com.flipcash.app.userflags.UserFlagsCoordinator
import com.flipcash.services.internal.model.thirdparty.OnRampProvider
import com.flipcash.services.user.UserManager
import com.getcode.opencode.model.financial.CurrencyCode
import com.getcode.opencode.model.financial.Rate
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test
import kotlin.test.assertEquals

/**
 * Regression coverage for the AddMoneyUX flag removal. That flag was `launched = true`
 * (always on), so the "deposit-first" add-money path is now unconditional: tapping
 * "Add Money" routes through [PurchaseMethodController.presentDepositOptions] and never falls
 * back to the old currency-discovery route. The one exception is the Money tab with the Coinbase
 * onramp unavailable, which opens Deposit USDC directly.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class BalanceViewModelTest {

    @get:Rule
    val instantExecutorRule = InstantTaskExecutorRule()

    @get:Rule
    var mainCoroutineRule = MainCoroutineRule(UnconfinedTestDispatcher())

    private val userManager: UserManager = mockk(relaxed = true)
    private val userFlags: UserFlagsCoordinator = mockk(relaxed = true)
    private val purchaseMethodController: PurchaseMethodController = mockk(relaxed = true)
    private val feedCoordinator: ActivityFeedCoordinator = mockk(relaxed = true)
    private val tokenCoordinator: TokenCoordinator = mockk(relaxed = true) {
        every { hasAnyBalance } returns flowOf(false)
    }

    private val walletReveal: WalletRevealCoordinator = mockk(relaxed = true) {
        every { pending } returns MutableStateFlow(null)
    }

    private val analytics = RecordingAnalytics()

    private lateinit var dispatchers: TestDispatchers

    private fun createViewModel() = WalletViewModel(
        userManager = userManager,
        userFlags = userFlags,
        dispatchers = dispatchers,
        purchaseMethodController = purchaseMethodController,
        analytics = analytics,
        feedCoordinator = feedCoordinator,
        tokenCoordinator = tokenCoordinator,
        walletReveal = walletReveal,
    )

    @Test
    fun `PresentDepositOptions still routes through add-money deposit options for every other entry`() =
        runTest(mainCoroutineRule.dispatcher) {
            dispatchers = TestDispatchers(testScheduler)
            val route = mockk<AppRoute>(relaxed = true)
            coEvery { purchaseMethodController.presentDepositOptions(popToRoot = true) } returns route

            val vm = createViewModel()
            vm.dispatchEvent(WalletViewModel.Event.PresentDepositOptions)
            advanceUntilIdle()

            // The removed AddMoneyUX flag used to short-circuit to a plain Deposit route;
            // the add-money sheet must now always be presented.
            coVerify(exactly = 1) { purchaseMethodController.presentDepositOptions(popToRoot = true) }
            assertEquals(listOf(AddMoneyEvents.opened(AddMoneySource.BALANCE)), analytics.events)
        }

    /** The onramp state once the user flags have loaded: available, or known to be off. */
    private fun settledOnRamp(available: Boolean) = PurchaseMethodState(
        coinbaseOnRampAvailable = available,
        coinbaseOnRampOff = !available,
        coinbaseOnRampSettled = true,
    )

    private fun setCoinbaseOnRampAvailable(available: Boolean) {
        every { purchaseMethodController.state } returns MutableStateFlow(settledOnRamp(available))
    }

    /** Add Money tapped before the flags load: the onramp state starts unsettled, and is returned to settle later. */
    private fun setUnsettledOnRamp(): MutableStateFlow<PurchaseMethodState> =
        MutableStateFlow(PurchaseMethodState()).also {
            every { purchaseMethodController.state } returns it
        }

    private val rate = Rate(fx = 1.3712, currency = CurrencyCode.CAD)

    @Test
    fun `PresentMoneyDeposit waits for the onramp to settle and keeps the deposit options when it settles on`() =
        runTest(mainCoroutineRule.dispatcher) {
            dispatchers = TestDispatchers(testScheduler)
            val state = setUnsettledOnRamp()
            val optionsRoute = mockk<AppRoute>(relaxed = true)
            coEvery { purchaseMethodController.presentDepositOptions(popToRoot = true) } returns optionsRoute
            val vm = createViewModel()
            val routes = mutableListOf<AppRoute>()
            val job = launch(UnconfinedTestDispatcher(testScheduler)) {
                vm.eventFlow.filterIsInstance<WalletViewModel.Event.OpenScreen>().collect { routes += it.screen }
            }

            vm.dispatchEvent(WalletViewModel.Event.PresentMoneyDeposit(rate))
            advanceTimeBy(1_000)
            assertEquals(emptyList(), routes) // still waiting on the flags

            state.value = settledOnRamp(available = true)
            advanceUntilIdle()
            job.cancel()

            assertEquals(listOf(optionsRoute), routes)
            coVerify(exactly = 1) { purchaseMethodController.presentDepositOptions(popToRoot = true) }
        }

    @Test
    fun `PresentMoneyDeposit opens Deposit USDC when the onramp settles off after the tap`() =
        runTest(mainCoroutineRule.dispatcher) {
            dispatchers = TestDispatchers(testScheduler)
            val state = setUnsettledOnRamp()
            val vm = createViewModel()
            val routes = mutableListOf<AppRoute>()
            val job = launch(UnconfinedTestDispatcher(testScheduler)) {
                vm.eventFlow.filterIsInstance<WalletViewModel.Event.OpenScreen>().collect { routes += it.screen }
            }

            vm.dispatchEvent(WalletViewModel.Event.PresentMoneyDeposit(rate))
            advanceTimeBy(1_000)
            assertEquals(emptyList(), routes)

            state.value = settledOnRamp(available = false)
            advanceUntilIdle()
            job.cancel()

            assertEquals(rate.toMoneyPurpose(), (routes.single() as AppRoute.Transfers.DepositUsdc).purpose)
            coVerify(exactly = 0) { purchaseMethodController.presentDepositOptions(popToRoot = true) }
        }

    @Test
    fun `PresentMoneyDeposit opens Deposit USDC when the onramp never settles within the timeout`() =
        runTest(mainCoroutineRule.dispatcher) {
            dispatchers = TestDispatchers(testScheduler)
            setUnsettledOnRamp()
            val vm = createViewModel()
            val routes = mutableListOf<AppRoute>()
            val job = launch(UnconfinedTestDispatcher(testScheduler)) {
                vm.eventFlow.filterIsInstance<WalletViewModel.Event.OpenScreen>().collect { routes += it.screen }
            }

            vm.dispatchEvent(WalletViewModel.Event.PresentMoneyDeposit(rate))
            advanceTimeBy(4_900)
            assertEquals(emptyList(), routes) // inside the 5 second bound

            advanceUntilIdle()
            job.cancel()

            assertEquals(rate.toMoneyPurpose(), (routes.single() as AppRoute.Transfers.DepositUsdc).purpose)
            coVerify(exactly = 0) { purchaseMethodController.presentDepositOptions(popToRoot = true) }
        }

    @Test
    fun `PresentMoneyDeposit tapped again while the picker is suspended leaves the first invocation running`() =
        runTest(mainCoroutineRule.dispatcher) {
            dispatchers = TestDispatchers(testScheduler)
            setCoinbaseOnRampAvailable(true)
            val selection = CompletableDeferred<AppRoute?>()
            val optionsRoute = mockk<AppRoute>(relaxed = true)
            var invocations = 0
            var cancelled = false
            coEvery { purchaseMethodController.presentDepositOptions(popToRoot = true) } coAnswers {
                invocations++
                try {
                    selection.await()
                } catch (e: CancellationException) {
                    cancelled = true
                    throw e
                }
            }
            val vm = createViewModel()
            val routes = mutableListOf<AppRoute>()
            val job = launch(UnconfinedTestDispatcher(testScheduler)) {
                vm.eventFlow.filterIsInstance<WalletViewModel.Event.OpenScreen>().collect { routes += it.screen }
            }

            vm.dispatchEvent(WalletViewModel.Event.PresentMoneyDeposit(rate))
            advanceTimeBy(500)
            vm.dispatchEvent(WalletViewModel.Event.PresentMoneyDeposit(rate)) // picker is still open
            advanceTimeBy(500)

            assertEquals(false, cancelled, "the second tap must not cancel the open picker")
            assertEquals(1, invocations)
            assertEquals(listOf(AddMoneyEvents.opened(AddMoneySource.BALANCE)), analytics.events)

            selection.complete(optionsRoute) // the user picks
            advanceUntilIdle()
            job.cancel()

            assertEquals(optionsRoute, routes.first(), "the first invocation still receives its selection")
        }

    @Test
    fun `PresentMoneyDeposit tapped twice while the onramp settles opens one route`() =
        runTest(mainCoroutineRule.dispatcher) {
            dispatchers = TestDispatchers(testScheduler)
            val state = setUnsettledOnRamp()
            val optionsRoute = mockk<AppRoute>(relaxed = true)
            coEvery { purchaseMethodController.presentDepositOptions(popToRoot = true) } returns optionsRoute
            val vm = createViewModel()
            val routes = mutableListOf<AppRoute>()
            val job = launch(UnconfinedTestDispatcher(testScheduler)) {
                vm.eventFlow.filterIsInstance<WalletViewModel.Event.OpenScreen>().collect { routes += it.screen }
            }

            vm.dispatchEvent(WalletViewModel.Event.PresentMoneyDeposit(rate))
            advanceTimeBy(500)
            vm.dispatchEvent(WalletViewModel.Event.PresentMoneyDeposit(rate))
            advanceTimeBy(500)
            state.value = settledOnRamp(available = true)
            advanceUntilIdle()
            job.cancel()

            assertEquals(listOf(optionsRoute), routes)
            assertEquals(listOf(AddMoneyEvents.opened(AddMoneySource.BALANCE)), analytics.events)
        }

    @Test
    fun `PresentMoneyDeposit keeps the add-money deposit options when the Coinbase onramp is available`() =
        runTest(mainCoroutineRule.dispatcher) {
            dispatchers = TestDispatchers(testScheduler)
            setCoinbaseOnRampAvailable(true)
            val optionsRoute = mockk<AppRoute>(relaxed = true)
            coEvery { purchaseMethodController.presentDepositOptions(popToRoot = true) } returns optionsRoute
            val vm = createViewModel()
            val routes = mutableListOf<AppRoute>()
            val job = launch(UnconfinedTestDispatcher(testScheduler)) {
                vm.eventFlow.filterIsInstance<WalletViewModel.Event.OpenScreen>().collect { routes += it.screen }
            }

            vm.dispatchEvent(WalletViewModel.Event.PresentMoneyDeposit(Rate(fx = 1.3712, currency = CurrencyCode.CAD)))
            advanceUntilIdle()
            job.cancel()

            assertEquals(listOf(optionsRoute), routes)
            coVerify(exactly = 1) { purchaseMethodController.presentDepositOptions(popToRoot = true) }
            assertEquals(listOf(AddMoneyEvents.opened(AddMoneySource.BALANCE)), analytics.events)
        }

    @Test
    fun `PresentMoneyDeposit opens Deposit USDC directly, with no picker`() =
        runTest(mainCoroutineRule.dispatcher) {
            dispatchers = TestDispatchers(testScheduler)
            setCoinbaseOnRampAvailable(false)
            val vm = createViewModel()
            val routes = mutableListOf<AppRoute>()
            val job = launch(UnconfinedTestDispatcher(testScheduler)) {
                vm.eventFlow.filterIsInstance<WalletViewModel.Event.OpenScreen>().collect { routes += it.screen }
            }

            vm.dispatchEvent(WalletViewModel.Event.PresentMoneyDeposit(Rate(fx = 1.3712, currency = CurrencyCode.CAD)))
            advanceUntilIdle()
            job.cancel()

            val route = routes.single() as AppRoute.Transfers.DepositUsdc
            val expected: DepositUsdcPurpose? = Rate(fx = 1.3712, currency = CurrencyCode.CAD).toMoneyPurpose()
            assertEquals(expected, route.purpose)
            coVerify(exactly = 0) { purchaseMethodController.presentDepositOptions(popToRoot = true) }
            assertEquals(listOf(AddMoneyEvents.opened(AddMoneySource.BALANCE)), analytics.events)
        }

    @Test
    fun `PresentMoneyDeposit keeps the wallet currency at a 1 to 1 placeholder when the rate has no fraction`() =
        runTest(mainCoroutineRule.dispatcher) {
            dispatchers = TestDispatchers(testScheduler)
            setCoinbaseOnRampAvailable(false)
            val vm = createViewModel()
            val routes = mutableListOf<AppRoute>()
            val job = launch(UnconfinedTestDispatcher(testScheduler)) {
                vm.eventFlow.filterIsInstance<WalletViewModel.Event.OpenScreen>().collect { routes += it.screen }
            }

            vm.dispatchEvent(WalletViewModel.Event.PresentMoneyDeposit(Rate(fx = 0.0, currency = CurrencyCode.CAD)))
            advanceUntilIdle()
            job.cancel()

            val route = routes.single() as AppRoute.Transfers.DepositUsdc
            assertEquals(DepositUsdcPurpose.Money(currencyCode = "CAD", rate = "1/1"), route.purpose)
            coVerify(exactly = 0) { purchaseMethodController.presentDepositOptions(popToRoot = true) }
        }

    @Test
    fun `OnPreferredOnRampProviderChanged updates state`() {
        val provider = mockk<OnRampProvider.Defined>()
        val updated = WalletViewModel.updateStateForEvent(
            WalletViewModel.Event.OnPreferredOnRampProviderChanged(provider)
        )(WalletViewModel.State())
        assertEquals(provider, updated.preferredOnRampProvider)
    }
}
