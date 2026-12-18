package com.flipcash.app.tokens

import com.getcode.opencode.model.financial.CurrencyCode
import com.getcode.util.resources.AndroidResources
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The funding line's paths `collection_funding.json` doesn't reach, ported from iOS
 * `CollectionFundingLineTests`. The vectors pin the rest. iOS says "Apple Pay" where these say
 * "Google Pay".
 */
@RunWith(RobolectricTestRunner::class)
class CollectionFundingLineTest {

    private val strings = ResourceCollectionFundingStrings(AndroidResources(RuntimeEnvironment.getApplication()))

    private fun formatter(currency: CurrencyCode = CurrencyCode.USD) = CollectionFundingFormatter(
        currency = currency,
        minorDigits = 2,
        topUpSourceName = "Google Pay",
        strings = strings,
    )

    /** A plan's leg; the Dollars leg carries a split, as every Dollars leg the planner makes does. */
    private fun leg(source: String, sold: Long, fee: Long = 0, split: DollarsSplit? = null) = FundingLeg(
        source = source,
        conversion = source != DOLLARS,
        soldMicros = sold,
        feeMicros = fee,
        deliveredMicros = sold - fee,
        dollarsSplit = split ?: if (source == DOLLARS) DollarsSplit(sold, 0) else null,
    )

    private fun line(
        amount: Long,
        paying: String = DOLLARS,
        shortfall: Long = 0,
        topUp: Long = 0,
        minimum: Long = 5_000_000,
        held: Map<String, Long> = emptyMap(),
        currency: CurrencyCode = CurrencyCode.USD,
        legs: List<FundingLeg>,
    ): CollectionFundingLine {
        val plan = CollectionFundingPlan(paying, shortfall, topUp, legs)
        // Unless a test says otherwise, each balance held exactly what its leg sold.
        val balances = legs.map { leg ->
            FundingBalance(leg.source, held[leg.source] ?: leg.dollarsSplit?.fromBalanceMicros ?: leg.soldMicros, 0)
        }
        return formatter(currency).fundingLine(plan, amount, balances, minimum) { NAMES.getValue(it) }
    }

    // Funding line

    @Test
    fun `a balance other than Dollars is used up when what stays of it displays as zero`() {
        fun line(heldJeffy: Long) = line(
            amount = 11_000_000,
            shortfall = 2_040_000,
            topUp = 5_000_000,
            held = mapOf(DOLLARS to 6_000_000, "jeffy" to heldJeffy),
            legs = listOf(
                leg(DOLLARS, sold = 8_040_000, split = DollarsSplit(6_000_000, 2_040_000)),
                leg("jeffy", sold = 2_990_000, fee = 29_900),
            ),
        )

        // $0.004999 stays: rounds to $0.00.
        val under = line(heldJeffy = 2_994_999)
        assertEquals(listOf("Uses all your Jeffy (~$0.03 fee)", "Google Pay adds $5.00, the minimum"), under.lines)
        assertEquals(CollectionFundingSlot.PayButton, under.slot)
        assertEquals("You’re $2.04 short", under.shortBy)
        assertEquals("Uses all your Jeffy, fee of about 3 cents. Google Pay adds 5 dollars, the minimum.", under.spoken)
        assertEquals("You’re 2 dollars 4 cents short.", under.shortSpoken)

        // $0.005 stays: rounds half-up to $0.01.
        assertEquals("Uses $2.99 of your Jeffy (~$0.03 fee)", line(heldJeffy = 2_995_000).lines.first())
    }

    @Test
    fun `without a top-up a drained balance reads by amount`() {
        val line = line(
            amount = 5_000_000,
            legs = listOf(
                leg(DOLLARS, sold = 2_039_900),
                leg("jeffy", sold = 2_990_000, fee = 29_900),
            ),
        )

        assertEquals(listOf("Uses $2.99 of your Jeffy (~$0.03 fee)"), line.lines)
        assertEquals(CollectionFundingSlot.SwipeToPay, line.slot)
        assertNull(line.shortBy)
        assertEquals("Uses 2 dollars 99 cents of your Jeffy, fee of about 3 cents.", line.spoken)
        assertNull(line.shortSpoken)
    }

    @Test
    fun `several balances at no fee read no fees`() {
        val line = line(
            amount = 6_000_000,
            paying = "jeffy",
            legs = listOf(
                leg("jeffy", sold = 2_000_000),
                leg(DOLLARS, sold = 2_000_000),
                leg("other", sold = 2_000_000),
            ),
        )

        assertEquals(listOf("Uses 2 other balances (no fees)"), line.lines)
        assertEquals("Uses 2 other balances, no fees.", line.spoken)
    }

    @Test
    fun `several balances sum their fees before rounding`() {
        val line = line(
            amount = 6_000_000,
            legs = listOf(
                leg(DOLLARS, sold = 0),
                leg("jeffy", sold = 3_000_000, fee = 34_900),
                leg("other", sold = 3_000_000, fee = 34_900),
            ),
        )

        // 0.0349 + 0.0349 = 0.0698, which rounds to 0.07; each alone would round to 0.03.
        assertEquals(listOf("Uses 2 other balances (~$0.07 in fees)"), line.lines)
    }

