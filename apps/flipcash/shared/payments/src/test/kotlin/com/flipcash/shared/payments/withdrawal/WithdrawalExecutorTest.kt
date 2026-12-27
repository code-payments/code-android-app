package com.flipcash.shared.payments.withdrawal

import com.flipcash.shared.payments.withdrawal.FakeWithdrawalTransport.Await
import com.flipcash.shared.payments.withdrawal.FakeWithdrawalTransport.Submit
import com.getcode.opencode.internal.solana.model.SwapId
import com.getcode.opencode.model.accounts.AccountCluster
import com.getcode.opencode.model.core.errors.ComputeVerifiedFiatError
import com.getcode.opencode.model.core.errors.GetSwapError
import com.getcode.opencode.model.core.errors.SubmitIntentError
import com.getcode.opencode.model.core.errors.SwapError
import com.getcode.opencode.model.financial.CurrencyCode
import com.getcode.opencode.model.financial.Rate
import com.getcode.opencode.model.financial.usdc
import com.getcode.opencode.model.financial.usdf
import com.getcode.opencode.model.transactions.SwapState
import com.getcode.solana.keys.Mint
import com.getcode.solana.keys.PublicKey
import com.getcode.solana.keys.base58
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import java.io.IOException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/** The regions named after a finding hold the regressions for the red-team report on e9dc6686ce. */
class WithdrawalExecutorTest {

    private val accountKey = PublicKey(List(32) { 1 })
    private val account = accountKey.base58()
    private val otherAccount = PublicKey(List(32) { 2 }).base58()
    private val owner = mockk<AccountCluster>(relaxed = true) {
        every { authorityPublicKey } returns accountKey
    }
    private val moony = Mint(List(32) { 7 })
    private val bits = Mint(List(32) { 9 })
    private val destination = PublicKey(List(32) { 22 })
    private val destinationOwner = PublicKey(List(32) { 21 })

    private val transport = FakeWithdrawalTransport(account)
    private val store = InMemoryWithdrawalStore()
    private var executor = newExecutor()

    private fun newExecutor() = WithdrawalExecutor(transport, store, trust = { true })

    /** What a new process has: the server, the wallet and the file, and nothing the executor remembered. */
    private fun recreateProcess() {
        executor = newExecutor()
    }

    private suspend fun review(
        amount: Long,
        to: PublicKey = destination,
        toOwner: PublicKey = destinationOwner,
    ): WithdrawalAuthorization {
        val authorizer = WithdrawalAuthorizer(transport, store)
        val inputs = authorizer.review(owner, transport.verifiedRate!!.currency).getOrThrow()
        return authorizer.authorize(owner, inputs, amount, to, toOwner).getOrThrow()
    }

    /** What the app does with an outcome: analytics takes it, then a screen shows it. */
    private suspend fun deliver(outcome: WithdrawalOutcome): Boolean {
        val (id, at) = when (outcome) {
            is WithdrawalOutcome.Sent -> outcome.receipt.authorizationId to outcome.startedAtMillis
            is WithdrawalOutcome.Failed -> outcome.authorizationId to outcome.startedAtMillis
            else -> error("nothing to deliver in $outcome")
        }
        val reported = executor.acknowledge(owner, id, at) {}
        executor.seen(owner, id, at)
        return reported
    }

    private suspend fun submit(authorization: WithdrawalAuthorization, at: Long = SWIPE) =
        executor.submit(authorization, owner, at)

    /** $2 in Dollars, $3 of moony and $10 of bits: $8 spends the Dollars, sells all the moony and some bits. */
    private suspend fun reviewMixed(): WithdrawalAuthorization {
        transport.serverDollars = 2_000_000
        transport.hold(moony, 3_000_000)
        transport.hold(bits, 10_000_000)
        return review(8_000_000)
    }

    /** $1 in Dollars and $9 of moony: $5 sells $4 of moony. */
    private suspend fun reviewOneSell(): WithdrawalAuthorization {
        transport.serverDollars = 1_000_000
        transport.hold(moony, 9_000_000)
        return review(5_000_000)
    }

    private suspend fun reviewDollarsOnly(amount: Long = 5_000_000): WithdrawalAuthorization {
        transport.serverDollars = 10_000_000
        return review(amount)
    }

    private fun assertFailed(
        outcome: WithdrawalOutcome,
        failure: WithdrawalFailure,
        screen: WithdrawalScreen,
    ): WithdrawalOutcome.Failed {
        val failed = assertIs<WithdrawalOutcome.Failed>(outcome)
        assertEquals(failure, failed.failure, "cause: ${failed.cause}")
        assertEquals(screen, failed.screen)
        return failed
    }

    private fun assertNothingStarted() {
        assertEquals(emptyList(), transport.sells)
        assertEquals(emptyList(), transport.withdrawals)
    }

    // region Sending

    @Test
    fun `dollars alone send once and are sent only when the swap finalises`() = runTest {
        val sent = assertIs<WithdrawalOutcome.Sent>(submit(reviewDollarsOnly()))

        assertTrue(sent.firstReport)
        assertEquals(5_000_000, sent.amount.underlyingTokenAmount.quarks)
        assertEquals(1, transport.withdrawals.size)
        assertEquals(0, transport.sells.size)
        assertEquals(SwapState.FINALIZED, transport.swaps.values.single().view.state)
        assertEquals(5_000_000, transport.serverDollars)
        assertNull(store.attempts[account])
    }

    @Test
    fun `a send that is still settling is pending, not sent`() = runTest {
        transport.withdrawScripts += Submit.Accept(Await.Hang)

        val pending = assertIs<WithdrawalOutcome.Pending>(submit(reviewDollarsOnly()))

        assertEquals(SWIPE, pending.startedAtMillis)
        assertNotNull(store.attempts[account]?.withdrawal)
    }

    @Test
    fun `after restart a different review cannot replace a funded Dollars withdrawal still settling`() = runTest {
        val first = reviewDollarsOnly()
        val other = review(3_000_000, toOwner = PublicKey(List(32) { 31 }))
        transport.withdrawScripts += Submit.Accept(Await.Hang)
        assertIs<WithdrawalOutcome.Pending>(submit(first))
        val original = store.attempts.getValue(account)
        assertEquals(SwapState.FUNDED, transport.swaps.values.single().view.state)

        recreateProcess()
        val blocked = assertIs<WithdrawalOutcome.Pending>(submit(other, SWIPE + 1))

        assertEquals(SWIPE, blocked.startedAtMillis)
        assertEquals(original, store.attempts.getValue(account))
        assertEquals(1, transport.withdrawals.size)
        assertTrue(transport.sells.isEmpty())
    }

    @Test
    fun `every sell is priced before the first, each finalises before the next, and Dollars are reread before the send`() = runTest {
        val authorization = reviewMixed()
        transport.events.clear()

        assertIs<WithdrawalOutcome.Sent>(submit(authorization))

        assertEquals(listOf(moony, bits), transport.sells.map { it.from })
        assertEquals(authorization.sells.map { it.quarks }, transport.sells.map { it.quarks })
        // The card and the check both price, so how often doesn't matter, only when.
        val steps = transport.events.filter { it in setOf("price", "sell", "await", "withdraw") }
        assertEquals(
            listOf("price", "sell", "await", "price", "sell", "await", "price", "withdraw", "await"),
            steps.filterIndexed { index, step -> index == 0 || steps[index - 1] != step },
        )
        assertTrue(steps.indexOf("sell") >= 2)
        val send = transport.events.indexOf("withdraw")
        val lastSettled = transport.events.subList(0, send).lastIndexOf("await")
        assertTrue("refresh" in transport.events.subList(lastSettled, send))
        assertEquals(8_000_000, transport.withdrawals.single().grossUsdMicros)
    }

    @Test
    fun `local display money is sent as its USD value, with the fee in USD`() = runTest {
        transport.verifiedRate = Rate(1.4, CurrencyCode.CAD)
        transport.serverDollars = 300_000_000

        assertIs<WithdrawalOutcome.Sent>(submit(review(300_000_000)))

        val sent = transport.withdrawals.single()
        assertEquals(214_285_714, sent.grossUsdMicros)
        assertEquals(500_000, sent.feeUsdMicros)
        assertEquals(destination, sent.destination)
        assertEquals(destinationOwner, sent.destinationOwner)
    }

    @Test
    fun `an attempt that can't be kept sends nothing`() = runTest {
        val authorization = reviewMixed()
        store.failWrites = true

        val failed = assertFailed(submit(authorization), WithdrawalFailure.PreSend, WithdrawalScreen.NothingSent)

        assertIs<WithdrawalError.NotKept>(failed.cause)
        assertNothingStarted()
    }

