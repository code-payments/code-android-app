package com.flipcash.shared.payments.withdrawal

import com.getcode.opencode.model.accounts.AccountCluster
import com.getcode.opencode.model.financial.CurrencyCode
import com.getcode.opencode.model.financial.Rate
import com.getcode.solana.keys.Mint
import com.getcode.solana.keys.PublicKey
import com.getcode.solana.keys.base58
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

class WithdrawalAuthorizerTest {

    private val accountKey = PublicKey(List(32) { 1 })
    private val owner = mockk<AccountCluster>(relaxed = true) {
        every { authorityPublicKey } returns accountKey
    }
    private val moony = Mint(List(32) { 7 })
    private val destination = PublicKey(List(32) { 22 })
    private val destinationOwner = PublicKey(List(32) { 21 })
    private val transport = FakeWithdrawalTransport(accountKey.base58())

    private suspend fun reviewed(): WithdrawalFundingInputs =
        WithdrawalAuthorizer(transport, InMemoryWithdrawalStore()).review(owner, transport.verifiedRate!!.currency).getOrThrow()

    private suspend fun authorize(reviewed: WithdrawalFundingInputs, amount: Long) =
        WithdrawalAuthorizer(transport, InMemoryWithdrawalStore()).authorize(owner, reviewed, amount, destination, destinationOwner)

    private fun assertOutdated(what: String, result: Result<WithdrawalAuthorization>) {
        assertEquals("$what changed since the review", assertIs<WithdrawalError.ReviewOutdated>(result.exceptionOrNull()).message)
    }

    @Test
    fun `a card built on more Dollars than are held now is outdated`() = runTest {
        transport.serverDollars = 5_000_000
        transport.hold(moony, 10_000_000)
        val card = reviewed()

        transport.serverDollars = 4_000_000

        assertOutdated("funding", authorize(card, 6_000_000))
    }

    @Test
    fun `a session that is over asks for nothing`() = runTest {
        transport.serverDollars = 10_000_000
        val card = reviewed()
        val asked = mutableListOf<String>()
        val over = object : WithdrawalTransport by transport {
            override fun isSignedIn(owner: AccountCluster) = false
            override suspend fun rate(currency: CurrencyCode) = transport.rate(currency).also { asked += "rate" }
        }

        val result = WithdrawalAuthorizer(over, InMemoryWithdrawalStore()).authorize(owner, card, 5_000_000, destination, destinationOwner)

        assertIs<WithdrawalError.AccountChanged>(result.exceptionOrNull())
        assertEquals(emptyList(), asked)
    }

    @Test
    fun `a session that ends during the fee read asks for no balances, whatever the fee`() = runTest {
        transport.serverDollars = 10_000_000
        val card = reviewed()

        for (answer in listOf(card.flatFeeUsdMicros, card.flatFeeUsdMicros + 1, null)) {
            var signedIn = true
            transport.events.clear()
            val ending = object : WithdrawalTransport by transport {
                override fun isSignedIn(owner: AccountCluster) = signedIn
                override suspend fun feeUsdMicros() = answer.also { signedIn = false }
            }

            val result = WithdrawalAuthorizer(ending, InMemoryWithdrawalStore()).authorize(owner, card, 5_000_000, destination, destinationOwner)

            assertIs<WithdrawalError.AccountChanged>(result.exceptionOrNull(), "fee $answer")
            assertEquals(emptyList(), transport.events, "fee $answer")
        }
    }

    /** The balances are priced first, to value them. The approved sales are priced after that. */
    @Test
    fun `a session that ends while the sales are priced has no authorization`() = runTest {
        transport.hold(moony, 10_000_000)
        val card = reviewed()
        var pricings = 0
        val ending = object : WithdrawalTransport by transport {
            override fun isSignedIn(owner: AccountCluster) = pricings < 2
            override suspend fun priceSells(quarks: Map<Mint, Long>, rate: Rate) =
                transport.priceSells(quarks, rate).also { pricings++ }
        }

        val result = WithdrawalAuthorizer(ending, InMemoryWithdrawalStore()).authorize(owner, card, 5_000_000, destination, destinationOwner)

        assertEquals(2, pricings)
        assertIs<WithdrawalError.AccountChanged>(result.exceptionOrNull())
    }
}
