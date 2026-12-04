package com.flipcash.app.tokens

import java.math.BigInteger

/**
 * How much USDC a payer who can't cover a collection payment is asked to deposit, and the figures the
 * Select Payment Method sheet and the Deposit USDC card draw for it.
 *
 * Pure and platform-free, so parity can compare it with iOS's `suggestUsdcDeposit` line for line.
 * Pinned by `test-vectors/deposit_suggestion.json` (`DepositSuggestionVectorsTest`). Request-currency
 * values are fiat micros; [usdcMicros] is USDC's own base unit (6 digits, always a whole cent).
 * Nothing goes through `Double` except [Rational.fromDouble], which reads the rates proto's value.
 */
data class UsdcDepositSuggestion(
    /** The face value of every non-dust balance, floored to the request currency's minor unit. */
    val haveMinor: Long,
    /** The request amount less [haveMinor], at least zero, in minor units. */
    val addMinor: Long,
    /** What the plan loses to sell fees on top of [addMinor], in minor units. */
    val conversionFeesMinor: Long,
    /**
     * The allowance for community-currency price moves, in request-currency micros: a whole number
     * of minor units, zero when the plan sells no community currency.
     */
    val priceBufferMicros: Long,
    /** The USDC to deposit, in USDC micros: a whole number of cents. */
    val usdcMicros: Long,
    /** Whether the plan, before the deposit, sells any currency other than Dollars. */
    val sellsCommunityCurrency: Boolean,
    /** Whether the exchange-rate buffer was added, as for every request not in USD. */
    val fxBufferApplied: Boolean,
) {
    /** Whether the card asks for exactly what the request needs rather than a buffered suggestion. */
    val isExact: Boolean get() = !fxBufferApplied && priceBufferMicros == 0L

    companion object {
        /** The added share of a non-USD deposit that covers exchange-rate moves (Q1), in basis points. */
        const val FX_BUFFER_BPS = 10L

        /** The share of the community currencies sold that covers price moves (Q2), in basis points. */
        const val PRICE_BUFFER_BPS = 100L
    }
}

/** Input [suggestUsdcDeposit] refuses. */
sealed class UsdcDepositSuggestionException(message: String) : IllegalArgumentException(message) {
    class UnpayableAmount(val amountMicros: Long) :
        UsdcDepositSuggestionException("amount $amountMicros is not a whole number of minor units")

    class InvalidRate(val rate: String) :
        UsdcDepositSuggestionException("rate $rate is not a positive rate of at most 24 digits")
}

/** The USDC base unit of one cent: USDC carries 6 digits and a deposit is a whole number of cents. */
private const val USDC_CENT_MICROS = 10_000L

private val BPS_WHOLE = BigInteger.valueOf(10_000)

/**
 * The USDC deposit that lets [balances] pay a collection of [amountMicros], or null when the balances
 * already cover it.
 *
 * Runs the collection planner with no minimum top-up. The suggestion is the shortfall ceiled to the
 * minor unit, plus 1% of what the plan sells of community currencies before any deposit, ceiled to
 * the minor unit. A request in USD deposits that amount as USDC; any other currency divides it by
 * [usdRate] (request-currency units per 1 USD), adds 0.1%, and ceils to the cent.
 *
 * Rounding boundary: every buffer and the USDC amount ceil on exact integers, so an amount that lands
 * on a whole cent stays there; the planner's own half-up rounding is unchanged.
 *
 * @param isUsd whether the request is in USD, which takes no rate conversion and no fx buffer.
 */
fun suggestUsdcDeposit(
    amountMicros: Long,
    minorDigits: Int,
    isUsd: Boolean,
    usdRate: Rational,
    selected: String?,
    lastPaid: String?,
    dollarsId: String,
    balances: List<FundingBalance>,
): UsdcDepositSuggestion? {
    val plan = planCollectionFunding(
        amountMicros = amountMicros,
        minorDigits = minorDigits,
        minTopUpMicros = 0,
        dollarsId = dollarsId,
        selected = selected,
        lastPaid = lastPaid,
        balances = balances,
    )
    if (plan.shortfallMicros <= 0) return null

    val unit = minorUnitMicros(minorDigits)
    if (amountMicros % unit != 0L) throw UsdcDepositSuggestionException.UnpayableAmount(amountMicros)
    if (usdRate.numerator.signum() <= 0) throw UsdcDepositSuggestionException.InvalidRate(usdRate.toString())
    if (isUsd && usdRate.numerator != usdRate.denominator) {
        throw UsdcDepositSuggestionException.InvalidRate(usdRate.toString())
    }

    val live = balances.filterNot { isDust(it.fiatMicros, unit) }
    val haveMinor = live.sumOf { it.fiatMicros } / unit
    val topUpMinor = ceilDiv(plan.shortfallMicros, unit)
    val addMinor = maxOf(amountMicros / unit - haveMinor, 0L)

    // The price buffer's base is the sale before the deposit lands: after it, the plan sells less.
    val community = fundingLegs(amountMicros, live, plan.payingCurrency, dollarsId)
        .filter { it.source != dollarsId }
    val priceBase = community.sumOf { it.soldMicros }
    val bigUnit = BigInteger.valueOf(unit)
    val priceBuffer = ceilDiv(
        BigInteger.valueOf(priceBase) * BigInteger.valueOf(UsdcDepositSuggestion.PRICE_BUFFER_BPS),
        BPS_WHOLE * bigUnit,
    ) * bigUnit
    val local = BigInteger.valueOf(topUpMinor) * bigUnit + priceBuffer

    val usdcCent = BigInteger.valueOf(USDC_CENT_MICROS)
    val usdc = if (isUsd) {
        ceilDiv(local, usdcCent) * usdcCent
    } else {
        ceilDiv(
            local * usdRate.denominator * (BPS_WHOLE + BigInteger.valueOf(UsdcDepositSuggestion.FX_BUFFER_BPS)),
            usdRate.numerator * BPS_WHOLE * usdcCent,
        ) * usdcCent
    }

    return UsdcDepositSuggestion(
        haveMinor = haveMinor,
        addMinor = addMinor,
        conversionFeesMinor = topUpMinor - addMinor,
        priceBufferMicros = priceBuffer.longValueExact(),
        usdcMicros = usdc.longValueExact(),
        sellsCommunityCurrency = community.isNotEmpty(),
        fxBufferApplied = !isUsd,
    )
}