    @Test
    fun `balances that can't be reloaded send nothing`() = runTest {
        val authorization = reviewMixed()
        transport.refreshSucceeds = false

        val failed = assertFailed(submit(authorization), WithdrawalFailure.PreSend, WithdrawalScreen.NothingSent)

        assertIs<WithdrawalError.BalancesUnavailable>(failed.cause)
        assertNothingStarted()
    }

    // region Another pending withdrawal to the same owner

    private fun foreignWithdrawal(
        id: Byte = 3,
        net: Long = 4_500_000L,
        to: PublicKey = destinationOwner,
        state: SwapState = SwapState.FUNDED,
    ) = SwapView(
        id = SwapId(List(32) { id }),
        state = state,
        withdrawalTo = to,
        from = Mint.usdf,
        to = Mint.usdc,
        swapQuarks = net,
        feeQuarks = 500_000L,
    )

    private fun pendingReads() = transport.events.count { it == "pending" }

    /** Listed as the server lists a withdrawal it has accepted, CREATED or FUNDED. Both are in flight. */
    private fun anyAmountIsBlockedWhileListed(listed: SwapState) = runTest {
        listOf(4_500_000L, 1_000_000L, 9_000_000L).forEachIndexed { index, net ->
            transport.foreignPending.clear()
            transport.foreignPending += foreignWithdrawal(id = (3 + index).toByte(), net = net, state = listed)
            transport.events.clear()
            assertEquals(null, store.attempts[account])

            val failed = assertFailed(
                submit(reviewDollarsOnly(), SWIPE + index),
                WithdrawalFailure.PreSend,
                WithdrawalScreen.NothingSent,
            )

            assertIs<WithdrawalError.OtherWithdrawalPending>(failed.cause, "$listed for $net")
            assertNothingStarted()
            assertEquals(1, pendingReads(), "$listed for $net")
        }
    }

    @Test
    fun `a funded withdrawal to the same owner blocks a send of any amount, with no local record of it`() =
        anyAmountIsBlockedWhileListed(SwapState.FUNDED)

    @Test
    fun `a created withdrawal to the same owner blocks a send of any amount, with no local record of it`() =
        anyAmountIsBlockedWhileListed(SwapState.CREATED)

    @Test
    fun `a withdrawal pending to another address, a swap that isn't a withdrawal and another account's withdrawal don't block`() = runTest {
        transport.foreignPending += foreignWithdrawal(id = 3, to = PublicKey(List(32) { 30 }))
        transport.foreignPending += SwapView(SwapId(List(32) { 4 }), SwapState.FUNDED)
        transport.pendingByAccount[otherAccount] = mutableListOf(foreignWithdrawal(id = 5))

        assertIs<WithdrawalOutcome.Sent>(submit(reviewDollarsOnly()))

        assertEquals(1, transport.withdrawals.size)
        assertEquals(listOf(account), transport.pendingReaders.distinct())

        // The same listing under this account does block.
        transport.pendingByAccount[account] = mutableListOf(foreignWithdrawal(id = 5))
        val failed = assertFailed(
            submit(reviewDollarsOnly(), SWIPE + 1),
            WithdrawalFailure.PreSend,
            WithdrawalScreen.NothingSent,
        )
        assertIs<WithdrawalError.OtherWithdrawalPending>(failed.cause)
        assertEquals(1, transport.withdrawals.size)
    }

    @Test
    fun `a pending list that can't be read starts nothing, before a sale and before a send`() = runTest {
        transport.pendingLookupError = IOException("offline")

        val mixed = assertFailed(submit(reviewMixed()), WithdrawalFailure.PreSend, WithdrawalScreen.NothingSent)
        assertIs<IOException>(mixed.cause)
        assertNothingStarted()
        assertEquals(1, pendingReads())

        val dollars = assertFailed(
            submit(reviewDollarsOnly(), SWIPE + 1),
            WithdrawalFailure.PreSend,
            WithdrawalScreen.NothingSent,
        )
        assertIs<IOException>(dollars.cause)
        assertNothingStarted()
    }

    @Test
    fun `once the other withdrawal clears, a replay, a status read, a reconcile and a restart start nothing until a fresh swipe, which sends once`() = runTest {
        val authorization = reviewDollarsOnly()
        transport.foreignPending += foreignWithdrawal()
        assertFailed(submit(authorization), WithdrawalFailure.PreSend, WithdrawalScreen.NothingSent)
        transport.foreignPending.clear()

        assertFailed(submit(authorization), WithdrawalFailure.PreSend, WithdrawalScreen.NothingSent)
        executor.status(owner, authorization.id)
        executor.reconcile(owner)
        recreateProcess()
        executor.status(owner, authorization.id)
        executor.reconcile(owner)
        assertFailed(submit(authorization), WithdrawalFailure.PreSend, WithdrawalScreen.NothingSent)
        assertNothingStarted()
        assertEquals(emptyList(), transport.funded)

        assertIs<WithdrawalOutcome.Sent>(submit(authorization, SWIPE + 1))
        assertEquals(1, transport.withdrawals.size)
        assertEquals(emptyList(), transport.funded)
    }

    @Test
    fun `a withdrawal that appears after a sale stops the send, keeps the sale, and a fresh swipe then sends once`() = runTest {
        val authorization = reviewOneSell()
        transport.onAwait = {
            if (transport.sells.size == 1 && transport.foreignPending.isEmpty()) transport.foreignPending += foreignWithdrawal()
        }

        val failed = assertFailed(submit(authorization), WithdrawalFailure.PreSend, WithdrawalScreen.PartialConversion)

        assertIs<WithdrawalError.OtherWithdrawalPending>(failed.cause)
        assertEquals(1, failed.completedSells)
        assertEquals(1, transport.sells.size)
        assertEquals(0, transport.withdrawals.size)

        transport.foreignPending.clear()
        assertFailed(submit(authorization), WithdrawalFailure.PreSend, WithdrawalScreen.PartialConversion)
        executor.reconcile(owner)
        recreateProcess()
        assertFailed(submit(authorization), WithdrawalFailure.PreSend, WithdrawalScreen.PartialConversion)
        assertEquals(1, transport.sells.size)
        assertEquals(0, transport.withdrawals.size)

        // The sale's Dollars now cover the amount, so a fresh review sends them without selling again.
        assertIs<WithdrawalOutcome.Sent>(submit(review(5_000_000), SWIPE + 1))
        assertEquals(1, transport.sells.size)
        assertEquals(1, transport.withdrawals.size)
    }

    @Test
    fun `a withdrawal that appears between two sales stops the second sale`() = runTest {
        val authorization = reviewMixed()
        transport.onAwait = {
            if (transport.sells.size == 1 && transport.foreignPending.isEmpty()) transport.foreignPending += foreignWithdrawal()
        }

        val failed = assertFailed(submit(authorization), WithdrawalFailure.PreSend, WithdrawalScreen.PartialConversion)

        assertIs<WithdrawalError.OtherWithdrawalPending>(failed.cause)
        assertEquals(listOf(moony), transport.sells.map { it.from })
        assertEquals(0, transport.withdrawals.size)
    }

    /**
     * Executor level only. The last step submits the same authorization again, which is how the executor funds a
     * recorded send, and no entry point in the app does: each swipe authorizes anew, and [WithdrawSubmission]
     * refuses it while this send is unresolved. What the app does is in
     * `WithdrawSessionFundingTest`, "a created send held by a pending withdrawal stays held after it clears".
     */
    @Test
    fun `a recovered created send isn't funded while another withdrawal is pending, nor after it clears until the swipe is delivered again`() = runTest {
        val authorization = leaveSendCreated()
        val kept = store.attempts.getValue(account)
        transport.foreignPending += foreignWithdrawal()

        val blocked = assertIs<WithdrawalOutcome.Pending>(submit(authorization, SWIPE + 1))

        assertIs<WithdrawalError.OtherWithdrawalPending>(blocked.cause)
        assertEquals(emptyList(), transport.funded)
        assertEquals(kept, store.attempts[account])

        transport.foreignPending.clear()
        executor.status(owner, authorization.id)
        executor.reconcile(owner)
        recreateProcess()
        executor.status(owner, authorization.id)
        executor.reconcile(owner)
        assertEquals(emptyList(), transport.funded)
        assertEquals(kept, store.attempts[account])
        assertEquals(1, transport.withdrawals.size)

        // A fresh swipe is what funds it: once, under the swap this attempt recorded.
        assertIs<WithdrawalOutcome.Sent>(submit(authorization, SWIPE + 2))
        assertEquals(listOf(transport.withdrawals.single().fundingIntentId), transport.funded)
        assertEquals(1, transport.withdrawals.size)
    }

    @Test
    fun `a recovered created send is funded once under its own id when only unrelated withdrawals are listed`() = runTest {
        val authorization = leaveSendCreated()
        transport.foreignPending += foreignWithdrawal(to = PublicKey(List(32) { 30 }))
        transport.pendingByAccount[otherAccount] = mutableListOf(foreignWithdrawal(id = 6))

        assertIs<WithdrawalOutcome.Sent>(submit(authorization, SWIPE + 1))

        assertEquals(listOf(transport.withdrawals.single().fundingIntentId), transport.funded)
        assertEquals(1, transport.withdrawals.size)
    }

