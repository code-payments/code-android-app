package com.flipcash.shared.payments.withdrawal

import com.flipcash.shared.payments.withdrawal.FakeWithdrawalTransport.Await
import com.flipcash.shared.payments.withdrawal.FakeWithdrawalTransport.Submit
import com.getcode.opencode.model.accounts.AccountCluster
import com.getcode.opencode.model.core.errors.ComputeVerifiedFiatError
import com.getcode.opencode.model.core.errors.GetSwapError
import com.getcode.opencode.model.core.errors.SubmitIntentError
import com.getcode.opencode.model.core.errors.SwapError
import com.getcode.opencode.model.financial.CurrencyCode
import com.getcode.opencode.model.financial.Rate
import com.getcode.opencode.model.transactions.SwapState
import com.getcode.solana.keys.Mint
import com.getcode.solana.keys.PublicKey
import io.mockk.mockk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration

class WithdrawalExecutorTest {

    private val owner = mockk<AccountCluster>(relaxed = true)
    private val moony = Mint(List(32) { 7 })
    private val bits = Mint(List(32) { 9 })
    private val destination = PublicKey(List(32) { 22 })
    private val destinationOwner = PublicKey(List(32) { 21 })

    private val transport = FakeWithdrawalTransport()
    private val store = InMemoryWithdrawalStore()
    private val executor = WithdrawalExecutor(transport, store).also { it.settleInterval = Duration.ZERO }

    private fun terms(
        amount: Long,
        currency: CurrencyCode = CurrencyCode.USD,
        receive: Long = amount - FEE,
    ) = WithdrawalTerms(
        currency = currency,
        amountMicros = amount,
        receiveMicros = receive,
        flatFeeUsdMicros = FEE,
        destination = destination,
        destinationOwner = destinationOwner,
    )

    private suspend fun submit(terms: WithdrawalTerms, at: Long = SWIPE) = executor.submit(terms, owner, at)

    // Sending

    @Test
    fun `dollars alone send once and are sent only when the swap finalises`() = runTest {
        transport.dollars = 10_000_000

        val outcome = submit(terms(5_000_000))

        val sent = assertIs<WithdrawalOutcome.Sent>(outcome)
        assertTrue(sent.firstReport)
        assertEquals(5_000_000, sent.amount.underlyingTokenAmount.quarks)
        assertEquals(1, transport.withdrawals.size)
        assertEquals(0, transport.sells.size)
        assertEquals(SwapState.FINALIZED, transport.swaps.values.single().state)
        assertEquals(5_000_000, transport.dollars)
        assertNull(store.current)
    }

    @Test
    fun `a send that is still settling is pending, not sent`() = runTest {
        transport.dollars = 10_000_000
        transport.withdrawScripts += Submit.Accept(Await.Hang)

        val outcome = submit(terms(5_000_000))

        assertEquals(WithdrawalOutcome.Pending(SWIPE), outcome)
        assertNotNull(store.current?.withdrawal)
    }

    @Test
    fun `every sell is priced before the first, each finalises before the next, and Dollars are reread before the send`() = runTest {
        transport.dollars = 1_000_000
        transport.balances[moony] = 2_000_000
        transport.balances[bits] = 5_000_000

        val outcome = submit(terms(5_000_000))

        assertIs<WithdrawalOutcome.Sent>(outcome)
        // Dollars first, then the smaller balance whole, then the larger one in part.
        assertEquals(listOf(moony, bits), transport.sells.map { it.from })
        assertEquals(listOf(2_000_000L, 2_000_000L), transport.sells.map { it.nativeMicros })
        val firstSell = transport.events.indexOf("sell")
        // Both legs in preflight, then the first again just before it is sold.
        assertEquals(3, transport.events.take(firstSell).count { it == "price" })
        val order = transport.events.filter { it in setOf("sell", "final", "withdraw") }
        assertEquals(listOf("sell", "final", "sell", "final", "withdraw", "final"), order)
        val send = transport.events.indexOf("withdraw")
        assertTrue(transport.events.subList(transport.events.lastIndexOf("sell"), send).contains("refresh"))
        assertEquals(5_000_000, transport.withdrawals.single().usdMicros)
    }

