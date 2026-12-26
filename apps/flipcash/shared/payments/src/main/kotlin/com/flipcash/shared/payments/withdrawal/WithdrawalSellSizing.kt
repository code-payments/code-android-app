package com.flipcash.shared.payments.withdrawal

import com.flipcash.libs.currency.math.Estimator
import com.flipcash.libs.currency.math.MarketState
import java.math.RoundingMode

/** What selling a balance brings in, in USD micros. Null past what can be sold. */
interface SellPricing {
    /** The most quarks there are to sell. */
    val supplyQuarks: Long
    val feeBps: Int

    /** What [quarks] are worth before the sell fee, rounded half up. */
    fun soldUsdMicros(quarks: Long): Long?

    /** What selling [quarks] delivers after the sell fee, floored. */
    fun netUsdMicros(quarks: Long): Long?

    /**
     * What [quarks] are worth before the sell fee, rounded down: the whole USD micros the sale is certain to
     * cover. A pricing whose [soldUsdMicros] is already exact need not override it.
     */
    fun floorUsdMicros(quarks: Long): Long? = soldUsdMicros(quarks)
}

/** The pool state a sell is priced against, on the curve the pool sells on. */
data class SellMarket(
    override val supplyQuarks: Long,
    val decimals: Int,
    override val feeBps: Int,
) : SellPricing {
    // The fee comes off the unrounded value, so the two figures round separately and the fee is their difference.
    override fun soldUsdMicros(quarks: Long): Long? = usdMicros(quarks, feeBps = 0, RoundingMode.HALF_UP)

    override fun netUsdMicros(quarks: Long): Long? = usdMicros(quarks, feeBps, RoundingMode.FLOOR)

    override fun floorUsdMicros(quarks: Long): Long? = usdMicros(quarks, feeBps = 0, RoundingMode.FLOOR)

    private fun usdMicros(quarks: Long, feeBps: Int, rounding: RoundingMode): Long? {
        // The estimator caps a sell at the supply instead of refusing it.
        if (quarks < 0L || quarks > supplyQuarks) return null
        val estimate = Estimator.sell(
            amountInQuarks = quarks,
            marketState = MarketState.FromSupply(supplyQuarks),
            mintDecimals = decimals,
            outputDecimals = USDF_DECIMALS,
            feeBps = feeBps,
        ).getOrNull() ?: return null
        return estimate.netAmountToReceive.movePointRight(USDF_DECIMALS).setScale(0, rounding).longValueExact()
    }

    private companion object {
        const val USDF_DECIMALS = 6
    }
}

/**
 * How many token quarks bring in a given number of Dollars. Token quarks and USD micros are different
 * units, and a sell's native value is before its fee, so only [SellPricing.netUsdMicros] may be added
 * to Dollars.
 */
object WithdrawalSellSizing {
    /** The USD micros selling [quarks] delivers after the sell fee, floored. Null past the [market]'s supply. */
    fun netUsdMicros(quarks: Long, market: SellPricing): Long? = market.netUsdMicros(quarks)

    /** The fewest quarks, up to [heldQuarks], that deliver at least [targetUsdMicros]. Null when all of them fall short. */
    fun smallestQuantity(targetUsdMicros: Long, market: SellPricing, heldQuarks: Long): Long? =
        smallest(targetUsdMicros, market, heldQuarks) { market.netUsdMicros(it) }

    /**
     * The fewest quarks, up to [heldQuarks], whose exact value before the sell fee is at least
     * [targetUsdMicros] (B3): the share a row takes. Compared on the rounded-down value, which reaches a whole
     * target exactly when the exact value does. Null when all of them fall short.
     */
    fun smallestQuantityBeforeFee(targetUsdMicros: Long, market: SellPricing, heldQuarks: Long): Long? =
        smallest(targetUsdMicros, market, heldQuarks) { market.floorUsdMicros(it) }

    private inline fun smallest(target: Long, market: SellPricing, heldQuarks: Long, worth: (Long) -> Long?): Long? {
        var enough = minOf(heldQuarks, market.supplyQuarks)
        if ((worth(enough) ?: return null) < target) return null
        var short = -1L
        while (enough - short > 1L) {
            val middle = short + (enough - short) / 2
            if ((worth(middle) ?: return null) >= target) enough = middle else short = middle
        }
        return enough
    }
}