    @Test
    fun `a session that ends while the pending list is read starts nothing, with or without another withdrawal listed`() = runTest {
        listOf(false, true).forEach { listed ->
            transport.foreignPending.clear()
            store.attempts.clear()
            store.results.clear()
            if (listed) transport.foreignPending += foreignWithdrawal()
            val authorization = reviewDollarsOnly()
            val reading = CompletableDeferred<Unit>()
            val readsBefore = pendingReads()
            transport.onPending = { reading.await() }
            val swipe = async { submit(authorization, SWIPE + if (listed) 1 else 0) }
            runCurrent()
            // The swipe is parked inside the pending read, so the session really ends mid-read.
            assertEquals(readsBefore + 1, pendingReads(), "listed=$listed")
            assertTrue(swipe.isActive, "listed=$listed")
            transport.account = otherAccount
            reading.complete(Unit)

            swipe.await()

            assertNothingStarted()
            assertEquals(emptySet(), store.results.keys, "listed=$listed")
            transport.account = account
            transport.onPending = {}
            executor.status(owner, authorization.id)
            executor.reconcile(owner)
            assertNothingStarted()
        }
    }

    // endregion

    // region Finding 1: quantities are priced to USD proceeds before anything is converted

    @Test
    fun `CA 4_21 sells the quarks whose USD proceeds cover the debit`() = runTest {
        transport.verifiedRate = Rate(1.3737, CurrencyCode.CAD)
        transport.serverDollars = 1_000_002
        transport.hold(moony, 2_000_000)
        transport.serverTokens[moony] = 24_903_966_599
        transport.hold(bits, 10_000_000)

        val authorization = review(4_210_000)

        assertEquals(3_064_716, authorization.grossUsdMicros)
        assertEquals(1_000_002, authorization.dollarsUsdMicros)
        assertEquals(
            listOf(
                AuthorizedSell(moony, 24_903_966_599, 2_000_002, sellFeeBps = 0, soldUsdMicros = 2_000_002),
                AuthorizedSell(bits, 805_791_938, 64_712, sellFeeBps = 0, soldUsdMicros = 64_712),
            ),
            authorization.sells,
        )

        assertIs<WithdrawalOutcome.Sent>(submit(authorization))
        assertEquals(listOf(24_903_966_599L, 805_791_938L), transport.sells.map { it.quarks })
        assertEquals(3_064_716, transport.withdrawals.single().grossUsdMicros)
        assertEquals(0, transport.serverDollars)
    }

    @Test
    fun `a 1 percent sell fee comes out of the amount entered, so the send is the amount less the fee`() = runTest {
        transport.hold(bits, 10_000_000, feeBps = 100)

        val authorization = review(6_000_000)

        val sell = authorization.sells.single()
        val market = transport.pools.getValue(bits).market
        assertEquals(6_000_000, market.soldUsdMicros(sell.quarks))
        assertEquals(100, sell.sellFeeBps)
        assertEquals(5_940_000, authorization.grossUsdMicros)
        assertIs<WithdrawalOutcome.Sent>(submit(authorization))
        assertEquals(5_940_000, transport.withdrawals.single().grossUsdMicros)
    }

    @Test
    fun `holding one quark less than authorised starts no sell, even when it is the second leg`() = runTest {
        val authorization = reviewMixed()
        transport.serverTokens[bits] = authorization.sells[1].quarks - 1

        val failed = assertFailed(submit(authorization), WithdrawalFailure.BalanceChanged, WithdrawalScreen.BalanceChanged)

        val short = assertIs<WithdrawalError.HoldingShort>(failed.cause)
        assertEquals(bits, short.from)
        assertNothingStarted()
    }

    @Test
    fun `a reserve that falls on the second leg within 1 percent still sends the approved quantities`() = runTest {
        val authorization = reviewMixed()
        transport.pools.getValue(bits).supply -= 200 * TOKEN

        assertIs<WithdrawalOutcome.Sent>(submit(authorization))

        assertEquals(authorization.sells.map { it.quarks }, transport.sells.map { it.quarks })
        assertTrue(transport.withdrawals.single().grossUsdMicros < authorization.grossUsdMicros)
    }

    @Test
    fun `a reserve that falls on the second leg past 1 percent starts no sell`() = runTest {
        val authorization = reviewMixed()
        transport.pools.getValue(bits).supply -= 200_000 * TOKEN

        assertFailed(submit(authorization), WithdrawalFailure.StaleRate, WithdrawalScreen.StaleRate)

        assertNothingStarted()
    }

    @Test
    fun `a reserve that rises sells the authorised quantities and sends the authorised debit`() = runTest {
        val authorization = reviewMixed()
        transport.pools.getValue(bits).supply += 200 * TOKEN

        assertIs<WithdrawalOutcome.Sent>(submit(authorization))

        assertEquals(authorization.sells.map { it.quarks }, transport.sells.map { it.quarks })
        assertEquals(8_000_000, transport.withdrawals.single().grossUsdMicros)
    }

    @Test
    fun `a second leg at the minimum runs, and a micro under it starts no sell`() = runTest {
        transport.serverDollars = 2_000_000
        transport.hold(moony, 3_000_000)
        transport.hold(bits, 10_000_000)
        val authorization = review(5_010_000)
        assertEquals(AuthorizedSell(bits, 124_519_709, 10_000, sellFeeBps = 0, soldUsdMicros = 10_000), authorization.sells[1])
        val reviewedSupply = transport.pools.getValue(bits).supply

        transport.pools.getValue(bits).supply -= 100 * TOKEN
        val failed = assertFailed(submit(authorization), WithdrawalFailure.BalanceChanged, WithdrawalScreen.BalanceChanged)
        val below = assertIs<WithdrawalError.SellBelowMinimum>(failed.cause)
        assertEquals(9_999, below.soldUsdMicros)
        assertNothingStarted()

        transport.pools.getValue(bits).supply = reviewedSupply
        assertIs<WithdrawalOutcome.Sent>(submit(authorization, SWIPE + 1))
    }

    @Test
    fun `a pricing failure on any leg starts no sell`() = runTest {
        val authorization = reviewMixed()
        val cases = listOf(
            Triple(ComputeVerifiedFiatError.StaleRate(), WithdrawalFailure.StaleRate, WithdrawalScreen.StaleRate),
            Triple(
                ComputeVerifiedFiatError.AmountBelowMinimum(),
                WithdrawalFailure.BalanceChanged,
                WithdrawalScreen.BalanceChanged,
            ),
            Triple(IllegalStateException("no pool"), WithdrawalFailure.PreSend, WithdrawalScreen.NothingSent),
        )
        cases.forEachIndexed { index, (error, failure, screen) ->
            transport.priceSellErrors[bits] = error
            assertFailed(submit(authorization, SWIPE + index), failure, screen)
        }
        assertNothingStarted()
    }

    // endregion

    // region Finding 2: the send is the one that was reviewed

    @Test
    fun `a rate move from 1_40 to 1_45 needs a new review before anything starts`() = runTest {
        transport.verifiedRate = Rate(1.4, CurrencyCode.CAD)
        transport.serverDollars = 90_000_000
        val authorization = review(100_000_000)
        assertEquals(7_093, authorization.netUsdcCents)
        transport.verifiedRate = Rate(1.45, CurrencyCode.CAD)

        val failed = assertFailed(submit(authorization), WithdrawalFailure.StaleRate, WithdrawalScreen.StaleRate)

        assertIs<WithdrawalError.ReviewOutdated>(failed.cause)
        assertNothingStarted()
    }

    @Test
    fun `a rate move within 1 percent needs a new review too`() = runTest {
        transport.verifiedRate = Rate(1.4, CurrencyCode.CAD)
        transport.serverDollars = 90_000_000
        val authorization = review(100_000_000)
        transport.verifiedRate = Rate(1.405, CurrencyCode.CAD)

        val failed = assertFailed(submit(authorization), WithdrawalFailure.StaleRate, WithdrawalScreen.StaleRate)

        assertIs<WithdrawalError.ReviewOutdated>(failed.cause)
        assertNothingStarted()
    }

    @Test
    fun `a rate that falls, so more lands, needs a new review`() = runTest {
        transport.verifiedRate = Rate(1.4, CurrencyCode.CAD)
        transport.serverDollars = 90_000_000
        val authorization = review(100_000_000)
        transport.verifiedRate = Rate(1.3, CurrencyCode.CAD)

        val failed = assertFailed(submit(authorization), WithdrawalFailure.StaleRate, WithdrawalScreen.StaleRate)

        assertIs<WithdrawalError.ReviewOutdated>(failed.cause)
        assertNothingStarted()
    }