    @Test
    fun `a Dollars balance is used up only when every held micro goes, and an empty one is left out`() {
        val legs = listOf(
            leg("jeffy", sold = 3_000_000, fee = 30_000),
            leg(DOLLARS, sold = 14_050_000, split = DollarsSplit(2_010_000, 12_040_000)),
        )
        val used = line(amount = 21_000_000, paying = "jeffy", shortfall = 12_040_000, topUp = 12_040_000, legs = legs)
        assertEquals(listOf("Uses all your Dollars (no fee)", "Google Pay adds $12.04"), used.lines)

        val dust = line(
            amount = 21_000_000,
            paying = "jeffy",
            shortfall = 12_040_000,
            topUp = 12_040_000,
            held = mapOf("jeffy" to 3_000_000, DOLLARS to 2_010_001),
            legs = legs,
        )
        assertEquals("Uses $2.01 of your Dollars (no fee)", dust.lines.first())

        val empty = line(
            amount = 10_000_000,
            paying = "jeffy",
            shortfall = 7_000_000,
            topUp = 7_000_000,
            legs = listOf(
                leg("jeffy", sold = 3_000_000),
                leg(DOLLARS, sold = 7_000_000, split = DollarsSplit(0, 7_000_000)),
            ),
        )
        assertEquals(listOf("Google Pay adds $7.00"), empty.lines)
        assertEquals("You’re $7.00 short", empty.shortBy)
    }

    // Rail line and short note

    @Test
    fun `nothing held shows the rail line only when it adds more than the payment, and no short note`() {
        val exact = line(
            amount = 10_000_000,
            shortfall = 10_000_000,
            topUp = 10_000_000,
            legs = listOf(leg(DOLLARS, sold = 10_000_000, split = DollarsSplit(0, 10_000_000))),
        )
        assertTrue(exact.lines.isEmpty())
        assertEquals("", exact.spoken)
        assertNull(exact.shortBy)
        assertNull(exact.shortSpoken)
        assertEquals(CollectionFundingSlot.PayButton, exact.slot)

        val minimum = line(
            amount = 2_000_000,
            shortfall = 2_000_000,
            topUp = 5_000_000,
            legs = listOf(leg(DOLLARS, sold = 2_000_000, split = DollarsSplit(0, 2_000_000))),
        )
        assertEquals(listOf("Google Pay adds $5.00, the minimum"), minimum.lines)
        assertNull(minimum.shortBy)
    }

    @Test
    fun `something held and the shortfall is the minimum still names it`() {
        val line = line(
            amount = 10_000_000,
            paying = "jeffy",
            shortfall = 5_000_000,
            topUp = 5_000_000,
            legs = listOf(
                leg("jeffy", sold = 5_000_000),
                leg(DOLLARS, sold = 5_000_000, split = DollarsSplit(0, 5_000_000)),
            ),
        )

        assertEquals(listOf("Google Pay adds $5.00, the minimum"), line.lines)
        assertEquals("You’re $5.00 short", line.shortBy)
    }

    @Test
    fun `the short note rounds the shortfall up to the cent`() {
        val line = line(
            amount = 10_000_000,
            shortfall = 2_030_001,
            topUp = 6_000_000,
            legs = listOf(leg(DOLLARS, sold = 10_000_000, split = DollarsSplit(7_969_999, 2_030_001))),
        )

        assertEquals("You’re $2.04 short", line.shortBy)
        assertEquals("You’re 2 dollars 4 cents short.", line.shortSpoken)
        assertEquals(listOf("Google Pay adds $6.00"), line.lines)
    }

    /**
     * A top-up while only a converted balance is held: the plan's legs are all Dollars from the
     * top-up, yet something is held, so the short note shows. Reading "nothing held" from the legs
     * alone would hide it; the line reads it from the amount.
     */
    @Test
    fun `a balance the plan leaves unsold still counts as held`() {
        val balances = listOf(
            FundingBalance(DOLLARS, 0, 0),
            FundingBalance("jeffy", 1_000_000, 100),
        )
        val plan = planCollectionFunding(
            amountMicros = 3_000_000,
            minorDigits = 2,
            minTopUpMicros = 5_000_000,
            dollarsId = DOLLARS,
            selected = DOLLARS,
            lastPaid = null,
            balances = balances,
        )
        val line = formatter().fundingLine(plan, 3_000_000, balances, 5_000_000) { NAMES.getValue(it) }

        assertEquals(5_000_000, plan.topUpMicros)
        assertEquals(listOf("Google Pay adds $5.00, the minimum"), line.lines)
        assertEquals("You’re $2.01 short", line.shortBy)
        assertEquals("You’re 2 dollars 1 cent short.", line.shortSpoken)
    }

    // Spoken

