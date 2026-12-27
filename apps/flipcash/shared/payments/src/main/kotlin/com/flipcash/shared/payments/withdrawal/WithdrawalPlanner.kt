package com.flipcash.shared.payments.withdrawal

/** One row of the withdrawal's funding: what is sold from [source], what it costs and what lands. */
data class WithdrawalLeg(
    val source: String,
    /** False for Dollars, which are spent as they are. */
    val conversion: Boolean,
    val soldMicros: Long,
    val feeMicros: Long,
    val deliveredMicros: Long,
    val sellFeeBps: Int,
    val balanceMicros: Long,
    /** Sells less than the whole balance. Only the last row can. */
    val partial: Boolean,
    /** What the row signs, from [WithdrawalPricing]. */
    val quarks: WithdrawalLegQuarks? = null,
    /** What the row takes of the amount: the sold figure, or less when the last sale is worth more than its share. */
    val takenMicros: Long = soldMicros,
)

/** Money's reading of the ceiling alone (1.1a, 1.1b). */
enum class WithdrawalMoneyState { Zero, AtOrBelowFee, Spendable }

/** What the amount entered is: over what can be funded, under the minimum, or fine. */
enum class WithdrawalStatus { OverCeiling, BelowMinimum, Ok }

/**
 * What an Ok plan signs, in USDF quarks. [grossUsdMicros] is what the sales are worth before their fees (the
 * amount entered plus the surplus), [conversionFeeUsdMicros] what the sales cost, [surplusUsdMicros] what the last sale is worth above its
 * share (it stays in Dollars), [sendUsdMicros] the gross less the conversion fees, and [signedNetUsdMicros]
 * the send less the flat fee: what the destination receives.
 */
data class WithdrawalSignedFigures(
    val grossUsdMicros: Long,
    val conversionFeeUsdMicros: Long,
    val surplusUsdMicros: Long,
    val sendUsdMicros: Long,
    val flatFeeUsdMicros: Long,
) {
    val signedNetUsdMicros: Long get() = sendUsdMicros - flatFeeUsdMicros
}

/**
 * What a Withdraw to Wallet amount comes to. Every value is an integer count of fiat micros of the
 * display currency. [legs], [grossMicros], [conversionFeeMicros] and [receiveMicros] describe the
 * funding and are empty or null unless [status] is [WithdrawalStatus.Ok].
 *
 * The amount entered is the total taken from the balances (Decision B): each currency sold pays its sell
 * fee out of what it takes, so [grossMicros] is the amount, [sendMicros] is the amount less
 * [conversionFeeMicros], and the user receives the send less the flat withdrawal fee ([receiveMicros]).
 */
data class WithdrawalPlan(
    val amountMicros: Long,
    val ceilingMicros: Long,
    val moneyState: WithdrawalMoneyState,
    val minMicros: Long,
    val status: WithdrawalStatus,
    val legs: List<WithdrawalLeg> = emptyList(),
    val grossMicros: Long? = null,
    val conversionFeeMicros: Long? = null,
    val receiveMicros: Long? = null,
    /** What the conversions deliver of [grossMicros], the send: [grossMicros] less [conversionFeeMicros]. */
    val sendMicros: Long? = null,
    /** The same plan in the USDF quarks it is signed in. Only [WithdrawalPricing] sets it. */
    val signed: WithdrawalSignedFigures? = null,
) {
    /** Dollars alone fund it (3.1, 3.2), as opposed to a mix that sells other currencies. */
    val isDollarsOnly: Boolean get() = status == WithdrawalStatus.Ok && legs.none { it.conversion }
}

/** The minor unit, minimum, shown ceiling and status of a Withdraw to Wallet v2 amount. [WithdrawalPricing] plans its funding. */
object WithdrawalPlanner {

    /** One minor unit of a currency with [minorDigits], in micros: 10_000 for USD's cent. */
    fun minorUnitMicros(minorDigits: Int): Long {
        require(minorDigits in 0..MICRO_DIGITS) { "minor digits $minorDigits outside 0..$MICRO_DIGITS" }
        var unit = 1L
        repeat(MICRO_DIGITS - minorDigits) { unit *= 10 }
        return unit
    }

    /** The smallest amount that covers the flat fee: the fee plus one minor unit. */
    fun minimumMicros(flatFeeMicros: Long, minorDigits: Int): Long =
        flatFeeMicros + minorUnitMicros(minorDigits)

    /**
     * A ceiling floored to a whole minor unit: the largest amount a keypad can type that the
     * ceiling funds. Stating the raw ceiling to the nearest cent can name an amount that is then over
     * it, so the hint and the over-ceiling comparison both use this.
     */
    fun displayCeilingMicros(ceilingMicros: Long, minorDigits: Int): Long {
        val unit = minorUnitMicros(minorDigits)
        return ceilingMicros - ceilingMicros.mod(unit)
    }

    /** What [amountMicros] is against the ceiling and the minimum, without planning its funding. */
    fun status(amountMicros: Long, ceilingMicros: Long, minMicros: Long): WithdrawalStatus = when {
        amountMicros > ceilingMicros -> WithdrawalStatus.OverCeiling
        amountMicros < minMicros -> WithdrawalStatus.BelowMinimum
        else -> WithdrawalStatus.Ok
    }

    private const val MICRO_DIGITS = 6
}