    /**
     * The swipe's send is measured from the Dollars the server holds (ruling C), so a micro short of the
     * approved Dollars row is inside the 1% and goes ahead with a micro less. The planner's vector
     * `exec-refreshed-dollars-one-micro-short-mixed` is about planning a review, which this path doesn't run.
     */
    @Test
    fun `Dollars a micro short of a mixed plan send a micro less`() = runTest {
        transport.fee = 250_000
        transport.serverDollars = 4_000_000
        transport.hold(moony, 20_000_000)
        val authorization = review(10_000_000)
        transport.serverDollars = 3_999_999

        assertIs<WithdrawalOutcome.Sent>(submit(authorization))

        assertEquals(authorization.sells.map { it.quarks }, transport.sells.map { it.quarks })
        assertEquals(authorization.grossUsdMicros - 1, transport.withdrawals.single().grossUsdMicros)
    }

    @Test
    fun `Dollars well short of a mixed plan start no conversion`() = runTest {
        transport.fee = 250_000
        transport.serverDollars = 4_000_000
        transport.hold(moony, 20_000_000)
        val authorization = review(10_000_000)
        transport.serverDollars = 2_000_000

        assertFailed(submit(authorization), WithdrawalFailure.StaleRate, WithdrawalScreen.StaleRate)

        assertNothingStarted()
    }

    @Test
    fun `a Dollars-only review never turns into a paid conversion`() = runTest {
        transport.serverDollars = 5_000_000
        transport.hold(moony, 10_000_000)
        val authorization = review(5_000_000)
        assertEquals(emptyList(), authorization.sells)
        transport.serverDollars = 4_999_999

        assertIs<WithdrawalOutcome.Sent>(submit(authorization))

        assertEquals(4_999_999, transport.withdrawals.single().grossUsdMicros)
        assertEquals(emptyList(), transport.sells)
    }

    @Test
    fun `a Dollars-only review with Dollars well short sends nothing and sells nothing`() = runTest {
        transport.serverDollars = 5_000_000
        transport.hold(moony, 10_000_000)
        val authorization = review(5_000_000)
        transport.serverDollars = 4_000_000

        assertFailed(submit(authorization), WithdrawalFailure.StaleRate, WithdrawalScreen.StaleRate)

        assertNothingStarted()
    }

    @Test
    fun `Dollars that arrive after the review don't replace a reviewed conversion`() = runTest {
        val authorization = reviewOneSell()
        transport.serverDollars = 20_000_000

        assertIs<WithdrawalOutcome.Sent>(submit(authorization))

        assertEquals(authorization.sells.single().quarks, transport.sells.single().quarks)
    }

    @Test
    fun `a flat fee that changed needs a new review`() = runTest {
        val authorization = reviewDollarsOnly()
        transport.fee = 510_000

        val failed = assertFailed(submit(authorization), WithdrawalFailure.StaleRate, WithdrawalScreen.StaleRate)

        val changed = assertIs<WithdrawalError.FeeChanged>(failed.cause)
        assertEquals(500_000, changed.reviewedUsdMicros)
        assertEquals(510_000, changed.currentUsdMicros)
        assertNothingStarted()
    }

    // endregion

    // region Finding 3: a dispatched swap is never started twice

    @Test
    fun `a send GetSwap can't find but the pending list shows funded is waited on`() = runTest {
        transport.withdrawScripts += Submit.Unanswered(landed = true, await = Await.Hang)
        transport.getSwapMissing = true
        val authorization = reviewDollarsOnly()

        assertIs<WithdrawalOutcome.Pending>(submit(authorization))
        val kept = assertNotNull(store.attempts[account]?.withdrawal)
        recreateProcess()
        assertIs<WithdrawalOutcome.Pending>(submit(authorization, SWIPE + 1))

        assertEquals(kept, store.attempts[account]?.withdrawal)
        transport.finalize(kept.swapId)
        transport.getSwapMissing = false
        assertIs<WithdrawalOutcome.Sent>(submit(authorization, SWIPE + 2))
        assertEquals(1, transport.withdrawals.size)
        assertEquals(emptyList(), transport.funded)
    }

    @Test
    fun `a send GetSwap can't find but the pending list shows created is funded under its recorded id`() = runTest {
        transport.withdrawScripts += Submit.LeftCreated(SwapError.Other(IOException("stream closed")))
        transport.getSwapMissing = true

        assertIs<WithdrawalOutcome.Sent>(submit(reviewDollarsOnly()))

        val send = transport.withdrawals.single()
        assertEquals(listOf(send.fundingIntentId), transport.funded)
    }

    @Test
    fun `a send neither lookup shows stays pending through a rate failure and a restart, then lands once`() = runTest {
        transport.withdrawScripts += Submit.Unanswered(landed = true)
        transport.getSwapMissing = true
        transport.pendingMissing = true
        val authorization = reviewDollarsOnly()

        val first = assertIs<WithdrawalOutcome.Pending>(submit(authorization))
        assertIs<WithdrawalError.SwapNotVisible>(first.cause)
        val kept = store.attempts.getValue(account)

        transport.verifiedRate = null
        assertIs<WithdrawalOutcome.Pending>(submit(authorization, SWIPE + 1))
        assertIs<WithdrawalOutcome.Pending>(executor.status(owner, authorization.id))
        recreateProcess()
        val restarted = assertIs<WithdrawalOutcome.Pending>(submit(authorization, SWIPE + 2))
        assertEquals(SWIPE, restarted.startedAtMillis)
        assertEquals(kept, store.attempts[account])

        transport.finalize(kept.withdrawal!!.swapId)
        transport.getSwapMissing = false
        assertIs<WithdrawalOutcome.Sent>(submit(authorization, SWIPE + 3))
        assertEquals(1, transport.withdrawals.size)
    }

    @Test
    fun `a sell neither lookup shows stays pending through a retry, then counts once`() = runTest {
        transport.sellScripts += Submit.Unanswered(landed = true)
        transport.getSwapMissing = true
        transport.pendingMissing = true
        val authorization = reviewMixed()

        assertIs<WithdrawalOutcome.Pending>(submit(authorization))
        transport.verifiedRate = null
        assertIs<WithdrawalOutcome.Pending>(submit(authorization, SWIPE + 1))
        recreateProcess()
        assertIs<WithdrawalOutcome.Pending>(submit(authorization, SWIPE + 2))
        assertEquals(1, transport.sells.size)

        transport.verifiedRate = Rate(1.0, CurrencyCode.USD)
        transport.getSwapMissing = false
        transport.pendingMissing = false
        assertIs<WithdrawalOutcome.Sent>(submit(authorization, SWIPE + 3))
        assertEquals(listOf(moony, bits), transport.sells.map { it.from })
        assertEquals(1, transport.withdrawals.size)
    }

    @Test
    fun `an unanswered send that may be paid for and never shows is never started again`() = runTest {
        transport.withdrawScripts += Submit.Unanswered(landed = true)
        transport.getSwapMissing = true
        transport.pendingMissing = true
        val authorization = reviewDollarsOnly()

        repeat(4) { assertIs<WithdrawalOutcome.Pending>(submit(authorization, SWIPE + it)) }

        assertEquals(1, transport.withdrawals.size)
        assertNotNull(store.attempts[account])
    }

    @Test
    fun `a funding failure after the start is ambiguous, not a refusal`() = runTest {
        transport.withdrawScripts += Submit.LeftCreated(SubmitIntentError.StaleState(listOf("stale verified state")))
        transport.getSwapMissing = true
        transport.pendingMissing = true
        val authorization = reviewDollarsOnly()

        assertIs<WithdrawalOutcome.Pending>(submit(authorization))

        transport.getSwapMissing = false
        transport.pendingMissing = false
        assertIs<WithdrawalOutcome.Sent>(submit(authorization, SWIPE + 1))
        assertEquals(1, transport.withdrawals.size)
        assertEquals(1, transport.funded.size)
    }

    @Test
    fun `a failed lookup stays pending`() = runTest {
        transport.withdrawScripts += Submit.Unanswered(landed = true)
        transport.swapLookupError = GetSwapError.Other(IOException("offline"))
        val authorization = reviewDollarsOnly()
        // The check before the send reads the pending list too, so it goes offline with the send.
        transport.onWithdraw = { transport.pendingLookupError = IOException("offline") }

        assertIs<WithdrawalOutcome.Pending>(submit(authorization))
        assertIs<WithdrawalOutcome.Pending>(executor.status(owner, authorization.id))

        assertNotNull(store.attempts[account]?.withdrawal)
        assertEquals(1, transport.withdrawals.size)
    }

