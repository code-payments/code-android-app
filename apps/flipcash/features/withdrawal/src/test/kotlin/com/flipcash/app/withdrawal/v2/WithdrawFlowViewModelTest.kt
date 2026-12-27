package com.flipcash.app.withdrawal.v2

import androidx.lifecycle.viewModelScope
import com.flipcash.services.user.UserManager
import com.flipcash.shared.payments.withdrawal.WithdrawSubmission
import com.flipcash.shared.payments.withdrawal.WithdrawalAuthorization
import com.flipcash.shared.payments.withdrawal.WithdrawalAuthorizer
import com.flipcash.shared.payments.withdrawal.WithdrawalAvailability
import com.flipcash.shared.payments.withdrawal.WithdrawalError
import com.flipcash.shared.payments.withdrawal.WithdrawalFunding
import com.flipcash.shared.payments.withdrawal.WithdrawalFundingInputs
import com.getcode.opencode.model.accounts.AccountCluster
import com.getcode.opencode.model.financial.CurrencyCode
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Before
import org.junit.Test
import java.io.IOException
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

/** The review and the submit wired to the cached balances and the verified reads they run on in the app. */
@OptIn(ExperimentalCoroutinesApi::class)
class WithdrawFlowViewModelTest {
    private val dispatcher = StandardTestDispatcher()
    private val owner = mockk<AccountCluster>(relaxed = true)
    private val userManager = mockk<UserManager>(relaxed = true) { every { accountCluster } returns owner }
    private val cached = MutableSharedFlow<WithdrawalFundingInputs?>(extraBufferCapacity = 8)
    private val funding = mockk<WithdrawalFunding> { every { observe(any()) } returns cached }

    /** What the next verified read answers. */
    private var verified: Result<WithdrawalFundingInputs> = Result.success(inputs(OLD_FEE))

    /** What the next authorization answers. */
    private var authorized: Result<WithdrawalAuthorization> = Result.failure(WithdrawalError.ReviewOutdated("fee"))

