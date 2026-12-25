package com.flipcash.shared.payments.withdrawal

import com.getcode.opencode.model.financial.HOUSE_SELL_FEE_BPS

/**
 * One held currency as the raw planner sees it: its value in the display currency, in fiat
 * micros at full precision, and its pool's sell fee. [poolSellFeeBps] is null when the pool states
 * none, which prices at the house rate ([HOUSE_SELL_FEE_BPS]). Dollars never pay a fee.
 */
data class WithdrawalBalance(
    val id: String,
    val fiatMicros: Long,
    val poolSellFeeBps: Int?,
)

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
    /** What the row signs, from [WithdrawalPricing]. The raw planner works in fiat and has none. */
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
    /**
     * The smallest whole-minor-unit amount, up to the ceiling, whose send reaches the minimum: where the
     * amount screen's "Minimum withdrawal" reads. Null when none does.
     */
    val minAmountMicros: Long? = null,
    /** The same plan in the USDF quarks it is signed in. Only [WithdrawalPricing] sets it. */
    val signed: WithdrawalSignedFigures? = null,
) {
    /** Dollars alone fund it (3.1, 3.2), as opposed to a mix that sells other currencies. */
    val isDollarsOnly: Boolean get() = status == WithdrawalStatus.Ok && legs.none { it.conversion }
}

