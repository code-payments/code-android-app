package com.flipcash.shared.payments.withdrawal

import com.flipcash.shared.payments.withdrawal.FakeWithdrawalTransport.Await
import com.flipcash.shared.payments.withdrawal.FakeWithdrawalTransport.Submit
import com.getcode.opencode.model.accounts.AccountCluster
import com.getcode.opencode.model.core.errors.SwapError
import com.getcode.solana.keys.Mint
import com.getcode.solana.keys.PublicKey
import com.getcode.solana.keys.base58
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.IOException
import java.math.BigDecimal
import java.math.RoundingMode
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * A withdrawal kept by the installed build (36d0ec036c) and finished by this one, through the shipped transport
 * ([SignedWithdrawalTransport]) so that every sell and send is signed the way it is on a phone. The fake transport
 * the other upgrade tests use skips that signing guard, which is how an upgraded record that sells and then fails
 * before it can send got past review on iOS.
 *
 * The record is the installed build's text ([installedRecord]) with what that build did not know: no worth for a sale
 * it had finished, no figure for a send it had made. Nothing is sold twice, nothing is sent above the approval, and a
 * retry that sells goes on to send.
 */
@RunWith(RobolectricTestRunner::class)
class WithdrawalUpgradeSendPathTest {

    private val accountKey = PublicKey(List(32) { 1 })
    private val account = accountKey.base58()
    private val owner = mockk<AccountCluster>(relaxed = true) { every { authorityPublicKey } returns accountKey }
    private val destination = PublicKey(List(32) { 22 })
    private val destinationOwner = PublicKey(List(32) { 21 })

    // Balances worth the same fund in id order, so the ids are given out in it.
    private val byId = listOf(7, 8).map { n -> Mint(List(32) { n.toByte() }) }.sortedBy { it.base58() }
    private val jeffy = byId[0]
    private val mock = byId[1]

    private val server = FakeWithdrawalTransport(account)
    private val signed = SignedWithdrawalTransport(server, owner)
    private val store = InMemoryWithdrawalStore()
    private var executor = WithdrawalExecutor(signed, store, trust = { true })

    private fun hold(mint: Mint, quarks: Long) {
        server.pools[mint] = FakeWithdrawalTransport.Pool(mint, REVIEWED_SUPPLY, 100)
        server.serverTokens[mint] = quarks
    }

    private suspend fun review(amount: Long): WithdrawalAuthorization {
        val authorizer = WithdrawalAuthorizer(signed, store)
        val card = authorizer.review(owner, server.verifiedRate!!.currency).getOrThrow()
        return authorizer.authorize(owner, card, amount, destination, destinationOwner).getOrThrow()
    }

    /** Two sales and a little Dollars: `price-conversion-fees-just-under-half-a-cent`'s figures. */
    private suspend fun reviewTwoSales(): WithdrawalAuthorization {
        server.fee = 250_000
        server.serverDollars = 6_000
        hold(jeffy, 5_000_000_000_000)
        hold(mock, 20_000_000_000_000)
        val authorization = review(8_420_000)
        assertEquals(2, authorization.sells.size)
        return authorization
    }

    /**
     * The app is closed, updated and opened: [mutate] says what the installed build had not recorded, the record is
     * the installed build's text, and the executor is a new one.
     */
    private fun upgrade(mutate: (WithdrawalAttempt) -> WithdrawalAttempt) {
        val kept = mutate(store.attempts.getValue(account))
        val read = WithdrawalCodec.attempt(installedRecord(kept))
        assertEquals(WithdrawalTerms.Untagged, read.authorization.terms)
        store.attempts[account] = read
        executor = WithdrawalExecutor(signed, store, trust = { true })
    }

    /**
     * The installed build was closed after the first sale was proven and before the second one was written down:
     * the server never saw the second, and the record has the first as the installed build wrote it. With [worth] false
     * it is the older, eight-field row that has no worth for the sale.
     */
    private suspend fun keepFirstSaleOnly(authorization: WithdrawalAuthorization, worth: Boolean = true) {
        server.sellScripts += Submit.Accept(Await.Finalize)
        server.sellScripts += Submit.Refuse(IOException("offline"))
        assertIs<WithdrawalOutcome.Pending>(executor.submit(authorization, owner, SWIPE))
        assertEquals(WithdrawalSellState.Proven, store.attempts.getValue(account).sells.first().state)
        assertEquals(1, server.swaps.size, "the second sale never became a swap")
        assertEquals(emptyList(), server.withdrawals)
        upgrade { it.copy(sells = it.sells.take(1).map { sale -> if (worth) sale else sale.copy(soldUsdMicros = null) }) }
        assertEquals(1, store.attempts.getValue(account).sells.size)
        assertEquals(worth, store.attempts.getValue(account).sells.single().soldUsdMicros != null)
        signed.signedSells.clear()
        signed.signedSends.clear()
    }

    /**
     * A finished sale whose record can't say what it was charged holds the rest. That is the existing rule
     * (`a finished sale with no record of its fee holds the rest as pending`); here it is asserted on the signing
     * path so that holding means nothing was signed, sold or sent, not that something went out and then failed.
     */
    @Test
    fun `an upgraded record with a finished sale of no recorded worth signs nothing and holds`() = runTest {
        val authorization = reviewTwoSales()
        keepFirstSaleOnly(authorization, worth = false)
        val swaps = server.swaps.size

        repeat(2) { again ->
            val outcome = executor.submit(authorization, owner, SWIPE + 1 + again)
            assertIs<WithdrawalError.SellFeeUnknown>(assertIs<WithdrawalOutcome.Pending>(outcome, "$outcome").cause)
        }

        assertEquals(emptyList(), signed.signedSells + signed.signedSends + signed.signedFundings)
        assertEquals(swaps, server.swaps.size)
        assertEquals(emptyList(), server.withdrawals)
        assertEquals(1, store.attempts.getValue(account).sells.size, "the record is kept as it was")
    }

