package com.flipcash.shared.payments.withdrawal

import com.flipcash.app.tokens.WithdrawEntry

import com.flipcash.app.tokens.Rational
import com.getcode.opencode.model.financial.CurrencyCode
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull

/** What Withdraw does on Money for the money held (1.1a, 1.1b). The fee here is $0.25. */
class WithdrawEntryOfTest {
    private object OneToOne : SellPricing {
        override val supplyQuarks = 1_000_000_000L
        override val feeBps = 0
        override fun soldUsdMicros(quarks: Long): Long = quarks
        override fun netUsdMicros(quarks: Long): Long = quarks
    }

    private fun held(
        dollarsMicros: Long,
        otherMicros: Long = 0,
        currency: CurrencyCode = CurrencyCode.USD,
        feeMicros: Long = 250_000,
        unpriced: List<String> = emptyList(),
    ) = WithdrawalFundingInputs(
        currency = currency,
        minorDigits = 2,
        flatFeeMicros = feeMicros,
        balances = listOfNotNull(
            dollarsMicros.takeIf { it > 0 }?.let(WithdrawalHolding::dollars),
            otherMicros.takeIf { it > 0 }?.let { assertNotNull(WithdrawalHolding.token("jeffy", it, OneToOne)) },
        ),
        usdRate = Rational.parse("1")!!,
        unpriced = unpriced,
    )

    @Test
    fun `nothing held in any currency is nothing to withdraw`() {
        assertEquals(WithdrawEntry.NothingToWithdraw, withdrawEntryOf(held(0)))
    }

    @Test
    fun `money at or below the fee is the tray, written as the review writes the fee`() {
        assertEquals(WithdrawEntry.BelowFee("$0.25"), withdrawEntryOf(held(250_000)))
        assertEquals(WithdrawEntry.BelowFee("$0.25"), withdrawEntryOf(held(10_000)))
        assertEquals(WithdrawEntry.Open, withdrawEntryOf(held(260_000)))
    }

    @Test
    fun `the fee is written in the wallet's currency`() {
        val cad = held(dollarsMicros = 100_000, currency = CurrencyCode.CAD, feeMicros = 350_000)
        assertEquals(WithdrawEntry.BelowFee("CA$0.35"), withdrawEntryOf(cad))
    }

    @Test
    fun `another currency opens Withdraw with no Dollars, or Dollars at the fee`() {
        assertEquals(WithdrawEntry.Open, withdrawEntryOf(held(dollarsMicros = 0, otherMicros = 6_000_000)))
        assertEquals(WithdrawEntry.Open, withdrawEntryOf(held(dollarsMicros = 250_000, otherMicros = 6_000_000)))
    }

    @Test
    fun `no rate or fee to price with lets the tap through`() {
        assertEquals(WithdrawEntry.Open, withdrawEntryOf(null))
    }

    @Test
    fun `no rate or fee, with nothing a withdrawal may use held, is nothing to withdraw`() {
        assertEquals(WithdrawEntry.NothingToWithdraw, withdrawEntryOf(null, EligibleHoldings.None))
    }

    @Test
    fun `no rate or fee, with something held or not yet synced, lets the tap through`() {
        for (held in listOf(EligibleHoldings.Some, EligibleHoldings.Unknown)) {
            assertEquals(WithdrawEntry.Open, withdrawEntryOf(null, held), held.name)
        }
    }

    @Test
    fun `a balance that could not be priced is never called nothing`() {
        assertEquals(WithdrawEntry.Open, withdrawEntryOf(held(0, unpriced = listOf("jeffy"))))
        assertEquals(WithdrawEntry.Open, withdrawEntryOf(held(100_000, unpriced = listOf("jeffy"))))
    }

    @Test
    fun `a kept attempt blocks both entry points until it clears even below the fee`() = runTest {
        val pending = MutableStateFlow<UnresolvedWithdrawal?>(null)
        val submission = mockk<WithdrawSubmission> {
            every { unresolved } returns pending
        }
        val inputs = held(100_000)
        val funding = mockk<WithdrawalFunding> {
            every { observe() } returns flowOf(inputs)
            every { observeEligibleHoldings() } returns flowOf(EligibleHoldings.Some)
        }
        val entry = observeWithdrawEntry(funding, submission)
        pending.value = UnresolvedWithdrawal("owner", null, 0L)
        assertEquals(WithdrawEntry.Processing, entry.first())
        assertEquals(false, entry.first().enabled)
        pending.value = null
        assertEquals(WithdrawEntry.BelowFee("$0.25"), entry.first())
    }
}