    @Test
    fun `a swipe cancelled mid-sell keeps its ids, and the next swipe resumes them`() = runTest {
        val authorization = reviewMixed()
        val waiting = CompletableDeferred<Unit>()
        transport.onAwait = { waiting.await() }
        val swipe = launch { submit(authorization) }
        runCurrent()
        swipe.cancel()
        runCurrent()
        val kept = store.attempts.getValue(account).sells.single()
        assertEquals(transport.sells.single().swapId, kept.swapId)

        transport.onAwait = {}
        recreateProcess()
        assertIs<WithdrawalOutcome.Sent>(submit(authorization, SWIPE + 1))

        assertEquals(listOf(moony, bits), transport.sells.map { it.from })
        assertEquals(1, transport.withdrawals.size)
    }

    /**
     * Same-approval cap. The shared interrupted_cases vectors (`interrupted-same-amount-would-sell-more`,
     * `-one-cent-over-what-is-left`, `-twice-over-what-is-left`, `-swipe-again-on-a-review-that-was-new`,
     * `-new-review-in-turn-same-amount`) plan a second swipe from the balances it finds and refuse it when it would
     * take more from other currencies than the review showed. Android never plans a second swipe: a swipe on the
     * same review resumes the attempt and sells only what the review authorised, so the cap holds by construction.
     * This pins that, with the wallet holding far more of each token than the review saw.
     */
    @Test
    fun `a swipe on the same review again sells the quarks it approved and no more, whatever the wallet holds now`() = runTest {
        val authorization = reviewMixed()
        var awaits = 0
        val stalled = CompletableDeferred<Unit>()
        transport.onAwait = { if (++awaits == 1) stalled.await() }
        val swipe = launch { submit(authorization) }
        runCurrent()
        swipe.cancel()
        runCurrent()
        // Only the first sale has gone out. The second is started after the wallet has changed.
        assertEquals(1, store.attempts.getValue(account).sells.size)
        assertEquals(1, transport.sells.size)

        transport.hold(moony, 30_000_000)
        transport.hold(bits, 30_000_000)
        transport.onAwait = {}
        recreateProcess()
        val sent = assertIs<WithdrawalOutcome.Sent>(submit(authorization, SWIPE + 1))

        assertEquals(authorization.sells.map { it.from to it.quarks }, transport.sells.map { it.from to it.quarks })
        assertEquals(1, transport.withdrawals.size)
        assertTrue(transport.withdrawals.single().grossUsdMicros <= authorization.grossUsdMicros)
        assertEquals(authorization.id, sent.receipt.authorizationId)
    }

    @Test
    fun `a new review over an attempt with a sale still open sells nothing and sends nothing`() = runTest {
        val first = reviewMixed()
        var awaits = 0
        val stalled = CompletableDeferred<Unit>()
        transport.onAwait = { if (++awaits == 2) stalled.await() }
        val swipe = launch { submit(first) }
        runCurrent()
        swipe.cancel()
        runCurrent()
        val kept = store.attempts.getValue(account)
        assertEquals(2, kept.sells.size)

        transport.onAwait = {}
        val second = review(7_000_000)
        assertNotEquals(first.id, second.id)
        assertIs<WithdrawalOutcome.Pending>(submit(second, SWIPE + 1))
        assertEquals(2, transport.sells.size)

        transport.finalize(kept.sells.last().swapId)
        val stopped = assertFailed(
            submit(second, SWIPE + 2),
            WithdrawalFailure.BalanceChanged,
            WithdrawalScreen.BalanceChanged,
        )
        assertIs<WithdrawalError.StaleAttempt>(stopped.cause)
        assertEquals(2, transport.sells.size)
        assertEquals(0, transport.withdrawals.size)
    }

    @Test
    fun `a review read while a sale was open, swiped after the attempt ended, sells nothing it already sold`() = runTest {
        val first = reviewMixed()
        var awaits = 0
        val stalled = CompletableDeferred<Unit>()
        transport.onAwait = { if (++awaits == 2) stalled.await() }
        val swipe = launch { submit(first) }
        runCurrent()
        swipe.cancel()
        runCurrent()
        val kept = store.attempts.getValue(account)
        assertEquals(2, kept.sells.size)

        // A review is opened over the balances as they are while the second sale is still open.
        val authorizer = WithdrawalAuthorizer(transport, store)
        val inputs = authorizer.review(owner, transport.verifiedRate!!.currency).getOrThrow()
        val open = authorizer.authorize(owner, inputs, 8_000_000, destination, destinationOwner)

        // The sale finishes and a different review ends the attempt into a result.
        transport.onAwait = {}
        transport.finalize(kept.sells.last().swapId)
        val elsewhere = review(7_000_000)
        assertNotEquals(first.id, elsewhere.id)
        assertIs<WithdrawalOutcome.Failed>(submit(elsewhere, SWIPE + 1))
        assertNull(store.attempts[account])
        val soldBefore = transport.sells.size

        val late = open.getOrThrow()
        assertTrue(late.readOverAttempt)
        val stopped = assertIs<WithdrawalOutcome.Failed>(submit(late, SWIPE + 2))
        assertEquals(WithdrawalFailure.BalanceChanged, stopped.failure)
        assertIs<WithdrawalError.StaleAttempt>(stopped.cause)

        assertEquals(soldBefore, transport.sells.size)
        assertTrue(transport.withdrawals.size <= 1)
    }

    @Test
    fun `a card read while a sale was open and authorized after the attempt ended sells nothing it already sold`() = runTest {
        val first = reviewMixed()
        var awaits = 0
        val stalled = CompletableDeferred<Unit>()
        transport.onAwait = { if (++awaits == 2) stalled.await() }
        val swipe = launch { submit(first) }
        runCurrent()
        swipe.cancel()
        runCurrent()
        val kept = store.attempts.getValue(account)
        assertEquals(2, kept.sells.size)

        // The card is drawn from balances read while the second sale is still open.
        val authorizer = WithdrawalAuthorizer(transport, store)
        val inputs = authorizer.review(owner, transport.verifiedRate!!.currency).getOrThrow()

        transport.onAwait = {}
        transport.finalize(kept.sells.last().swapId)
        val elsewhere = review(7_000_000)
        assertIs<WithdrawalOutcome.Failed>(submit(elsewhere, SWIPE + 1))
        assertNull(store.attempts[account])
        val soldBefore = transport.sells.size

        // The swipe on that card signs it now, when no attempt is kept any more.
        val late = authorizer.authorize(owner, inputs, 8_000_000, destination, destinationOwner)
            .getOrElse { null }
        // A card that can't be signed at all sells nothing either; one that can is stopped at the swipe.
        late?.let { assertIs<WithdrawalOutcome.Failed>(submit(it, SWIPE + 2)) }

        assertEquals(soldBefore, transport.sells.size)
        assertEquals(0, transport.withdrawals.size)
    }

    @Test
    fun `a second swipe while one runs is pending and starts no swap`() = runTest {
        val authorization = reviewDollarsOnly()
        val waiting = CompletableDeferred<Unit>()
        transport.onAwait = { waiting.await() }
        val first = async { submit(authorization) }
        runCurrent()

        val second = assertIs<WithdrawalOutcome.Pending>(submit(authorization, SWIPE + 5))
        assertEquals(SWIPE, second.startedAtMillis)
        waiting.complete(Unit)

        assertIs<WithdrawalOutcome.Sent>(first.await())
        assertEquals(1, transport.withdrawals.size)
    }

    // endregion

    // region Finding 4: a finalised sell counts once, whatever the wallet shows

    @Test
    fun `a finalised sell whose Dollars aren't proven is not sold again by a retry or a new process`() = runTest {
        val authorization = reviewOneSell()
        transport.onSell = { transport.vaultError = WithdrawalTransportError.UnusableAccounts("scripted") }

        val first = assertIs<WithdrawalOutcome.Pending>(submit(authorization))
        assertIs<WithdrawalTransportError.UnusableAccounts>(first.cause)
        assertEquals(WithdrawalSellState.Finalized, store.attempts.getValue(account).sells.single().state)
        assertIs<WithdrawalOutcome.Pending>(submit(authorization, SWIPE + 1))
        recreateProcess()
        assertIs<WithdrawalOutcome.Pending>(submit(authorization, SWIPE + 2))
        assertIs<WithdrawalOutcome.Pending>(executor.status(owner, authorization.id))
        assertEquals(1, transport.sells.size)
        assertEquals(0, transport.withdrawals.size)

        transport.vaultError = null
        assertIs<WithdrawalOutcome.Sent>(submit(authorization, SWIPE + 3))
        assertEquals(1, transport.sells.size)
        assertEquals(1, transport.withdrawals.size)
    }

    @Test
    fun `a wallet that never catches up doesn't hold back proven sells`() = runTest {
        transport.lagAfterSale = Int.MAX_VALUE

        assertIs<WithdrawalOutcome.Sent>(submit(reviewMixed()))

        assertEquals(2, transport.sells.size)
        assertEquals(1, transport.withdrawals.size)
    }