    @Test
    fun `a plan a micro short of the send at an uneven rate stops before any sell`() = runTest {
        // Known gap in the planner's leg sizing (WithdrawalFunding.kt, not this executor): at
        // 1.3737 CAD per USD it sizes the partial leg as amount - round(D*fx) - round(M*fx) in CAD
        // micros, while whole legs deliver their exact USD. Dollars plus the priced sells come to
        // 1 micro of USD under the send. Preflight refuses it before converting anything, rather
        // than after real sells. This pins today's behaviour until the planner sizes the partial
        // leg to cover the send in USD; then this case should be Sent.
        transport.rate = Rate(1.3737, CurrencyCode.CAD)
        transport.dollars = 1_000_002
        transport.balances[moony] = 2_000_002
        transport.balances[bits] = 5_000_000
        val amount = 4_210_000L
        val fee = FakeWithdrawalTransport.local(FEE, transport.rate!!)

        val outcome = assertIs<WithdrawalOutcome.Failed>(
            submit(terms(amount, CurrencyCode.CAD, receive = amount - fee)),
        )

        assertTrue(transport.sells.isEmpty())
        assertTrue(transport.withdrawals.isEmpty())
        assertEquals(WithdrawalFailure.BalanceChanged, outcome.failure)
        assertEquals(WithdrawalScreen.BalanceChanged, outcome.screen)
        val short = assertIs<WithdrawalError.DollarsShort>(outcome.cause)
        assertEquals(3_064_716, short.neededUsdMicros)
        assertEquals(3_064_715, short.heldUsdMicros)
        assertEquals(1_000_002, transport.dollars)
    }

    @Test
    fun `local display money is sent as its USD value, with the fee in USD`() = runTest {
        transport.rate = Rate(2.0, CurrencyCode.CAD)
        transport.dollars = 10_000_000

        val outcome = submit(terms(8_000_000, CurrencyCode.CAD, receive = 8_000_000 - 2 * FEE))

        assertIs<WithdrawalOutcome.Sent>(outcome)
        val call = transport.withdrawals.single()
        assertEquals(4_000_000, call.usdMicros)
        assertEquals(8_000_000, call.nativeMicros)
        assertEquals(CurrencyCode.CAD, call.currency)
        assertEquals(FEE, call.feeUsdMicros)
        assertEquals(6_000_000, transport.dollars)
    }

    // Preflight (Q1)

    @Test
    fun `a sell under the minimum stops before any sell, without skipping or raising it`() = runTest {
        transport.dollars = 1_000_000
        transport.balances[moony] = 2_000_000
        transport.balances[bits] = 5_000_000
        transport.priceSellOverrides[bits] = 5_000

        val outcome = assertIs<WithdrawalOutcome.Failed>(submit(terms(5_000_000)))

        assertEquals(WithdrawalFailure.BalanceChanged, outcome.failure)
        assertEquals(WithdrawalScreen.BalanceChanged, outcome.screen)
        assertIs<WithdrawalError.SellBelowMinimum>(outcome.cause)
        assertTrue(transport.sells.isEmpty())
        assertTrue(transport.withdrawals.isEmpty())
    }

    @Test
    fun `a stale rate while pricing sells sends nothing`() = runTest {
        transport.dollars = 1_000_000
        transport.balances[moony] = 9_000_000
        transport.priceSellErrors[moony] = ComputeVerifiedFiatError.StaleRate()

        val outcome = assertIs<WithdrawalOutcome.Failed>(submit(terms(5_000_000)))

        assertEquals(WithdrawalScreen.StaleRate, outcome.screen)
        assertTrue(transport.sells.isEmpty())
    }

