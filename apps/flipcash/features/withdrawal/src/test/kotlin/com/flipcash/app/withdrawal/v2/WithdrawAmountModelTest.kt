package com.flipcash.app.withdrawal.v2

import com.flipcash.shared.amountentry.AmountEntryHint
import com.flipcash.shared.payments.withdrawal.WithdrawalFundingInputs
import com.getcode.opencode.exchange.Exchange
import com.getcode.opencode.model.financial.Currency
import com.getcode.opencode.model.financial.CurrencyCode
import com.getcode.opencode.model.financial.Rate
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class WithdrawAmountModelTest {

    private class Rig(test: TestScope, inputs: WithdrawalFundingInputs, code: String, name: String) {
        val scope = CoroutineScope(UnconfinedTestDispatcher(test.testScheduler) + SupervisorJob())
        val effects = mutableListOf<AmountEffect>()
        private val exchange = mockk<Exchange>(relaxed = true).also {
            val rate = Rate(1.0, inputs.currency)
            every { it.observePreferredRate() } returns flowOf(rate)
            every { it.preferredRate } returns rate
            every { it.rates() } returns mapOf(inputs.currency to rate)
            every { it.getCurrency(code) } returns Currency(code = code, name = name)
        }
        val model = WithdrawAmountModel(
            scope = scope,
            exchange = exchange,
            funding = flowOf(inputs),
            copy = AmountCopy(
                next = "Next",
                enterUpTo = { "Enter up to $it" },
                minimum = { "Minimum withdrawal $it" },
            ),
        )

        init {
            scope.launch { model.delegate.config.collect { } }
            scope.launch { model.effects.collect { effects += it } }
        }

        /** Types [text] on the keypad, e.g. "0.15". */
        fun type(text: String) = text.forEach {
            if (it == '.') model.delegate.onDecimal() else model.delegate.onNumber(it.digitToInt())
        }

        val canConfirm get() = model.delegate.config.value.canConfirm
        val hint get() = model.delegate.config.value.hint
    }

    private fun usd(dollars: Long, flat: Long = 250_000) = WithdrawalFundingInputs(
        currency = CurrencyCode.USD,
        minorDigits = 2,
        flatFeeMicros = flat,
        balances = listOf(dollars(dollars * 1_000_000)),
        usdRate = AT_PAR,
    )

    @Test
    fun `an amount inside the ceiling confirms and goes to review`() = runTest {
        val rig = Rig(this, usd(10), "USD", "US Dollar")
        rig.type("5")
        assertTrue(rig.canConfirm)
        rig.model.onNext()
        assertEquals(listOf<AmountEffect>(AmountEffect.Review(5_000_000, "USD")), rig.effects)
    }

    @Test
    fun `the hint shows the ceiling`() = runTest {
        val rig = Rig(this, usd(10), "USD", "US Dollar")
        val hint = rig.hint
        assertIs<AmountEntryHint.Info>(hint)
        assertEquals("Enter up to $10.00", hint.text.replace("US$", "$"))
    }

    @Test
    fun `over the ceiling turns the hint to an error, disables Next and shows no dialog`() = runTest {
        val rig = Rig(this, usd(10), "USD", "US Dollar")
        rig.type("15")
        assertIs<AmountEntryHint.Error>(rig.hint)
        assertEquals(false, rig.canConfirm)
        rig.model.onNext()
        assertTrue(rig.effects.isEmpty(), "no review and no too-small dialog over the ceiling")
    }

    @Test
    fun `a positive amount under fee plus one unit keeps Next enabled and opens the too-small dialog`() = runTest {
        val rig = Rig(this, usd(10), "USD", "US Dollar")
        rig.type("0.26")
        assertTrue(rig.canConfirm, "0.26 is the minimum and is allowed")
        rig.model.onNext()
        assertEquals(listOf<AmountEffect>(AmountEffect.Review(260_000, "USD")), rig.effects)

        val under = Rig(this, usd(10), "USD", "US Dollar")
        under.type("0.15")
        assertTrue(under.canConfirm, "Next stays enabled so the dialog can explain")
        under.model.onNext()
        assertEquals(listOf<AmountEffect>(AmountEffect.TooSmall), under.effects)
    }

    @Test
    fun `an amount that is over the ceiling and under the minimum is over, not too small`() = runTest {
        // Spendable $0.10 is under the $0.26 minimum, so 0.15 is both.
        val rig = Rig(this, usd(0).copy(balances = listOf(dollars(100_000))), "USD", "US Dollar")
        rig.type("0.15")
        assertEquals(false, rig.canConfirm)
        rig.model.onNext()
        assertTrue(rig.effects.isEmpty())
    }

    @Test
    fun `zero never confirms`() = runTest {
        val rig = Rig(this, usd(10), "USD", "US Dollar")
        assertEquals(false, rig.canConfirm)
        rig.model.onNext()
        assertTrue(rig.effects.isEmpty())
    }

    @Test
    fun `a non-USD ceiling is floored to a whole minor unit of that currency`() = runTest {
        // Dollars worth CA$254.1099 → "Enter up to" must not round up past what can be funded.
        val inputs = WithdrawalFundingInputs(
            currency = CurrencyCode.CAD,
            minorDigits = 2,
            flatFeeMicros = 340_000,
            balances = listOf(dollars(254_109_900, AT_1_40)),
            usdRate = AT_1_40,
        )
        val rig = Rig(this, inputs, "CAD", "Canadian Dollar")
        assertEquals(254_100_000L, rig.model.maxAmount.value?.quarks)
        val hint = rig.hint
        assertIs<AmountEntryHint.Info>(hint)
        // A6: the ceiling names its currency, as the review does, so a CA$ ceiling is not read as US$.
        assertEquals("Enter up to CA\$254.10", hint.text)
        rig.type("254.11")
        assertEquals(false, rig.canConfirm)
        val over = rig.hint
        assertIs<AmountEntryHint.Error>(over)
        assertEquals("Enter up to CA\$254.10", over.text)
    }

    @Test
    fun `a dollar-sign local currency prefixes its field with the country and a partial entry is untouched`() = runTest {
        val rig = Rig(this, cad(), "CAD", "Canadian Dollar")
        assertEquals("CA\$", rig.model.delegate.config.value.symbolOverride)
        rig.type("12.")
        // The override is the prefix alone: what was typed, down to the trailing point, is kept.
        assertEquals(12.0, rig.model.delegate.state.value.enteredAmount)
        assertEquals("CA\$", rig.model.delegate.config.value.symbolOverride)
    }

    @Test
    fun `a USD entry keeps its own symbol`() = runTest {
        val rig = Rig(this, usd(10), "USD", "US Dollar")
        assertEquals(null, rig.model.delegate.config.value.symbolOverride)
    }

    @Test
    fun `the floor names its currency too`() = runTest {
        val rig = Rig(this, cad(), "CAD", "Canadian Dollar")
        rig.type("0.5")
        val hint = rig.hint
        assertIs<AmountEntryHint.Error>(hint)
        assertEquals("Minimum withdrawal CA\$0.71", hint.text)
    }

    /** No Dollars, $10 of a token: every amount sells, and the 1% sell fee takes the smallest passing amount to $0.27. */
    private fun sellingOnly() = WithdrawalFundingInputs(
        currency = CurrencyCode.USD,
        minorDigits = 2,
        flatFeeMicros = 250_000,
        balances = listOf(token("jeffy", 10_000_000)),
        usdRate = AT_PAR,
    )

    @Test
    fun `an amount that sells names the smallest amount whose send passes the fee, not the fee plus a unit`() = runTest {
        val rig = Rig(this, sellingOnly(), "USD", "US Dollar")
        rig.type("0.15")
        val hint = rig.hint
        assertIs<AmountEntryHint.Error>(hint)
        assertEquals("Minimum withdrawal $0.27", hint.text.replace("US$", "$"))
        assertEquals(270_000L, rig.model.minAmount.value?.quarks)
    }

    @Test
    fun `an amount a sale's fee leaves under the minimum is too small, and the first amount past it reviews`() = runTest {
        val under = Rig(this, sellingOnly(), "USD", "US Dollar")
        under.type("0.26")
        under.model.onNext()
        assertEquals(listOf<AmountEffect>(AmountEffect.TooSmall), under.effects)

        val at = Rig(this, sellingOnly(), "USD", "US Dollar")
        at.type("0.27")
        at.model.onNext()
        assertEquals(listOf<AmountEffect>(AmountEffect.Review(270_000, "USD")), at.effects)
    }

    @Test
    fun `when no amount reaches the minimum the hint falls back to the fee plus one unit`() = runTest {
        // $0.26 in all: the most that can be asked for passes no sale fee, and the fee plus a unit stands in.
        val inputs = sellingOnly().copy(balances = listOf(token("jeffy", 260_000)))
        assertEquals(null, inputs.minAmountMicros())
        val rig = Rig(this, inputs, "USD", "US Dollar")
        assertEquals(260_000L, rig.model.minAmount.value?.quarks)
    }

    @Test
    fun `when no amount reaches the minimum, an amount up to the ceiling is too small`() = runTest {
        val inputs = sellingOnly().copy(balances = listOf(token("jeffy", 260_000)))
        val rig = Rig(this, inputs, "USD", "US Dollar")
        rig.type("0.26")
        rig.model.onNext()
        assertEquals(listOf<AmountEffect>(AmountEffect.TooSmall), rig.effects)
    }

    private fun cad() = WithdrawalFundingInputs(
        currency = CurrencyCode.CAD,
        minorDigits = 2,
        flatFeeMicros = 700_000,
        balances = listOf(dollars(100_000_000, AT_1_40)),
        usdRate = AT_1_40,
    )

    @Test
    fun `micros come from the typed decimal without float drift`() {
        assertEquals(150_000L, WithdrawAmountModel.microsOf(0.15))
        assertEquals(254_110_000L, WithdrawAmountModel.microsOf(254.11))
        assertEquals(1_100_000L, WithdrawAmountModel.microsOf(1.1))
    }
}