/**
 * Plans a Withdraw to Wallet v2 amount: the ceiling, the minimum, and which balances fund the amount.
 * It reproduces `test-vectors/withdraw_v2.json` (`WithdrawalPlannerVectorsTest`), which iOS also does.
 *
 * - A balance under half a minor unit is dust and neither funds anything nor counts toward the
 *   ceiling, Dollars included.
 * - The ceiling is Dollars plus every other live balance at its value before the sell fee.
 * - The minimum is the flat withdrawal fee plus one minor unit, and the send, the amount less the
 *   conversion fees, has to reach it.
 * - Over the ceiling wins over below the minimum when an amount is both.
 * - Rows are Dollars first (no fee), then the other live balances smallest first, ties by id. Each row
 *   takes the lesser of its balance and what is still to be taken, and a sold currency's fee comes out of it.
 *
 * This is the raw plan, in fiat. It does not know the server refuses a swap worth under one minor unit
 * ([WithdrawalExecutablePlanner]) or what a sale brings in on the curve; what the apps show and sign is
 * [WithdrawalPricing].
 */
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
     * The most that can be withdrawn: every live balance at its value before the sell fee, Dollars included.
     * Not generally a whole minor unit; see [displayCeilingMicros].
     */
    fun ceilingMicros(minorDigits: Int, dollarsId: String, balances: List<WithdrawalBalance>): Long {
        val unit = minorUnitMicros(minorDigits)
        return balances.filterNot { isDust(it.fiatMicros, unit) }.sumOf { it.fiatMicros }
    }

    /**
     * [ceilingMicros] floored to a whole minor unit: the largest amount a keypad can type that the
     * ceiling funds. Stating the raw ceiling to the nearest cent can name an amount that is then over
     * it, so the hint and the over-ceiling comparison both use this.
     */
    fun displayCeilingMicros(ceilingMicros: Long, minorDigits: Int): Long {
        val unit = minorUnitMicros(minorDigits)
        return ceilingMicros - ceilingMicros.mod(unit)
    }

    fun moneyState(ceilingMicros: Long, flatFeeMicros: Long): WithdrawalMoneyState = when {
        ceilingMicros <= 0L -> WithdrawalMoneyState.Zero
        ceilingMicros <= flatFeeMicros -> WithdrawalMoneyState.AtOrBelowFee
        else -> WithdrawalMoneyState.Spendable
    }

    /** What [amountMicros] is against the ceiling and the minimum, without planning its funding. */
    fun status(amountMicros: Long, ceilingMicros: Long, minMicros: Long): WithdrawalStatus = when {
        amountMicros > ceilingMicros -> WithdrawalStatus.OverCeiling
        amountMicros < minMicros -> WithdrawalStatus.BelowMinimum
        else -> WithdrawalStatus.Ok
    }

    /**
     * The rows an [amountMicros] takes over [live] balances: Dollars first, then the others by balance
     * ascending, ties by id. [amountMicros] must not pass what [live] holds.
     */
    private fun rows(amountMicros: Long, dollarsId: String, live: List<WithdrawalBalance>): List<WithdrawalLeg> {
        val legs = mutableListOf<WithdrawalLeg>()
        var left = amountMicros
        for (balance in live.sortedWith(compareBy({ it.id != dollarsId }, { it.fiatMicros }, { it.id }))) {
            if (left == 0L) break
            val sold = minOf(balance.fiatMicros, left)
            val bps = balance.bps(dollarsId)
            val conversion = balance.id != dollarsId
            val fee = if (conversion) sellFee(sold, bps) else 0L
            legs += WithdrawalLeg(
                source = balance.id,
                conversion = conversion,
                soldMicros = sold,
                feeMicros = fee,
                deliveredMicros = sold - fee,
                sellFeeBps = bps,
                balanceMicros = balance.fiatMicros,
                partial = sold < balance.fiatMicros,
            )
            left -= sold
        }
        check(left == 0L) { "an amount under the ceiling left $left untaken" }
        return legs
    }

    fun plan(
        amountMicros: Long,
        minorDigits: Int,
        flatFeeMicros: Long,
        dollarsId: String,
        balances: List<WithdrawalBalance>,
    ): WithdrawalPlan {
        val unit = minorUnitMicros(minorDigits)
        val live = balances.filterNot { isDust(it.fiatMicros, unit) }
        val ceiling = live.sumOf { it.fiatMicros }
        val min = minimumMicros(flatFeeMicros, minorDigits)

        fun sendFor(amount: Long): Long = amount - rows(amount, dollarsId, live).sumOf { it.feeMicros }

        val status = when {
            amountMicros > ceiling -> WithdrawalStatus.OverCeiling
            sendFor(amountMicros) < min -> WithdrawalStatus.BelowMinimum
            else -> WithdrawalStatus.Ok
        }
        val moneyState = when {
            ceiling <= 0L -> WithdrawalMoneyState.Zero
            sendFor(ceiling) <= flatFeeMicros -> WithdrawalMoneyState.AtOrBelowFee
            else -> WithdrawalMoneyState.Spendable
        }
        val minAmount = minAmountMicros(ceiling, min, unit, ::sendFor)
        if (status != WithdrawalStatus.Ok) {
            return WithdrawalPlan(amountMicros, ceiling, moneyState, min, status, minAmountMicros = minAmount)
        }

        val legs = rows(amountMicros, dollarsId, live)
        val conversionFee = legs.sumOf { it.feeMicros }
        return WithdrawalPlan(
            amountMicros = amountMicros,
            ceilingMicros = ceiling,
            moneyState = moneyState,
            minMicros = min,
            status = status,
            legs = legs,
            grossMicros = legs.sumOf { it.soldMicros },
            conversionFeeMicros = conversionFee,
            receiveMicros = amountMicros - conversionFee - flatFeeMicros,
            sendMicros = amountMicros - conversionFee,
            minAmountMicros = minAmount,
        )
    }

    /**
     * The smallest whole-minor-unit amount up to [ceiling] whose send reaches [min]. A send never falls as the
     * amount rises (each row's delivered share is the sold share less a fee that grows by at most as much), so
     * the first amount that reaches it is found by halving.
     */
    private fun minAmountMicros(ceiling: Long, min: Long, unit: Long, sendFor: (Long) -> Long): Long? {
        var low = (min + unit - 1) / unit
        var high = ceiling / unit
        if (low > high || sendFor(high * unit) < min) return null
        while (low < high) {
            val mid = low + (high - low) / 2
            if (sendFor(mid * unit) >= min) high = mid else low = mid + 1
        }
        return low * unit
    }

    private fun WithdrawalBalance.bps(dollarsId: String): Int =
        if (id == dollarsId) 0 else poolSellFeeBps ?: HOUSE_SELL_FEE_BPS

    /** Under half a minor unit, so it displays as zero. Exactly half is not dust. */
    internal fun isDust(micros: Long, unitMicros: Long): Boolean = micros * 2 < unitMicros

    /** `round(x × bps / 10_000)`, half-up, on integers. */
    internal fun sellFee(micros: Long, bps: Int): Long {
        val capped = bps.coerceIn(0, BPS_DENOMINATOR.toInt())
        val numerator = micros * capped
        val quotient = numerator / BPS_DENOMINATOR
        return if (2 * (numerator % BPS_DENOMINATOR) >= BPS_DENOMINATOR) quotient + 1 else quotient
    }

    private const val MICRO_DIGITS = 6
    private const val BPS_DENOMINATOR = 10_000L
}