    @Test
    fun `no current rate is a stale rate`() = runTest {
        transport.rate = null
        transport.dollars = 10_000_000

        val outcome = assertIs<WithdrawalOutcome.Failed>(submit(terms(5_000_000)))

        assertEquals(WithdrawalFailure.StaleRate, outcome.failure)
        assertTrue(outcome.firstReport)
        assertTrue(transport.withdrawals.isEmpty())
    }

    @Test
    fun `a receive that drops more than 1 percent since review is a stale rate, never a silent new quote`() = runTest {
        // Reviewed at 1 CAD per USD; the fee is now 0.75 CAD, so 5.00 CAD receives 4.25, not 4.50.
        transport.rate = Rate(1.5, CurrencyCode.CAD)
        transport.dollars = 10_000_000

        val outcome = assertIs<WithdrawalOutcome.Failed>(submit(terms(5_000_000, CurrencyCode.CAD)))

        assertEquals(WithdrawalFailure.StaleRate, outcome.failure)
        assertIs<WithdrawalError.QuoteDropped>(outcome.cause)
        assertTrue(transport.withdrawals.isEmpty())
    }

    @Test
    fun `a receive that rises lands without a new review`() = runTest {
        transport.rate = Rate(0.9, CurrencyCode.CAD)
        transport.dollars = 10_000_000

        assertIs<WithdrawalOutcome.Sent>(submit(terms(5_000_000, CurrencyCode.CAD)))
    }

    @Test
    fun `balances that no longer cover the amount are a balance change`() = runTest {
        transport.dollars = 3_000_000

        val outcome = assertIs<WithdrawalOutcome.Failed>(submit(terms(5_000_000)))

        assertEquals(WithdrawalScreen.BalanceChanged, outcome.screen)
        assertFalse(outcome.balanceAtOrBelowFee)
    }

    @Test
    fun `an amount the fee meets is the fee tray`() = runTest {
        transport.dollars = 10_000_000

        val outcome = assertIs<WithdrawalOutcome.Failed>(submit(terms(FEE)))

        assertEquals(WithdrawalScreen.FeeExceedsAmount, outcome.screen)
        assertFalse(outcome.balanceAtOrBelowFee)
    }

    @Test
    fun `a balance at or below the fee leaves Done as the only action`() = runTest {
        transport.dollars = FEE

        val outcome = assertIs<WithdrawalOutcome.Failed>(submit(terms(FEE)))

        assertEquals(WithdrawalFailure.FeeExceedsAmount, outcome.failure)
        assertTrue(outcome.balanceAtOrBelowFee)
    }

    @Test
    fun `balances that can't be reloaded send nothing`() = runTest {
        transport.dollars = 10_000_000
        transport.refreshSucceeds = false

        val outcome = assertIs<WithdrawalOutcome.Failed>(submit(terms(5_000_000)))

        assertEquals(WithdrawalScreen.NothingSent, outcome.screen)
        assertTrue(outcome.firstReport)
        assertTrue(transport.withdrawals.isEmpty())
    }

    @Test
    fun `an attempt that can't be kept sends nothing`() = runTest {
        transport.dollars = 10_000_000
        store.putSucceeds = false

        val outcome = assertIs<WithdrawalOutcome.Failed>(submit(terms(5_000_000)))

        assertIs<WithdrawalError.NotKept>(outcome.cause)
        assertTrue(outcome.firstReport)
        assertTrue(transport.withdrawals.isEmpty())
    }

    // Duplicates and interruption (Q2, Q3)