    private val authorizer = mockk<WithdrawalAuthorizer> {
        coEvery { review(any(), any()) } answers { verified }
        coEvery { authorize(any(), any(), any(), any(), any()) } answers { authorized }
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

    private fun inputs(feeMicros: Long, dollarsMicros: Long = 4_000_000) = WithdrawalFundingInputs(
        currency = CurrencyCode.USD,
        minorDigits = 2,
        flatFeeMicros = feeMicros,
        balances = listOf(dollars(dollarsMicros)),
        usdRate = AT_PAR,
    )

    /** Dollars and a token to sell: 6.00 of this is a mixed card unless the Dollars cover it. */
    private fun mixed(dollarsMicros: Long, feeMicros: Long = OLD_FEE) = WithdrawalFundingInputs(
        currency = CurrencyCode.USD,
        minorDigits = 2,
        flatFeeMicros = feeMicros,
        balances = listOf(dollars(dollarsMicros), token("tok-a", 10_000_000)),
        usdRate = AT_PAR,
    )

    private fun WithdrawalFundingInputs.dollarsQuarks() = balances.first { it.isDollars }.quarks

    private fun viewModel() = WithdrawFlowViewModel(authorizer, submission, funding, userManager, mockk(relaxed = true))

    /** The review as it stands once the flow has opened, before anything has settled. */
    private fun TestScope.opened(amountMicros: Long): WithdrawSession {
        val vm = viewModel()
        vm.open(WithdrawAddressResult("ADDRESS", amountMicros, mockk(relaxed = true), mockk(relaxed = true)), "USD")
        runCurrent()
        return assertIs<FlowOpening.Ready>(vm.opening.value).session
    }

    private fun TestScope.review(amountMicros: Long = 1_000_000): WithdrawSession =
        opened(amountMicros).also { assertTrue(it.review.state.value.canSwipe) }

    private fun TestScope.swipe(session: WithdrawSession) {
        assertTrue(session.review.onConfirm(session.review.state.value.generation), "the swipe is armed")
        settle()
    }

    /** Past the shake and any quote refresh on the card. */
    private fun TestScope.settle() {
        advanceTimeBy(5_000)
        runCurrent()
    }

    private fun authorizations(times: Int) =
        coVerify(exactly = times) { authorizer.authorize(any(), any(), any(), any(), any()) }

    @Test
    fun `an earlier withdrawal with no end closes the flow`() = runTest(dispatcher) {
        coEvery { submission.blocks(owner) } returns true
        val vm = viewModel()
        runCurrent()
        assertTrue(vm.blocked.value)
    }

    @Test
    fun `with nothing unresolved the flow stays open`() = runTest(dispatcher) {
        val vm = viewModel()
        runCurrent()
        assertFalse(vm.blocked.value)
        verify(exactly = 1) { submission.pauseEntryPolling(owner, vm.viewModelScope) }
        coVerify(exactly = 1) { submission.blocks(owner) }
    }

    @Test
    fun `after a changed fee the cached balances never arm the swipe, only a verified read does`() = runTest(dispatcher) {
        val session = review()
        verified = Result.failure(IOException("offline"))
        swipe(session)
        assertEquals(ReviewPhase.Unavailable, session.review.state.value.phase)

        // The cached copy is complete and valid, and even has the new fee. It is still not the read.
        for (fee in listOf(OLD_FEE, NEW_FEE)) {
            cached.emit(inputs(fee, dollarsMicros = 5_000_000))
            settle()
            assertEquals(ReviewPhase.Unavailable, session.review.state.value.phase, "cached fee $fee")
            assertFalse(session.review.onConfirm(session.review.state.value.generation))
        }

        // The next emission asks for a verified read again, and this one lands.
        verified = Result.success(inputs(NEW_FEE))
        cached.emit(inputs(OLD_FEE))
        settle()
        assertTrue(session.review.state.value.canSwipe)
        authorizations(1)
    }

    @Test
    fun `the replaced fee does not come back from the cache`() = runTest(dispatcher) {
        val session = review()
        verified = Result.success(inputs(NEW_FEE))
        swipe(session)
        val fresh = session.review.state.value
        assertTrue(fresh.canSwipe)

        cached.emit(inputs(OLD_FEE, dollarsMicros = 5_000_000))
        settle()
        assertEquals(fresh, session.review.state.value)

        // The swipe after it is authorized on the new fee.
        swipe(session)
        coVerify(exactly = 1) {
            authorizer.authorize(owner, match { it.flatFeeMicros == NEW_FEE }, 1_000_000, any(), any())
        }
    }

    @Test
    fun `an unreadable fee re-arms the reviewed terms and every retry is authorized again`() = runTest(dispatcher) {
        val session = review()
        authorized = Result.failure(WithdrawalError.FeeUnavailable())
        val first = session.review.state.value
        swipe(session)
        repeat(2) {
            val armed = session.review.state.value
            assertTrue(armed.canSwipe)
            assertEquals(first.receiveUsdcCents, armed.receiveUsdcCents)
            assertTrue(armed.generation > first.generation, "a new gesture")
            swipe(session)
        }
        authorizations(3)
    }

    /** A swipe on a card that sells, refused because the Dollars the server holds are not the ones reviewed. */
    private fun TestScope.refusedOnDollars(reviewed: Long, server: Long): WithdrawSession {
        val (session, _) = refusedOnTerms(reviewed, mixed(server))
        assertTrue(session.review.state.value.canSwipe, "the server's read armed the card")
        return session
    }

    /** The review a swipe was on (6.00 over [reviewed] Dollars), refused as outdated, and what the tray closed on. */
    private fun TestScope.refusedOnTerms(reviewed: Long, server: WithdrawalFundingInputs): Pair<WithdrawSession, ReviewState> {
        every { submission.availability() } returns WithdrawalAvailability.All
        verified = Result.success(mixed(reviewed))
        val session = review(amountMicros = 6_000_000)
        val swiped = session.review.state.value
        authorized = Result.failure(WithdrawalError.ReviewOutdated("funding"))
        verified = Result.success(server)
        swipe(session)
        // The failure tray closes; the review is on what the server read.
        session.submit.onCancel()
        settle()
        return session to swiped
    }

    @Test
    fun `landed Dollars that cover the amount turn the mixed card into a Dollars-only one at rest`() = runTest(dispatcher) {
        val (session, swiped) = refusedOnTerms(reviewed = 4_000_000, server = mixed(7_000_000))
        val now = session.review.state.value
        assertEquals(ReviewCard.Mixed, swiped.card)
        assertEquals(ReviewCard.DollarsOnly, now.card)
        assertTrue(now.canSwipe, "armed on the new card")
        assertTrue(now.generation > swiped.generation, "a new gesture from rest")
        assertFalse(session.review.onConfirm(swiped.generation), "the swipe on the old card cannot submit")

        // The swipe on it sells nothing.
        swipe(session)
        coVerify(exactly = 1) {
            authorizer.authorize(owner, match { it.plan(6_000_000).isDollarsOnly }, 6_000_000, any(), any())
        }
    }

    @Test
    fun `an older mixed tick from the cache does not take the Dollars-only card away`() = runTest(dispatcher) {
        val (session, _) = refusedOnTerms(reviewed = 4_000_000, server = mixed(7_000_000))
        val armed = session.review.state.value
        assertEquals(ReviewCard.DollarsOnly, armed.card)

        cached.emit(mixed(4_000_000))
        settle()
        assertEquals(armed, session.review.state.value)
        assertTrue(session.review.state.value.phase != ReviewPhase.Unavailable)
    }

    @Test
    fun `a Dollars-only card that lands more than 1 percent under the swiped estimate waits for Accept`() = runTest(dispatcher) {
        // The fee went up as the Dollars landed: 5.60 to receive, where the swipe was on 5.74.
        val (session, swiped) = refusedOnTerms(reviewed = 4_000_000, server = mixed(7_000_000, feeMicros = 400_000))
        val now = session.review.state.value
        assertEquals(ReviewCard.DollarsOnly, now.card)
        assertEquals(ReviewPhase.Dropped, now.phase)
        assertTrue(now.showsAccept && !now.canSwipe)
        assertEquals(QuoteDrop(previousCents = swiped.receiveUsdcCents, newCents = now.receiveUsdcCents), now.drop)
        assertTrue(now.generation > swiped.generation)
        assertFalse(session.review.onConfirm(now.generation), "no swipe until it is accepted")

        session.review.onAccept()
        val accepted = session.review.state.value
        assertTrue(accepted.canSwipe && accepted.generation > now.generation)
        swipe(session)
        authorizations(2)
    }

    @Test
    fun `an older Dollars figure from the cache does not replace the one the server read gave`() = runTest(dispatcher) {
        val session = refusedOnDollars(reviewed = 4_000_000, server = 5_000_000)
        val fresh = session.review.state.value

        // The cached copy has not caught up with the sale that paid in: it is older, not a change.
        cached.emit(mixed(4_000_000))
        settle()
        assertEquals(fresh, session.review.state.value)

        // The next swipe is authorized on the server's Dollars and is not refused for them again.
        swipe(session)
        coVerify(exactly = 1) {
            authorizer.authorize(owner, match { it.dollarsQuarks() == 5_000_000L }, 6_000_000, any(), any())
        }
    }

    @Test
    fun `a Dollars drop that is real is not held back once the server read has it`() = runTest(dispatcher) {
        val session = refusedOnDollars(reviewed = 4_000_000, server = 3_000_000)
        val fresh = session.review.state.value

        // The cache agrees with the server's figure: nothing to hold back.
        cached.emit(mixed(3_000_000))
        settle()
        assertEquals(fresh, session.review.state.value)

        // And it can fall further: a figure below the baseline reaches the review once one at it has.
        cached.emit(mixed(2_500_000))
        settle()
        assertTrue(session.review.state.value != fresh, "the later drop reached the review")
        authorizations(1)
    }

    /** A funding flow that hands its cached value to whoever subscribes, as the app's cached balances do. */
    private fun replaying(value: WithdrawalFundingInputs) {
        val flow = MutableSharedFlow<WithdrawalFundingInputs?>(replay = 1, extraBufferCapacity = 8)
        check(flow.tryEmit(value))
        every { funding.observe(any()) } returns flow
    }

    @Test
    fun `a cached Dollars figure lower than the opening read does not break a Dollars-only card`() = runTest(dispatcher) {
        // 3.50 over 4.00 Dollars: the cache still has 3.00, from before an earlier sale paid in.
        verified = Result.success(inputs(OLD_FEE, dollarsMicros = 4_000_000))
        replaying(inputs(OLD_FEE, dollarsMicros = 3_000_000))
        val session = opened(amountMicros = 3_500_000)
        settle()
        assertEquals(ReviewCard.DollarsOnly, session.review.state.value.card)
        assertTrue(session.review.state.value.canSwipe, "still swipeable")
    }

    @Test
    fun `a cached Dollars figure lower than the opening read does not get the first swipe on a mixed card refused`() = runTest(dispatcher) {
        every { submission.availability() } returns WithdrawalAvailability.All
        verified = Result.success(mixed(4_000_000))
        replaying(mixed(3_000_000))
        val session = opened(amountMicros = 6_000_000)
        settle()
        swipe(session)
        // The swipe is on the Dollars the opening read had, which is what the server holds.
        coVerify(exactly = 1) {
            authorizer.authorize(owner, match { it.dollarsQuarks() == 4_000_000L }, 6_000_000, any(), any())
        }
    }

    @Test
    fun `a cached value at or above the opening read still reaches the review`() = runTest(dispatcher) {
        verified = Result.success(inputs(OLD_FEE, dollarsMicros = 4_000_000))
        val opening = run {
            val s = review(amountMicros = 1_000_000)
            s.review.state.value.receiveUsdcCents
        }
        replaying(inputs(NEW_FEE, dollarsMicros = 5_000_000))
        val session = review(amountMicros = 1_000_000)
        settle()
        val landed = session.review.state.value
        assertTrue(landed.receiveUsdcCents < opening, "the changed fee reached the card: $opening -> ${landed.receiveUsdcCents}")
        assertTrue(landed.canSwipe)
    }

    @Test
    fun `a Review Again whose read failed does not keep the card from a Dropped lock on the next refusal`() = runTest(dispatcher) {
        every { submission.availability() } returns WithdrawalAvailability.All
        verified = Result.success(mixed(4_000_000))
        val session = review(amountMicros = 6_000_000)
        val swiped = session.review.state.value
        // An earlier sale's Dollars may not show yet: the tray is up, and its own read lands behind it.
        authorized = Result.failure(WithdrawalError.CreditLag())
        swipe(session)
        assertEquals(SubmitTray.PartialConversion, session.submit.state.value.tray)
        assertTrue(session.review.state.value.canSwipe, "the card came back behind the tray")

        // Review Again reads, and the read fails: the card stays as it was.
        verified = Result.failure(IOException("offline"))
        session.submit.onTryAgain()
        settle()
        assertTrue(session.review.state.value.canSwipe)

        // A new swipe is refused as outdated funding, and the Dollars landed with a fee that takes it over 1 percent.
        authorized = Result.failure(WithdrawalError.ReviewOutdated("funding"))
        verified = Result.success(mixed(7_000_000, feeMicros = 400_000))
        swipe(session)
        val now = session.review.state.value
        assertEquals(ReviewCard.DollarsOnly, now.card)
        assertEquals(ReviewPhase.Dropped, now.phase)
        assertTrue(now.generation > swiped.generation)
        assertFalse(session.review.onConfirm(now.generation), "no swipe until it is accepted")
    }

    private companion object {
        const val OLD_FEE = 250_000L
        const val NEW_FEE = 500_000L
    }
}