    @Test
    fun `a sell that pays a little less than its quote within 1 percent still sends`() = runTest {
        transport.proceedsDelta = -1_000

        assertIs<WithdrawalOutcome.Sent>(submit(reviewOneSell()))

        assertEquals(1, transport.sells.size)
        assertEquals(1, transport.withdrawals.size)
    }

    @Test
    fun `a sell that pays past 1 percent less than its quote stops before the send as a partial conversion`() = runTest {
        transport.proceedsDelta = -100_000

        val failed = assertIs<WithdrawalOutcome.Failed>(submit(reviewOneSell()))

        // The Dollars the sale brought in leave the net more than 1% under the estimate: the money is held, and the
        // tray says what it is short of.
        assertIs<WithdrawalError.DollarsShort>(failed.cause)
        assertEquals(WithdrawalScreen.PartialConversion, failed.screen)
        assertEquals(1, failed.completedSells)
        assertNull(store.attempts[account])
        assertEquals(1, transport.sells.size)
        assertEquals(0, transport.withdrawals.size)
    }

    @Test
    fun `a second sell that can't be priced ends as a partial conversion, and isn't retried once it can`() = runTest {
        val authorization = reviewMixed()
        transport.onAwait = { transport.priceSellErrors[bits] = ComputeVerifiedFiatError.StaleRate() }

        val failed = assertIs<WithdrawalOutcome.Failed>(submit(authorization))
        assertIs<ComputeVerifiedFiatError.StaleRate>(failed.cause)
        assertEquals(WithdrawalScreen.PartialConversion, failed.screen)

        transport.onAwait = {}
        transport.priceSellErrors.clear()
        recreateProcess()
        assertIs<WithdrawalOutcome.Failed>(submit(authorization, SWIPE + 1))
        assertEquals(listOf(moony), transport.sells.map { it.from })
        assertEquals(0, transport.withdrawals.size)
    }

    @Test
    fun `a partial conversion delivered again replays and sells nothing more`() = runTest {
        val authorization = reviewMixed()
        transport.withdrawScripts += Submit.Accept(Await.Fail)

        val partial = assertFailed(submit(authorization), WithdrawalFailure.PostSend, WithdrawalScreen.PartialConversion)
        assertTrue(partial.firstReport)
        assertEquals(2, partial.completedSells)
        assertTrue(deliver(partial))
        recreateProcess()

        val again = assertFailed(
            submit(authorization, SWIPE + 1),
            WithdrawalFailure.PostSend,
            WithdrawalScreen.PartialConversion,
        )
        assertFalse(again.firstReport)
        assertEquals(2, transport.sells.size)
        assertEquals(1, transport.withdrawals.size)
    }

    // endregion

    // region Finding 5: a created swap is paid for only as reviewed

    /** The server has the send but not its payment, and the submit that started it couldn't look it up. */
    private suspend fun leaveSendCreated(): WithdrawalAuthorization {
        val authorization = reviewDollarsOnly()
        transport.withdrawScripts += Submit.LeftCreated(SwapError.Timeout())
        transport.swapLookupError = IOException("offline")
        transport.onWithdraw = { transport.pendingLookupError = IOException("offline") }
        assertIs<WithdrawalOutcome.Pending>(submit(authorization))
        assertEquals(emptyList(), transport.funded)
        transport.swapLookupError = null
        transport.pendingLookupError = null
        return authorization
    }

    @Test
    fun `a created send is funded once under its recorded ids`() = runTest {
        val authorization = leaveSendCreated()

        assertIs<WithdrawalOutcome.Sent>(submit(authorization, SWIPE + 1))

        assertEquals(listOf(transport.withdrawals.single().fundingIntentId), transport.funded)
        assertEquals(1, transport.withdrawals.size)
    }

    @Test
    fun `a created send whose record differs from the review is not funded`() = runTest {
        val authorization = leaveSendCreated()
        val swap = transport.swaps.values.single()
        val recorded = swap.view
        val changed = mapOf(
            "funding id" to recorded.copy(fundingIntentId = List(32) { 5 }),
            "no funding id" to recorded.copy(fundingIntentId = null),
            "destination" to recorded.copy(withdrawalTo = PublicKey(List(32) { 30 })),
            "fee" to recorded.copy(feeQuarks = recorded.feeQuarks + 1),
            "amount" to recorded.copy(swapQuarks = recorded.swapQuarks - 1),
            "source" to recorded.copy(from = moony),
        )

        for ((what, view) in changed) {
            swap.view = view
            val pending = assertIs<WithdrawalOutcome.Pending>(submit(authorization, SWIPE + 1), what)
            assertIs<WithdrawalError.SwapMismatch>(pending.cause, what)
            assertEquals(emptyList(), transport.funded, what)
        }

        swap.view = recorded
        assertIs<WithdrawalOutcome.Sent>(submit(authorization, SWIPE + 2))
        assertEquals(1, transport.withdrawals.size)
    }

    @Test
    fun `a created send is not funded from less Dollars, another fee or a worse rate`() = runTest {
        val authorization = leaveSendCreated()

        transport.serverDollars = 4_999_999
        assertIs<WithdrawalOutcome.Pending>(submit(authorization, SWIPE + 1))
        transport.serverDollars = 10_000_000
        transport.fee = 600_000
        assertIs<WithdrawalOutcome.Pending>(submit(authorization, SWIPE + 2))
        transport.fee = 500_000
        transport.verifiedRate = null
        assertIs<WithdrawalOutcome.Pending>(submit(authorization, SWIPE + 3))

        assertEquals(emptyList(), transport.funded)
        assertEquals(1, transport.withdrawals.size)
        assertNotNull(store.attempts[account]?.withdrawal)
    }

    @Test
    fun `a created sell that fell under the minimum is not funded`() = runTest {
        transport.serverDollars = 2_000_000
        transport.hold(bits, 10_000_000)
        val authorization = review(2_010_000)
        transport.sellScripts += Submit.LeftCreated(SwapError.Timeout())
        transport.onSell = {
            transport.swapLookupError = IOException("offline")
            transport.pendingLookupError = IOException("offline")
        }
        assertIs<WithdrawalOutcome.Pending>(submit(authorization))
        transport.swapLookupError = null
        transport.pendingLookupError = null
        transport.pools.getValue(bits).supply -= 100 * TOKEN

        val pending = assertIs<WithdrawalOutcome.Pending>(submit(authorization, SWIPE + 1))
        assertIs<WithdrawalError.SellBelowMinimum>(pending.cause)
        assertEquals(emptyList(), transport.funded)

        transport.pools.getValue(bits).supply += 100 * TOKEN
        assertIs<WithdrawalOutcome.Sent>(submit(authorization, SWIPE + 2))
        assertEquals(1, transport.sells.size)
        assertEquals(1, transport.funded.size)
    }

    @Test
    fun `a created send that moves on during the checks is waited on, not funded`() = runTest {
        val authorization = leaveSendCreated()
        val swap = transport.swaps.values.single()
        transport.onRefresh = { swap.view = swap.view.copy(state = SwapState.FUNDED) }

        assertIs<WithdrawalOutcome.Sent>(submit(authorization, SWIPE + 1))

        assertEquals(emptyList(), transport.funded)
        assertEquals(1, transport.withdrawals.size)
    }

    @Test
    fun `a created send that fails during the checks is the send-failed screen`() = runTest {
        val authorization = leaveSendCreated()
        val swap = transport.swaps.values.single()
        transport.onRefresh = { swap.view = swap.view.copy(state = SwapState.FAILED) }

        assertFailed(submit(authorization, SWIPE + 1), WithdrawalFailure.PostSend, WithdrawalScreen.SendFailed)

        assertEquals(emptyList(), transport.funded)
    }

    @Test
    fun `a funding failure keeps the created send for the next try`() = runTest {
        val authorization = leaveSendCreated()
        transport.fundError = IOException("offline")
        assertIs<WithdrawalOutcome.Pending>(submit(authorization, SWIPE + 1))
        transport.fundError = null

        assertIs<WithdrawalOutcome.Sent>(submit(authorization, SWIPE + 2))

        assertEquals(1, transport.withdrawals.size)
        assertEquals(1, transport.funded.size)
    }

    // endregion

    // region Finding 6: one account, one readable record

    @Test
    fun `an account switched during a sell gets no writes and no send`() = runTest {
        val authorization = reviewMixed()
        val selling = CompletableDeferred<Unit>()
        transport.onSell = { selling.await() }
        val swipe = async { submit(authorization) }
        runCurrent()
        transport.account = otherAccount
        selling.complete(Unit)

        assertIs<WithdrawalOutcome.Pending>(swipe.await())
        assertEquals(1, transport.sells.size)
        assertEquals(account, transport.sells.single().account)
        assertEquals(0, transport.withdrawals.size)
        assertEquals(setOf(account), store.attempts.keys)
        assertEquals(emptySet(), store.results.keys)

        transport.account = account
        transport.onSell = {}
        assertIs<WithdrawalOutcome.Sent>(submit(authorization, SWIPE + 1))
        assertEquals(listOf(moony, bits), transport.sells.map { it.from })
        assertEquals(setOf(account), store.results.keys)
    }

