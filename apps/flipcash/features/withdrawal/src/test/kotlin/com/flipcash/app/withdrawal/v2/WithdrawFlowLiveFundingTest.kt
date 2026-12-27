package com.flipcash.app.withdrawal.v2

import com.flipcash.app.tokens.Rational
import com.flipcash.services.user.UserManager
import com.flipcash.shared.payments.withdrawal.WithdrawSubmission
import com.flipcash.shared.payments.withdrawal.WithdrawalAuthorization
import com.flipcash.shared.payments.withdrawal.WithdrawalAuthorizer
import com.flipcash.shared.payments.withdrawal.WithdrawalAvailability
import com.flipcash.shared.payments.withdrawal.WithdrawalError
import com.flipcash.shared.payments.withdrawal.WithdrawalFunding
import com.flipcash.shared.payments.withdrawal.WithdrawalFundingInputs
import com.flipcash.shared.payments.withdrawal.WithdrawalHolding
import com.getcode.opencode.model.accounts.AccountCluster
import com.getcode.opencode.model.financial.CurrencyCode
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.MainCoroutineDispatcher
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withContext
import org.junit.After
import org.junit.Before
import org.junit.Test
import java.io.IOException
import kotlin.coroutines.CoroutineContext
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * The review and the submit wired to the app's own `WithdrawalFunding.observe` over a wallet a test moves by hand
 * ([RealFundingWallet]): the live flow leads with the null that `chosenCurrency` emits before the preference loads, as
 * it does in production, and each cache change is one emission.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class WithdrawFlowLiveFundingTest {
    private val dispatcher = StandardTestDispatcher()
    private val owner = mockk<AccountCluster>(relaxed = true)
    private val userManager = mockk<UserManager>(relaxed = true) { every { accountCluster } returns owner }
    private var wallet = RealFundingWallet()

    /** What the next verified read answers, and how many have been asked. */
    private var verified: Result<WithdrawalFundingInputs> = Result.success(inputs(4_000_000))
    private var reads = 0

    /** Held on every verified read after the opening one, when a test wants a read that stays open. */
    private var readGate: CompletableDeferred<Unit>? = null

    /** What a verified read does to the token cache after the opening one, as `tokenCoordinator.refresh()` does. */
    private var onRead: () -> Unit = {}

    /** Held on the authorization, when a test wants a swipe that stays open. */
    private var authorizeGate: CompletableDeferred<Unit>? = null

    /** A dispatcher the opening read hops to, so the flow's own coroutine resumes through its dispatcher. */
    private var hop: CoroutineDispatcher? = null

    private val authorizer = mockk<WithdrawalAuthorizer> {
        coEvery { review(any(), any()) } coAnswers {
            reads++
            val n = reads
            hop?.let { withContext(it) { } }
            if (n > 1) readGate?.await()
            if (n > 1) onRead()
            verified
        }
        coEvery { authorize(any(), any(), any(), any(), any()) } coAnswers {
            authorizeGate?.await()
            Result.failure<WithdrawalAuthorization>(WithdrawalError.ReviewOutdated("fee"))
        }
    }
    private val submission = mockk<WithdrawSubmission> {
        every { pauseEntryPolling(any(), any()) } returns Unit
        every { availability() } returns WithdrawalAvailability.DollarsOnly
        coEvery { blocks(any()) } returns false
        coEvery { withdraw(any(), any(), any(), any(), any()) } coAnswers {
            arg<suspend () -> Result<WithdrawalAuthorization>>(4)().map { error("nothing is approved in these tests") }
        }
    }

    @Before
    fun setUp() = Dispatchers.setMain(dispatcher)

    @After
    fun tearDown() = Dispatchers.resetMain()

    private fun inputs(dollarsMicros: Long, feeMicros: Long = OLD_FEE) = WithdrawalFundingInputs(
        currency = CurrencyCode.USD,
        minorDigits = 2,
        flatFeeMicros = feeMicros,
        balances = listOf(dollars(dollarsMicros)),
        usdRate = AT_PAR,
    )

    private fun mixed(dollarsMicros: Long) = WithdrawalFundingInputs(
        currency = CurrencyCode.USD,
        minorDigits = 2,
        flatFeeMicros = OLD_FEE,
        balances = listOf(dollars(dollarsMicros), token("tok-a", 10_000_000)),
        usdRate = AT_PAR,
    )

    private fun viewModel(funding: WithdrawalFunding = wallet.funding) =
        WithdrawFlowViewModel(authorizer, submission, funding, userManager, mockk(relaxed = true))

    /** Every phase the review passes through, from the moment it exists. */
    private val phases = mutableListOf<ReviewPhase>()

    private fun TestScope.opened(amountMicros: Long, funding: WithdrawalFunding = wallet.funding): WithdrawSession {
        val vm = viewModel(funding)
        // Records from the review's first value on, before anything has been collected into it.
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            val ready = vm.opening.first { it is FlowOpening.Ready } as FlowOpening.Ready
            ready.session.review.state.collect { phases += it.phase }
        }
        vm.open(WithdrawAddressResult("ADDRESS", amountMicros, mockk(relaxed = true), mockk(relaxed = true)), "USD")
        runCurrent()
        return assertIs<FlowOpening.Ready>(vm.opening.value).session
    }

    private fun TestScope.settle() {
        advanceTimeBy(5_000)
        runCurrent()
    }

    private fun TestScope.swipe(session: WithdrawSession) {
        assertTrue(session.review.onConfirm(session.review.state.value.generation), "the swipe is armed")
        settle()
    }

    private fun swipedOnDollars(quarks: Long, amountMicros: Long) = coVerify(exactly = 1) {
        authorizer.authorize(owner, match { it.balances.first { h -> h.isDollars }.quarks == quarks }, amountMicros, any(), any())
    }

    @Test
    fun `a not-loaded null then a lower cached figure keeps a Dollars-only card ready, never off`() = runTest(dispatcher) {
        wallet.tick(dollarsMicros = 3_900_000)
        val session = opened(amountMicros = 1_000_000)
        settle()
        assertFalse(ReviewPhase.Unavailable in phases, "the first null says nothing about the card: $phases")
        assertTrue(session.review.state.value.canSwipe, "still swipeable")
        swipe(session)
        swipedOnDollars(4_000_000, 1_000_000)
    }

    @Test
    fun `a not-loaded null then a lower cached figure keeps a mixed card ready and its first swipe on the read's Dollars`() =
        runTest(dispatcher) {
            every { submission.availability() } returns WithdrawalAvailability.All
            verified = Result.success(mixed(4_000_000))
            wallet.tick(dollarsMicros = 3_900_000, withCoin = true)
            val session = opened(amountMicros = 6_000_000)
            settle()
            assertFalse(ReviewPhase.Unavailable in phases, "the first null says nothing about the card: $phases")
            assertTrue(session.review.state.value.canSwipe, "still swipeable")
            swipe(session)
            swipedOnDollars(4_000_000, 6_000_000)
        }

    /**
     * A swipe refused on a fee puts the read's Dollars (4.00) in as the floor. The fee flag then drops out, which is a
     * real null, and returns with a cache that still says 3.90.
     */
    private fun TestScope.aReadFloorThenARealNull(): WithdrawSession {
        verified = Result.success(inputs(4_000_000, NEW_FEE))
        wallet.tick(dollarsMicros = 4_000_000)
        val session = opened(amountMicros = 1_000_000)
        settle()
        swipe(session)
        assertTrue(session.review.state.value.canSwipe, "the read landed and the card is back at rest")
        wallet.loseFee()
        settle()
        assertEquals(ReviewPhase.Unavailable, session.review.state.value.phase, "a null after a real value turns the card off")
        return session
    }

    @Test
    fun `a real null then a lower cached figure asks for one read and the card comes back`() = runTest(dispatcher) {
        val session = aReadFloorThenARealNull()
        val before = reads
        wallet.tick(dollarsMicros = 3_900_000, feeMicros = NEW_FEE)
        settle()
        assertEquals(before + 1, reads, "one read")
        assertTrue(session.review.state.value.canSwipe, "ready again")
    }

    @Test
    fun `a replaced fee coming back from the flag asks for one read and the card comes back`() = runTest(dispatcher) {
        // The card opens on the old fee, the swipe is refused on it and the read lands the new one: the old fee is replaced.
        wallet.tick(dollarsMicros = 4_000_000)
        val session = opened(amountMicros = 1_000_000)
        settle()
        verified = Result.success(inputs(4_000_000, NEW_FEE))
        swipe(session)
        wallet.loseFee()
        settle()
        assertEquals(ReviewPhase.Unavailable, session.review.state.value.phase, "the fee flag is gone")
        val before = reads
        // The flag comes back still saying the old fee, with the Dollars at the read's figure: only the fee holds it back.
        wallet.setFee(OLD_FEE)
        settle()
        assertEquals(before + 1, reads, "one read")
        assertTrue(session.review.state.value.canSwipe, "ready on the read's terms")
    }

    @Test
    fun `when that read fails the card stays off and the next live figure asks again`() = runTest(dispatcher) {
        val session = aReadFloorThenARealNull()
        val before = reads
        verified = Result.failure(IOException("offline"))
        wallet.tick(dollarsMicros = 3_900_000, feeMicros = NEW_FEE)
        settle()
        assertEquals(before + 1, reads)
        assertEquals(ReviewPhase.Unavailable, session.review.state.value.phase, "still off")

        verified = Result.success(inputs(4_000_000, NEW_FEE))
        wallet.tick(dollarsMicros = 3_900_000)
        settle()
        assertEquals(before + 2, reads, "asked again")
        assertTrue(session.review.state.value.canSwipe, "recovered")
    }

    @Test
    fun `a cached figure at or above the read with a changed rate reaches the review`() = runTest(dispatcher) {
        wallet = RealFundingWallet(CurrencyCode.CAD, fx = 1.5)
        verified = Result.success(
            WithdrawalFundingInputs(
                currency = CurrencyCode.CAD,
                minorDigits = 2,
                flatFeeMicros = 350_000,
                balances = listOf(WithdrawalHolding.dollars(4_000_000)),
                usdRate = Rational.parse("1.4")!!,
            ),
        )
        wallet.tick(dollarsMicros = 4_000_000)
        val session = opened(amountMicros = 1_000_000)
        settle()
        assertTrue(session.review.state.value.canSwipe)
        swipe(session)
        coVerify(exactly = 1) { authorizer.authorize(owner, match { it.rate.fx == 1.5 }, 1_000_000, any(), any()) }
    }

    @Test
    fun `ten held-back figures while a read is open ask for one read`() = runTest(dispatcher) {
        readGate = CompletableDeferred()
        wallet.tick(dollarsMicros = 3_900_000)
        val session = opened(amountMicros = 1_000_000)
        settle()
        repeat(10) { wallet.tick(dollarsMicros = 3_900_000L - it) }
        settle()
        assertEquals(2, reads, "the opening read and one more")
        assertTrue(session.review.state.value.canSwipe, "the card stays at rest while the read is out")
        readGate!!.complete(Unit)
        settle()
        assertTrue(session.review.state.value.canSwipe)
    }

    @Test
    fun `a read still open when the user swipes does not change the swiped card`() = runTest(dispatcher) {
        readGate = CompletableDeferred()
        authorizeGate = CompletableDeferred()
        wallet.tick(dollarsMicros = 3_900_000)
        val session = opened(amountMicros = 1_000_000)
        settle()
        // The opening read said OLD_FEE; the held-back figure asked for one that will say NEW_FEE, and it is still out.
        assertEquals(2, reads, "the held-back figure asked for a read")
        verified = Result.success(inputs(4_000_000, NEW_FEE))
        val before = session.review.state.value
        assertTrue(session.review.onConfirm(before.generation), "swiped while the read is out")
        runCurrent()
        readGate!!.complete(Unit)
        runCurrent()
        assertEquals(before.generation, session.review.state.value.generation, "the read did not replace the swiped card")
        coVerify(exactly = 1) { authorizer.authorize(owner, match { it.flatFeeMicros == OLD_FEE }, 1_000_000, any(), any()) }
        authorizeGate!!.complete(Unit)
        settle()
    }

    @Test
    fun `a read that refreshes the cache to the figure it lands does not ask for another`() = runTest(dispatcher) {
        // The read applies the server's balances to the cache before it answers, so the cache emits.
        onRead = { wallet.tick(dollarsMicros = 4_000_000) }
        wallet.tick(dollarsMicros = 3_900_000)
        val session = opened(amountMicros = 1_000_000)
        settle()
        assertEquals(2, reads, "the opening read and the one the lagging figure asked for")
        assertTrue(session.review.state.value.canSwipe)
        wallet.tick(dollarsMicros = 4_000_000)
        settle()
        assertEquals(2, reads, "an emission at the landed figure asks for nothing")
        assertTrue(session.review.state.value.canSwipe)
    }

    /**
     * The viewModelScope's `Dispatchers.Main.immediate`: a coroutine that resumes through the dispatcher runs the
     * rest of its body in a dispatched task, and a launch from inside that task starts inline.
     */
    private class ImmediateMain(private val delegate: CoroutineDispatcher) : MainCoroutineDispatcher() {
        private var inside = false
        override val immediate: MainCoroutineDispatcher get() = this
        override fun isDispatchNeeded(context: CoroutineContext) = !inside
        override fun dispatch(context: CoroutineContext, block: Runnable) {
            delegate.dispatch(context) {
                val was = inside
                inside = true
                try { block.run() } finally { inside = was }
            }
        }
    }

    @Test
    fun `a cached figure that is there before the submit model exists still waits for it`() = runTest(dispatcher) {
        Dispatchers.setMain(ImmediateMain(dispatcher))
        hop = StandardTestDispatcher(testScheduler)
        every { submission.availability() } returns WithdrawalAvailability.DollarsOnly
        val replay = MutableSharedFlow<WithdrawalFundingInputs?>(replay = 1, extraBufferCapacity = 8)
        check(replay.tryEmit(inputs(3_000_000)))
        val replayed = mockk<WithdrawalFunding> { every { observe(any()) } returns replay }
        val session = opened(amountMicros = 1_000_000, funding = replayed)
        settle()
        assertTrue(session.review.state.value.canSwipe)
        swipe(session)
        swipedOnDollars(4_000_000, 1_000_000)
    }

    private companion object {
        const val OLD_FEE = 250_000L
        const val NEW_FEE = 500_000L
    }
}
