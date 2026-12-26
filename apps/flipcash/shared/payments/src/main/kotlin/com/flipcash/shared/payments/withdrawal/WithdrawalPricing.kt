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
 * review. Both token figures are null for Dollars. [takenUsdMicros] is what the row takes of the amount:
 * [soldUsdMicros], or less on the last row when its sale is worth more than the share left (the surplus
 * stays in Dollars). [oneQuarkLessWorthUsdMicros] is what one quark fewer would be worth before the fee,
 * rounded down, on a partly sold row: it proves the row is the fewest quarks that cover the share.
 */
data class WithdrawalLegQuarks(
    val tokenQuarks: Long?,
    val heldTokenQuarks: Long?,
    val balanceUsdMicros: Long,
    val soldUsdMicros: Long,
    val deliveredUsdMicros: Long,
    val takenUsdMicros: Long = soldUsdMicros,
    val oneQuarkLessWorthUsdMicros: Long? = null,
) {
    val feeUsdMicros: Long get() = soldUsdMicros - deliveredUsdMicros
}

/**
 * Prices a withdrawal in the quarks it is signed in, before the review shows it, so the card, the
 * breakdown and the signed sells are one set of figures. It reproduces `pricing_cases` in
 * `test-vectors/withdraw_v2.json` (`WithdrawalPricingVectorsTest`), which iOS also does.
 *
 * - The amount entered becomes USD micros once, half up at the exact rate ([usdMicros]). It is the total
 *   taken from the balances (Decision B): every sale's fee comes out of it, and the send is what is left.
 * - The ceiling is the eligible Dollars plus what each other eligible balance is worth before its sell fee.
 *   The amount screen and the review use the same one.
 * - Funding is Dollars first, then the other balances smallest first, ties by id. A balance is sold
 *   whole when it is worth no more than is still to be taken; otherwise the row is the fewest quarks whose
 *   exact value before the fee covers the rest (B3). What the last sale is worth past that share stays in
 *   Dollars (B4).
 * - Eligibility and the server's one-minor-unit minimum are read in the display currency. A sale under
 *   the minimum fails the plan; it is never raised, skipped or tolerated. The send has to reach the flat
 *   fee plus one minor unit (B6), compared without subtracting on the amount's side.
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

    /**
     * The native amount a send of [sendUsdMicros] is signed with. The amount typed ([typedAmountMicros]) only when the
     * send is exactly that amount in quarks, as a Dollars-only withdrawal is. A send net of conversion fees is less than
     * the amount typed, and signing the typed amount beside fewer quarks is what the server refuses as a native amount
     * that doesn't match the quarks.
     */
    fun signedNativeMicros(sendUsdMicros: Long, typedAmountMicros: Long, usdRate: Rational): Long =
        if (sendUsdMicros == usdMicros(typedAmountMicros, usdRate)) typedAmountMicros else displayMicros(sendUsdMicros, usdRate)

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

    /** Dollars plus every other eligible balance at its value before the sell fee. */
    fun ceilingUsdMicros(holdings: List<WithdrawalHolding>, minorDigits: Int, usdRate: Rational): Long =
        eligible(holdings, minorDigits, usdRate).sumOf { it.balanceUsdMicros }

    /** The ceiling in whole minor units, rounded down: what the keypad can reach. */
    fun hintMinorUnits(ceilingUsdMicros: Long, minorDigits: Int, usdRate: Rational): Long {
        val unit = BigInteger.valueOf(WithdrawalPlanner.minorUnitMicros(minorDigits)) * usdRate.denominator
        return (BigInteger.valueOf(ceilingUsdMicros) * usdRate.numerator).divide(unit).toLongChecked()
    }

    fun plan(
        amountMicros: Long,
        minorDigits: Int,
        flatFeeMicros: Long,
        flatFeeUsdMicros: Long,
        holdings: List<WithdrawalHolding>,
        usdRate: Rational,
    ): ExecutableWithdrawalPlan {
        val live = eligible(holdings, minorDigits, usdRate)
        val ceiling = live.sumOf { it.balanceUsdMicros }
        val unit = WithdrawalPlanner.minorUnitMicros(minorDigits)
        val minimum = WithdrawalPlanner.minimumMicros(flatFeeMicros, minorDigits)
        val amount = usdMicros(amountMicros, usdRate)
        val entryCeiling = largestAmountMicros(ceiling, usdRate)
        val moneyState = when {
            ceiling <= 0L -> WithdrawalMoneyState.Zero
            ceiling - feesOf(ceiling, live) <= flatFeeUsdMicros -> WithdrawalMoneyState.AtOrBelowFee
            else -> WithdrawalMoneyState.Spendable
        }
        val raw = WithdrawalPlan(
            amountMicros = amountMicros,
            ceilingMicros = entryCeiling,
            moneyState = moneyState,
            minMicros = minimum,
            status = if (amount > ceiling) WithdrawalStatus.OverCeiling else WithdrawalStatus.Ok,
        )
        val excluded = (holdings - live.toSet()).map { it.id }.sorted()
        if (raw.status == WithdrawalStatus.OverCeiling) {
            return ExecutableWithdrawalPlan(raw, ExecutableStatus.OverCeiling, excluded, failure = null)
        }

        val sized = size(amount, live, usdRate)
        val fees = sized.legs.sumOf { it.quarks!!.feeUsdMicros }
        if (isBelowMinimum(amountMicros, amount, fees, flatFeeUsdMicros, unit, usdRate)) {
            return ExecutableWithdrawalPlan(raw.copy(status = WithdrawalStatus.BelowMinimum), ExecutableStatus.BelowMinimum, excluded, failure = null)
        }

        val legs = sized.legs
        val short = legs.firstOrNull { it.conversion && !isSellable(it.quarks!!.soldUsdMicros, minorDigits, usdRate) }
        val gross = legs.sumOf { it.quarks!!.soldUsdMicros }
        val send = amount - fees
        return ExecutableWithdrawalPlan(
            plan = raw.copy(
                legs = legs,
                grossMicros = displayMicros(gross, usdRate),
                conversionFeeMicros = displayMicros(fees, usdRate),
                sendMicros = displayMicros(send, usdRate),
                receiveMicros = displayMicros(send - flatFeeUsdMicros, usdRate),
                signed = WithdrawalSignedFigures(
                    grossUsdMicros = gross,
                    conversionFeeUsdMicros = fees,
                    surplusUsdMicros = sized.surplusUsdMicros,
                    sendUsdMicros = send,
                    flatFeeUsdMicros = flatFeeUsdMicros,
                ),
            ),
            status = if (short == null) ExecutableStatus.Ok else ExecutableStatus.PreflightFailed,
            excludedSources = excluded,
            failure = short?.let { PreflightFailure.LegBelowMinimum(it.source, it.soldMicros, unit) },
        )
    }

    /**
     * The smallest whole-minor-unit amount, up to the ceiling, whose send reaches the minimum: where the
     * amount screen's "Minimum withdrawal" reads. Null when no amount does. The send never falls as the amount
     * rises, so the first one that reaches it is found by halving.
     */
    fun minAmountMicros(
        minorDigits: Int,
        flatFeeMicros: Long,
        flatFeeUsdMicros: Long,
        holdings: List<WithdrawalHolding>,
        usdRate: Rational,
    ): Long? {
        val live = eligible(holdings, minorDigits, usdRate)
        val unit = WithdrawalPlanner.minorUnitMicros(minorDigits)
        val minimum = WithdrawalPlanner.minimumMicros(flatFeeMicros, minorDigits)
        var low = maxOf(1L, (minimum + unit - 1) / unit)
        var high = hintMinorUnits(live.sumOf { it.balanceUsdMicros }, minorDigits, usdRate)
        fun reaches(units: Long): Boolean {
            val micros = Math.multiplyExact(units, unit)
            val quarks = usdMicros(micros, usdRate)
            return !isBelowMinimum(micros, quarks, feesOf(quarks, live), flatFeeUsdMicros, unit, usdRate)
        }
        if (low > high || !reaches(high)) return null
        while (low < high) {
            val mid = low + (high - low) / 2
            if (reaches(mid)) high = mid else low = mid + 1
        }
        return low * unit
    }

    /**
     * Whether a send of [amountUsdMicros] less [feesUsdMicros] falls short of the flat fee plus one minor unit
     * (B6). A send that doesn't pass the flat fee is short outright. The rest is compared in exact fractions with
     * the fees added to the far side, so nothing is subtracted from the amount: `amount − fees·fx < (flat)·fx + unit`
     * becomes `amount·d < (flat + fees)·n + unit·d` at the rate `n/d`.
     */
    internal fun isBelowMinimum(
        amountMicros: Long,
        amountUsdMicros: Long,
        feesUsdMicros: Long,
        flatFeeUsdMicros: Long,
        unitMicros: Long,
        usdRate: Rational,
    ): Boolean {
        if (amountUsdMicros - feesUsdMicros <= flatFeeUsdMicros) return true
        val far = (BigInteger.valueOf(flatFeeUsdMicros) + BigInteger.valueOf(feesUsdMicros)) * usdRate.numerator +
            BigInteger.valueOf(unitMicros) * usdRate.denominator
        return BigInteger.valueOf(amountMicros) * usdRate.denominator < far
    }

    private class Sized(val legs: List<WithdrawalLeg>, val surplusUsdMicros: Long)

    private fun feesOf(amountUsdMicros: Long, live: List<WithdrawalHolding>): Long =
        size(amountUsdMicros, live, null).legs.sumOf { it.quarks!!.feeUsdMicros }

    /**
     * The rows that take [amountUsdMicros]: Dollars first, then each balance smallest first. A balance worth no
     * more than what is left is sold whole; otherwise the row is the fewest quarks whose value before the fee
     * covers what is left, and what that sale is worth past the share is the surplus. [usdRate] is null where
     * only the quarks are wanted and no figure is shown.
     */
    private fun size(amountUsdMicros: Long, live: List<WithdrawalHolding>, usdRate: Rational?): Sized {
        var left = amountUsdMicros
        val legs = ArrayList<WithdrawalLeg>()
        for (holding in live) {
            if (left <= 0L) break
            val pricing = holding.pricing
            val quarks = when {
                pricing == null -> minOf(holding.quarks, left)
                holding.balanceUsdMicros <= left -> holding.quarks
                else -> checkNotNull(WithdrawalSellSizing.smallestQuantityBeforeFee(left, pricing, holding.quarks)) {
                    "${holding.id} is worth ${holding.balanceUsdMicros} and covers $left, yet no quantity does"
                }
            }
            val leg = leg(holding, quarks, left, usdRate)
            legs += leg
            left -= leg.quarks!!.soldUsdMicros
        }
        check(left <= 0L) { "a withdrawal under its ceiling is $left short" }
        return Sized(legs, -left)
    }

    private fun leg(holding: WithdrawalHolding, quarks: Long, left: Long, usdRate: Rational?): WithdrawalLeg {
        val pricing = holding.pricing
        val sold = if (pricing == null) quarks else checkNotNull(pricing.soldUsdMicros(quarks))
        val amounts = WithdrawalLegQuarks(
            tokenQuarks = quarks.takeIf { pricing != null },
            heldTokenQuarks = holding.quarks.takeIf { pricing != null },
            balanceUsdMicros = holding.balanceUsdMicros,
            soldUsdMicros = sold,
            deliveredUsdMicros = if (pricing == null) quarks else checkNotNull(pricing.netUsdMicros(quarks)),
            takenUsdMicros = minOf(sold, left),
            oneQuarkLessWorthUsdMicros = if (pricing != null && quarks < holding.quarks) pricing.floorUsdMicros(quarks - 1) else null,
        )
        fun shown(usdMicros: Long): Long = if (usdRate == null) 0L else displayMicros(usdMicros, usdRate)
        return WithdrawalLeg(
            source = holding.id,
            conversion = pricing != null,
            soldMicros = shown(amounts.soldUsdMicros),
            feeMicros = shown(amounts.feeUsdMicros),
            deliveredMicros = shown(amounts.deliveredUsdMicros),
            sellFeeBps = pricing?.feeBps ?: 0,
            balanceMicros = shown(amounts.balanceUsdMicros),
            partial = quarks < holding.quarks,
            quarks = amounts,
            takenMicros = shown(amounts.takenUsdMicros),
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