    @Test
    fun `an account switched during the checks starts nothing`() = runTest {
        val authorization = reviewMixed()
        transport.onPriceSell = { transport.account = otherAccount }

        val pending = assertIs<WithdrawalOutcome.Pending>(submit(authorization))

        assertIs<WithdrawalError.AccountChanged>(pending.cause)
        assertNothingStarted()
    }

    @Test
    fun `an account switched while a send settles is reported when it is back`() = runTest {
        val authorization = reviewDollarsOnly()
        transport.onAwait = { transport.account = otherAccount }

        assertIs<WithdrawalOutcome.Pending>(submit(authorization))
        assertEquals(emptySet(), store.results.keys)
        assertIs<WithdrawalOutcome.Pending>(executor.status(owner, authorization.id))

        transport.account = account
        val sent = assertIs<WithdrawalOutcome.Sent>(executor.status(owner, authorization.id))
        assertTrue(sent.firstReport)
        assertEquals(1, transport.withdrawals.size)
    }

    @Test
    fun `an authorization for another account is refused without a write`() = runTest {
        val authorization = reviewDollarsOnly()
        transport.account = otherAccount

        val failed = assertFailed(submit(authorization), WithdrawalFailure.PreSend, WithdrawalScreen.NothingSent)

        assertIs<WithdrawalError.AccountChanged>(failed.cause)
        assertFalse(failed.firstReport)
        assertEquals(emptySet(), store.attempts.keys + store.results.keys)
        assertNothingStarted()
    }

    @Test
    fun `an unreadable record is pending, not empty, and the kept sell survives it`() = runTest {
        transport.sellScripts += Submit.Accept(Await.Hang)
        val authorization = reviewMixed()
        assertIs<WithdrawalOutcome.Pending>(submit(authorization))
        val kept = store.attempts.getValue(account)
        val cause = IOException("disk")
        store.unreadable = cause

        val pending = assertIs<WithdrawalOutcome.Pending>(submit(authorization, SWIPE + 1))
        assertSame(cause, pending.cause)
        assertIs<WithdrawalOutcome.Pending>(executor.status(owner, authorization.id))
        assertIs<StoredWithdrawal.Unreadable>(executor.kept(owner))

        store.unreadable = null
        assertEquals(kept, store.attempts[account])
        transport.finalize(kept.sells.single().swapId)
        assertIs<WithdrawalOutcome.Sent>(submit(authorization, SWIPE + 2))
        assertEquals(listOf(moony, bits), transport.sells.map { it.from })
    }

    // endregion

    // region Finding 7: every swipe gets its own result, once

    @Test
    fun `a kept send on other terms never answers for the new swipe`() = runTest {
        transport.withdrawScripts += Submit.Accept(Await.Hang)
        val first = reviewDollarsOnly()
        assertIs<WithdrawalOutcome.Pending>(submit(first))
        val elsewhere = PublicKey(List(32) { 40 })
        val second = review(3_000_000, to = elsewhere, toOwner = PublicKey(List(32) { 41 }))
        assertNotEquals(first.id, second.id)

        val running = assertIs<WithdrawalOutcome.Pending>(submit(second, SWIPE + 1))
        assertEquals(SWIPE, running.startedAtMillis)
        transport.finalize(transport.withdrawals.single().swapId)

        val stopped = assertFailed(
            submit(second, SWIPE + 2),
            WithdrawalFailure.BalanceChanged,
            WithdrawalScreen.BalanceChanged,
        )
        assertIs<WithdrawalError.StaleAttempt>(stopped.cause)
        assertEquals(second.id, stopped.authorizationId)
        assertTrue(stopped.firstReport)
        assertTrue(deliver(stopped))
        assertEquals(1, transport.withdrawals.size)

        val sent = assertIs<WithdrawalOutcome.Sent>(executor.reconcile(owner))
        assertTrue(sent.firstReport)
        assertEquals(first.id, sent.receipt.authorizationId)
        assertEquals(destination, sent.receipt.destination)
        assertTrue(deliver(sent))
        assertIs<WithdrawalOutcome.Idle>(executor.reconcile(owner))
    }

    @Test
    fun `the same swipe delivered again gets its own receipt without a second send or report`() = runTest {
        val authorization = reviewDollarsOnly()
        val first = assertIs<WithdrawalOutcome.Sent>(submit(authorization))
        assertTrue(deliver(first))
        recreateProcess()

        val second = assertIs<WithdrawalOutcome.Sent>(submit(authorization))

        assertTrue(first.firstReport)
        assertFalse(second.firstReport)
        assertEquals(first.receipt, second.receipt)
        assertFalse(deliver(second))
        assertEquals(1, transport.withdrawals.size)
        assertIs<WithdrawalOutcome.Idle>(executor.reconcile(owner))
    }

    @Test
    fun `a failed swipe delivered again replays, and a new swipe on it runs`() = runTest {
        val authorization = reviewDollarsOnly()
        transport.refreshSucceeds = false
        assertTrue(deliver(assertIs<WithdrawalOutcome.Failed>(submit(authorization))))
        transport.refreshSucceeds = true

        assertFalse(assertIs<WithdrawalOutcome.Failed>(submit(authorization)).firstReport)
        assertNothingStarted()

        assertIs<WithdrawalOutcome.Sent>(submit(authorization, SWIPE + 1))
    }

    @Test
    fun `a status check that sees the send land first is the only one to report it`() = runTest {
        val authorization = reviewDollarsOnly()
        val waiting = CompletableDeferred<Unit>()
        transport.onAwait = { waiting.await() }
        val swipe = async { submit(authorization) }
        runCurrent()
        assertIs<WithdrawalOutcome.Pending>(executor.status(owner, authorization.id))
        transport.finalize(transport.withdrawals.single().swapId)

        val checked = assertIs<WithdrawalOutcome.Sent>(executor.status(owner, authorization.id))
        waiting.complete(Unit)
        val submitted = assertIs<WithdrawalOutcome.Sent>(swipe.await())

        assertTrue(deliver(checked))
        assertFalse(deliver(submitted))
        assertEquals(checked.receipt, submitted.receipt)
        assertEquals(1, store.results.getValue(account).size)
    }

    // endregion

    // region Finding 8: unknown, then partial, then the typed screens

    @Test
    fun `a refusal is typed by its error`() = runTest {
        val sellFee = SwapError.Denied(listOf("swap would not generate a sell fee"))
        val cases = listOf(
            Triple(sellFee, WithdrawalFailure.FeeExceedsAmount, WithdrawalScreen.FeeExceedsAmount),
            Triple(
                SwapError.InvalidSwap(listOf("insufficient balance")),
                WithdrawalFailure.BalanceChanged,
                WithdrawalScreen.BalanceChanged,
            ),
            // Unclassified answers are 4.3c (Q13).
            Triple(SwapError.Denied(listOf("not today")), WithdrawalFailure.PostSend, WithdrawalScreen.SendFailed),
            Triple(SwapError.InvalidSwap(listOf("bad")), WithdrawalFailure.PostSend, WithdrawalScreen.SendFailed),
            Triple(SwapError.Signature(), WithdrawalFailure.PostSend, WithdrawalScreen.SendFailed),
            Triple(SwapError.Unrecognized(), WithdrawalFailure.PostSend, WithdrawalScreen.SendFailed),
        )
        val authorization = reviewDollarsOnly()
        cases.forEachIndexed { index, (error, failure, screen) ->
            transport.withdrawScripts += Submit.Refuse(error)
            assertFailed(submit(authorization, SWIPE + index), failure, screen)
            assertEquals(emptyMap(), transport.swaps)
        }
        assertEquals(cases.size, transport.withdrawals.size)
    }

    @Test
    fun `a send stopped at dispatch every time is given up as nothing sent`() = runTest {
        val authorization = reviewDollarsOnly()
        // Every check passes and every dispatch finds the fee gone.
        var dispatches = 0
        transport.onRefresh = { transport.fee = authorization.feeUsdMicros }
        transport.onDispatch = { dispatches++; transport.fee = null }

        val failed = assertFailed(submit(authorization), WithdrawalFailure.PreSend, WithdrawalScreen.NothingSent)

        assertIs<WithdrawalError.FeeUnavailable>(failed.cause)
        assertEquals(3, dispatches)
        assertNothingStarted()
        assertNull(store.attempts[account])
    }

