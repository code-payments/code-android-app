package com.flipcash.shared.payments.withdrawal

import com.flipcash.app.tokens.FundingBalance
import com.flipcash.app.tokens.planCollectionFunding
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
)

/** Money's reading of the ceiling alone (1.1a, 1.1b). */
enum class WithdrawalMoneyState { Zero, AtOrBelowFee, Spendable }

/** What the amount entered is: over what can be funded, under the minimum, or fine. */
enum class WithdrawalStatus { OverCeiling, BelowMinimum, Ok }

/**
 * What a Withdraw to Wallet amount comes to. Every value is an integer count of fiat micros of the
 * display currency. [legs], [grossMicros], [conversionFeeMicros] and [receiveMicros] describe the
 * funding and are empty or null unless [status] is [WithdrawalStatus.Ok].
 *
 * The amount entered is what the conversions deliver: each currency sold pays its sell fee on top,
 * so [grossMicros] is the amount plus [conversionFeeMicros], and the user receives the amount less
 * the flat withdrawal fee ([receiveMicros]).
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
 * - The ceiling is Dollars plus, for every other live balance, the balance less its sell fee.
 * - The minimum is the flat withdrawal fee plus one minor unit.
 * - Over the ceiling wins over below the minimum when an amount is both.
 * - Funding is Dollars first (no fee), then the other live balances smallest first, ties by id. The
 *   funding order and the fee arithmetic are the collection planner's, run with Dollars as the paying
 *   currency and no top-up.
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
     * The most that can be withdrawn: live Dollars plus every other live balance less its sell fee.
     * Not generally a whole minor unit; see [displayCeilingMicros].
     */
    fun ceilingMicros(minorDigits: Int, dollarsId: String, balances: List<WithdrawalBalance>): Long {
        val unit = minorUnitMicros(minorDigits)
        return balances.filterNot { isDust(it.fiatMicros, unit) }.sumOf { balance ->
            if (balance.id == dollarsId) {
                balance.fiatMicros
            } else {
                balance.fiatMicros - sellFee(balance.fiatMicros, balance.bps(dollarsId))
            }
        }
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

    fun plan(
        amountMicros: Long,
        minorDigits: Int,
        flatFeeMicros: Long,
        dollarsId: String,
        balances: List<WithdrawalBalance>,
    ): WithdrawalPlan {
        val ceiling = ceilingMicros(minorDigits, dollarsId, balances)
        val min = minimumMicros(flatFeeMicros, minorDigits)
        val status = status(amountMicros, ceiling, min)
        val moneyState = moneyState(ceiling, flatFeeMicros)
        if (status != WithdrawalStatus.Ok) {
            return WithdrawalPlan(amountMicros, ceiling, moneyState, min, status)
        }

        val held = balances.associateBy { it.id }
        val funding = planCollectionFunding(
            amountMicros = amountMicros,
            minorDigits = minorDigits,
            minTopUpMicros = 0L,
            dollarsId = dollarsId,
            selected = dollarsId,
            lastPaid = null,
            balances = balances.map { FundingBalance(it.id, it.fiatMicros, it.bps(dollarsId)) },
        )
        // Under the ceiling nothing is short, so there is no top-up to fund.
        check(funding.topUpMicros == 0L) { "a withdrawal under its ceiling asked for a top-up" }

        val legs = funding.legs.map { leg ->
            val balance = held.getValue(leg.source)
            WithdrawalLeg(
                source = leg.source,
                conversion = leg.conversion,
                soldMicros = leg.soldMicros,
                feeMicros = leg.feeMicros,
                deliveredMicros = leg.deliveredMicros,
                sellFeeBps = balance.bps(dollarsId),
                balanceMicros = balance.fiatMicros,
                partial = leg.soldMicros < balance.fiatMicros,
            )
        }
        val conversionFee = legs.sumOf { it.feeMicros }
        return WithdrawalPlan(
            amountMicros = amountMicros,
            ceilingMicros = ceiling,
            moneyState = moneyState,
            minMicros = min,
            status = status,
            legs = legs,
            grossMicros = amountMicros + conversionFee,
            conversionFeeMicros = conversionFee,
            receiveMicros = amountMicros - flatFeeMicros,
        )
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