    @Test
    fun `a second swipe while one runs is pending and starts no swap`() = runTest {
        transport.dollars = 10_000_000
        val gate = CompletableDeferred<Unit>()
        transport.withdrawGate = gate

        val first = async { submit(terms(5_000_000)) }
        runCurrent()
        val second = submit(terms(5_000_000), at = SWIPE + 2_000)
        gate.complete(Unit)

        assertEquals(WithdrawalOutcome.Pending(SWIPE), second)
        assertIs<WithdrawalOutcome.Sent>(first.await())
        assertEquals(1, transport.withdrawals.size)
        assertEquals(1, transport.swaps.size)
    }

    @Test
    fun `an unanswered send that landed is waited on, not sent again`() = runTest {
        transport.dollars = 10_000_000
        transport.withdrawScripts += Submit.Unanswered(landed = true, await = Await.Hang)

        assertEquals(WithdrawalOutcome.Pending(SWIPE), submit(terms(5_000_000)))
        transport.swaps.values.single().await = Await.Finalize

        val retry = submit(terms(5_000_000), at = SWIPE + 60_000)

        assertIs<WithdrawalOutcome.Sent>(retry)
        assertEquals(1, transport.withdrawals.size)
        assertEquals(5_000_000, transport.dollars)
    }

    @Test
    fun `an unanswered send the server never saw starts again under the same ids`() = runTest {
        transport.dollars = 10_000_000
        transport.withdrawScripts += Submit.Unanswered(landed = false)

        assertEquals(WithdrawalOutcome.Pending(SWIPE), submit(terms(5_000_000)))
        val retry = submit(terms(5_000_000), at = SWIPE + 60_000)

        assertIs<WithdrawalOutcome.Sent>(retry)
        val (first, second) = transport.withdrawals
        assertEquals(first.swapId, second.swapId)
        assertEquals(first.fundingIntentId, second.fundingIntentId)
        assertEquals(1, transport.swaps.size)
    }

    @Test
    fun `an unanswered sell that landed is counted on retry and the replan sells nothing more`() = runTest {
        transport.dollars = 1_000_000
        transport.balances[moony] = 9_000_000
        transport.sellScripts += Submit.Unanswered(landed = true, await = Await.Hang)

        assertEquals(WithdrawalOutcome.Pending(SWIPE), submit(terms(5_000_000)))
        assertEquals(1, store.current?.sells?.size)
        transport.finalize(transport.swaps.keys.single())

        val retry = submit(terms(5_000_000), at = SWIPE + 60_000)

        assertIs<WithdrawalOutcome.Sent>(retry)
        assertEquals(1, transport.sells.size)
        assertEquals(1, transport.withdrawals.size)
    }

    @Test
    fun `a swipe cancelled while its sell is unanswered keeps the ids, and the next swipe resumes it`() = runTest {
        transport.dollars = 1_000_000
        transport.balances[moony] = 9_000_000
        transport.sellGate = CompletableDeferred()

        val swipe = launch { submit(terms(5_000_000)) }
        runCurrent()
        swipe.cancel()
        swipe.join()

        val kept = assertNotNull(store.current)
        assertEquals(transport.sells.single().swapId, kept.sells.single().swapId)
        assertTrue(transport.withdrawals.isEmpty())

        transport.sellGate = null
        val resumed = WithdrawalExecutor(transport, store).also { it.settleInterval = Duration.ZERO }
        val retry = resumed.submit(terms(5_000_000), owner, SWIPE + 60_000)

        assertIs<WithdrawalOutcome.Sent>(retry)
        assertEquals(1, transport.sells.size)
        assertEquals(1, transport.withdrawals.size)
    }

    @Test
    fun `a swipe cancelled before its send reaches the server sends once, under the kept ids`() = runTest {
        transport.dollars = 10_000_000
        transport.withdrawGate = CompletableDeferred()

        val swipe = launch { submit(terms(5_000_000)) }
        runCurrent()
        swipe.cancel()
        swipe.join()

        val keptId = assertNotNull(store.current?.withdrawal).swapId
        assertTrue(transport.withdrawals.isEmpty())

        transport.withdrawGate = null
        val resumed = WithdrawalExecutor(transport, store).also { it.settleInterval = Duration.ZERO }
        val retry = resumed.submit(terms(5_000_000), owner, SWIPE + 60_000)

        assertIs<WithdrawalOutcome.Sent>(retry)
        assertEquals(keptId, transport.withdrawals.single().swapId)
    }

