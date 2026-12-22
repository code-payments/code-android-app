package com.flipcash.libs.currency.math.curve

import com.ionspin.kotlin.bignum.decimal.BigDecimal
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi
import kotlin.random.Random
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Rules the curve must keep for any supply and any buy, checked over generated inputs. The vector
 * tests pin exact answers for chosen inputs; these cover the inputs nobody chose.
 *
 * The seed is fixed, so a failure reproduces. Add the failing input to
 * `test-vectors/gen_curve_edge_cases.py` when you fix it.
 */
class DiscreteCurvePropertyTest {

    private val random = Random(SEED)

    @OptIn(ExperimentalEncodingApi::class)
    @BeforeTest
    fun setUp() {
        if (!DiscreteCurveTables.isInitialized) {
            DiscreteCurveEngine.initialize(
                pricingTableBytes = Base64.decode(readTestResource("discrete_pricing_table.bin.b64").trim()),
                cumulativeTableBytes = Base64.decode(readTestResource("discrete_cumulative_table.bin.b64").trim()),
            )
        }
    }

    @Test
    fun a_buy_never_takes_supply_past_the_max() = repeat(CASES) {
        val supply = anySupply()
        val value = anyValue(supply)
        val tokens = DiscreteCurveEngine.valueToTokens(supply, value) ?: return@repeat

        assertTrue(
            tokens <= BigDecimal.fromInt(MAX_SUPPLY - supply),
            "supply=$supply value=${value.toStringExpanded()} bought ${tokens.toStringExpanded()}, " +
                "only ${MAX_SUPPLY - supply} left",
        )
    }

    @Test
    fun a_buy_is_refused_only_when_it_costs_more_than_the_supply_left() = repeat(CASES) {
        val supply = anySupply()
        val value = anyValue(supply)

        assertEquals(
            value > costOfSupplyLeft(supply),
            DiscreteCurveEngine.valueToTokens(supply, value) == null,
            "supply=$supply value=${value.toStringExpanded()}: refused?",
        )
    }

    @Test
    fun the_tokens_a_buy_returns_are_worth_what_was_paid() = repeat(CASES) {
        val supply = anySupply()
        val value = anyAffordableValue(supply)
        val tokens = assertNotNull(DiscreteCurveEngine.valueToTokens(supply, value))
        val worth = assertNotNull(DiscreteCurveEngine.tokensToValue(BigDecimal.fromInt(supply), tokens))

        assertClose(value, worth, "supply=$supply value=${value.toStringExpanded()}")
    }

    @Test
    fun paying_more_never_buys_fewer_tokens() = repeat(CASES) {
        val supply = anySupply()
        val (less, more) = listOf(anyAffordableValue(supply), anyAffordableValue(supply)).sorted()
        val fewer = assertNotNull(DiscreteCurveEngine.valueToTokens(supply, less))
        val greater = assertNotNull(DiscreteCurveEngine.valueToTokens(supply, more))

        assertTrue(
            fewer <= greater,
            "supply=$supply: ${less.toStringExpanded()} bought more than ${more.toStringExpanded()}",
        )
    }

    @Test
    fun two_buys_in_a_row_match_one_buy_of_both() = repeat(CASES) {
        val supply = anySupply()
        val first = random.nextInt(MAX_SUPPLY - supply + 1)
        val firstCost = assertNotNull(
            DiscreteCurveEngine.tokensToValue(BigDecimal.fromInt(supply), BigDecimal.fromInt(first)),
        )
        val secondCost = anyAffordableValue(supply + first)
        val second = assertNotNull(DiscreteCurveEngine.valueToTokens(supply + first, secondCost))
        val both = assertNotNull(DiscreteCurveEngine.valueToTokens(supply, firstCost.addHP(secondCost)))

        assertClose(
            BigDecimal.fromInt(first).addHP(second),
            both,
            "supply=$supply first=$first secondCost=${secondCost.toStringExpanded()}",
        )
    }

    /** Whole-token supply, weighted toward the ends of the curve and the step boundaries. */
    private fun anySupply(): Int = when (random.nextInt(4)) {
        0 -> MAX_SUPPLY - random.nextInt(10 * DiscreteCurveEngine.STEP_SIZE + 1)
        1 -> random.nextInt(10 * DiscreteCurveEngine.STEP_SIZE + 1)
        2 -> random.nextInt(DiscreteCurveEngine.TABLE_SIZE) * DiscreteCurveEngine.STEP_SIZE
        else -> random.nextInt(MAX_SUPPLY + 1)
    }

    /** A USDF amount in whole quarks: any order of magnitude, or within 10 quarks of buying everything left. */
    private fun anyValue(supply: Int): BigDecimal {
        if (random.nextInt(4) == 0) {
            val nudged = costOfSupplyLeft(supply).addHP(quarks(random.nextLong(-10, 11)))
            return if (nudged.isNegative) BigDecimal.ZERO else nudged
        }
        val magnitude = random.nextInt(1, 19)
        var bound = 1L
        repeat(magnitude) { bound *= 10 }
        return quarks(random.nextLong(bound))
    }

    private fun anyAffordableValue(supply: Int): BigDecimal {
        val left = costOfSupplyLeft(supply)
        val value = anyValue(supply)
        return if (value > left) left else value
    }

    private fun costOfSupplyLeft(supply: Int): BigDecimal = assertNotNull(
        DiscreteCurveEngine.tokensToValue(BigDecimal.fromInt(supply), BigDecimal.fromInt(MAX_SUPPLY - supply)),
    )

    private fun quarks(count: Long): BigDecimal =
        BigDecimal.fromLong(count).divideHP(BigDecimal.fromInt(1_000_000))

    /** Equal to within 1e-18, the smallest unit the tables hold. Each step rounds to 50 digits. */
    private fun assertClose(expected: BigDecimal, actual: BigDecimal, inputs: String) {
        val difference = expected.subtractHP(actual).abs()
        assertTrue(
            difference <= tolerance,
            "$inputs: expected ${expected.toStringExpanded()}, got ${actual.toStringExpanded()}",
        )
    }

    private companion object {
        const val SEED = 20261222
        const val CASES = 1_000
        const val MAX_SUPPLY = 21_000_000
        val tolerance = BigDecimal.parseString("0.000000000000000001")
    }
}
