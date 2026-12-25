package com.flipcash.shared.payments.withdrawal

import com.flipcash.shared.payments.withdrawal.FakeWithdrawalTransport.Await
import com.flipcash.shared.payments.withdrawal.FakeWithdrawalTransport.Submit
import com.getcode.opencode.internal.solana.model.SwapId
import com.getcode.opencode.model.accounts.AccountCluster
import com.getcode.opencode.model.transactions.SwapState
import com.getcode.solana.keys.Mint
import com.getcode.solana.keys.PublicKey
import com.getcode.solana.keys.base58
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * A withdrawal kept by the installed build, commit 36d0ec036c ("fail closed when a pending swap can't be decoded"),
 * read by this one. That build's serializer wrote a `send=` row of two fields (swap id, funding intent id) and a
 * `result=` row of six; this build adds a trailing field to each. [installed] writes the rows the way that commit's
 * `WithdrawalCodec.encode` did, field by field and independent of today's codec, so a later change to the codec
 * (the kept-attempt tag, say) cannot change what these tests feed it. [a record written by 36d0ec036c, as stored]
 * pins the same shape as literal text.
 *
 * What an upgrade must not do: leave the account stopped for good, read the old terms as fee-inclusive ones, or drop
 * the record on its own. A sale that is really uncertain still stops the swipe.
 */
class WithdrawalUpgradeRecordTest {

    private val accountKey = PublicKey(List(32) { 1 })
    private val account = accountKey.base58()
    private val owner = mockk<AccountCluster>(relaxed = true) { every { authorityPublicKey } returns accountKey }
    private val moony = Mint(List(32) { 7 })
    private val bits = Mint(List(32) { 9 })
    private val destination = PublicKey(List(32) { 22 })
    private val destinationOwner = PublicKey(List(32) { 21 })

    private val transport = FakeWithdrawalTransport(account)
    private val store = InMemoryWithdrawalStore()
    private var executor = WithdrawalExecutor(transport, store, trust = { true })

    private suspend fun review(amount: Long): WithdrawalAuthorization {
        val authorizer = WithdrawalAuthorizer(transport, store)
        val inputs = authorizer.review(owner, transport.verifiedRate!!.currency).getOrThrow()
        return authorizer.authorize(owner, inputs, amount, destination, destinationOwner).getOrThrow()
    }

    /** $2 in Dollars, $3 of moony and $10 of bits: $8 spends the Dollars, sells all the moony and some bits. */
    private suspend fun reviewMixed(): WithdrawalAuthorization {
        transport.serverDollars = 2_000_000
        transport.hold(moony, 3_000_000)
        transport.hold(bits, 10_000_000)
        return review(8_000_000)
    }

    /**
     * The text 36d0ec036c wrote for [attempt]: `started`, `authorization` (ten fields) with its `leg` rows, a `sell` row
     * of nine fields per sale and, once a send was made, a `send` row of two. Nothing here comes from today's codec.
     */
    @OptIn(ExperimentalStdlibApi::class)
    private fun installed(attempt: WithdrawalAttempt): String = buildString {
        fun row(name: String, vararg fields: Any) = appendLine("$name=${fields.joinToString("|")}")
        val a = attempt.authorization
        appendLine("v2")
        row("started", attempt.startedAtMillis)
        row(
            "authorization", a.id, a.account, a.currency.name, a.amountMicros, a.fx.toRawBits(), a.grossUsdMicros,
            a.feeUsdMicros, a.dollarsUsdMicros, a.destination.base58(), a.destinationOwner.base58(),
        )
        for (leg in a.sells) {
            row("leg", leg.from.base58(), leg.quarks, leg.proceedsUsdMicros, leg.sellFeeBps ?: "none", leg.soldUsdMicros ?: "none")
        }
        for (sell in attempt.sells) {
            row(
                "sell", sell.from.base58(), sell.swapId.value.toByteArray().toHexString(),
                sell.fundingIntentId.toByteArray().toHexString(), sell.quarks, sell.proceedsUsdMicros, sell.heldQuarks,
                sell.dollarsUsdMicros, sell.state.name, sell.soldUsdMicros ?: "none",
            )
        }
        attempt.withdrawal?.let {
            row("send", it.swapId.value.toByteArray().toHexString(), it.fundingIntentId.toByteArray().toHexString())
        }
        append("end")
    }

    private fun asInstalled(attempt: WithdrawalAttempt): String {
        val text = installed(attempt)
        if (attempt.withdrawal != null) {
            assertEquals(2, text.lines().single { it.startsWith("send=") }.substringAfter('=').split('|').size)
        }
        assertEquals(10, text.lines().single { it.startsWith("authorization=") }.substringAfter('=').split('|').size)
        return text
    }

