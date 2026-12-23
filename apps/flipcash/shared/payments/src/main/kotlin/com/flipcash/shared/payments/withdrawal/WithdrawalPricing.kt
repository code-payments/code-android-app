package com.flipcash.shared.payments.withdrawal

import com.flipcash.app.tokens.Rational
import com.flipcash.shared.payments.withdrawal.WithdrawalFunding.Companion.DOLLARS_ID
import java.math.BigInteger

/**
 * One held balance in the units a withdrawal moves: [quarks] of the token and the [pricing] it sells
 * at. Dollars have no [pricing]; their quarks are USD micros and are spent as they are. Build a token
 * with [token], which refuses one the pool can't price whole.
 */
data class WithdrawalHolding(
    val id: String,
    val quarks: Long,
    val pricing: SellPricing?,
) {
    val isDollars: Boolean get() = pricing == null

    /** What the whole balance is worth before its sell fee. */
    val balanceUsdMicros: Long =
        if (pricing == null) quarks else requireNotNull(pricing.soldUsdMicros(quarks)) { "$id sells past its supply" }

    /** What selling the whole balance brings in: the most it can add to a withdrawal. */
    val deliverableUsdMicros: Long =
        if (pricing == null) quarks else requireNotNull(pricing.netUsdMicros(quarks)) { "$id sells past its supply" }

    companion object {
        fun dollars(usdMicros: Long): WithdrawalHolding = WithdrawalHolding(DOLLARS_ID, usdMicros, pricing = null)

        /** Null when [pricing] can't value all of [quarks]. */
        fun token(id: String, quarks: Long, pricing: SellPricing): WithdrawalHolding? =
            if (pricing.soldUsdMicros(quarks) == null || pricing.netUsdMicros(quarks) == null) {
                null
            } else {
                WithdrawalHolding(id, quarks, pricing)
            }
    }
}

/**
 * A row in the units it is signed in. [tokenQuarks] is frozen with the review: it is the most that may
 * be sold from the row, and selling it has to bring in [deliveredUsdMicros] or the row needs a new
 * review. Both token figures are null for Dollars.
 */
data class WithdrawalLegQuarks(
    val tokenQuarks: Long?,
    val heldTokenQuarks: Long?,
    val balanceUsdMicros: Long,
    val soldUsdMicros: Long,
    val deliveredUsdMicros: Long,
) {
    val feeUsdMicros: Long get() = soldUsdMicros - deliveredUsdMicros
}

/**
 * Prices a withdrawal in the quarks it is signed in, before the review shows it, so the card, the
 * breakdown and the signed sells are one set of figures. It reproduces `pricing_cases` in
 * `test-vectors/withdraw_v2.json` (`WithdrawalPricingVectorsTest`), which iOS also does.
 *
 * - The amount entered becomes USD micros once, half up at the exact rate ([usdMicros]).
 * - The ceiling is the eligible Dollars plus what each other eligible balance brings in when all of it
 *   is sold. The amount screen and the review use the same one.
 * - Funding is Dollars first, then the other balances smallest first, ties by id. A balance is sold
 *   whole when it brings in no more than is still needed; otherwise the row is the fewest quarks that
 *   cover the rest. What a row brings in past that stays in Dollars.
 * - Eligibility and the server's one-minor-unit minimum are read in the display currency. A sale under
 *   the minimum fails the plan; it is never raised, skipped or tolerated.
 */
object WithdrawalPricing {

    /** [amountMicros] of the display currency in USD micros at [usdRate], half up in one rounding. */
    fun usdMicros(amountMicros: Long, usdRate: Rational): Long {
        val numerator = BigInteger.valueOf(amountMicros) * usdRate.denominator * TWO + usdRate.numerator
        return numerator.divide(usdRate.numerator * TWO).toLongChecked()
    }

    /** [usdMicros] shown in the display currency at [usdRate], half up. */
    fun displayMicros(usdMicros: Long, usdRate: Rational): Long {
        val numerator = BigInteger.valueOf(usdMicros) * usdRate.numerator * TWO + usdRate.denominator
        return numerator.divide(usdRate.denominator * TWO).toLongChecked()
    }