    @Test
    fun `US cents are spelled out, dropping a zero part`() {
        val formatter = formatter()
        assertEquals("0 cents", formatter.spokenMoney(0))
        assertEquals("1 cent", formatter.spokenMoney(1))
        assertEquals("1 dollar", formatter.spokenMoney(100))
        assertEquals("1 dollar 1 cent", formatter.spokenMoney(101))
        assertEquals("1,250 dollars", formatter.spokenMoney(125_000))
    }

    @Test
    @Config(qualifiers = "ru")
    fun `a Russian locale still says 21 dollars 51 cents`() {
        // Russian's plural rules call 21 and 51 "one"; the English words follow the count instead.
        assertEquals("21 dollars 51 cents", formatter().spokenMoney(2151))
        assertEquals("1 dollar 1 cent", formatter().spokenMoney(101))
    }

    @Test
    @Config(qualifiers = "ja")
    fun `a Japanese locale still says 1 dollar`() {
        // Japanese has no "one" form; the English words still do.
        assertEquals("1 dollar 1 cent", formatter().spokenMoney(101))
        assertEquals("21 dollars 51 cents", formatter().spokenMoney(2151))
    }

    @Test
    fun `an amount is said rounded half-up as it shows`() {
        assertEquals("7 dollars 90 cents", formatter().spoken(7_900_000))
        assertEquals("9 dollars 51 cents", formatter().spoken(9_505_000))
        assertEquals("€7.90", formatter(CurrencyCode.EUR).spoken(7_900_000))
    }

    @Test
    fun `the swipe's fee clause reads the fee as the funding line does`() {
        val formatter = formatter()
        assertNull(formatter.spokenConversionFee(0))
        assertEquals("less than 1 cent", formatter.spokenConversionFee(4_000))
        assertEquals("3 cents", formatter.spokenConversionFee(30_000))
        assertEquals("about 51 cents", formatter.spokenConversionFee(505_000))
    }

    @Test
    fun `another currency says the line as shown, with the symbols said`() {
        val line = line(
            amount = 11_000_000,
            shortfall = 2_040_000,
            topUp = 5_000_000,
            held = mapOf(DOLLARS to 6_000_000, "jeffy" to 2_990_000),
            currency = CurrencyCode.EUR,
            legs = listOf(
                leg(DOLLARS, sold = 8_040_000, split = DollarsSplit(6_000_000, 2_040_000)),
                leg("jeffy", sold = 2_990_000, fee = 29_900),
            ),
        )

        assertEquals(listOf("Uses all your Jeffy (~€0.03 fee)", "Google Pay adds €5.00, the minimum"), line.lines)
        assertEquals("Uses all your Jeffy, about €0.03 fee. Google Pay adds €5.00, the minimum.", line.spoken)
        assertEquals("You’re €2.04 short.", line.shortSpoken)

        val tiny = line(amount = 5_000_000, currency = CurrencyCode.EUR, legs = listOf(leg("jeffy", sold = 5_000_000, fee = 4_000)))
        assertEquals("Uses €5.00 of your Jeffy, less than €0.01 fee.", tiny.spoken)
    }

    // Currency menu

    @Test
    fun `a menu row's cost reads the top-up, the fee, or no fee`() {
        fun cost(topUp: Long = 0, legs: List<FundingLeg>) =
            formatter().menuCost(CollectionFundingPlan("jeffy", topUp, topUp, legs))

        assertEquals("Google Pay adds $7.90", cost(topUp = 7_900_000, legs = listOf(leg("jeffy", sold = 2_100_000))))
        assertEquals("~$0.51 fee", cost(legs = listOf(leg("jeffy", sold = 10_000_000, fee = 505_000))))
        assertEquals("$0.04 fee", cost(legs = listOf(leg("jeffy", sold = 10_000_000, fee = 40_000))))
        assertEquals("<$0.01 fee", cost(legs = listOf(leg("jeffy", sold = 10_000_000, fee = 4_000))))
        assertEquals("no fee", cost(legs = listOf(leg(DOLLARS, sold = 10_000_000))))
    }

    @Test
    fun `menu costs plan each currency as the selected one`() {
        val costs = formatter().menuCosts(
            currencies = listOf("jeffy", "other"),
            amountMicros = 5_000_000,
            minimumTopUpMicros = 5_000_000,
            dollarsId = DOLLARS,
            balances = listOf(
                FundingBalance("jeffy", 2_000_000, 100),
                FundingBalance("other", 10_000_000, 100),
            ),
        )

        // Other covers the payment alone, and the paying currency never converts.
        assertEquals("no fee", costs["other"])
        // Jeffy's $2.00 leaves $3.00 for Other to sell at 1%.
        assertEquals("~$0.03 fee", costs["jeffy"])
        assertEquals(2, costs.size)
    }

    private companion object {
        const val DOLLARS = "dollars"
        val NAMES = mapOf(DOLLARS to "Dollars", "jeffy" to "Jeffy", "other" to "Other")
    }
}
