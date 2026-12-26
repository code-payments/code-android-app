package com.flipcash.shared.payments.withdrawal

import com.getcode.opencode.model.accounts.AccountCluster
import com.getcode.solana.keys.Mint
import com.getcode.solana.keys.PublicKey
import com.getcode.solana.keys.base58
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * A sale that has already paid in must not be sold again. The review plans from the Dollars it read; if the swipe
 * finds more Dollars than the review had and the review sells, those Dollars may be an earlier sale's proceeds, and
 * the sale the card shows would cover them a second time. iOS: `WithdrawSubmissionCoordinator.authorize`.
 */
class WithdrawalPaidInSaleTest {

    private val accountKey = PublicKey(List(32) { 1 })
    private val account = accountKey.base58()
    private val owner = mockk<AccountCluster>(relaxed = true) { every { authorityPublicKey } returns accountKey }
    private val moony = Mint(List(32) { 7 })
    private val destination = PublicKey(List(32) { 22 })
    private val destinationOwner = PublicKey(List(32) { 21 })
    private val transport = FakeWithdrawalTransport(account)

    private val clock = WithdrawalClock { NOW }
    private val store = InMemoryWithdrawalStore()

    private suspend fun card() =
        WithdrawalAuthorizer(transport, store, clock).review(owner, transport.verifiedRate!!.currency).getOrThrow()

    private suspend fun authorize(reviewed: WithdrawalFundingInputs, amount: Long) =
        WithdrawalAuthorizer(transport, store, clock).authorize(owner, reviewed, amount, destination, destinationOwner)

    private fun sale() = WithdrawalLagSale("sale-1", NOW - 1_000, 1_000_000L, 4_000_000L)

    /** The account list still shows [shown] while the server holds [credited]; [creditArrives] lets them agree. */
    private fun creditLate(shown: Long, credited: Long) {
        transport.serverDollars = credited
        transport.shownDollars = shown
        transport.lag = Int.MAX_VALUE
    }

    private fun creditArrives() {
        transport.lag = 0
    }

    private fun assertFundingOutdated(result: Result<WithdrawalAuthorization>) {
        val error = assertIs<WithdrawalError.ReviewOutdated>(result.exceptionOrNull())
        assertEquals("funding changed since the review", error.message)
    }

    @Test
    fun `a sale that paid in after the review is not sold again`() = runTest {
        // $1 shown, the earlier sale's $4 already credited by the server but not yet listed; $9 of moony.
        creditLate(shown = 1_000_000, credited = 5_000_000)
        transport.hold(moony, 9_000_000)
        store.lagSales = listOf(sale())
        val reviewed = card()
        creditArrives()

        val result = authorize(reviewed, 8_000_000)

        assertFundingOutdated(result)
        // Refused before the hold is asked: the records are exactly as they were.
        assertEquals(listOf(sale()), store.lagSales)
    }

    @Test
    fun `after that refusal the next review counts the credit and sells only what is still needed`() = runTest {
        creditLate(shown = 1_000_000, credited = 5_000_000)
        transport.hold(moony, 9_000_000)
        store.lagSales = listOf(sale())
        val stale = card()
        creditArrives()
        assertIs<WithdrawalError.ReviewOutdated>(authorize(stale, 8_000_000).exceptionOrNull())

        val fresh = card()
        val authorization = authorize(fresh, 8_000_000).getOrThrow()

        assertEquals(5_000_000L, authorization.plannedDollarsUsdMicros)
        assertEquals(1, authorization.sells.size)
        // $8 less the $5 now shown is $3 of moony, never the $7 the stale card sold.
        assertTrue(checkNotNull(authorization.sells.single().soldUsdMicros) <= 3_100_000L, "${authorization.sells}")
    }

    @Test
    fun `a Dollars figure that is lower than the review is not refused by this rule`() = runTest {
        // The review saw $5; the next read shows $4.999999. That is the existing drop check, not this one.
        transport.serverDollars = 5_000_000
        transport.hold(moony, 5_000_000)
        val reviewed = card()
        transport.serverDollars = 4_999_999

        val result = authorize(reviewed, 8_000_000)

        assertFundingOutdated(result)
        // And the card read again from that figure goes through.
        assertEquals(1, authorize(card(), 8_000_000).getOrThrow().sells.size)
    }

    @Test
    fun `more Dollars on a withdrawal that sells nothing still goes ahead`() = runTest {
        transport.serverDollars = 10_000_000
        val reviewed = card()
        transport.serverDollars = 12_000_000

        val authorization = authorize(reviewed, 5_000_000).getOrThrow()

        assertEquals(emptyList(), authorization.sells)
    }

    @Test
    fun `the same Dollars with the reserve moved inside one percent still goes ahead`() = runTest {
        transport.serverDollars = 1_000_000
        transport.hold(moony, 9_000_000)
        val reviewed = card()
        // The pool moves a little; Dollars are unchanged to the quark.
        transport.hold(moony, 9_050_000)

        val authorization = authorize(reviewed, 5_000_000).getOrThrow()

        assertEquals(1, authorization.sells.size)
    }

    @Test
    fun `a review with no Dollars row refuses a swipe that sells once Dollars are shown`() = runTest {
        transport.serverDollars = 0
        transport.hold(moony, 9_000_000)
        val reviewed = card()
        assertTrue(reviewed.balances.none { it.id == WithdrawalFunding.DOLLARS_ID })
        transport.serverDollars = 1
        transport.shownDollars = 1

        val result = authorize(reviewed, 5_000_000)

        assertFundingOutdated(result)
    }

    private companion object {
        const val NOW = 1_700_000_000_000L
    }
}