    @Test
    fun `a delayed sell keeps the attempt pending, then the retry counts it and replans`() = runTest {
        transport.dollars = 1_000_000
        transport.balances[moony] = 2_000_000
        transport.balances[bits] = 5_000_000
        transport.sellScripts += Submit.Accept()
        transport.sellScripts += Submit.Accept(Await.Hang)

        assertEquals(WithdrawalOutcome.Pending(SWIPE), submit(terms(5_000_000)))
        assertEquals(1, store.current?.completedSells)
        transport.finalize(transport.sells.last().swapId)

        val retry = submit(terms(5_000_000), at = SWIPE + 60_000)

        assertIs<WithdrawalOutcome.Sent>(retry)
        assertEquals(2, transport.sells.size)
        assertEquals(1, transport.withdrawals.size)
    }

    @Test
    fun `a completed sell then a refused one is a partial conversion, and its Dollars stay`() = runTest {
        transport.dollars = 1_000_000
        transport.balances[moony] = 2_000_000
        transport.balances[bits] = 5_000_000
        transport.sellScripts += Submit.Accept()
        transport.sellScripts += Submit.Refuse(SwapError.InvalidSwap(listOf("insufficient balance")))

        val outcome = assertIs<WithdrawalOutcome.Failed>(submit(terms(5_000_000)))

        assertEquals(WithdrawalFailure.BalanceChanged, outcome.failure)
        assertEquals(1, outcome.completedSells)
        assertEquals(WithdrawalScreen.PartialConversion, outcome.screen)
        assertEquals(3_000_000, transport.dollars)
        assertTrue(transport.withdrawals.isEmpty())
        assertNull(store.current)
    }

    @Test
    fun `a sell the server failed sends nothing`() = runTest {
        transport.dollars = 1_000_000
        transport.balances[moony] = 9_000_000
        transport.sellScripts += Submit.Accept(Await.Fail)

        val outcome = assertIs<WithdrawalOutcome.Failed>(submit(terms(5_000_000)))

        assertEquals(WithdrawalScreen.NothingSent, outcome.screen)
        assertTrue(transport.withdrawals.isEmpty())
    }

    @Test
    fun `a send the server failed after submit is the send-failed screen`() = runTest {
        transport.dollars = 10_000_000
        transport.withdrawScripts += Submit.Accept(Await.Fail)

        val outcome = assertIs<WithdrawalOutcome.Failed>(submit(terms(5_000_000)))

        assertEquals(WithdrawalScreen.SendFailed, outcome.screen)
    }

    @Test
    fun `Dollars that settle late are waited for, then sent`() = runTest {
        transport.dollars = 1_000_000
        transport.balances[moony] = 9_000_000
        transport.dollarsLagRefreshes = 3

        assertIs<WithdrawalOutcome.Sent>(submit(terms(5_000_000)))
    }

    @Test
    fun `Dollars that never settle stop before the send as a partial conversion`() = runTest {
        transport.dollars = 1_000_000
        transport.balances[moony] = 9_000_000
        transport.dollarsLagRefreshes = 100

        val outcome = assertIs<WithdrawalOutcome.Failed>(submit(terms(5_000_000)))

        assertIs<WithdrawalError.DollarsShort>(outcome.cause)
        assertEquals(WithdrawalScreen.PartialConversion, outcome.screen)
        assertTrue(transport.withdrawals.isEmpty())
    }

