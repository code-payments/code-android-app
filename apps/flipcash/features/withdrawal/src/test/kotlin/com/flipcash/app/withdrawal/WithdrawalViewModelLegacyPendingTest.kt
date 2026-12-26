package com.flipcash.app.withdrawal

import android.content.ClipboardManager
import com.flipcash.app.analytics.FlipcashAnalytics
import com.flipcash.app.core.MainCoroutineRule
import com.flipcash.app.core.dispatchers.TestDispatchers
import com.flipcash.app.tokens.TokenCoordinator
import com.flipcash.app.userflags.UserFlagsCoordinator
import com.flipcash.libs.currency.math.CurveTestInitializer
import com.flipcash.services.user.UserManager
import com.flipcash.shared.payments.withdrawal.LegacyWithdrawalGuard
import com.flipcash.shared.payments.withdrawal.SwapView
import com.flipcash.shared.payments.withdrawal.WithdrawalTransport
import com.flipcash.shared.payments.withdrawal.WithdrawalTransportError
import com.flipcash.shared.transactionhistory.ActivityFeedCoordinator
import com.getcode.manager.BottomBarAction
import com.getcode.manager.BottomBarManager
import com.getcode.manager.SelectedBottomBarAction
import com.getcode.opencode.controllers.TransactionOperations
import com.getcode.opencode.exchange.Exchange
import com.getcode.opencode.exchange.VerifiedFiat
import com.getcode.opencode.exchange.VerifiedFiatCalculator
import com.getcode.opencode.internal.solana.model.SwapId
import com.getcode.opencode.model.core.errors.GetPendingSwapsError
import com.getcode.opencode.model.accounts.AccountCluster
import com.getcode.opencode.model.financial.CurrencyCode
import com.getcode.opencode.model.financial.Fiat
import com.getcode.opencode.model.financial.LocalFiat
import com.getcode.opencode.model.financial.Token
import com.getcode.opencode.model.financial.TokenWithBalance
import com.getcode.opencode.model.financial.usdc
import com.getcode.opencode.model.financial.usdf
import com.getcode.opencode.model.transactions.SwapState
import com.getcode.opencode.model.transactions.WithdrawalAvailability
import com.getcode.solana.keys.Mint
import com.getcode.solana.keys.PublicKey
import com.getcode.util.resources.FakeResourceHelper
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.ExperimentalCoroutinesApi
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
import kotlin.test.assertTrue