    /** The largest amount that [usdMicros] turns into no more than [ceilingUsdMicros]. */
    fun largestAmountMicros(ceilingUsdMicros: Long, usdRate: Rational): Long {
        // Everything strictly under (ceiling + 1/2) × rate rounds to the ceiling or less.
        val edge = (BigInteger.valueOf(ceilingUsdMicros) * TWO + BigInteger.ONE) * usdRate.numerator
        val (whole, rest) = edge.divideAndRemainder(usdRate.denominator * TWO)
        return (if (rest.signum() == 0) whole - BigInteger.ONE else whole).toLongChecked()
    }

    /** How many minor units of the display currency [usdMicros] shows as, half up in one rounding. */
    fun minorUnits(usdMicros: Long, usdRate: Rational, minorDigits: Int): Long {
        val unit = BigInteger.valueOf(WithdrawalPlanner.minorUnitMicros(minorDigits)) * usdRate.denominator
        val numerator = BigInteger.valueOf(usdMicros) * usdRate.numerator * TWO + unit
        return numerator.divide(unit * TWO).toLongChecked()
    }

    /** How many minor units an amount already in micros of its own currency shows as, half up. */
    fun minorUnits(amountMicros: Long, minorDigits: Int): Long {
        val unit = WithdrawalPlanner.minorUnitMicros(minorDigits)
        return Math.floorDiv(Math.addExact(amountMicros, unit / 2), unit)
    }

    /**
     * [minorUnits] in micros of the display currency: what a screen writes for [usdMicros]. [displayMicros]
     * is rounded to a micro already, so writing that in minor units would round it a second time.
     */
    fun shownMicros(usdMicros: Long, usdRate: Rational, minorDigits: Int): Long =
        Math.multiplyExact(minorUnits(usdMicros, usdRate, minorDigits), WithdrawalPlanner.minorUnitMicros(minorDigits))

    /**
     * Whether a sale worth [soldUsdMicros] before its fee is at least one minor unit, compared exactly. The
     * list of balances, the plan and every check before a sell use this one test, so a balance that is offered
     * can also be sold.
     */
    fun isSellable(soldUsdMicros: Long, minorDigits: Int, usdRate: Rational): Boolean =
        !soldUsdMicros.isUnder(WithdrawalPlanner.minorUnitMicros(minorDigits), usdRate)

    /** The [holdings] that can be sent, in the order they fund a withdrawal. */
    fun eligible(holdings: List<WithdrawalHolding>, minorDigits: Int, usdRate: Rational): List<WithdrawalHolding> {
        val unit = WithdrawalPlanner.minorUnitMicros(minorDigits)
        return holdings
            .filter { holding ->
                // Dollars live from half a minor unit; the server refuses to swap anything under a whole one.
                if (holding.isDollars) {
                    !Math.multiplyExact(holding.balanceUsdMicros, 2L).isUnder(unit, usdRate)
                } else {
                    isSellable(holding.balanceUsdMicros, minorDigits, usdRate)
                }
            }
            .sortedWith(compareBy({ !it.isDollars }, { it.balanceUsdMicros }, { it.id }))
    }

    fun ceilingUsdMicros(holdings: List<WithdrawalHolding>, minorDigits: Int, usdRate: Rational): Long =
        eligible(holdings, minorDigits, usdRate).sumOf { it.deliverableUsdMicros }