/**
 * [usdcMicros] restated in the request currency at [usdRate], rounded half-up to the micro: what a
 * landed deposit adds to Dollars when the planner runs again.
 */
fun landedMicros(usdcMicros: Long, usdRate: Rational): Long {
    val scaled = BigInteger.valueOf(usdcMicros) * usdRate.numerator
    val (quotient, remainder) = scaled.divideAndRemainder(usdRate.denominator)
    val up = remainder.shiftLeft(1) >= usdRate.denominator
    return (if (up) quotient + BigInteger.ONE else quotient).longValueExact()
}

/**
 * [usdcMicros] restated in the request currency at [usdRate], rounded half-even to the minor unit:
 * the amount the "You deposited" bill draws.
 */
fun depositedMinor(usdcMicros: Long, usdRate: Rational, minorDigits: Int): Long {
    val unit = BigInteger.valueOf(minorUnitMicros(minorDigits))
    val numerator = BigInteger.valueOf(usdcMicros) * usdRate.numerator
    val denominator = usdRate.denominator * unit
    val (quotient, remainder) = numerator.divideAndRemainder(denominator)
    val twice = remainder.shiftLeft(1)
    val roundsUp = twice > denominator || (twice == denominator && quotient.testBit(0))
    return (if (roundsUp) quotient + BigInteger.ONE else quotient).longValueExact()
}

/**
 * A positive decimal as an exact, reduced fraction.
 *
 * iOS builds this from `Decimal(Double)`'s description. Android has no such conversion, so
 * [fromDouble] reads the shortest decimal string that round-trips the `Double`: the two agree for a
 * rate whose decimal form is short (1.3712 is 13712/10000 reduced), and may differ by a cent on a
 * long one.
 */
class Rational private constructor(val numerator: BigInteger, val denominator: BigInteger) {

    override fun equals(other: Any?): Boolean =
        other is Rational && numerator == other.numerator && denominator == other.denominator

    override fun hashCode(): Int = 31 * numerator.hashCode() + denominator.hashCode()

    override fun toString(): String = "$numerator/$denominator"

    companion object {
        /** Digits a rate may carry in all, so the suggestion's products stay small. */
        const val MAX_DIGITS = 24

        /**
         * The fraction for the plain decimal [text] ("1.3712", "1450.25"), or null when it isn't
         * positive, isn't plain digits with at most one ".", or carries more than [MAX_DIGITS] digits.
         */
        fun parse(text: String): Rational? {
            val parts = text.split('.')
            if (parts.size > 2) return null
            val whole = parts[0]
            val fraction = parts.getOrElse(1) { "" }
            val digits = whole + fraction
            if (digits.isEmpty() || digits.length > MAX_DIGITS) return null
            if (!digits.all { it in '0'..'9' }) return null
            val numerator = BigInteger(digits)
            if (numerator.signum() <= 0) return null
            val denominator = BigInteger.TEN.pow(fraction.length)
            val divisor = numerator.gcd(denominator)
            return Rational(numerator / divisor, denominator / divisor)
        }

        /**
         * The fraction [toString] wrote ("13712/10000" reduced to "857/625"), or a plain decimal as
         * [parse] reads it. Null when either part isn't a positive whole number of at most
         * [MAX_DIGITS] + 1 digits, which a reduced decimal never exceeds.
         */
        fun parseFraction(text: String): Rational? {
            val parts = text.split('/')
            if (parts.size == 1) return parse(text)
            if (parts.size != 2) return null
            if (parts.any { it.isEmpty() || it.length > MAX_DIGITS + 1 || !it.all { c -> c in '0'..'9' } }) return null
            val numerator = BigInteger(parts[0])
            val denominator = BigInteger(parts[1])
            if (numerator.signum() <= 0 || denominator.signum() <= 0) return null
            val divisor = numerator.gcd(denominator)
            return Rational(numerator / divisor, denominator / divisor)
        }

        /**
         * The fraction for [value], read from its shortest round-trip decimal string, or null when
         * it isn't finite and positive or carries more than [MAX_DIGITS] digits.
         */
        fun fromDouble(value: Double): Rational? {
            if (!value.isFinite() || value <= 0.0) return null
            val plain = java.math.BigDecimal(value.toString()).stripTrailingZeros().toPlainString()
            return parse(plain)
        }
    }
}

/** `⌈numerator / denominator⌉` for a non-negative numerator and positive denominator. */
private fun ceilDiv(numerator: BigInteger, denominator: BigInteger): BigInteger =
    (numerator + denominator - BigInteger.ONE) / denominator
