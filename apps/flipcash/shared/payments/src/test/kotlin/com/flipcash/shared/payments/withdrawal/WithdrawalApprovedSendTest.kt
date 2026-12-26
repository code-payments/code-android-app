package com.flipcash.shared.payments.withdrawal

import com.getcode.opencode.model.accounts.AccountCluster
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
 * The swipe rule of Option B (B7, ruling C): a swipe goes ahead when the net it would send is within 1% of the
 * lower of the estimate reviewed and the net approved, measured from the Dollars balance after every sale is final,
 * and what goes out is the lower of the approved send and the Dollars held.
 */
class WithdrawalApprovedSendTest {

    private val accountKey = PublicKey(List(32) { 1 })
    private val account = accountKey.base58()
    private val owner = mockk<AccountCluster>(relaxed = true) {
        every { authorityPublicKey } returns accountKey
    }
    private val destination = PublicKey(List(32) { 22 })
    private val destinationOwner = PublicKey(List(32) { 21 })

    private val transport = FakeWithdrawalTransport(account)
    private val store = InMemoryWithdrawalStore()
    private val executor = WithdrawalExecutor(transport, store, trust = { true })

    private suspend fun review(amount: Long): WithdrawalAuthorization {
        val authorizer = WithdrawalAuthorizer(transport, store)
        val inputs = authorizer.review(owner, transport.verifiedRate!!.currency).getOrThrow()
        return authorizer.authorize(owner, inputs, amount, destination, destinationOwner).getOrThrow()
    }

    private suspend fun submit(authorization: WithdrawalAuthorization) = executor.submit(authorization, owner, SWIPE)

    @Test
    fun `Dollars a few thousandths short but inside 1 percent of the net send what is held`() = runTest {
        // $5.00 with the $0.50 fee shows $4.50. 4_996_000 leaves $4.496, which is 0.09% down.
        transport.serverDollars = 10_000_000
        val authorization = review(5_000_000)
        transport.serverDollars = 4_996_000

        val sent = assertIs<WithdrawalOutcome.Sent>(submit(authorization))

        assertEquals(emptyList(), transport.sells)
        assertEquals(4_996_000, transport.withdrawals.single().grossUsdMicros)
        // The receipt shows what was paid out, not the net approved.
        assertEquals(4_496_000, sent.receipt.netUsdMicros)
        // $4.496 shows as $4.50: cents round half up.
        assertEquals(450, sent.receipt.netUsdcCents)
    }

    @Test
    fun `Dollars past 1 percent of the net send nothing`() = runTest {
        // 4_900_000 leaves $4.40 against $4.50: 2.2% down.
        transport.serverDollars = 10_000_000
        val authorization = review(5_000_000)
        transport.serverDollars = 4_900_000

        assertIs<WithdrawalOutcome.Failed>(submit(authorization))

        assertEquals(emptyList(), transport.sells)
        assertEquals(emptyList(), transport.withdrawals)
    }

    @Test
    fun `Dollars that rise after the review send no more than the approved send`() = runTest {
        transport.serverDollars = 5_000_000
        val authorization = review(5_000_000)
        transport.serverDollars = 9_000_000

        assertIs<WithdrawalOutcome.Sent>(submit(authorization))

        assertTrue(transport.withdrawals.single().grossUsdMicros <= 5_000_000)
        assertEquals(5_000_000, transport.withdrawals.single().grossUsdMicros)
    }

    private companion object {
        const val SWIPE = 1_700_000_000_000L
    }
}