    @Test
    fun `an upgraded record that finished one sale sells the other, then sends, once`() = runTest {
        val authorization = reviewTwoSales()
        keepFirstSaleOnly(authorization)

        val outcome = executor.submit(authorization, owner, SWIPE + 1)

        val sent = assertIs<WithdrawalOutcome.Sent>(outcome, "$outcome")
        assertEquals(authorization.sells.map { it.from }, server.sells.map { it.from }.distinct(), "sold: ${server.sells.map { it.from.base58().take(4) to it.quarks }} outcome $outcome")
        assertEquals(1, signed.signedSells.size, "only the sale that was left is signed")
        assertEquals(1, signed.signedSends.size)
        assertEquals(1, server.withdrawals.size)
        assertTrue(
            server.withdrawals.single().grossUsdMicros <= authorization.grossUsdMicros,
            "the send is at most what the review signed",
        )
        assertTrue(sent.receipt.netUsdMicros <= authorization.netUsdMicros)
        assertNull(store.attempts[account])
    }

    /**
     * The send after a sale is net of that sale's fees, so it is fewer quarks than the amount typed. A record kept with
     * the sale finished and no send recorded is sent by this build, and signs the worth of the send, not the amount typed.
     */
    @Test
    fun `an upgraded record that finished one sale signs the native amount of the send it makes`() = runTest {
        val authorization = reviewTwoSales()
        keepFirstSaleOnly(authorization)

        assertIs<WithdrawalOutcome.Sent>(executor.submit(authorization, owner, SWIPE + 1))

        val send = signed.signedSends.single().localFiat
        val sent = server.withdrawals.single().grossUsdMicros
        assertEquals(sent, send.underlyingTokenAmount.quarks)
        val worth = BigDecimal(sent).multiply(BigDecimal.valueOf(authorization.fx)).setScale(0, RoundingMode.HALF_UP).toLong()
        assertEquals(worth, send.nativeAmount.quarks, "signs the worth of the quarks sent, not the ${authorization.amountMicros} typed")
        val off = BigDecimal(send.nativeAmount.quarks).subtract(BigDecimal(sent).multiply(BigDecimal.valueOf(authorization.fx))).abs()
        assertTrue(off <= BigDecimal(5_000), "within half a minor unit of the quarks' worth: $off")
    }

    /**
     * A send that was recorded and left created is paid for under its own ids, at the native amount it was first signed
     * with: the funding is the same send, not a new figure.
     */
    @Test
    fun `a recorded send left created is paid for under its ids with the native amount it was signed with`() = runTest {
        val authorization = reviewTwoSales()
        server.withdrawScripts += Submit.LeftCreated(SwapError.Timeout())
        server.fundError = IOException("offline")
        assertIs<WithdrawalOutcome.Pending>(executor.submit(authorization, owner, SWIPE))
        val first = signed.signedSends.single().localFiat
        val recorded = checkNotNull(store.attempts.getValue(account).withdrawal)
        server.fundError = null
        signed.signedFundings.clear()
        signed.fundingIntents.clear()
        executor = WithdrawalExecutor(signed, store, trust = { true })

        assertIs<WithdrawalOutcome.Sent>(executor.submit(authorization, owner, SWIPE + 1))

        assertEquals(listOf(recorded.fundingIntentId), signed.fundingIntents)
        val again = signed.signedFundings.single().localFiat
        assertEquals(first.nativeAmount.quarks, again.nativeAmount.quarks, "the same native amount")
        assertEquals(first.underlyingTokenAmount.quarks, again.underlyingTokenAmount.quarks, "the same quarks")
        assertEquals(1, server.withdrawals.size)
    }

    @Test
    fun `a second swipe on the same review after that retry sells nothing and sends nothing more`() = runTest {
        val authorization = reviewTwoSales()
        keepFirstSaleOnly(authorization)
        assertIs<WithdrawalOutcome.Sent>(executor.submit(authorization, owner, SWIPE + 1))
        val sold = server.swaps.size
        val sent = server.withdrawals.size
        // The wallet is topped up, so that a swipe that ignored what was already done would have something to sell.
        server.serverTokens[jeffy] = 5_000_000_000_000
        server.serverTokens[mock] = 20_000_000_000_000
        server.serverDollars = 10_000_000

        val again = executor.submit(authorization, owner, SWIPE + 2)

        assertEquals(sold, server.swaps.size, "$again")
        assertEquals(sent, server.withdrawals.size, "$again")
        assertEquals(3, server.swaps.size, "two sales and the send, each a swap, and no more")
        assertEquals(1, server.withdrawals.size)
    }

    @Test
    fun `an upgraded record whose send had no figure is not sent again by the next swipe`() = runTest {
        server.serverDollars = 10_000_000
        server.withdrawScripts += Submit.Accept(Await.Hang)
        val authorization = review(5_000_000)
        assertIs<WithdrawalOutcome.Pending>(executor.submit(authorization, owner, SWIPE))
        assertEquals(1, server.withdrawals.size)
        upgrade { it }

        val again = executor.submit(authorization, owner, SWIPE + 1)

        assertIs<WithdrawalOutcome.Pending>(again, "$again")
        assertEquals(1, server.withdrawals.size, "the send the installed build made is not made twice")
    }

    private companion object {
        const val SWIPE = 1_700_000_000_000L
        const val REVIEWED_SUPPLY = 500_000_000_000_000L
    }
}
