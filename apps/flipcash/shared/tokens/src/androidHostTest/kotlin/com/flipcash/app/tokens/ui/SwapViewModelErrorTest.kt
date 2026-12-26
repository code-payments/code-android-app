package com.flipcash.app.tokens.ui

import org.mockito.kotlin.eq
import com.getcode.opencode.model.transactions.SwapState
import com.getcode.opencode.model.core.errors.SwapError
import androidx.lifecycle.viewModelScope
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.launchIn
import com.flipcash.shared.transactionhistory.ActivityFeedCoordinator
import com.flipcash.analytics.AddMoneyMethod
import com.flipcash.analytics.Amount
import com.flipcash.analytics.PropertyValue
import com.flipcash.analytics.PurchaseMethod
import com.flipcash.analytics.State as AnalyticsState
import com.flipcash.analytics.WalletProvider
import com.flipcash.analytics.events.AddMoneyEvents
import com.flipcash.analytics.events.SwapEvents
import com.flipcash.analytics.events.WalletEvents
import com.flipcash.app.analytics.RecordingAnalytics
import com.flipcash.app.analytics.analytics
import com.flipcash.app.core.tokens.SwapPurpose
import com.flipcash.app.core.tokens.FundingSource
import com.flipcash.app.onramp.CoinbaseOnRampController
import com.flipcash.app.onramp.DeeplinkError
import com.flipcash.app.onramp.DeeplinkOnRampError
import com.flipcash.app.funding.PurchaseMethodController
import com.flipcash.services.internal.model.thirdparty.OnRampProvider
import com.flipcash.app.tokens.TokenCoordinator
import com.flipcash.app.tokens.InlineCompletion
import com.flipcash.app.tokens.BalancePollError
import com.flipcash.app.tokens.AddMoneyTimer
import com.flipcash.app.tokens.UsdcSweepMilestone
import com.flipcash.app.tokens.BalancePoller
import com.flipcash.app.tokens.UsdcDepositSweep
import com.flipcash.services.user.UserManager
import com.getcode.manager.BottomBarManager
import com.getcode.opencode.controllers.AccountController
import com.getcode.opencode.controllers.TransactionOperations
import com.getcode.opencode.exchange.Exchange
import com.getcode.opencode.exchange.VerifiedFiat
import com.getcode.opencode.exchange.VerifiedFiatCalculator
import com.getcode.opencode.internal.solana.model.SwapId
import com.getcode.opencode.model.accounts.AccountCluster
import com.getcode.opencode.model.financial.Fiat
import com.getcode.opencode.model.financial.Currency
import com.getcode.opencode.model.financial.CurrencyCode
import com.getcode.opencode.model.financial.Limits
import com.getcode.opencode.model.financial.Rate
import com.getcode.opencode.model.financial.SendLimit
import com.getcode.opencode.model.financial.LocalFiat
import com.getcode.solana.keys.Mint
import com.getcode.solana.keys.base58
import com.getcode.opencode.model.financial.Token
import com.getcode.opencode.model.financial.TokenWithBalance
import com.getcode.opencode.utils.generate
import com.getcode.solana.keys.PublicKey
import com.getcode.util.resources.FakeResourceHelper
import com.flipcash.app.core.MainCoroutineRule
import com.flipcash.app.core.dispatchers.TestDispatchers
import com.flipcash.app.onramp.OrderDeliveryResult
import com.flipcash.app.onramp.PhantomSwapResult
import com.flipcash.app.onramp.PhantomWalletController
import com.flipcash.app.userflags.UserFlagsCoordinator
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import io.mockk.verify
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlin.time.TestTimeSource
import com.flipcash.app.onramp.CoinbaseOnRampMilestone
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import org.mockito.kotlin.stub
import org.mockito.kotlin.whenever
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class SwapViewModelErrorTest {

    @get:Rule
    var mainCoroutineRule = MainCoroutineRule(UnconfinedTestDispatcher())

    private val userManager = mockk<UserManager>(relaxed = true)
    private val accountController = mockk<AccountController>(relaxed = true)
    private val exchange = mockk<Exchange>(relaxed = true)
    private val verifiedFiatCalculator = mockk<VerifiedFiatCalculator>(relaxed = true)
    // Mockito for Result-returning methods (MockK double-boxes Result inline class)
    private val transactionController: TransactionOperations = mock()
    private val resources = FakeResourceHelper()
    private val tokenCoordinator = mockk<TokenCoordinator>(relaxed = true)
    private val feedCoordinator = mockk<ActivityFeedCoordinator>(relaxed = true)
    private val analytics = RecordingAnalytics()
    private val purchaseMethodController = mockk<PurchaseMethodController>(relaxed = true)
    private val coinbaseOnRampController = mockk<CoinbaseOnRampController>(relaxed = true)
    private val phantomWalletController = mockk<PhantomWalletController>(relaxed = true)
    private val userFlagsCoordinator = mockk<UserFlagsCoordinator>(relaxed = true)
    private val usdcDepositSweep = mockk<UsdcDepositSweep>(relaxed = true)
    private val balancePoller = mockk<BalancePoller>(relaxed = true)
    private val timeSource = TestTimeSource()
    private val addMoneyTimer = AddMoneyTimer(timeSource)
    private val coinbaseMilestones = MutableSharedFlow<CoinbaseOnRampMilestone>(extraBufferCapacity = 4)
    private val sweepMilestones = MutableSharedFlow<UsdcSweepMilestone>(extraBufferCapacity = 2)

    private val accountCluster = mockk<AccountCluster>(relaxed = true)

    private lateinit var dispatchers: TestDispatchers

    @Before
    fun setUp() {
        BottomBarManager.clear()

        // Mock PublicKey.generate() to prevent Ed25519 native lib load
        // (TransactionController.buy default param evaluates SwapFundingSource.SubmitIntent which calls Ed25519)
        mockkStatic("com.getcode.opencode.utils.PublicKeyKt")
        every { PublicKey.generate() } returns mockk<PublicKey>(relaxed = true)

        every { userManager.accountCluster } returns accountCluster
        every { coinbaseOnRampController.milestones } returns coinbaseMilestones
        every { usdcDepositSweep.milestones } returns sweepMilestones

        // A Get asks whether the mint already has a token account to decide first-buy vs top-up.
        // Nothing here exercises that branch, so answer "no" rather than leaving it on a relaxed
        // mock's empty flow.
        every { accountController.observeHasAccountFor(any()) } returns MutableStateFlow(false)

        // Stub limits StateFlow so init block doesn't NPE on null flow
        whenever(transactionController.limits).thenReturn(MutableStateFlow(null))

        // A Get seeds its funding source from the first non-empty balance snapshot. Serve one
        // right away so that chain finishes: it awaits the snapshot inside the shared event
        // bus's collector, and a collector parked there would stall every later dispatch. The
        // relaxed balance isn't displayable, so nothing is actually seeded.
        every { tokenCoordinator.tokenBalances } returns
            MutableStateFlow(listOf(mockk<TokenWithBalance>(relaxed = true)))
    }

    @After
    fun tearDown() {
        BottomBarManager.clear()
        unmockkStatic("com.getcode.opencode.utils.PublicKeyKt")
    }

    private fun createViewModel(): SwapViewModel {
        return SwapViewModel(
            userManager = userManager,
            accountController = accountController,
            exchange = exchange,
            verifiedFiatCalculator = verifiedFiatCalculator,
            transactionController = transactionController,
            resources = resources,
            tokenCoordinator = tokenCoordinator,
            feedCoordinator = feedCoordinator,
            analytics = analytics,
            purchaseMethodController = purchaseMethodController,
            coinbaseOnRampController = coinbaseOnRampController,
            phantomWalletController = phantomWalletController,
            dispatchers = dispatchers,
            userFlags = userFlagsCoordinator,
            usdcDepositSweep = usdcDepositSweep,
            balancePoller = balancePoller,
            addMoneyTimer = addMoneyTimer,
        )
    }

    @Test
    fun `buy failure shows buySellFailed error`() = runTest(mainCoroutineRule.dispatcher) {
        dispatchers = TestDispatchers(testScheduler)
        transactionController.stub {
            onBlocking { buy(any(), any(), anyOrNull(), anyOrNull(), any(), anyOrNull(), anyOrNull()) } doReturn
                Result.failure(RuntimeException("buy failed"))
        }

        val token = mockk<Token>(relaxed = true) {
            every { address } returns Mint.usdf
        }
        val tokenWithBalance = mockk<TokenWithBalance>(relaxed = true) {
            every { this@mockk.token } returns token
        }
        val amount = VerifiedFiat(mockk<LocalFiat>(relaxed = true), null)

        val vm = createViewModel()
        vm.dispatchEvent(SwapViewModel.Event.OnPurposeChanged(SwapPurpose.Buy(mockk(relaxed = true))))
        vm.dispatchEvent(SwapViewModel.Event.OnSelectedTokenChanged(tokenWithBalance))
        // A straight reserves buy funds itself from the target token; without this the
        // ViewModel short-circuits before ever calling transactionController.buy.
        vm.dispatchEvent(SwapViewModel.Event.OnFundingTokenResolved(tokenWithBalance))
        vm.dispatchEvent(SwapViewModel.Event.ProceedWithPurchase(amount))
        advanceUntilIdle()

        assertTrue(BottomBarManager.messages.value.any { it.title == "error_title_buySellFailed" })

        val result = analytics.events.single { it.name == "Token Purchase With Reserves" }
        assertIs<PropertyValue.Number>(result.properties["Fiat"])
        // The amount block is the net of the entry and its fee; only its shape is fixed here.
        val amountKeys = setOf("Fiat", "Currency", "USDC", "Quarks")
        val expected = SwapEvents.purchase(
            PurchaseMethod.RESERVES,
            Mint.usdf.base58(),
            amount = Amount(fiat = 0.0, currency = "", usdc = 0.0, quarks = 0),
            error = "buy failed",
        )
        assertEquals(
            expected.copy(properties = expected.properties - amountKeys),
            result.copy(properties = result.properties - amountKeys),
        )
    }

    @Test
    fun `a buy paid with a held currency tracks Token Purchase With Currency`() = runTest(mainCoroutineRule.dispatcher) {
        dispatchers = TestDispatchers(testScheduler)
        transactionController.stub {
            onBlocking { swap(any(), any(), anyOrNull(), any(), any(), anyOrNull(), any(), anyOrNull()) } doReturn
                Result.failure(RuntimeException("swap failed"))
        }

        val target = mockk<Token>(relaxed = true) { every { address } returns Mint.usdf }
        val targetWithBalance = mockk<TokenWithBalance>(relaxed = true) {
            every { this@mockk.token } returns target
        }
        val fundingMint = Mint(ByteArray(32) { 3 }.toList())
        val funding = mockk<Token>(relaxed = true) { every { address } returns fundingMint }
        val fundingWithBalance = mockk<TokenWithBalance>(relaxed = true) {
            every { this@mockk.token } returns funding
        }
        val amount = VerifiedFiat(mockk<LocalFiat>(relaxed = true), null)

        val vm = createViewModel()
        vm.dispatchEvent(SwapViewModel.Event.OnPurposeChanged(SwapPurpose.Buy(mockk(relaxed = true))))
        vm.dispatchEvent(SwapViewModel.Event.OnSelectedTokenChanged(targetWithBalance))
        vm.dispatchEvent(SwapViewModel.Event.OnFundingTokenResolved(fundingWithBalance))
        vm.dispatchEvent(SwapViewModel.Event.ProceedWithPurchase(amount))
        advanceUntilIdle()

        val result = analytics.events.single { it.name == "Token Purchase With Currency" }
        assertEquals(PropertyValue.Text("swap failed"), result.properties["Error"])
        assertTrue(analytics.events.none { it.name == "Token Purchase With Reserves" })
    }

    @Test
    fun `sell failure shows buySellFailed error`() = runTest(mainCoroutineRule.dispatcher) {
        dispatchers = TestDispatchers(testScheduler)
        // Ensure balance check passes so the sell call is reached
        every { tokenCoordinator.balanceForToken(any<Token>()) } returns Fiat(999_999.0)
        whenever(transactionController.sell(any(), any(), any(), anyOrNull(), any(), any()))
            .thenReturn(Result.failure(RuntimeException("sell failed")))

        val token = mockk<Token>(relaxed = true) {
            every { address } returns Mint.usdf
        }
        val tokenWithBalance = mockk<TokenWithBalance>(relaxed = true) {
            every { this@mockk.token } returns token
        }
        val amount = VerifiedFiat(mockk<LocalFiat>(relaxed = true), null)

        val vm = createViewModel()
        vm.dispatchEvent(SwapViewModel.Event.OnPurposeChanged(SwapPurpose.Sell(mockk(relaxed = true))))
        vm.dispatchEvent(SwapViewModel.Event.OnSelectedTokenChanged(tokenWithBalance))
        vm.dispatchEvent(SwapViewModel.Event.ProceedWithSale(amount))
        advanceUntilIdle()

        assertTrue(BottomBarManager.messages.value.any { it.title == "error_title_buySellFailed" })

        val result = analytics.events.single { it.name == "Token Sell" }
        assertIs<PropertyValue.Number>(result.properties["Fee"])
        // The amount and fee are computed off launchpad metadata the relaxed token mock doesn't
        // model; only their shape is fixed here.
        val amountKeys = setOf("Fiat", "Currency", "USDC", "Quarks", "Fee")
        val expected = SwapEvents.sell(
            mint = Mint.usdf.base58(),
            amount = Amount(fiat = 0.0, currency = "", usdc = 0.0, quarks = 0),
            fee = 0.0,
            error = "sell failed",
        )
        assertEquals(
            expected.copy(properties = expected.properties - amountKeys),
            result.copy(properties = result.properties - amountKeys),
        )
    }

    @Test
    fun `coinbase deposit waits for delivery before sweeping`() = runTest(mainCoroutineRule.dispatcher) {
        dispatchers = TestDispatchers(testScheduler)
        every { tokenCoordinator.balanceForToken(Mint.usdf) } returns MutableStateFlow(Fiat.Zero)
        coEvery { coinbaseOnRampController.awaitOrderDelivered("order-1") } returns
            OrderDeliveryResult.Delivered(txHash = "sig")

        val vm = createViewModel()
        vm.dispatchEvent(SwapViewModel.Event.DepositSubmitted(orderId = "order-1"))
        advanceUntilIdle()

        // Coinbase delivery must be confirmed on-chain before the sweep runs.
        coVerify { coinbaseOnRampController.awaitOrderDelivered("order-1") }
        verify { usdcDepositSweep.execute(accountCluster) }
    }

    @Test
    fun `coinbase deposit does not sweep when delivery fails`() = runTest(mainCoroutineRule.dispatcher) {
        dispatchers = TestDispatchers(testScheduler)
        every { tokenCoordinator.balanceForToken(Mint.usdf) } returns MutableStateFlow(Fiat.Zero)
        coEvery { coinbaseOnRampController.awaitOrderDelivered("order-2") } returns
            OrderDeliveryResult.Failed

        val vm = createViewModel()
        vm.dispatchEvent(SwapViewModel.Event.DepositSubmitted(orderId = "order-2"))
        advanceUntilIdle()

        verify(exactly = 0) { usdcDepositSweep.execute(any()) }
    }

    // --- In-place completion ----------------------------------------------------------------

    private val swapId = com.getcode.opencode.internal.solana.model.SwapId(ByteArray(32) { 3 }.toList())

    private fun SwapViewModel.primeForSell() {
        val token = mockk<Token>(relaxed = true) { every { address } returns Mint.usdf }
        val tokenWithBalance = mockk<TokenWithBalance>(relaxed = true) {
            every { this@mockk.token } returns token
        }
        dispatchEvent(SwapViewModel.Event.OnPurposeChanged(SwapPurpose.Sell(mockk(relaxed = true))))
        dispatchEvent(SwapViewModel.Event.OnSelectedTokenChanged(tokenWithBalance))
        dispatchEvent(SwapViewModel.Event.UpdateSellState(loading = true))
    }

    private fun SwapViewModel.collectEvents(): MutableList<SwapViewModel.Event> {
        val seen = mutableListOf<SwapViewModel.Event>()
        eventFlow.onEach { seen += it }.launchIn(viewModelScope)
        return seen
    }

    @Test
    fun `fast success skips Processing, holds success, then exits`() = runTest(mainCoroutineRule.dispatcher) {
        dispatchers = TestDispatchers(testScheduler)
        transactionController.stub {
            onBlocking {
                pollSwapForState(any(), any(), any(), eq(InlineCompletion.FAST_POLL_ATTEMPTS), eq(InlineCompletion.FAST_POLL_INTERVAL))
            } doReturn Result.success(mockk(relaxed = true))
        }
        val vm = createViewModel().also { it.primeForSell() }
        val seen = vm.collectEvents()

        vm.dispatchEvent(SwapViewModel.Event.OnSwapIdChanged(swapId, SwapViewModel.Event.ConfirmButton.Sell))
        runCurrent()

        assertTrue(vm.stateFlow.value.sellProgress.success)
        assertTrue(seen.none { it is SwapViewModel.Event.OnTransactionSuccessful })

        advanceTimeBy(InlineCompletion.SUCCESS_HOLD + 1.milliseconds)
        runCurrent()

        assertTrue(seen.any { it is SwapViewModel.Event.OnTransactionSuccessful })
        assertTrue(seen.none { it is SwapViewModel.Event.ProcessingTakingLonger })
    }

    @Test
    fun `fast window timeout navigates to Processing and keeps the remaining budget`() = runTest(mainCoroutineRule.dispatcher) {
        dispatchers = TestDispatchers(testScheduler)
        transactionController.stub {
            onBlocking {
                pollSwapForState(any(), any(), any(), eq(InlineCompletion.FAST_POLL_ATTEMPTS), eq(InlineCompletion.FAST_POLL_INTERVAL))
            } doReturn Result.failure(SwapError.Timeout())
            onBlocking {
                pollSwapForState(any(), any(), any(), eq(InlineCompletion.SWAP_SLOW_ATTEMPTS), eq(InlineCompletion.SLOW_POLL_INTERVAL))
            } doReturn Result.success(mockk(relaxed = true))
        }
        val vm = createViewModel().also { it.primeForSell() }
        val seen = vm.collectEvents()

        vm.dispatchEvent(SwapViewModel.Event.OnSwapIdChanged(swapId, SwapViewModel.Event.ConfirmButton.Sell))
        runCurrent()

        assertTrue(seen.any { it is SwapViewModel.Event.ProcessingTakingLonger })
        assertTrue(vm.stateFlow.value.processingProgress.success)
        assertTrue(seen.none { it is SwapViewModel.Event.OnTransactionSuccessful })
        assertEquals(85, InlineCompletion.SWAP_SLOW_ATTEMPTS)
        assertEquals(20, InlineCompletion.FAST_POLL_ATTEMPTS)
    }

    @Test
    fun `unknown swap state in the fast window is a slow path, not a failure`() = runTest(mainCoroutineRule.dispatcher) {
        dispatchers = TestDispatchers(testScheduler)
        transactionController.stub {
            onBlocking {
                pollSwapForState(any(), any(), any(), eq(InlineCompletion.FAST_POLL_ATTEMPTS), eq(InlineCompletion.FAST_POLL_INTERVAL))
            } doReturn Result.failure(SwapError.UnknownState())
            onBlocking {
                pollSwapForState(any(), any(), any(), eq(InlineCompletion.SWAP_SLOW_ATTEMPTS), eq(InlineCompletion.SLOW_POLL_INTERVAL))
            } doReturn Result.failure(SwapError.Timeout())
        }
        val vm = createViewModel().also { it.primeForSell() }
        val seen = vm.collectEvents()

        vm.dispatchEvent(SwapViewModel.Event.OnSwapIdChanged(swapId, SwapViewModel.Event.ConfirmButton.Sell))
        runCurrent()

        assertTrue(seen.any { it is SwapViewModel.Event.ProcessingTakingLonger })
        assertTrue(BottomBarManager.messages.value.none { it.title == "error_title_buySellFailed" })
    }

    @Test
    fun `terminal failure in the fast window stays put, shows the error and resets the button`() = runTest(mainCoroutineRule.dispatcher) {
        dispatchers = TestDispatchers(testScheduler)
        transactionController.stub {
            onBlocking {
                pollSwapForState(any(), any(), any(), eq(InlineCompletion.FAST_POLL_ATTEMPTS), eq(InlineCompletion.FAST_POLL_INTERVAL))
            } doReturn Result.failure(SwapError.Terminal(SwapState.FAILED))
        }
        val vm = createViewModel().also { it.primeForSell() }
        val seen = vm.collectEvents()

        vm.dispatchEvent(SwapViewModel.Event.OnSwapIdChanged(swapId, SwapViewModel.Event.ConfirmButton.Sell))
        runCurrent()

        assertTrue(BottomBarManager.messages.value.any { it.title == "error_title_buySellFailed" })
        assertEquals(false, vm.stateFlow.value.sellProgress.loading)
        assertEquals(false, vm.stateFlow.value.sellProgress.success)
        assertTrue(seen.none { it is SwapViewModel.Event.ProcessingTakingLonger })
        assertTrue(seen.none { it is SwapViewModel.Event.OnTransactionSuccessful })
    }

    // --- Phantom add-money completes in place -------------------------------------------------

    private val usdfBalance = MutableStateFlow(Fiat.Zero)

    /** A Phantom add-money confirm whose wallet call resolves with [result]. */
    private fun phantomConfirm(result: PhantomSwapResult): SwapViewModel {
        every { exchange.preferredRate } returns Rate.oneToOne
        every { tokenCoordinator.balanceForToken(Mint.usdf) } returns usdfBalance
        coEvery {
            verifiedFiatCalculator.compute(any(), any(), any(), any(), any())
        } returns Result.success(
            VerifiedFiat(LocalFiat.fromUsd(usdf = Fiat(12.0, CurrencyCode.USD)), null)
        )
        coEvery { phantomWalletController.executeSwap(any(), any(), any(), any()) } returns
            Result.success(result)

        val token = mockk<Token>(relaxed = true) { every { address } returns Mint.usdf }
        val tokenWithBalance = mockk<TokenWithBalance>(relaxed = true) {
            every { this@mockk.token } returns token
        }
        return createViewModel().also { vm ->
            vm.dispatchEvent(
                SwapViewModel.Event.OnPurposeChanged(
                    SwapPurpose.Buy(Mint.usdf, fundingSource = FundingSource.Phantom)
                )
            )
            vm.dispatchEvent(SwapViewModel.Event.OnSelectedTokenChanged(tokenWithBalance))
            vm.amountDelegate.setAmount(12.0)
        }
    }

    private fun stubUsdfPoll(attempts: Int, interval: kotlin.time.Duration, result: Result<Fiat>) {
        coEvery {
            balancePoller.awaitBalanceChange(Mint.usdf, any(), any(), attempts, interval)
        } returns result
    }

    @Test
    fun `phantom token buy completes in place through the swap poll`() = runTest(mainCoroutineRule.dispatcher) {
        dispatchers = TestDispatchers(testScheduler)
        transactionController.stub {
            onBlocking {
                pollSwapForState(any(), any(), any(), eq(InlineCompletion.FAST_POLL_ATTEMPTS), eq(InlineCompletion.FAST_POLL_INTERVAL))
            } doReturn Result.success(mockk(relaxed = true))
        }
        val vm = phantomConfirm(PhantomSwapResult.WithSwapId(swapId))
        val seen = vm.collectEvents()

        vm.dispatchEvent(SwapViewModel.Event.ConfirmPhantomTransaction)
        runCurrent()

        assertTrue(vm.stateFlow.value.buyProgress.success)
        advanceTimeBy(InlineCompletion.SUCCESS_HOLD + 1.milliseconds)
        runCurrent()
        assertTrue(seen.any { it is SwapViewModel.Event.OnTransactionSuccessful })
        assertTrue(seen.none { it is SwapViewModel.Event.ProcessingTakingLonger })
    }

    @Test
    fun `phantom token buy stops on a denied swap without falling back`() = runTest(mainCoroutineRule.dispatcher) {
        dispatchers = TestDispatchers(testScheduler)
        transactionController.stub {
            onBlocking {
                pollSwapForState(any(), any(), any(), eq(InlineCompletion.FAST_POLL_ATTEMPTS), eq(InlineCompletion.FAST_POLL_INTERVAL))
            } doReturn Result.failure(SwapError.AccessDenied("swap", "denied"))
        }
        val vm = phantomConfirm(PhantomSwapResult.WithSwapId(swapId))
        val seen = vm.collectEvents()

        vm.dispatchEvent(SwapViewModel.Event.ConfirmPhantomTransaction)
        runCurrent()

        assertTrue(seen.none { it is SwapViewModel.Event.ProcessingTakingLonger })
        assertTrue(seen.none { it is SwapViewModel.Event.OnTransactionSuccessful })
        assertEquals(false, vm.stateFlow.value.buyProgress.loading)
        assertTrue(BottomBarManager.messages.value.any { it.title == "error_title_buySellFailed" })
    }

    @Test
    fun `phantom usdf deposit completes in place when the balance rises within the fast window`() =
        runTest(mainCoroutineRule.dispatcher) {
            dispatchers = TestDispatchers(testScheduler)
            stubUsdfPoll(InlineCompletion.FAST_POLL_ATTEMPTS, InlineCompletion.FAST_POLL_INTERVAL, Result.success(Fiat(12.0)))
            val vm = phantomConfirm(PhantomSwapResult.DepositCompleted(12_000_000))
            val seen = vm.collectEvents()

            vm.dispatchEvent(SwapViewModel.Event.ConfirmPhantomTransaction)
            runCurrent()

            assertTrue(vm.stateFlow.value.buyProgress.success)
            assertTrue(seen.none { it is SwapViewModel.Event.ProcessingTakingLonger })
            advanceTimeBy(InlineCompletion.SUCCESS_HOLD + 1.milliseconds)
            runCurrent()
            assertTrue(seen.any { it is SwapViewModel.Event.OnTransactionSuccessful })
            // The baseline was captured before the wallet was asked to sign.
            coVerify {
                balancePoller.awaitBalanceChange(Mint.usdf, Fiat.Zero, any(), InlineCompletion.FAST_POLL_ATTEMPTS, InlineCompletion.FAST_POLL_INTERVAL)
            }
        }

    @Test
    fun `phantom usdf deposit timeout falls back to Processing with the remaining budget`() =
        runTest(mainCoroutineRule.dispatcher) {
            dispatchers = TestDispatchers(testScheduler)
            stubUsdfPoll(
                InlineCompletion.FAST_POLL_ATTEMPTS,
                InlineCompletion.FAST_POLL_INTERVAL,
                Result.failure(BalancePollError.Timeout(Mint.usdf, InlineCompletion.FAST_POLL_ATTEMPTS)),
            )
            stubUsdfPoll(InlineCompletion.BALANCE_SLOW_ATTEMPTS, InlineCompletion.SLOW_POLL_INTERVAL, Result.success(Fiat(12.0)))
            val vm = phantomConfirm(PhantomSwapResult.DepositCompleted(12_000_000))
            val seen = vm.collectEvents()

            vm.dispatchEvent(SwapViewModel.Event.ConfirmPhantomTransaction)
            runCurrent()

            assertTrue(seen.any { it is SwapViewModel.Event.ProcessingTakingLonger })
            assertTrue(vm.stateFlow.value.processingProgress.success)
            assertTrue(seen.none { it is SwapViewModel.Event.OnTransactionSuccessful })
            assertEquals(295, InlineCompletion.BALANCE_SLOW_ATTEMPTS)
            coVerify {
                balancePoller.awaitBalanceChange(Mint.usdf, any(), any(), InlineCompletion.BALANCE_SLOW_ATTEMPTS, InlineCompletion.SLOW_POLL_INTERVAL)
            }
        }

    @Test
    fun `phantom usdf deposit poll failure other than a timeout stays on the confirm screen`() =
        runTest(mainCoroutineRule.dispatcher) {
            dispatchers = TestDispatchers(testScheduler)
            stubUsdfPoll(InlineCompletion.FAST_POLL_ATTEMPTS, InlineCompletion.FAST_POLL_INTERVAL, Result.failure(RuntimeException("rpc")))
            val vm = phantomConfirm(PhantomSwapResult.DepositCompleted(12_000_000))
            val seen = vm.collectEvents()

            vm.dispatchEvent(SwapViewModel.Event.ConfirmPhantomTransaction)
            runCurrent()

            assertTrue(seen.none { it is SwapViewModel.Event.ProcessingTakingLonger })
            assertEquals(false, vm.stateFlow.value.buyProgress.loading)
            assertTrue(BottomBarManager.messages.value.any { it.title == "error_title_buySellFailed" })
        }

    // --- Wallet (Phantom) events -----------------------------------------------------------

    @Test
    fun `connecting phantom successfully tracks Wallet Connect`() = runTest(mainCoroutineRule.dispatcher) {
        dispatchers = TestDispatchers(testScheduler)
        coEvery { phantomWalletController.connectWallet() } returns Result.success(Unit)

        val vm = createViewModel()
        vm.dispatchEvent(SwapViewModel.Event.StartPhantomCeremony)
        advanceUntilIdle()

        assertEquals(
            WalletEvents.connect(OnRampProvider.Phantom.analytics),
            analytics.events.single(),
        )
    }

    @Test
    fun `user rejecting the phantom connect tracks Wallet Cancel`() = runTest(mainCoroutineRule.dispatcher) {
        dispatchers = TestDispatchers(testScheduler)
        coEvery { phantomWalletController.connectWallet() } returns Result.failure(
            DeeplinkOnRampError.WalletProvidedError(
                DeeplinkError.UserRejectedRequest,
                message = "User cancelled connection",
            )
        )

        val vm = createViewModel()
        vm.dispatchEvent(SwapViewModel.Event.StartPhantomCeremony)
        advanceUntilIdle()

        assertEquals(
            WalletEvents.cancel(OnRampProvider.Phantom.analytics),
            analytics.events.single(),
        )
    }

    @Test
    fun `a failed send during the phantom connect tracks Wallet Transactions Failed`() =
        runTest(mainCoroutineRule.dispatcher) {
            dispatchers = TestDispatchers(testScheduler)
            coEvery { phantomWalletController.connectWallet() } returns Result.failure(
                DeeplinkOnRampError.FailedToSendTransaction(code = 7L, message = "boom")
            )

            val vm = createViewModel()
            vm.dispatchEvent(SwapViewModel.Event.StartPhantomCeremony)
            advanceUntilIdle()

            assertEquals(
                WalletEvents.transactionsFailed(OnRampProvider.Phantom.analytics),
                analytics.events.single { it.name == "Wallet: Transactions Failed" },
            )
        }

    @Test
    fun `confirming a phantom transaction tracks Wallet Request Amount with the token amount`() =
        runTest(mainCoroutineRule.dispatcher) {
            dispatchers = TestDispatchers(testScheduler)
            every { exchange.preferredRate } returns Rate.oneToOne

            val verifiedFiat = VerifiedFiat(
                LocalFiat.fromUsd(usdf = Fiat(12.0, CurrencyCode.USD)),
                null,
            )
            coEvery {
                verifiedFiatCalculator.compute(any(), any(), any(), any(), any())
            } returns Result.success(verifiedFiat)

            val token = mockk<Token>(relaxed = true) {
                every { address } returns Mint.usdf
            }
            val tokenWithBalance = mockk<TokenWithBalance>(relaxed = true) {
                every { this@mockk.token } returns token
            }

            // Fail the swap after the pre-sign callback fires, rather than succeeding — a
            // successful WithSwapId result drives an unrelated swap-polling collector that
            // would need its own mocking and isn't part of what this test is checking.
            val swapId = SwapId(ByteArray(32) { 0 }.toList())
            coEvery {
                phantomWalletController.executeSwap(any(), any(), any(), any())
            } coAnswers {
                val onBeforeSign = arg<(suspend (SwapId) -> Unit)?>(3)
                onBeforeSign?.invoke(swapId)
                Result.failure(DeeplinkOnRampError.FailedToCreateTransaction(message = "boom"))
            }

            val vm = createViewModel()
            vm.dispatchEvent(
                SwapViewModel.Event.OnPurposeChanged(
                    SwapPurpose.Buy(Mint.usdf, fundingSource = FundingSource.Phantom)
                )
            )
            vm.dispatchEvent(SwapViewModel.Event.OnSelectedTokenChanged(tokenWithBalance))
            vm.amountDelegate.setAmount(12.0)
            vm.dispatchEvent(SwapViewModel.Event.ConfirmPhantomTransaction)
            advanceUntilIdle()

            assertEquals(
                WalletEvents.requestAmount(
                    OnRampProvider.Phantom.analytics,
                    verifiedFiat.localFiat.underlyingTokenAmount.analytics,
                ),
                analytics.events.single { it.name == "Wallet: Request Amount" },
            )
        }

    @Test
    fun `a failed Coinbase delivery tracks Add Money as a failure`() = runTest(mainCoroutineRule.dispatcher) {
        dispatchers = TestDispatchers(testScheduler)
        every { tokenCoordinator.balanceForToken(Mint.usdf) } returns MutableStateFlow(Fiat.Zero)
        coEvery { coinbaseOnRampController.awaitOrderDelivered("order-3") } returns
            OrderDeliveryResult.Failed

        val vm = createViewModel()
        vm.dispatchEvent(
            SwapViewModel.Event.OnPurposeChanged(SwapPurpose.Buy(Mint.usdf, fundingSource = FundingSource.Coinbase))
        )
        vm.dispatchEvent(SwapViewModel.Event.DepositSubmitted(orderId = "order-3"))
        advanceUntilIdle()

        val result = analytics.events.single { it.name == "Add Money" }
        // The amount block is the net of the entry and its fee; only its shape is fixed here.
        assertIs<PropertyValue.Number>(result.properties["Fiat"])
        val amountKeys = setOf("Fiat", "Currency", "USDC", "Quarks", "Exchange Rate", "Mint")
        assertEquals(
            AddMoneyEvents.result(AddMoneyMethod.COINBASE, AnalyticsState.FAILURE, amount = null, error = "Order delivery failed"),
            result.copy(properties = result.properties - amountKeys),
        )
    }

    // --- Coinbase phase times ------------------------------------------------------------------
    //
    // Placing the order runs through Coinbase's JWT and order APIs, which this suite doesn't stand
    // up, so these tests open the timer and mark the order themselves, as OnAmountConfirmed and
    // placeOrderAndStartPayment do.

    private val amountKeys = setOf("Fiat", "Currency", "USDC", "Quarks", "Exchange Rate", "Mint")

    private fun SwapViewModel.buyUsdfWith(fundingSource: FundingSource) = dispatchEvent(
        SwapViewModel.Event.OnPurposeChanged(SwapPurpose.Buy(Mint.usdf, fundingSource = fundingSource))
    )

    /** Confirms the amount, then walks Coinbase's checkout through polling_success. */
    private suspend fun TestScope.payThroughCoinbase() {
        addMoneyTimer.start()
        timeSource += 100.milliseconds
        addMoneyTimer.mark(AddMoneyTimer.Moment.ORDER_PLACED)
        timeSource += 200.milliseconds
        coinbaseMilestones.emit(CoinbaseOnRampMilestone.PaymentAuthorized)
        runCurrent()
        timeSource += 300.milliseconds
        coinbaseMilestones.emit(CoinbaseOnRampMilestone.PaymentCompleted)
        runCurrent()
        timeSource += 400.milliseconds
    }

    @Test
    fun `a coinbase purchase sends Add Money with every phase time`() = runTest(mainCoroutineRule.dispatcher) {
        dispatchers = TestDispatchers(testScheduler)
        val usdf = MutableStateFlow(Fiat.Zero)
        every { tokenCoordinator.balanceForToken(Mint.usdf) } returns usdf
        coEvery { coinbaseOnRampController.awaitOrderDelivered("order-5") } returns
            OrderDeliveryResult.Delivered(txHash = "sig")

        val vm = createViewModel()
        vm.buyUsdfWith(FundingSource.Coinbase)
        runCurrent()
        payThroughCoinbase()

        vm.dispatchEvent(SwapViewModel.Event.DepositSubmitted(orderId = "order-5"))
        runCurrent()
        sweepMilestones.emit(UsdcSweepMilestone.UsdcSeen)
        runCurrent()
        timeSource += 500.milliseconds
        sweepMilestones.emit(UsdcSweepMilestone.Swapped)
        runCurrent()
        timeSource += 600.milliseconds
        usdf.value = Fiat(12.0)
        advanceUntilIdle()

        val result = analytics.events.single { it.name == "Add Money" }
        assertEquals(
            AddMoneyEvents.result(
                method = AddMoneyMethod.COINBASE,
                state = AnalyticsState.SUCCESS,
                amount = null,
                error = null,
                orderTimeMillis = 100,
                paymentTimeMillis = 200,
                coinbaseTimeMillis = 300,
                depositTimeMillis = 400,
                swapTimeMillis = 500,
                creditTimeMillis = 600,
                totalTimeMillis = 2_100,
            ),
            result.copy(properties = result.properties - amountKeys),
        )
    }

    @Test
    fun `a failed coinbase delivery sends the phases that completed and the total`() =
        runTest(mainCoroutineRule.dispatcher) {
            dispatchers = TestDispatchers(testScheduler)
            every { tokenCoordinator.balanceForToken(Mint.usdf) } returns MutableStateFlow(Fiat.Zero)
            coEvery { coinbaseOnRampController.awaitOrderDelivered("order-6") } returns
                OrderDeliveryResult.Failed

            val vm = createViewModel()
            vm.buyUsdfWith(FundingSource.Coinbase)
            runCurrent()
            payThroughCoinbase()

            vm.dispatchEvent(SwapViewModel.Event.DepositSubmitted(orderId = "order-6"))
            advanceUntilIdle()

            val result = analytics.events.single { it.name == "Add Money" }
            assertEquals(
                AddMoneyEvents.result(
                    method = AddMoneyMethod.COINBASE,
                    state = AnalyticsState.FAILURE,
                    amount = null,
                    error = "Order delivery failed",
                    orderTimeMillis = 100,
                    paymentTimeMillis = 200,
                    coinbaseTimeMillis = 300,
                    totalTimeMillis = 1_000,
                ),
                result.copy(properties = result.properties - amountKeys),
            )
        }

    @Test
    fun `a phantom deposit sends Add Money without phase times`() = runTest(mainCoroutineRule.dispatcher) {
        dispatchers = TestDispatchers(testScheduler)
        val usdf = MutableStateFlow(Fiat.Zero)
        every { tokenCoordinator.balanceForToken(Mint.usdf) } returns usdf

        val vm = createViewModel()
        vm.buyUsdfWith(FundingSource.Phantom)
        runCurrent()
        // A Coinbase attempt left open earlier in the session must not leak into this send.
        payThroughCoinbase()

        vm.dispatchEvent(SwapViewModel.Event.DepositSubmitted(orderId = null))
        runCurrent()
        usdf.value = Fiat(12.0)
        advanceUntilIdle()

        val result = analytics.events.single { it.name == "Add Money" }
        assertEquals(
            AddMoneyEvents.result(AddMoneyMethod.PHANTOM, AnalyticsState.SUCCESS, amount = null, error = null),
            result.copy(properties = result.properties - amountKeys),
        )
    }

    @Test
    fun `a deposit outside a USDF buy tracks no Add Money result`() = runTest(mainCoroutineRule.dispatcher) {
        dispatchers = TestDispatchers(testScheduler)
        every { tokenCoordinator.balanceForToken(Mint.usdf) } returns MutableStateFlow(Fiat.Zero)
        coEvery { coinbaseOnRampController.awaitOrderDelivered("order-4") } returns
            OrderDeliveryResult.Failed

        val vm = createViewModel()
        vm.dispatchEvent(SwapViewModel.Event.DepositSubmitted(orderId = "order-4"))
        advanceUntilIdle()

        assertTrue(analytics.events.none { it.name == "Add Money" })
    }

    // --- Entry-currency conversion on the buy gate ---------------------------------------------
    //
    // transactionLimit() is USD-denominated. A user entering in a currency that trades well below
    // 1:1 was blocked on any amount, because the gate read the typed number as dollars: 500 naira
    // was compared against the ~$0.87 held rather than the $0.33 it is worth.

    /** ~1,530 NGN to the dollar, the rate at the time this was reported. */
    private val ngnPerUsd = 1530.0

    private fun nairaBuyHolding(usd: Double): SwapViewModel {
        every { exchange.rateToUsd(CurrencyCode.NGN) } returns
            Rate(fx = 1 / ngnPerUsd, currency = CurrencyCode.USD)

        // A daily limit high enough to never be the binding constraint; the balance is what this
        // exercises. Left as `null`, sendLimitFor() answers SendLimit.Zero and every entry is over.
        whenever(transactionController.limits).thenReturn(
            MutableStateFlow(
                Limits(
                    sinceDate = 0L,
                    fetchDate = System.currentTimeMillis(),
                    sendLimits = mapOf(
                        CurrencyCode.USD to SendLimit(
                            nextTransaction = 10_000.0,
                            maxPerTransaction = 10_000.0,
                            maxPerDay = 10_000.0,
                        )
                    ),
                    amountUsdTransactedSinceConsumption = Fiat(0.0),
                )
            )
        )

        val fundingToken = mockk<Token>(relaxed = true) {
            every { address } returns Mint.usdf
        }
        val held = mockk<TokenWithBalance>(relaxed = true) {
            every { this@mockk.token } returns fundingToken
            every { this@mockk.balance } returns Fiat(usd)
        }
        every { tokenCoordinator.tokenBalances } returns MutableStateFlow(listOf(held))

        val vm = createViewModel()
        // Flexible funding is the Get path, the one that caps on the held balance.
        vm.dispatchEvent(
            SwapViewModel.Event.OnPurposeChanged(
                SwapPurpose.Buy(
                    mint = Mint(ByteArray(32) { 1 }.toList()),
                    fundingSource = FundingSource.Flexible,
                )
            )
        )
        vm.amountDelegate.onCurrencyChanged(Currency(code = "NGN", name = "Nigerian Naira"))
        return vm
    }

    @Test
    fun `buy gate converts the entered amount out of the entry currency`() =
        runTest(mainCoroutineRule.dispatcher) {
            dispatchers = TestDispatchers(testScheduler)
            val vm = nairaBuyHolding(usd = 0.87)
            advanceUntilIdle()

            vm.amountDelegate.setAmount(500.0)
            advanceUntilIdle()

            // 500 NGN is ~$0.33 — inside the $0.87 held, so the buy proceeds.
            assertFalse(vm.checkFundingAmount())
            assertTrue(BottomBarManager.messages.value.isEmpty())
        }

    @Test
    fun `buy gate blocks an entry above the converted balance`() =
        runTest(mainCoroutineRule.dispatcher) {
            dispatchers = TestDispatchers(testScheduler)
            val vm = nairaBuyHolding(usd = 0.87)
            advanceUntilIdle()

            vm.amountDelegate.setAmount(5_000.0)
            advanceUntilIdle()

            // 5,000 NGN is ~$3.27 — over the $0.87 held.
            assertTrue(vm.checkFundingAmount())
            assertTrue(
                BottomBarManager.messages.value.any { it.title == "title_insufficientBalance" }
            )
        }

    @Test
    fun `buy gate blocks when no rate is available to convert with`() =
        runTest(mainCoroutineRule.dispatcher) {
            dispatchers = TestDispatchers(testScheduler)
            val vm = nairaBuyHolding(usd = 0.87)
            every { exchange.rateToUsd(CurrencyCode.NGN) } returns null
            advanceUntilIdle()

            // Deliberately under the $0.87 ceiling read as a raw number, so the only thing that
            // can block this is the missing-rate guard itself.
            vm.amountDelegate.setAmount(0.5)
            advanceUntilIdle()

            // Rate.ignore would convert this to ~0 and clear every ceiling. Fail closed instead.
            assertTrue(vm.checkFundingAmount())
        }

    private fun held(mint: Mint, usd: Double): TokenWithBalance {
        val token = mockk<Token>(relaxed = true) { every { address } returns mint }
        return mockk(relaxed = true) {
            every { this@mockk.token } returns token
            every { this@mockk.balance } returns Fiat(usd)
        }
    }

    private fun convertFromDollars(balances: List<TokenWithBalance>): SwapViewModel {
        every { tokenCoordinator.tokenBalances } returns MutableStateFlow(balances)
        // The destination resolver waits on a rate; a relaxed mock's flow never emits.
        every { exchange.observePreferredRate() } returns
            MutableStateFlow(Rate(fx = 1.0, currency = CurrencyCode.USD))
        val vm = createViewModel()
        vm.dispatchEvent(
            SwapViewModel.Event.OnPurposeChanged(
                SwapPurpose.Convert(mint = Mint.usdf, destinationMint = Mint.usdf)
            )
        )
        return vm
    }

    @Test
    fun `converting from Dollars defaults to the largest other holding`() =
        runTest(mainCoroutineRule.dispatcher) {
            dispatchers = TestDispatchers(testScheduler)
            val small = Mint(ByteArray(32) { 2 }.toList())
            val large = Mint(ByteArray(32) { 3 }.toList())
            val vm = convertFromDollars(
                listOf(held(Mint.usdf, 5.0), held(small, 1.0), held(large, 3.0))
            )
            advanceUntilIdle()

            val purpose = assertIs<SwapPurpose.Convert>(vm.stateFlow.value.purpose)
            assertEquals(large, purpose.destinationMint)
        }

    @Test
    fun `converting from Dollars never defaults to an empty holding`() =
        runTest(mainCoroutineRule.dispatcher) {
            dispatchers = TestDispatchers(testScheduler)
            // A zero-balance row the coordinator kept after the account left the server's list.
            val stale = Mint(ByteArray(32) { 4 }.toList())
            val vm = convertFromDollars(listOf(held(Mint.usdf, 5.0), held(stale, 0.0)))
            advanceUntilIdle()

            val purpose = assertIs<SwapPurpose.Convert>(vm.stateFlow.value.purpose)
            assertEquals(Mint.usdf, purpose.destinationMint)
        }

    @Test
    fun `confirming a conversion without a destination clears the loading state`() =
        runTest(mainCoroutineRule.dispatcher) {
            dispatchers = TestDispatchers(testScheduler)
            val vm = convertFromDollars(listOf(held(Mint.usdf, 5.0)))
            advanceUntilIdle()

            vm.dispatchEvent(SwapViewModel.Event.OnConvertConfirmed)
            advanceUntilIdle()

            assertFalse(vm.stateFlow.value.sellProgress.loading)
        }
}
