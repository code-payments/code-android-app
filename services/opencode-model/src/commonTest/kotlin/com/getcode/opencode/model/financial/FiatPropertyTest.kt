package com.getcode.opencode.model.financial

import com.getcode.opencode.internal.extensions.fractionDigits
import kotlin.math.abs
import kotlin.random.Random
import kotlin.random.nextInt
import kotlin.random.nextLong
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Rules amounts must keep for any value, currency and rate, checked over generated inputs. The
 * other tests pin exact answers for chosen inputs; these cover the inputs nobody chose.
 *
 * The seed is fixed, so a failure reproduces.
 */
class FiatPropertyTest {

    private val random = Random(SEED)

    /**
     * The JDK behind the Android host tests throws for the digits of [UNKNOWN_TO_THE_JDK]; a phone
     * doesn't. Any other code that throws stays in the list, and fails the rule.
     */
    private val currenciesWithDigits = CurrencyCode.entries.filter { code ->
        code !in UNKNOWN_TO_THE_JDK || runCatching { code.fractionDigits }.isSuccess
    }

    @Test
    fun adding_then_subtracting_gives_back_the_amount() = repeat(CASES) {
        val currency = anyCurrency()
        val amount = Fiat(anySignedQuarks(), currency)
        val other = Fiat(anySignedQuarks(), currency)

        val sum = amount + other
        val back = sum - other
        val inputs = "${amount.quarks} + ${other.quarks} - ${other.quarks} $currency"

        assertEquals(amount.quarks + other.quarks, sum.quarks, inputs)
        assertEquals(amount.quarks, back.quarks, inputs)
        assertEquals(listOf(currency, currency), listOf(sum.currencyCode, back.currencyCode), inputs)
    }

    /** One quark may go missing because [Fiat] truncates a Double: "2.01" becomes 2_009_999. */
    @Test
    fun an_entered_amount_is_never_more_and_at_most_one_quark_less() = repeat(CASES) {
        val decimals = random.nextInt(0..6)
        val unit = pow10(6 - decimals)
        val entered = anyQuarks() / unit * unit
        val fraction = (entered % QUARKS).toString().padStart(6, '0').take(decimals)
        val text = "${entered / QUARKS}" + if (decimals > 0) ".$fraction" else ""

        assertTrue(entered - Fiat(text).quarks in 0L..1L, "\"$text\" became ${Fiat(text).quarks} quarks")
    }

    @Test
    fun converting_more_never_gives_less() = repeat(CASES) {
        val fxMillionths = anyFxInMillionths()
        val rate = Rate(fxMillionths / 1e6, anyCurrency())
        val more = anyQuarks()
        val less = if (random.nextBoolean()) random.nextLong(0..more) else maxOf(0, more - random.nextLong(0L..3L))

        val fromMore = Fiat(more).convertingTo(rate)
        val fromLess = Fiat(less).convertingTo(rate)

        assertTrue(fromMore >= fromLess, "at $rate $more gave ${fromMore.quarks}, $less gave ${fromLess.quarks}")
        assertWithinAQuark(timesFraction(more, fxMillionths, 1_000_000), fromMore.quarks, "$more at $rate")
        assertEquals(rate.currency, fromMore.currencyCode, "$more at $rate")
    }

    @Test
    fun flooring_drops_less_than_one_unit_and_never_adds() = repeat(CASES) {
        val currency = currenciesWithDigits.random(random)
        val unit = pow10(6 - currency.fractionDigits)
        val nearAUnit = anySignedQuarks() / unit * unit + random.nextLong(-1L..1L)
        val amount = Fiat(if (random.nextBoolean()) nearAUnit else anySignedQuarks(), currency)

        val floored = amount.flooredToSmallestUnit()
        val inputs = "${amount.quarks} $currency floored to ${floored.quarks}, unit=$unit"

        assertTrue(amount.quarks - floored.quarks in 0 until unit, inputs)
        assertEquals(0L, floored.quarks % unit, inputs)
    }

    /**
     * Grossing up rounds by at most half a quark, which the fee then shrinks, and the fee itself
     * rounds by at most half a quark: together, never more than one.
     */
    @Test
    fun an_amount_grossed_up_for_the_sell_fee_nets_back_within_one_quark() = repeat(CASES) {
        val net = Fiat(anyQuarks())
        val bps = if (random.nextInt(4) == 0) listOf(0, 1, 100, 9_999).random(random) else random.nextInt(0 until 10_000)

        val gross = net.grossingUpLaunchpadSellFee(bps)
        val fee = gross.launchpadSellFee(bps)
        val received = gross - fee

        val kept = 10_000L - bps
        assertWithinAQuark(net.quarks * 10_000 / kept, gross.quarks, "${net.quarks} grossed up at $bps bps", 10_000.0 / kept)
        assertWithinAQuark(timesFraction(gross.quarks, bps.toLong(), 10_000), fee.quarks, "fee on ${gross.quarks} at $bps bps")
        assertTrue(
            abs(received.quarks - net.quarks) <= 1,
            "${net.quarks} at $bps bps grossed up to ${gross.quarks}, which nets ${received.quarks}",
        )
    }

    /** `value * numerator / denominator` in whole numbers, split so that the product fits a Long. */
    private fun timesFraction(value: Long, numerator: Long, denominator: Long): Long =
        value / denominator * numerator + value % denominator * numerator / denominator

    /**
     * [Fiat] computes in Double, which holds about 16 digits: past that, the last quarks are lost.
     * Subtracting a fee close to 1 loses more of them, by [magnified] times.
     */
    private fun assertWithinAQuark(expected: Long, actual: Long, inputs: String, magnified: Double = 1.0) = assertTrue(
        abs(actual - expected) <= 1 + expected * 1e-15 * magnified,
        "$inputs: expected $expected, got $actual",
    )

    /** Up to a million dollars, with every size as likely as the next. */
    private fun anyQuarks(): Long = when (random.nextInt(10)) {
        0 -> random.nextLong(0L..2L)
        1 -> pow10(random.nextInt(0..12))
        else -> random.nextLong(0L..pow10(random.nextInt(1..12)))
    }

    private fun anySignedQuarks(): Long = if (random.nextInt(4) == 0) -anyQuarks() else anyQuarks()

    private fun anyCurrency(): CurrencyCode = CurrencyCode.entries.random(random)

    /** From a strong currency to one that trades in the tens of thousands per dollar. */
    private fun anyFxInMillionths(): Long =
        if (random.nextInt(10) == 0) 1_000_000 else random.nextLong(1_000_000L..10_000_000L) * pow10(random.nextInt(0..5)) / 10

    private fun pow10(exponent: Int): Long = (1..exponent).fold(1L) { power, _ -> power * 10 }

    private companion object {
        const val SEED = 20261222
        const val CASES = 1_000
        const val QUARKS = 1_000_000L
        val UNKNOWN_TO_THE_JDK = setOf(CurrencyCode.BTC, CurrencyCode.GGP, CurrencyCode.IMP, CurrencyCode.JEP)
    }
}