    @Test
    fun `a refused second sell ends as a partial conversion, and the first one's Dollars stay`() = runTest {
        transport.sellScripts += Submit.Accept()
        transport.sellScripts += Submit.Refuse(SwapError.Denied(listOf("not today")))
        val authorization = reviewMixed()

        val failed = assertIs<WithdrawalOutcome.Failed>(submit(authorization))

        assertIs<SwapError.Denied>(failed.cause)
        assertEquals(WithdrawalScreen.PartialConversion, failed.screen)
        assertEquals(1, failed.completedSells)
        assertTrue(transport.serverDollars >= 5_000_000)
        assertIs<WithdrawalOutcome.Failed>(submit(authorization, SWIPE + 1))
        assertEquals(2, transport.sells.size)
        assertEquals(0, transport.withdrawals.size)
    }

    @Test
    fun `a sell the server failed is send-failed, and is not replanned`() = runTest {
        transport.sellScripts += Submit.Accept(Await.Fail)

        val failed = assertFailed(submit(reviewMixed()), WithdrawalFailure.PostSend, WithdrawalScreen.SendFailed)

        assertIs<WithdrawalError.SellEnded>(failed.cause)
        assertEquals(1, transport.sells.size)
        assertEquals(0, transport.withdrawals.size)
    }

    @Test
    fun `a sell recovered as failed is reported, not dropped for a new plan`() = runTest {
        transport.sellScripts += Submit.Accept(Await.Hang)
        val authorization = reviewMixed()
        assertIs<WithdrawalOutcome.Pending>(submit(authorization))
        transport.fail(transport.sells.single().swapId)
        recreateProcess()

        assertFailed(submit(authorization, SWIPE + 1), WithdrawalFailure.PostSend, WithdrawalScreen.SendFailed)

        assertEquals(1, transport.sells.size)
        assertEquals(0, transport.withdrawals.size)
    }

    @Test
    fun `a send the server failed is the send-failed screen`() = runTest {
        transport.withdrawScripts += Submit.Accept(Await.Fail)

        val failed = assertFailed(submit(reviewDollarsOnly()), WithdrawalFailure.PostSend, WithdrawalScreen.SendFailed)

        assertIs<WithdrawalError.SendEnded>(failed.cause)
    }

    @Test
    fun `a balance at or below the fee offers only Done, though the amount is over the ceiling`() = runTest {
        val authorization = reviewDollarsOnly()
        transport.serverDollars = 500_000

        val failed = assertFailed(submit(authorization), WithdrawalFailure.FeeExceedsAmount, WithdrawalScreen.FeeExceedsAmount)

        assertTrue(failed.balanceAtOrBelowFee)
        assertNothingStarted()
    }

    @Test
    fun `a fee that meets the amount is the fee tray, with another amount still possible`() = runTest {
        val authorization = reviewDollarsOnly(amount = 1_000_000)
        transport.fee = 1_000_000

        val failed = assertFailed(submit(authorization), WithdrawalFailure.FeeExceedsAmount, WithdrawalScreen.FeeExceedsAmount)

        assertFalse(failed.balanceAtOrBelowFee)
        assertNothingStarted()
    }

    @Test
    fun `an unknown sell outranks the completed one before it`() = runTest {
        transport.sellScripts += Submit.Accept()
        transport.sellScripts += Submit.Unanswered(landed = true)
        transport.onSell = {
            transport.getSwapMissing = transport.sells.size == 2
            transport.pendingMissing = transport.sells.size == 2
        }

        assertIs<WithdrawalOutcome.Pending>(submit(reviewMixed()))

        assertEquals(1, store.attempts.getValue(account).completedSells)
    }

    @Test
    fun `a completed sell outranks every typed failure`() {
        for (failure in WithdrawalFailure.entries) {
            assertEquals(WithdrawalScreen.PartialConversion, WithdrawalExecutor.route(failure, completedSells = 1))
            assertNotEquals(WithdrawalScreen.PartialConversion, WithdrawalExecutor.route(failure, completedSells = 0))
        }
    }

    // endregion

    // region Finding 9: the figures shown are the ones signed

    @Test
    fun `CA 107_65 at 1_3737 receives the 77_87 that is signed, on the review and the receipt`() = runTest {
        transport.verifiedRate = Rate(1.3737, CurrencyCode.CAD)
        transport.serverDollars = 200_000_000
        val authorization = review(107_650_000)
        assertEquals(77_865_000, authorization.netUsdMicros)
        assertEquals(7_787, authorization.netUsdcCents)

        val sent = assertIs<WithdrawalOutcome.Sent>(submit(authorization))

        assertEquals(
            WithdrawalReceipt(authorization.id, 77_865_000, 7_787, destination, destinationOwner),
            sent.receipt,
        )
        val signed = transport.swaps.values.single().view
        assertEquals(77_865_000, signed.swapQuarks)
        assertEquals(500_000, signed.feeQuarks)
        assertEquals(Mint.usdc, signed.to)
        assertEquals(Mint.usdf, signed.from)
    }

    @Test
    fun `a rate that is no longer verified sends nothing, and verified par does`() = runTest {
        transport.verifiedRate = Rate(1.0, CurrencyCode.CAD)
        val authorization = reviewDollarsOnly()
        transport.verifiedRate = null
        val failed = assertFailed(submit(authorization), WithdrawalFailure.StaleRate, WithdrawalScreen.StaleRate)
        assertIs<WithdrawalError.NoRate>(failed.cause)

        // The app's fallback when it has no rates is USD at par; it isn't the reviewed currency.
        transport.verifiedRate = Rate(1.0, CurrencyCode.USD)
        assertFailed(submit(authorization, SWIPE + 1), WithdrawalFailure.StaleRate, WithdrawalScreen.StaleRate)
        assertNothingStarted()

        transport.verifiedRate = Rate(1.0, CurrencyCode.CAD)
        assertIs<WithdrawalOutcome.Sent>(submit(authorization, SWIPE + 2))
    }

    // endregion

    // region Check Status

    @Test
    fun `Check Status only reads, and reports a send that landed while away once`() = runTest {
        transport.withdrawScripts += Submit.Accept(Await.Hang)
        assertIs<WithdrawalOutcome.Pending>(submit(reviewDollarsOnly()))
        recreateProcess()
        assertIs<WithdrawalOutcome.Pending>(executor.reconcile(owner))
        transport.finalize(transport.withdrawals.single().swapId)

        assertTrue(deliver(assertIs<WithdrawalOutcome.Sent>(executor.reconcile(owner))))
        assertIs<WithdrawalOutcome.Idle>(executor.reconcile(owner))
        assertEquals(1, transport.withdrawals.size)
    }

    @Test
    fun `Check Status never funds a created swap or starts a missing one`() = runTest {
        leaveSendCreated()
        assertIs<WithdrawalOutcome.Pending>(executor.reconcile(owner))
        transport.getSwapMissing = true
        transport.pendingMissing = true
        assertIs<WithdrawalOutcome.Pending>(executor.reconcile(owner))

        assertEquals(emptyList(), transport.funded)
        assertEquals(1, transport.withdrawals.size)
    }

    @Test
    fun `Check Status after a proven conversion with no send reports it once, and sends nothing`() = runTest {
        transport.sellScripts += Submit.Accept(Await.Hang)
        val authorization = reviewOneSell()
        assertIs<WithdrawalOutcome.Pending>(submit(authorization))
        transport.finalize(transport.sells.single().swapId)

        val failed = assertIs<WithdrawalOutcome.Failed>(executor.status(owner, authorization.id))

        assertEquals(WithdrawalScreen.PartialConversion, failed.screen)
        assertEquals(1, failed.completedSells)
        assertTrue(deliver(failed))
        assertFalse(assertIs<WithdrawalOutcome.Failed>(executor.status(owner, authorization.id)).firstReport)
        assertEquals(1, transport.sells.size)
        assertEquals(0, transport.withdrawals.size)
    }

    @Test
    fun `Check Status reports a send that failed on the server`() = runTest {
        transport.withdrawScripts += Submit.Accept(Await.Hang)
        assertIs<WithdrawalOutcome.Pending>(submit(reviewDollarsOnly()))
        transport.fail(transport.withdrawals.single().swapId)

        assertFailed(executor.reconcile(owner), WithdrawalFailure.PostSend, WithdrawalScreen.SendFailed)
    }

    @Test
    fun `Check Status with nothing kept is idle`() = runTest {
        assertIs<WithdrawalOutcome.Idle>(executor.reconcile(owner))
    }

    @Test
    fun `Still Processing opens 30 seconds after the swipe, counting time away`() {
        assertFalse(WithdrawalExecutor.stillProcessing(SWIPE, SWIPE + 29_999))
        assertTrue(WithdrawalExecutor.stillProcessing(SWIPE, SWIPE + 30_000))
    }

    // endregion

    private companion object {
        const val SWIPE = 1_700_000_000_000L
        const val TOKEN = 10_000_000_000L
    }
}
