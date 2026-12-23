package com.flipcash.shared.payments.withdrawal

/**
 * The server's minimum transfer, kept apart from [WithdrawalPlanner] on purpose.
 *
 * The raw plan counts a balance from half a minor unit and can end on a partial sale of a few
 * micros, but the server refuses a swap worth under one minor unit (`CollectionFunder.kt` legSends,
 * iOS `CollectionFundingExecutor.legSwaps`). So a raw plan can name a sale no send can run.
 * Whether the withdrawal's ceiling, plan or review step should be bound by that is still under
 * review, and nothing here decides it: these helpers only report what the minimum would touch.
 * Nothing in the withdrawal screens calls them, and a leg is never raised to the minimum.
 */
object WithdrawalMinimumTransfer {

    /** The server's minimum transfer: one minor unit of the display currency, in micros. */
    fun minimumMicros(minorDigits: Int): Long = WithdrawalPlanner.minorUnitMicros(minorDigits)

    /**
     * The conversion rows of [plan] that sell under the minimum. Whole rows are balances, so a large
     * balance can also end here: a partial last row that sells a handful of micros. Dollars are not
     * converted, so their row never counts.
     */
    fun legsBelowMinimum(plan: WithdrawalPlan, minorDigits: Int): List<WithdrawalLeg> {
        val minimum = minimumMicros(minorDigits)
        return plan.legs.filter { it.conversion && it.soldMicros < minimum }
    }

    /**
     * [balances] less the non-Dollars ones under the minimum, which could not be sold at all. Dollars
     * keep the dust rule's floor, since they are spent as they are.
     */
    fun sellable(
        balances: List<WithdrawalBalance>,
        minorDigits: Int,
        dollarsId: String,
    ): List<WithdrawalBalance> {
        val minimum = minimumMicros(minorDigits)
        return balances.filter { it.id == dollarsId || it.fiatMicros >= minimum }
    }
}