    @Test
    fun `a swap left created is funded by a submit under its recorded ids`() = runTest {
        transport.dollars = 10_000_000
        transport.withdrawScripts += Submit.LeftCreated(SwapError.TransactionFailed(listOf("funding failed")))

        val outcome = submit(terms(5_000_000))

        assertIs<WithdrawalOutcome.Sent>(outcome)
        assertEquals(listOf(transport.withdrawals.single().swapId), transport.funded)
    }

    @Test
    fun `a refused send the server never started is classified by its error`() = runTest {
        transport.dollars = 10_000_000
        transport.withdrawScripts += Submit.Refuse(SwapError.Denied(listOf("swap would not generate a sell fee")))

        val fee = assertIs<WithdrawalOutcome.Failed>(submit(terms(5_000_000)))
        assertEquals(WithdrawalScreen.FeeExceedsAmount, fee.screen)

        transport.withdrawScripts += Submit.Refuse(SubmitIntentError.StaleState(listOf("stale")))
        val stale = assertIs<WithdrawalOutcome.Failed>(submit(terms(5_000_000), at = SWIPE + 1))
        assertEquals(WithdrawalScreen.StaleRate, stale.screen)
        assertEquals(10_000_000, transport.dollars)
    }

    @Test
    fun `another pending withdrawal to the same owner blocks the send, other swaps don't`() = runTest {
        transport.dollars = 10_000_000
        transport.foreignPending += SwapView(com.getcode.opencode.internal.solana.model.SwapId(List(32) { 40 }), SwapState.FUNDED)

        assertIs<WithdrawalOutcome.Sent>(submit(terms(5_000_000)))

        transport.foreignPending += SwapView(
            com.getcode.opencode.internal.solana.model.SwapId(List(32) { 41 }),
            SwapState.SUBMITTING,
            withdrawalTo = destinationOwner,
        )
        val blocked = assertIs<WithdrawalOutcome.Failed>(submit(terms(1_000_000), at = SWIPE + 1))
        assertIs<WithdrawalError.OtherWithdrawalPending>(blocked.cause)
        assertEquals(1, transport.withdrawals.size)
    }

    @Test
    fun `a kept attempt on other terms is settled by reading, and the new swipe sends nothing`() = runTest {
        transport.dollars = 10_000_000
        transport.withdrawScripts += Submit.Accept(Await.Hang)
        assertEquals(WithdrawalOutcome.Pending(SWIPE), submit(terms(5_000_000)))

        val other = submit(terms(2_000_000), at = SWIPE + 60_000)

        assertEquals(WithdrawalOutcome.Pending(SWIPE), other)
        assertEquals(1, transport.withdrawals.size)
    }

    // Check Status and resume (Q17, Q35)

    @Test
    fun `Check Status only reads, and reports a send that landed while away once`() = runTest {
        transport.dollars = 10_000_000
        transport.withdrawScripts += Submit.Accept(Await.Hang)
        assertEquals(WithdrawalOutcome.Pending(SWIPE), submit(terms(5_000_000)))

        assertEquals(WithdrawalOutcome.Pending(SWIPE), executor.status(owner))
        transport.finalize(transport.withdrawals.single().swapId)

        val sent = assertIs<WithdrawalOutcome.Sent>(executor.status(owner))
        assertTrue(sent.firstReport)
        assertEquals(WithdrawalOutcome.Idle, executor.status(owner))
        assertEquals(1, transport.withdrawals.size)
    }

    @Test
    fun `Check Status never funds a created swap or starts a missing one`() = runTest {
        transport.dollars = 10_000_000
        transport.withdrawScripts += Submit.Unanswered(landed = false)
        assertEquals(WithdrawalOutcome.Pending(SWIPE), submit(terms(5_000_000)))

        assertEquals(WithdrawalOutcome.Pending(SWIPE), executor.status(owner))
        assertEquals(1, transport.withdrawals.size)

        transport.swaps.clear()
        transport.withdrawScripts += Submit.LeftCreated(SwapError.TransactionFailed(listOf("x")), Await.Hang)
        assertEquals(WithdrawalOutcome.Pending(SWIPE), submit(terms(5_000_000), at = SWIPE + 1))
        transport.funded.clear()
        transport.swaps.values.single().state = SwapState.CREATED

        assertEquals(WithdrawalOutcome.Pending(SWIPE), executor.status(owner))
        assertTrue(transport.funded.isEmpty())
        assertEquals(2, transport.withdrawals.size)
    }