    fun plan(
        amountMicros: Long,
        minorDigits: Int,
        flatFeeMicros: Long,
        flatFeeUsdMicros: Long,
        holdings: List<WithdrawalHolding>,
        usdRate: Rational,
    ): ExecutableWithdrawalPlan {
        val live = eligible(holdings, minorDigits, usdRate)
        val ceiling = live.sumOf { it.deliverableUsdMicros }
        val minimum = WithdrawalPlanner.minimumMicros(flatFeeMicros, minorDigits)
        val send = usdMicros(amountMicros, usdRate)
        val raw = WithdrawalPlan(
            amountMicros = amountMicros,
            ceilingMicros = largestAmountMicros(ceiling, usdRate),
            moneyState = WithdrawalPlanner.moneyState(ceiling, flatFeeUsdMicros),
            minMicros = minimum,
            status = WithdrawalPlanner.status(amountMicros, largestAmountMicros(ceiling, usdRate), minimum),
        )
        val excluded = (holdings - live.toSet()).map { it.id }.sorted()
        val refused = when (raw.status) {
            WithdrawalStatus.OverCeiling -> ExecutableStatus.OverCeiling
            WithdrawalStatus.BelowMinimum -> ExecutableStatus.BelowMinimum
            WithdrawalStatus.Ok -> null
        }
        if (refused != null) return ExecutableWithdrawalPlan(raw, refused, excluded, failure = null)

        val legs = legs(send, live, usdRate)
        val unit = WithdrawalPlanner.minorUnitMicros(minorDigits)
        val short = legs.firstOrNull { it.conversion && !isSellable(it.quarks!!.soldUsdMicros, minorDigits, usdRate) }
        val conversionFee = displayMicros(legs.sumOf { it.quarks!!.feeUsdMicros }, usdRate)
        return ExecutableWithdrawalPlan(
            plan = raw.copy(
                legs = legs,
                grossMicros = amountMicros + conversionFee + displayMicros(legs.sumOf { it.quarks!!.deliveredUsdMicros } - send, usdRate),
                conversionFeeMicros = conversionFee,
                receiveMicros = amountMicros - flatFeeMicros,
            ),
            status = if (short == null) ExecutableStatus.Ok else ExecutableStatus.PreflightFailed,
            excludedSources = excluded,
            failure = short?.let { PreflightFailure.LegBelowMinimum(it.source, it.soldMicros, unit) },
        )
    }

    private fun legs(sendUsdMicros: Long, live: List<WithdrawalHolding>, usdRate: Rational): List<WithdrawalLeg> {
        var needed = sendUsdMicros
        val legs = ArrayList<WithdrawalLeg>()
        for (holding in live) {
            if (needed <= 0L) break
            val quarks = when {
                holding.deliverableUsdMicros <= needed -> holding.quarks
                holding.pricing == null -> needed
                else -> checkNotNull(WithdrawalSellSizing.smallestQuantity(needed, holding.pricing, holding.quarks))
            }
            val leg = leg(holding, quarks, usdRate)
            legs += leg
            needed -= leg.quarks!!.deliveredUsdMicros
        }
        check(needed <= 0L) { "a withdrawal under its ceiling is $needed short" }
        return legs
    }

    private fun leg(holding: WithdrawalHolding, quarks: Long, usdRate: Rational): WithdrawalLeg {
        val pricing = holding.pricing
        val amounts = WithdrawalLegQuarks(
            tokenQuarks = quarks.takeIf { pricing != null },
            heldTokenQuarks = holding.quarks.takeIf { pricing != null },
            balanceUsdMicros = holding.balanceUsdMicros,
            soldUsdMicros = if (pricing == null) quarks else checkNotNull(pricing.soldUsdMicros(quarks)),
            deliveredUsdMicros = if (pricing == null) quarks else checkNotNull(pricing.netUsdMicros(quarks)),
        )
        return WithdrawalLeg(
            source = holding.id,
            conversion = pricing != null,
            soldMicros = displayMicros(amounts.soldUsdMicros, usdRate),
            feeMicros = displayMicros(amounts.feeUsdMicros, usdRate),
            deliveredMicros = displayMicros(amounts.deliveredUsdMicros, usdRate),
            sellFeeBps = pricing?.feeBps ?: 0,
            balanceMicros = displayMicros(amounts.balanceUsdMicros, usdRate),
            partial = quarks < holding.quarks,
            quarks = amounts,
        )
    }

    /** Whether this many USD micros are worth less than [micros] of the display currency, compared exactly. */
    private fun Long.isUnder(micros: Long, usdRate: Rational): Boolean =
        BigInteger.valueOf(this) * usdRate.numerator < BigInteger.valueOf(micros) * usdRate.denominator

    private val TWO = BigInteger.valueOf(2L)
}

/**
 * This value as a [Long], or an [ArithmeticException] when it doesn't fit. `BigInteger.longValueExact` does
 * the same but only exists from API 31, and isn't desugared for the older versions this app runs on.
 */
internal fun BigInteger.toLongChecked(): Long {
    if (bitLength() > 63) throw ArithmeticException("$this is out of Long range")
    return toLong()
}
