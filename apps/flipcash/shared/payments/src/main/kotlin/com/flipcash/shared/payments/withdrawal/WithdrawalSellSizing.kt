package com.flipcash.shared.payments.withdrawal

import com.flipcash.libs.currency.math.Estimator
import com.flipcash.libs.currency.math.MarketState
import java.math.RoundingMode

/** The verified pool state a sell is priced against. */
data class SellMarket(
    val supplyQuarks: Long,
    val decimals: Int,
    val feeBps: Int,
)

/**
 * How many token quarks bring in a given number of Dollars, on the curve the pool sells on. Token
 * quarks and USD micros are different units, and a sell's native value is before its fee, so only
 * [netUsdMicros] may be added to Dollars.
 */
object WithdrawalSellSizing {
    private const val USDF_DECIMALS = 6

    /** The USD micros selling [quarks] delivers after the sell fee, floored. Null past the [market]'s supply. */
    fun netUsdMicros(quarks: Long, market: SellMarket): Long? {
        // The estimator caps a sell at the supply instead of refusing it.
        if (quarks < 0L || quarks > market.supplyQuarks) return null
        val estimate = Estimator.sell(
            amountInQuarks = quarks,
            marketState = MarketState.FromSupply(market.supplyQuarks),
            mintDecimals = market.decimals,
            outputDecimals = USDF_DECIMALS,
            feeBps = market.feeBps,
        ).getOrNull() ?: return null
        return estimate.netAmountToReceive.movePointRight(USDF_DECIMALS).setScale(0, RoundingMode.FLOOR).longValueExact()
    }

    /** The fewest quarks, up to [heldQuarks], that deliver at least [targetUsdMicros]. Null when all of them fall short. */
    fun smallestQuantity(targetUsdMicros: Long, market: SellMarket, heldQuarks: Long): Long? {
        var enough = minOf(heldQuarks, market.supplyQuarks)
        if ((netUsdMicros(enough, market) ?: return null) < targetUsdMicros) return null
        var short = -1L
        while (enough - short > 1L) {
            val middle = short + (enough - short) / 2
            if ((netUsdMicros(middle, market) ?: return null) >= targetUsdMicros) enough = middle else short = middle
        }
        return enough
    }
}