    /** The app is closed, updated and opened: the file holds the installed build's text, and nothing else is remembered. */
    private fun upgrade() {
        val kept = store.attempts.getValue(account)
        val text = asInstalled(kept)
        val read = WithdrawalCodec.attempt(text)
        // Nothing the installed build wrote is lost or given a value it didn't have.
        assertEquals(WithdrawalTerms.Untagged, read.authorization.terms)
        // The installed build never wrote the planned Dollars, so an upgraded record reads it as absent.
        assertEquals(kept.authorization.copy(terms = WithdrawalTerms.Untagged, plannedDollarsUsdMicros = null), read.authorization)
        assertEquals(kept.sells, read.sells)
        assertEquals(kept.withdrawal?.swapId, read.withdrawal?.swapId)
        assertNull(read.withdrawal?.sendUsdMicros)
        store.attempts[account] = read
        executor = WithdrawalExecutor(transport, store, trust = { true })
    }

    private fun end(state: SwapState, swap: SwapId) {
        when (state) {
            SwapState.FINALIZED -> transport.finalize(swap)
            SwapState.FAILED -> transport.fail(swap)
            else -> transport.swaps.getValue(swap).let { it.view = it.view.copy(state = state) }
        }
    }

    @Test
    fun `a sale left uncertain by the installed build stays pending while it is uncertain, then is resolved either way`() =
        runTest {
            for (ended in listOf(SwapState.FINALIZED, SwapState.FAILED, SwapState.CANCELLED)) {
                WithdrawalUpgradeRecordTest().sameReviewAfter(ended)
            }
        }

    private suspend fun sameReviewAfter(ended: SwapState) {
        transport.sellScripts += Submit.Accept(Await.Hang)
        val authorization = reviewMixed()
        assertIs<WithdrawalOutcome.Pending>(executor.submit(authorization, owner, SWIPE))
        val sale = store.attempts.getValue(account).sells.single()
        assertEquals(WithdrawalSellState.Dispatched, sale.state)
        upgrade()

        // Uncertain: nothing is sold again or sent, and the record stays.
        assertIs<WithdrawalOutcome.Pending>(executor.submit(authorization, owner, SWIPE + 1))
        assertEquals(1, transport.sells.size)
        assertEquals(emptyList(), transport.withdrawals)
        assertEquals(sale, store.attempts.getValue(account).sells.single())

        end(ended, sale.swapId)
        val outcome = executor.submit(authorization, owner, SWIPE + 2)
        if (ended == SwapState.FINALIZED) {
            val sent = assertIs<WithdrawalOutcome.Sent>(outcome, "$ended: $outcome")
            // The send is what the installed build's review signed: its figures, not a re-reading of them.
            assertEquals(authorization.grossUsdMicros, transport.withdrawals.single().grossUsdMicros)
            assertEquals(authorization.netUsdMicros, sent.receipt.netUsdMicros)
        } else {
            val failed = assertIs<WithdrawalOutcome.Failed>(outcome, "$ended: $outcome")
            assertEquals(0, failed.completedSells)
            assertEquals(emptyList(), transport.withdrawals)
            assertNull(store.attempts[account])
        }
    }

    @Test
    fun `a new review over the installed build's uncertain sale waits, then replaces the record once the sale is over`() =
        runTest {
            for (ended in listOf(SwapState.FINALIZED, SwapState.FAILED, SwapState.CANCELLED)) {
                WithdrawalUpgradeRecordTest().newReviewAfter(ended)
            }
        }

    private suspend fun newReviewAfter(ended: SwapState) {
        transport.sellScripts += Submit.Accept(Await.Hang)
        val first = reviewMixed()
        assertIs<WithdrawalOutcome.Pending>(executor.submit(first, owner, SWIPE))
        val sale = store.attempts.getValue(account).sells.single()
        upgrade()
        val second = review(1_000_000)
        assertNotEquals(first.id, second.id)

        // Uncertain: the new review neither sells nor replaces the record. The user is told it is pending.
        assertIs<WithdrawalOutcome.Pending>(executor.submit(second, owner, SWIPE + 1))
        assertEquals(1, transport.sells.size)
        assertEquals(first.id, store.attempts.getValue(account).authorization.id)

        end(ended, sale.swapId)
        val stopped = assertIs<WithdrawalOutcome.Failed>(executor.submit(second, owner, SWIPE + 2), "$ended")
        assertIs<WithdrawalError.StaleAttempt>(stopped.cause)
        assertEquals(second.id, stopped.authorizationId)
        assertNull(store.attempts[account], "the record ends in a result, it isn't left kept")
        // The old record's outcome is still there to be reported: it was ended, not dropped.
        val kept = assertIs<StoredWithdrawal.Available>(executor.kept(owner))
        assertTrue(kept.results.any { it.authorization.id == first.id })
        assertTrue(kept.results.any { it.authorization.id == second.id })
        // A review made now is not refused on account of the record.
        val third = review(1_000_000)
        assertIs<WithdrawalOutcome.Sent>(executor.submit(third, owner, SWIPE + 3), "$ended")
    }

