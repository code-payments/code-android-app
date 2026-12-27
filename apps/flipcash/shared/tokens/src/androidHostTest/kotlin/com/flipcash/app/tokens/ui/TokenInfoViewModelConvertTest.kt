package com.flipcash.app.tokens.ui

import com.flipcash.analytics.events.TokenInfoEvents
import com.flipcash.app.analytics.RecordingAnalytics
import com.flipcash.app.analytics.analytics
import com.flipcash.analytics.CurrencyInfoMoreOption
import com.flipcash.app.core.MainCoroutineRule
import com.flipcash.app.core.dispatchers.TestDispatchers
import com.flipcash.app.funding.PurchaseMethodState
import com.flipcash.app.tokens.toMoneyPurpose
import com.flipcash.app.funding.PurchaseMethodController
import com.flipcash.app.shareable.ShareSheetController
import com.flipcash.app.tokens.TokenCoordinator
import com.flipcash.app.tokens.WithdrawEntry
import com.flipcash.app.core.AppRoute
import com.flipcash.app.core.withdrawal.isDollarWithdrawal
import com.flipcash.app.core.tokens.SwapPurpose
import com.flipcash.shared.transactionhistory.ActivityFeedCoordinator
import com.getcode.manager.BottomBarManager
import com.getcode.opencode.controllers.AccountController
import com.getcode.opencode.exchange.Exchange
import com.getcode.opencode.model.financial.CurrencyCode
import com.getcode.opencode.model.financial.DataSource
import com.getcode.opencode.model.financial.Fiat
import com.getcode.opencode.model.financial.Rate
import com.getcode.opencode.model.financial.Token
import com.getcode.opencode.model.financial.TokenResult
import com.getcode.opencode.model.financial.TokenWithBalance
import com.getcode.solana.keys.Mint
import com.getcode.util.resources.FakeResourceHelper
import io.mockk.coVerify
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * Convert on the Dollars screen is enabled only when the user holds another currency with a
 * displayable balance. Bugsnag 6ac36f88991833fd09434aad: a Dollars-only user reached the convert
 * flow with a leftover zero-balance USDC row as the only "other" holding.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class TokenInfoViewModelConvertTest {

    @get:Rule
    var mainCoroutineRule = MainCoroutineRule(UnconfinedTestDispatcher())

    private val tokenCoordinator = mockk<TokenCoordinator>(relaxed = true)
    private val exchange = mockk<Exchange>(relaxed = true)
    private val accountController = mockk<AccountController>(relaxed = true)
    private val analytics = RecordingAnalytics()
    private val balances = MutableStateFlow<List<TokenWithBalance>>(emptyList())

    private val purchases = mockk<PurchaseMethodController>(relaxed = true)
    private val withdrawal = MutableStateFlow<WithdrawEntry>(WithdrawEntry.Open)
    private val other = Mint(ByteArray(32) { 2 }.toList())

    private fun held(mint: Mint, usd: Double): TokenWithBalance {
        val token = mockk<Token>(relaxed = true) { every { address } returns mint }
        return mockk(relaxed = true) {
            every { this@mockk.token } returns token
            every { this@mockk.balance } returns Fiat(usd)
        }
    }

    @Before
    fun setUp() {
        BottomBarManager.clear()
        every { exchange.observePreferredRate() } returns
            MutableStateFlow(Rate(fx = 1.0, currency = CurrencyCode.USD))
        every { accountController.observeHasAccountFor(any()) } returns MutableStateFlow(false)
        every { tokenCoordinator.tokenBalances } returns balances
        every { tokenCoordinator.balanceForToken(any<Mint>()) } returns MutableStateFlow(Fiat.Zero)
        every { tokenCoordinator.appreciationForToken(any()) } returns MutableStateFlow(Fiat.Zero)
        coEvery { tokenCoordinator.getHistoricalMarketCapData(any(), any(), any()) } returns
            Result.success(emptyList())
        listOf(Mint.usdf, Mint.usdc, other).forEach { mint ->
            val token = mockk<Token>(relaxed = true) { every { address } returns mint }
            every { tokenCoordinator.cachedToken(mint) } returns token
            coEvery { tokenCoordinator.getTokenMetadata(mint) } returns
                Result.success(TokenResult(token, DataSource.Cache))
        }
    }

    @After
    fun tearDown() {
        BottomBarManager.clear()
    }

    private fun TestScope.openToken(
        mint: Mint,
        entries: Flow<WithdrawEntry> = withdrawal,
        resumed: Boolean = true,
    ): TokenInfoViewModel {
        val vm = TokenInfoViewModel(
            withdrawEntry = entries,
            accountController = accountController,
            tokenCoordinator = tokenCoordinator,
            exchange = exchange,
            shareController = mockk<ShareSheetController>(relaxed = true),
            resources = FakeResourceHelper(),
            purchaseMethodController = purchases,
            feedCoordinator = mockk<ActivityFeedCoordinator>(relaxed = true),
            communityController = mockk<com.flipcash.services.controllers.CommunityController> {
                io.mockk.coEvery { getCommunity(any()) } returns Result.failure(Throwable("none"))
            },
            analytics = analytics,
            dispatchers = TestDispatchers(testScheduler),
        )
        if (resumed && mint.isDollarWithdrawal) vm.dollarsEntry.launchIn(backgroundScope)
        vm.dispatchEvent(TokenInfoViewModel.Event.OnMintProvided(mint))
        advanceUntilIdle()
        return vm
    }

    private fun TestScope.openedRoutes(vm: TokenInfoViewModel): List<AppRoute> {
        val routes = mutableListOf<AppRoute>()
        vm.eventFlow.filterIsInstance<TokenInfoViewModel.Event.OpenScreen>()
            .onEach { routes += it.screen }
            .launchIn(backgroundScope)
        return routes
    }

    @Test
    fun `Convert from Dollars is disabled while balances load`() = runTest(mainCoroutineRule.dispatcher) {
        val vm = openToken(Mint.usdf)
        assertFalse(vm.stateFlow.value.canConvert)
    }

    @Test
    fun `Convert from Dollars is disabled when only Dollars is held`() = runTest(mainCoroutineRule.dispatcher) {
        balances.value = listOf(held(Mint.usdf, 5.0))
        val vm = openToken(Mint.usdf)
        val routes = openedRoutes(vm)

        assertFalse(vm.stateFlow.value.canConvert)
        vm.dispatchEvent(TokenInfoViewModel.Event.OnConvert)
        advanceUntilIdle()
        assertTrue(routes.isEmpty(), routes.toString())
    }

    @Test
    fun `Convert from Dollars is disabled when the only other holding is empty`() =
        runTest(mainCoroutineRule.dispatcher) {
            balances.value = listOf(held(Mint.usdf, 5.0), held(other, 0.0))
            val vm = openToken(Mint.usdf)
            assertFalse(vm.stateFlow.value.canConvert)
        }

    @Test
    fun `Convert from Dollars is enabled when another currency has a balance`() =
        runTest(mainCoroutineRule.dispatcher) {
            balances.value = listOf(held(Mint.usdf, 5.0), held(other, 2.0))
            val vm = openToken(Mint.usdf)
            val routes = openedRoutes(vm)

            assertTrue(vm.stateFlow.value.canConvert)
            vm.dispatchEvent(TokenInfoViewModel.Event.OnConvert)
            advanceUntilIdle()
            val route = assertIs<AppRoute.Token.Swap>(routes.single())
            assertEquals(SwapPurpose.Convert(mint = Mint.usdf, destinationMint = Mint.usdf), route.purpose)
        }

    @Test
    fun `Convert from another currency stays enabled with only Dollars held`() =
        runTest(mainCoroutineRule.dispatcher) {
            balances.value = listOf(held(Mint.usdf, 5.0))
            val vm = openToken(other)
            assertTrue(vm.stateFlow.value.canConvert)
        }

    @Test
    fun `Convert from the More sheet sends More Option Picked when it proceeds`() =
        runTest(mainCoroutineRule.dispatcher) {
            balances.value = listOf(held(Mint.usdf, 5.0), held(other, 2.0))
            val vm = openToken(Mint.usdf)

            vm.dispatchEvent(TokenInfoViewModel.Event.OnConvert)
            advanceUntilIdle()

            assertEquals(
                listOf(TokenInfoEvents.moreOptionPicked(CurrencyInfoMoreOption.CONVERT, Mint.usdf.analytics)),
                analytics.events,
            )
        }

    @Test
    fun `a Convert that is a no-op sends nothing`() = runTest(mainCoroutineRule.dispatcher) {
        balances.value = listOf(held(Mint.usdf, 5.0))
        val vm = openToken(Mint.usdf)

        vm.dispatchEvent(TokenInfoViewModel.Event.OnConvert)
        advanceUntilIdle()

        assertTrue(analytics.events.isEmpty(), analytics.events.toString())
    }

    @Test
    fun `Withdraw and Deposit each send More Option Picked from their row`() =
        runTest(mainCoroutineRule.dispatcher) {
            val vm = openToken(other)
            vm.dispatchEvent(TokenInfoViewModel.Event.OnMore)
            advanceUntilIdle()
            assertTrue(analytics.events.isEmpty(), "opening More is not a pick")

            val actions = BottomBarManager.messages.value.last().actions
            actions.single { it.testTag == "more_action_withdraw" }.onClick()
            actions.single { it.testTag == "more_action_deposit" }.onClick()

            assertEquals(
                listOf(CurrencyInfoMoreOption.WITHDRAW, CurrencyInfoMoreOption.DEPOSIT)
                    .map { TokenInfoEvents.moreOptionPicked(it, other.analytics) },
                analytics.events,
            )
        }

    private fun TestScope.tapWithdraw(vm: TokenInfoViewModel) {
        vm.dispatchEvent(TokenInfoViewModel.Event.OnMore)
        advanceUntilIdle()
        val action = BottomBarManager.messages.value.last().actions.single { it.testTag == "more_action_withdraw" }
        assertTrue(action.enabled)
        action.onClick()
        advanceUntilIdle()
    }

    @Test
    fun `Dollars opens v2 before the first entry update just like Money`() = runTest(mainCoroutineRule.dispatcher) {
        val vm = openToken(Mint.usdf, entries = emptyFlow())
        val routes = openedRoutes(vm)
        tapWithdraw(vm)
        assertEquals(AppRoute.Transfers.Withdrawal(null), routes.single())
    }

    @Test
    fun `leaving Dollars releases the entry subscription even when the wallet retains its model`() =
        runTest(mainCoroutineRule.dispatcher) {
            val vm = openToken(Mint.usdf, resumed = false)
            val screen = vm.dollarsEntry.launchIn(backgroundScope)
            withdrawal.value = WithdrawEntry.Processing
            advanceUntilIdle()
            assertEquals(1, withdrawal.subscriptionCount.value)
            assertEquals(WithdrawEntry.Processing, vm.dollarsEntry.value)
            screen.cancel()
            advanceUntilIdle()
            assertEquals(0, withdrawal.subscriptionCount.value)
            assertEquals(WithdrawEntry.Open, vm.dollarsEntry.value)
        }

    @Test
    fun `Dollars More opens Money's withdrawal route`() = runTest(mainCoroutineRule.dispatcher) {
        val vm = openToken(Mint.usdf)
        val routes = openedRoutes(vm)
        tapWithdraw(vm)
        assertEquals(AppRoute.Transfers.Withdrawal(null), routes.single())
    }

    @Test
    fun `USDC More opens Money's withdrawal route`() = runTest(mainCoroutineRule.dispatcher) {
        val vm = openToken(Mint.usdc)
        val routes = openedRoutes(vm)
        tapWithdraw(vm)
        assertEquals(AppRoute.Transfers.Withdrawal(null), routes.single())
    }

    @Test
    fun `another currency keeps its own withdrawal route`() = runTest(mainCoroutineRule.dispatcher) {
        withdrawal.value = WithdrawEntry.Processing
        val vm = openToken(other)
        val routes = openedRoutes(vm)
        tapWithdraw(vm)
        assertEquals(AppRoute.Transfers.Withdrawal(other), routes.single())
    }

    @Test
    fun `at or below the fee Dollars opens the fee tray without leaving the currency`() =
        runTest(mainCoroutineRule.dispatcher) {
            withdrawal.value = WithdrawEntry.BelowFee("$0.25")
            val vm = openToken(Mint.usdf)
            val routes = openedRoutes(vm)
            tapWithdraw(vm)
            assertTrue(routes.isEmpty())
            val tray = BottomBarManager.messages.value.last()
            assertEquals(listOf("withdraw-below-fee-add-money", "withdraw-below-fee-not-now"), tray.actions.map { it.testTag })
            tray.actions.last().onClick()
            advanceUntilIdle()
            assertTrue(routes.isEmpty())
        }

    @Test
    fun `a kept withdrawal disables Dollars and blocks a tap from an already open sheet`() =
        runTest(mainCoroutineRule.dispatcher) {
            val vm = openToken(Mint.usdf)
            val routes = openedRoutes(vm)
            vm.dispatchEvent(TokenInfoViewModel.Event.OnMore)
            advanceUntilIdle()
            val action = BottomBarManager.messages.value.last().actions.single { it.testTag == "more_action_withdraw" }
            withdrawal.value = WithdrawEntry.Processing
            advanceUntilIdle()
            action.onClick()
            advanceUntilIdle()
            assertTrue(routes.isEmpty())
            BottomBarManager.clear()
            vm.dispatchEvent(TokenInfoViewModel.Event.OnMore)
            advanceUntilIdle()
            assertFalse(BottomBarManager.messages.value.last().actions.single { it.testTag == "more_action_withdraw" }.enabled)
            withdrawal.value = WithdrawEntry.Open
            advanceUntilIdle()
            BottomBarManager.clear()
            tapWithdraw(vm)
            assertEquals(AppRoute.Transfers.Withdrawal(null), routes.single())
        }

    private fun TestScope.addMoneyFromFeeTray(balance: Fiat, onRamp: Boolean): List<AppRoute> {
        withdrawal.value = WithdrawEntry.BelowFee("$0.25")
        every { purchases.state } returns MutableStateFlow(
            PurchaseMethodState(coinbaseOnRampAvailable = onRamp, coinbaseOnRampSettled = true),
        )
        every { tokenCoordinator.balanceForToken(Mint.usdf) } returns MutableStateFlow(balance)
        every { exchange.preferredRate } returns preferred
        every { exchange.observePreferredRate() } returns MutableStateFlow(preferred)
        every { exchange.rates() } returns mapOf(preferred.currency to preferred)
        val vm = openToken(Mint.usdf)
        val routes = openedRoutes(vm)
        tapWithdraw(vm)
        BottomBarManager.messages.value.last().actions.single { it.testTag == "withdraw-below-fee-add-money" }.onClick()
        advanceUntilIdle()
        return routes
    }

    private val preferred = Rate(fx = 1.3712, currency = CurrencyCode.CAD)

    @Test
    fun `Add Money uses the preferred rate when Dollars is empty`() = runTest(mainCoroutineRule.dispatcher) {
        val routes = addMoneyFromFeeTray(Fiat.Zero, onRamp = false)
        assertEquals(AppRoute.Transfers.DepositUsdc(preferred.toMoneyPurpose()), routes.single())
    }

    @Test
    fun `Add Money uses the preferred rate when the converted balance rounds`() = runTest(mainCoroutineRule.dispatcher) {
        val routes = addMoneyFromFeeTray(Fiat(1L, CurrencyCode.USD), onRamp = false)
        assertEquals(AppRoute.Transfers.DepositUsdc(preferred.toMoneyPurpose()), routes.single())
    }

    @Test
    fun `Add Money from the fee tray keeps Dollars under the deposit options`() = runTest(mainCoroutineRule.dispatcher) {
        coEvery { purchases.presentDepositOptions(any()) } returns null
        addMoneyFromFeeTray(Fiat.Zero, onRamp = true)
        coVerify(exactly = 1) { purchases.presentDepositOptions(popToRoot = false) }
    }
}