/**
 * Dollars → More → Withdraw, USDF to USDC, from the confirmation the person taps to the call the money
 * controller sees. The real [LegacyWithdrawalGuard] and the real view model run; only the two edges are
 * scripted: the transport behind the guard (the same `pendingSwaps` read the Money flow's check uses, and
 * `isSignedIn` answering as the shipped one does, by session instance) and the money controller, whose
 * `withdrawUsdf` calls are what "sent" means here.
 *
 * Every case asserts what the person sees (the loading flag and the existing failed-withdrawal alert) and
 * what the money controller was asked to do, because a screen that shows an error while a swap is still
 * created would pass the first and fail the second.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class WithdrawalViewModelLegacyPendingTest {

    @get:Rule
    var mainCoroutineRule = MainCoroutineRule(UnconfinedTestDispatcher())

    private val userManager = mockk<UserManager>(relaxed = true)
    private val transactionController = mockk<TransactionOperations>(relaxed = true)
    private val tokenCoordinator = mockk<TokenCoordinator>(relaxed = true)
    private val transport = mockk<WithdrawalTransport>()

    private val destination = PublicKey(List(32) { 21 })
    private val resolved = PublicKey(List(32) { 24 })
    private val unrelated = PublicKey(List(32) { 23 })

    private var session: AccountCluster = mockk(relaxed = true)
    private val other: AccountCluster = mockk(relaxed = true)

    /** The listings the transport answers with, per account it is asked about. */
    private val listings = mutableMapOf<AccountCluster, Result<List<SwapView>>>()

    /** Runs inside the read, after it is answered, to model what happens while it is in flight. */
    private var duringRead: (() -> Unit)? = null

    @Before
    fun setUp() {
        BottomBarManager.clear()
        CurveTestInitializer.initialize()
        every { userManager.accountCluster } answers { session }
        every { transport.isSignedIn(any()) } answers { userManager.accountCluster === firstArg<AccountCluster>() }
        coEvery { transport.pendingSwaps(any()) } answers {
            val answer = listings[firstArg<AccountCluster>()] ?: Result.success(emptyList())
            duringRead?.invoke()
            answer
        }
        every { tokenCoordinator.balanceForToken(any<Token>()) } returns Fiat.MAX_VALUE
        coEvery {
            transactionController.withdrawUsdf(any(), any(), any(), any(), any(), any(), any(), any())
        } returns Result.success(SwapId(List(32) { 9 }))
        coEvery {
            transactionController.withdraw(any(), any(), any(), any(), any(), any(), any())
        } returns Result.failure(IllegalStateException("not under test"))
    }

    @After
    fun tearDown() {
        BottomBarManager.clear()
    }

    private fun TestScope.viewModel(
        token: Token = Token.usdf,
        dollars: Double = 5.0,
    ): WithdrawalViewModel {
        val vm = WithdrawalViewModel(
            resources = FakeResourceHelper(),
            exchange = mockk<Exchange>(relaxed = true),
            verifiedFiatCalculator = mockk<VerifiedFiatCalculator>(relaxed = true),
            userManager = userManager,
            userFlags = mockk<UserFlagsCoordinator>(relaxed = true),
            transactionController = transactionController,
            clipboardManager = mockk<ClipboardManager>(relaxed = true),
            activityFeedCoordinator = mockk<ActivityFeedCoordinator>(relaxed = true),
            analytics = mockk<FlipcashAnalytics>(relaxed = true),
            tokenCoordinator = tokenCoordinator,
            withdrawalGuard = LegacyWithdrawalGuard(transport),
            dispatchers = TestDispatchers(testScheduler),
        )
        vm.dispatchEvent(WithdrawalViewModel.Event.OnTokenUpdated(TokenWithBalance(token, Fiat(100, CurrencyCode.USD))))
        vm.dispatchEvent(
            WithdrawalViewModel.Event.OnAmountAccepted(
                VerifiedFiat(LocalFiat.fromUsd(Fiat(dollars, CurrencyCode.USD)), null)
            )
        )
        vm.dispatchEvent(
            WithdrawalViewModel.Event.OnAvailabilityChecked(
                WithdrawalAvailability(
                    destination = destination,
                    isValid = true,
                    kind = WithdrawalAvailability.Kind.OwnerAccount,
                    hasResolvedDestination = true,
                    resolvedDestination = resolved,
                    requiresInitialization = false,
                    feeAmount = null,
                )
            )
        )
        return vm
    }

    private fun TestScope.confirm(vm: WithdrawalViewModel) {
        vm.dispatchEvent(WithdrawalViewModel.Event.OnWithdrawalConfirmed)
        advanceUntilIdle()
    }

    private fun listed(
        state: SwapState,
        to: PublicKey? = destination,
        id: Int = 3,
    ) = SwapView(
        id = SwapId(List(32) { id.toByte() }),
        state = state,
        withdrawalTo = to,
        from = Mint.usdf,
        to = Mint.usdc,
        swapQuarks = 4_500_000L,
        feeQuarks = 500_000L,
    )

    private fun failedAlertShown() =
        BottomBarManager.messages.value.any { it.title == "error_title_failedWithdrawal" }

    private fun pendingDialog() =
        BottomBarManager.messages.value.singleOrNull { it.title == "withdrawV2_pending_title" }

    private fun assertNothingCreated(vm: WithdrawalViewModel) {
        assertFalse(vm.stateFlow.value.withdrawalState.loading, "the confirmation stops loading")
        coVerify(exactly = 0) {
            transactionController.withdrawUsdf(any(), any(), any(), any(), any(), any(), any(), any())
        }
        coVerify(exactly = 0) {
            transactionController.withdraw(any(), any(), any(), any(), any(), any(), any())
        }
    }

    /** A read that failed, or a session that ended: the existing failed-withdrawal alert, and nothing sent. */
    private fun assertBlocked(vm: WithdrawalViewModel) {
        assertTrue(failedAlertShown(), "the existing failed-withdrawal alert is shown")
        assertTrue(pendingDialog() == null, "not the pending-transaction dialog")
        assertNothingCreated(vm)
    }

    /** A listed withdrawal, or an entry the list can't read: the pending-transaction dialog, and nothing sent. */
    private fun assertPending(vm: WithdrawalViewModel) {
        val dialog = pendingDialog()
        assertTrue(dialog != null, "the pending-transaction dialog is shown")
        assertEquals("withdrawV2_pending_body", dialog.subtitle.toString())
        assertEquals(listOf(BottomBarAction.OK_DESCRIPTOR), dialog.actions.map { it.text.toString() })
        assertFalse(failedAlertShown(), "not the failed-withdrawal alert")
        assertNothingCreated(vm)
    }

    private fun assertSentOnce() {
        assertFalse(failedAlertShown(), "no failed-withdrawal alert")
        coVerify(exactly = 1) {
            transactionController.withdrawUsdf(any(), any(), any(), any(), any(), any(), any(), any())
        }
    }

    // ── what blocks ──────────────────────────────────────────────────────────────────────────────

    @Test
    fun `a FUNDED listing to this destination blocks and nothing is created`() =
        runTest(mainCoroutineRule.dispatcher) {
            listings[session] = Result.success(listOf(listed(SwapState.FUNDED)))
            val vm = viewModel()
            confirm(vm)
            assertPending(vm)
        }

    @Test
    fun `a CREATED listing to this destination blocks and nothing is created`() =
        runTest(mainCoroutineRule.dispatcher) {
            listings[session] = Result.success(listOf(listed(SwapState.CREATED)))
            val vm = viewModel()
            confirm(vm)
            assertPending(vm)
        }

    @Test
    fun `a listing blocks a different amount to the same destination`() =
        runTest(mainCoroutineRule.dispatcher) {
            // Listed for 4.50 + 0.50 fee; this confirmation is for 1.00.
            listings[session] = Result.success(listOf(listed(SwapState.CREATED)))
            val vm = viewModel(dollars = 1.0)
            confirm(vm)
            assertPending(vm)
        }

    @Test
    fun `the read is scoped to the signed-in account and its answer is what decides`() =
        runTest(mainCoroutineRule.dispatcher) {
            listings[session] = Result.success(listOf(listed(SwapState.FUNDED)))
            val vm = viewModel()
            confirm(vm)
            coVerify(exactly = 1) { transport.pendingSwaps(session) }
            coVerify(exactly = 0) { transport.pendingSwaps(other) }
            assertPending(vm)
        }

    @Test
    fun `a list that cannot be read blocks`() =
        runTest(mainCoroutineRule.dispatcher) {
            listings[session] = Result.failure(WithdrawalTransportError.UnreadablePendingSwap("destination owner"))
            val vm = viewModel()
            confirm(vm)
            assertPending(vm)
        }

    @Test
    fun `an entry the server could not decode blocks with the pending dialog`() =
        runTest(mainCoroutineRule.dispatcher) {
            listings[session] = Result.failure(GetPendingSwapsError.Undecodable(1))
            val vm = viewModel()
            confirm(vm)
            assertPending(vm)
        }

    @Test
    fun `dismissing the pending dialog sends nothing and reads nothing again`() =
        runTest(mainCoroutineRule.dispatcher) {
            listings[session] = Result.success(listOf(listed(SwapState.FUNDED)))
            val vm = viewModel()
            confirm(vm)
            assertPending(vm)
            val dialog = pendingDialog()!!
            dialog.onClose(SelectedBottomBarAction(0))
            advanceUntilIdle()
            coVerify(exactly = 1) { transport.pendingSwaps(session) }
            assertNothingCreated(vm)
        }

    @Test
    fun `a read that fails for any other reason blocks`() =
        runTest(mainCoroutineRule.dispatcher) {
            listings[session] = Result.failure(java.io.IOException("offline"))
            val vm = viewModel()
            confirm(vm)
            assertBlocked(vm)
        }

    // ── what does not block ──────────────────────────────────────────────────────────────────────

    @Test
    fun `an empty list, which is what NOT_FOUND reads as, sends once`() =
        runTest(mainCoroutineRule.dispatcher) {
            listings[session] = Result.success(emptyList())
            val vm = viewModel()
            confirm(vm)
            assertSentOnce()
            coVerify(exactly = 1) {
                transactionController.withdrawUsdf(
                    amount = any(), owner = session, destination = resolved, destinationOwner = destination,
                    fee = any(), swapId = any(), source = any(), mayFund = any(),
                )
            }
        }

    @Test
    fun `a listing to a different destination does not block`() =
        runTest(mainCoroutineRule.dispatcher) {
            listings[session] = Result.success(listOf(listed(SwapState.FUNDED, to = unrelated)))
            val vm = viewModel()
            confirm(vm)
            assertSentOnce()
        }

    @Test
    fun `a pending swap that is not a withdrawal does not block`() =
        runTest(mainCoroutineRule.dispatcher) {
            listings[session] = Result.success(listOf(listed(SwapState.FUNDED, to = null)))
            val vm = viewModel()
            confirm(vm)
            assertSentOnce()
        }

    @Test
    fun `another account's listing is not consulted and does not block`() =
        runTest(mainCoroutineRule.dispatcher) {
            listings[other] = Result.success(listOf(listed(SwapState.FUNDED)))
            val vm = viewModel()
            confirm(vm)
            assertSentOnce()
            coVerify(exactly = 0) { transport.pendingSwaps(other) }
        }

    @Test
    fun `a currency other than Dollars never reads the list and is sent as before`() =
        runTest(mainCoroutineRule.dispatcher) {
            listings[session] = Result.success(listOf(listed(SwapState.FUNDED)))
            val vm = viewModel(token = Token.usdc, dollars = 0.0)
            confirm(vm)
            coVerify(exactly = 0) { transport.pendingSwaps(any()) }
            coVerify(exactly = 0) {
                transactionController.withdrawUsdf(any(), any(), any(), any(), any(), any(), any(), any())
            }
            coVerify(exactly = 1) {
                transactionController.withdraw(any(), Mint.usdc, any(), resolved, destination, any(), any())
            }
        }

    // ── sessions ─────────────────────────────────────────────────────────────────────────────────

    @Test
    fun `a session that ends after the confirmation and before the list is read reads nothing and blocks`() =
        runTest(mainCoroutineRule.dispatcher) {
            listings[session] = Result.success(emptyList())
            // The balance refresh is the last await before the guard; the session ends during it.
            coEvery { tokenCoordinator.updateTokenAccount(any<Mint>()) } answers { session = other }
            val vm = viewModel()
            confirm(vm)
            coVerify(exactly = 0) { transport.pendingSwaps(any()) }
            assertBlocked(vm)
        }

    @Test
    fun `a session that ends while the list is read blocks`() =
        runTest(mainCoroutineRule.dispatcher) {
            listings[session] = Result.success(emptyList())
            duringRead = { session = other }
            val vm = viewModel()
            confirm(vm)
            assertBlocked(vm)
        }

    @Test
    fun `the same account signing in again while the list is read blocks`() =
        runTest(mainCoroutineRule.dispatcher) {
            listings[session] = Result.success(emptyList())
            duringRead = { session = mockk(relaxed = true) } // a new session for the same account
            val vm = viewModel()
            confirm(vm)
            assertBlocked(vm)
        }

    @Test
    fun `funding of the one send stops when its session ends, even for the same account`() =
        runTest(mainCoroutineRule.dispatcher) {
            val original = session
            val vm = viewModel()
            val mayFund = io.mockk.slot<() -> Boolean>()
            coEvery {
                transactionController.withdrawUsdf(any(), any(), any(), any(), any(), any(), any(), capture(mayFund))
            } returns Result.success(SwapId(List(32) { 9 }))
            confirm(vm)
            assertSentOnce()
            assertTrue(mayFund.captured(), "funding may go on while the session is the one that confirmed")
            session = mockk(relaxed = true) // signs in again as the same account
            assertFalse(mayFund.captured(), "funding stops once that session is over")
            assertTrue(userManager.accountCluster !== original)
        }

    // ── no retry, fresh confirmation ─────────────────────────────────────────────────────────────

    @Test
    fun `a listing that clears sends nothing on its own and one send follows a fresh confirmation`() =
        runTest(mainCoroutineRule.dispatcher) {
            listings[session] = Result.success(listOf(listed(SwapState.CREATED)))
            val vm = viewModel()
            confirm(vm)
            assertPending(vm)
            coVerify(exactly = 1) { transport.pendingSwaps(session) }

            // The listing clears. Nothing is sent, and nothing is read again, until the person confirms.
            listings[session] = Result.success(emptyList())
            advanceUntilIdle()
            coVerify(exactly = 1) { transport.pendingSwaps(session) }
            coVerify(exactly = 0) {
                transactionController.withdrawUsdf(any(), any(), any(), any(), any(), any(), any(), any())
            }

            BottomBarManager.clear()
            confirm(vm)
            coVerify(exactly = 2) { transport.pendingSwaps(session) }
            assertSentOnce()
        }

    @Test
    fun `a blocked confirmation adopts and funds no listed swap`() =
        runTest(mainCoroutineRule.dispatcher) {
            listings[session] = Result.success(listOf(listed(SwapState.CREATED)))
            val vm = viewModel()
            confirm(vm)
            assertPending(vm)
            coVerify(exactly = 0) {
                transactionController.withdrawUsdf(
                    amount = any(), owner = any(), destination = any(), destinationOwner = any(), fee = any(),
                    swapId = SwapId(List(32) { 3 }), source = any(), mayFund = any(),
                )
            }
        }

    @Test
    fun `a list that cannot be fetched ends with the same alert the screen already shows for a failed withdrawal`() =
        runTest(mainCoroutineRule.dispatcher) {
            listings[session] = Result.failure(java.io.IOException("offline"))
            val vm = viewModel()
            confirm(vm)
            val titles = BottomBarManager.messages.value.map { it.title }
            assertEquals(listOf("error_title_failedWithdrawal"), titles)
        }

    @Test
    fun `a listed withdrawal ends with the pending dialog and no other message`() =
        runTest(mainCoroutineRule.dispatcher) {
            listings[session] = Result.success(listOf(listed(SwapState.FUNDED)))
            val vm = viewModel()
            confirm(vm)
            val titles = BottomBarManager.messages.value.map { it.title }
            assertEquals(listOf("withdrawV2_pending_title"), titles)
        }
}