    @Test
    fun `a send left uncertain by the installed build, with no figure for what it sent, is resolved either way`() = runTest {
        for (ended in listOf(SwapState.FINALIZED, SwapState.FAILED, SwapState.CANCELLED)) {
            WithdrawalUpgradeRecordTest().sendAfter(ended)
        }
    }

    private suspend fun sendAfter(ended: SwapState) {
        transport.serverDollars = 10_000_000
        transport.withdrawScripts += Submit.Accept(Await.Hang)
        val authorization = review(5_000_000)
        assertIs<WithdrawalOutcome.Pending>(executor.submit(authorization, owner, SWIPE))
        val send = checkNotNull(store.attempts.getValue(account).withdrawal)
        upgrade()

        assertIs<WithdrawalOutcome.Pending>(executor.submit(authorization, owner, SWIPE + 1))
        assertEquals(1, transport.withdrawals.size)

        end(ended, send.swapId)
        val outcome = executor.submit(authorization, owner, SWIPE + 2)
        if (ended == SwapState.FINALIZED) {
            val sent = assertIs<WithdrawalOutcome.Sent>(outcome, "$ended: $outcome")
            // No sent figure was kept, so the receipt is the approved one, as the installed build showed it.
            assertEquals(authorization.netUsdMicros, sent.receipt.netUsdMicros)
            assertEquals(1, transport.withdrawals.size)
        } else {
            assertIs<WithdrawalOutcome.Failed>(outcome, "$ended: $outcome")
            assertNull(store.attempts[account])
            assertEquals(1, transport.withdrawals.size)
        }
    }

    @Test
    fun `the installed build's record carries no tag, so its terms are never read as fee-inclusive`() = runTest {
        transport.sellScripts += Submit.Accept(Await.Hang)
        val authorization = reviewMixed()
        executor.submit(authorization, owner, SWIPE)
        val text = asInstalled(store.attempts.getValue(account))
        assertTrue("amount_includes_fees" !in text)
        // The send the record carries is the one its review signed, whatever fees the amount entered had on top.
        val read = WithdrawalCodec.attempt(text)
        assertEquals(authorization.grossUsdMicros, read.authorization.grossUsdMicros)
        assertEquals(authorization.netUsdMicros, read.authorization.netUsdMicros)
        assertEquals(authorization.amountMicros, read.authorization.amountMicros)
    }

    @Test
    fun `a record written by 36d0ec036c, as stored, is read with no send figure and no sale worth`() {
        val usd = "USD"
        val auth = "authorization=auth-1|$ACCOUNT|$usd|8000000|4607182418800017408|7750000|250000|2000000|$DESTINATION|$OWNER"
        val leg = "leg=$MOONY|3000000000000|3000000|100|none"
        val swap = "aa".repeat(32)
        val intent = "bb".repeat(32)
        // Eight fields: a sale written before its gross worth was kept.
        val sell = "sell=$MOONY|$swap|$intent|3000000000000|3000000|3000000000000|2000000|Dispatched"
        val text = listOf("v2", "started=1700000000000", auth, leg, sell, "send=$swap|$intent", "end").joinToString("\n")

        val read = WithdrawalCodec.attempt(text)
        assertEquals(7_750_000L, read.authorization.grossUsdMicros)
        assertEquals(250_000L, read.authorization.feeUsdMicros)
        assertEquals(7_500_000L, read.authorization.netUsdMicros)
        assertEquals(100, read.authorization.sells.single().sellFeeBps)
        assertNull(read.authorization.sells.single().soldUsdMicros)
        assertEquals(WithdrawalSellState.Dispatched, read.sells.single().state)
        assertNull(read.sells.single().soldUsdMicros)
        assertNull(checkNotNull(read.withdrawal).sendUsdMicros)

        // A result is six fields, with the sale's `held` row after the authorization.
        val results = WithdrawalCodec.results(
            listOf("v2", "result=1700000000000|Sent|1|false|true|true", auth, leg, "held=1700000000500|2000000|$MOONY:3000000000000", "end")
                .joinToString("\n"),
        )
        val result = results.single()
        assertNull(result.failure)
        assertNull(result.sentUsdMicros)
        assertEquals(7_500_000L, result.sentNetUsdMicros)
        assertEquals(listOf(2_000_000L), result.heldSales?.dollarsBeforeUsdMicros)
    }

    private companion object {
        const val SWIPE = 1_700_000_000_000L
        const val ACCOUNT = "4vJ9JU1bJJE96FWSJKvHsmmFADCg4gpZQff4P3bkLKi"
        const val MOONY = "US517G5965aydkZ46HS38QLi7UQiSojurfbQfKCELFx"
        const val DESTINATION = "2VDW9dFE1ZXz4zWAbaBDQFynNVdRpQ73HyfSHMzBSL6Z"
        const val OWNER = "2RJD1KnDRGEkvuFfAGrJ7PD28LRE9LRDjZznDywagzmr"
    }
}