    @Test
    fun `Check Status keeps a sell the server can't find yet, so the next swipe doesn't sell again`() = runTest {
        transport.dollars = 1_000_000
        transport.balances[moony] = 9_000_000
        transport.sellScripts += Submit.Unanswered(landed = true, await = Await.Hang)
        assertEquals(WithdrawalOutcome.Pending(SWIPE), submit(terms(5_000_000)))

        // The server hasn't recorded the unanswered sell yet.
        transport.swapLookupError = GetSwapError.NotFound()
        assertEquals(WithdrawalOutcome.Pending(SWIPE), executor.status(owner))
        assertEquals(1, store.current?.sells?.size)

        transport.swapLookupError = null
        transport.finalize(transport.sells.single().swapId)
        val retry = submit(terms(5_000_000), at = SWIPE + 60_000)

        assertIs<WithdrawalOutcome.Sent>(retry)
        assertEquals(1, transport.sells.size)
        assertEquals(1, transport.withdrawals.size)
    }

    @Test
    fun `Check Status reports a send that failed on the server`() = runTest {
        transport.dollars = 10_000_000
        transport.withdrawScripts += Submit.Accept(Await.Hang)
        submit(terms(5_000_000))
        transport.fail(transport.withdrawals.single().swapId)

        val outcome = assertIs<WithdrawalOutcome.Failed>(executor.status(owner))

        assertEquals(WithdrawalScreen.SendFailed, outcome.screen)
        assertTrue(outcome.firstReport)
    }

    @Test
    fun `Check Status with nothing kept is idle`() = runTest {
        assertEquals(WithdrawalOutcome.Idle, executor.status(owner))
    }

    @Test
    fun `a failed lookup stays pending`() = runTest {
        transport.dollars = 10_000_000
        transport.withdrawScripts += Submit.Accept(Await.Hang)
        submit(terms(5_000_000))
        transport.swapLookupError = IllegalStateException("offline")

        assertEquals(WithdrawalOutcome.Pending(SWIPE), executor.status(owner))
        assertNotNull(store.current)
    }

    // Still Processing and routing (Q14, Q43)

    @Test
    fun `Still Processing opens 30 seconds after the swipe, counting time away`() {
        assertFalse(WithdrawalExecutor.stillProcessing(SWIPE, SWIPE + 29_999))
        assertTrue(WithdrawalExecutor.stillProcessing(SWIPE, SWIPE + 30_000))
        assertTrue(WithdrawalExecutor.stillProcessing(SWIPE, SWIPE + 600_000))
    }

    @Test
    fun `a completed sell outranks every typed failure`() {
        val expected = mapOf(
            WithdrawalFailure.StaleRate to WithdrawalScreen.StaleRate,
            WithdrawalFailure.PreSend to WithdrawalScreen.NothingSent,
            WithdrawalFailure.BalanceChanged to WithdrawalScreen.BalanceChanged,
            WithdrawalFailure.FeeExceedsAmount to WithdrawalScreen.FeeExceedsAmount,
            WithdrawalFailure.PostSend to WithdrawalScreen.SendFailed,
        )
        for ((failure, screen) in expected) {
            assertEquals(screen, WithdrawalExecutor.route(failure, completedSells = 0))
            assertEquals(WithdrawalScreen.PartialConversion, WithdrawalExecutor.route(failure, completedSells = 1))
        }
    }

    private companion object {
        const val FEE = 500_000L
        const val SWIPE = 1_700_000_000_000L
    }
}
