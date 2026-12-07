package com.flipcash.app.tokens

import java.math.BigInteger

/**
 * How much USDC a payer who can't cover a collection payment is asked to deposit, and the figures the
 * Select Payment Method sheet and the Deposit USDC card draw for it.
 *
 * Pure and platform-free, so parity can compare it with iOS's `suggestUsdcDeposit` line for line.
 * Pinned by `test-vectors/deposit_suggestion.json` (`DepositSuggestionVectorsTest`). Request-currency
 * values are fiat micros; [usdcMicros] is USDC's own base unit (6 digits, always a whole cent).
 * Nothing goes through `Double` except [Rational.fromBits], which reads the rates proto's value.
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

/** What [suggestUsdcDeposit] found. */
sealed interface UsdcDepositQuote {
    /** The balances already cover the amount: nothing to deposit. */
    data object Covered : UsdcDepositQuote

    /** The balances fall short, and [suggestion] is the deposit that closes the gap. */
    data class Suggested(val suggestion: UsdcDepositSuggestion) : UsdcDepositQuote

    /** No suggestion can be made, for [reason]. Not the same as [Covered]: the payer is still short. */
    data class Unavailable(val reason: UsdcDepositUnavailable) : UsdcDepositQuote
}

/** Why [UsdcDepositQuote.Unavailable]; the names are the fixture's `unavailable_reason` values. */
enum class UsdcDepositUnavailable(val wireName: String) {
    /** The rate is missing, not finite, or not above zero. */
    Rate("rate"),

    /** The amount is negative, or is not a whole number of minor units. */
    Amount("amount"),

    /** An input or result is past signed 64 bits, or a product past signed 128 bits. */
    Range("range"),
}

/** The USDC base unit of one cent: USDC carries 6 digits and a deposit is a whole number of cents. */
private const val USDC_CENT_MICROS = 10_000L

private val BPS_WHOLE = BigInteger.valueOf(10_000)

/** Thrown inside [suggestUsdcDeposit] when a checked product or result leaves its range. */
private object RangeExceeded : RuntimeException() {
    private fun readResolve(): Any = RangeExceeded
    override fun fillInStackTrace(): Throwable = this
}

private const val SIGNED_64_BITS = 63
private const val SIGNED_128_BITS = 127

/** This value, which has to fit a signed 128-bit integer. */
private fun BigInteger.within128(): BigInteger = if (bitLength() <= SIGNED_128_BITS) this else throw RangeExceeded

/** This value as a `Long`, which has to fit a signed 64-bit integer. */
private fun BigInteger.within64(): Long = if (bitLength() <= SIGNED_64_BITS) toLong() else throw RangeExceeded

/** `this × other`, which has to fit a signed 128-bit integer. */
private infix fun BigInteger.times128(other: BigInteger): BigInteger = multiply(other).within128()

/**
 * The USDC deposit that lets [balances] pay a collection of [amountMicros], or [UsdcDepositQuote.Covered]
 * when the balances already cover it, or [UsdcDepositQuote.Unavailable] when no suggestion can be made.
 *
 * Runs the collection planner with no minimum top-up. The suggestion is the shortfall ceiled to the
 * minor unit, plus 1% of what the plan sells of community currencies before any deposit, ceiled to
 * the minor unit. A request in USD deposits that amount as USDC; any other currency divides it by
 * [usdRate] (request-currency units per 1 USD), adds 0.1%, and ceils to the cent.
 *
 * Rounding boundary: every buffer and the USDC amount ceil on exact integers, so an amount that lands
 * on a whole cent stays there; the planner's own half-up rounding is unchanged.
 *
 * Range: inputs and results are signed 64-bit, and every product in the formulas is exact and has to
 * stay inside signed 128 bits. Past either, the quote is unavailable with [UsdcDepositUnavailable.Range]
 * instead of a wrapped or thrown figure.
 *
 * @param usdRate the rate as a fraction, or null when the rate is not finite and above zero.
 * @param isUsd whether the request is in USD, which takes no rate conversion and no fx buffer.
 */
fun suggestUsdcDeposit(
    amountMicros: Long,
    minorDigits: Int,
    isUsd: Boolean,
    usdRate: Rational?,
    selected: String?,
    lastPaid: String?,
    dollarsId: String,
    balances: List<FundingBalance>,
): UsdcDepositQuote {
    if (usdRate == null) return UsdcDepositQuote.Unavailable(UsdcDepositUnavailable.Rate)
    if (isUsd && usdRate.numerator != usdRate.denominator) {
        return UsdcDepositQuote.Unavailable(UsdcDepositUnavailable.Rate)
    }
    if (amountMicros < 0) return UsdcDepositQuote.Unavailable(UsdcDepositUnavailable.Amount)
    if (balances.any { it.fiatMicros < 0 }) return UsdcDepositQuote.Unavailable(UsdcDepositUnavailable.Amount)

    return try {
        quote(amountMicros, minorDigits, isUsd, usdRate, selected, lastPaid, dollarsId, balances)
    } catch (_: RangeExceeded) {
        UsdcDepositQuote.Unavailable(UsdcDepositUnavailable.Range)
    }
}

private fun quote(
    amountMicros: Long,
    minorDigits: Int,
    isUsd: Boolean,
    usdRate: Rational,
    selected: String?,
    lastPaid: String?,
    dollarsId: String,
    balances: List<FundingBalance>,
): UsdcDepositQuote {
    // The planner adds balances in `Long`: refuse a wallet it would wrap on.
    balances.fold(BigInteger.ZERO) { sum, balance -> sum + BigInteger.valueOf(balance.fiatMicros) }.within64()

    val plan = planCollectionFunding(
        amountMicros = amountMicros,
        minorDigits = minorDigits,
        minTopUpMicros = 0,
        dollarsId = dollarsId,
        selected = selected,
        lastPaid = lastPaid,
        balances = balances,
    )
    if (plan.shortfallMicros <= 0) return UsdcDepositQuote.Covered

    val unit = minorUnitMicros(minorDigits)
    if (amountMicros % unit != 0L) return UsdcDepositQuote.Unavailable(UsdcDepositUnavailable.Amount)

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
        BigInteger.valueOf(priceBase) times128 BigInteger.valueOf(UsdcDepositSuggestion.PRICE_BUFFER_BPS),
        BPS_WHOLE times128 bigUnit,
    ) times128 bigUnit
    val local = (BigInteger.valueOf(topUpMinor) times128 bigUnit).add(priceBuffer).within128()

    val usdcCent = BigInteger.valueOf(USDC_CENT_MICROS)
    val usdc = if (isUsd) {
        ceilDiv(local, usdcCent) times128 usdcCent
    } else {
        val fxBuffered = BPS_WHOLE + BigInteger.valueOf(UsdcDepositSuggestion.FX_BUFFER_BPS)
        ceilDiv(
            local times128 usdRate.denominator times128 fxBuffered,
            usdRate.numerator times128 BPS_WHOLE times128 usdcCent,
        ) times128 usdcCent
    }

    return UsdcDepositQuote.Suggested(
        UsdcDepositSuggestion(
            haveMinor = haveMinor,
            addMinor = addMinor,
            conversionFeesMinor = topUpMinor - addMinor,
            priceBufferMicros = priceBuffer.within64(),
            usdcMicros = usdc.within64(),
            sellsCommunityCurrency = community.isNotEmpty(),
            fxBufferApplied = !isUsd,
        ),
    )
}

/**
 * [usdcMicros] restated in the request currency at [usdRate], rounded half-up to the micro: what a
 * landed deposit adds to Dollars when the planner runs again. Null when the restatement is past
 * signed 64 bits, which leaves a suggestion with no bill amount.
 */
fun landedMicros(usdcMicros: Long, usdRate: Rational): Long? {
    val scaled = BigInteger.valueOf(usdcMicros) * usdRate.numerator
    if (scaled.bitLength() > SIGNED_128_BITS) return null
    val (quotient, remainder) = scaled.divideAndRemainder(usdRate.denominator)
    val up = remainder.shiftLeft(1) >= usdRate.denominator
    val rounded = if (up) quotient + BigInteger.ONE else quotient
    return if (rounded.bitLength() <= SIGNED_64_BITS) rounded.toLong() else null
}

/**
 * [usdcMicros] restated in the request currency at [usdRate], rounded half-even to the minor unit:
 * the amount the "You deposited" bill draws. Null when the restatement is past signed 64 bits.
 */
fun depositedMinor(usdcMicros: Long, usdRate: Rational, minorDigits: Int): Long? {
    val unit = BigInteger.valueOf(minorUnitMicros(minorDigits))
    val numerator = BigInteger.valueOf(usdcMicros) * usdRate.numerator
    if (numerator.bitLength() > SIGNED_128_BITS) return null
    val denominator = usdRate.denominator * unit
    val (quotient, remainder) = numerator.divideAndRemainder(denominator)
    val twice = remainder.shiftLeft(1)
    val roundsUp = twice > denominator || (twice == denominator && quotient.testBit(0))
    val rounded = if (roundsUp) quotient + BigInteger.ONE else quotient
    return if (rounded.bitLength() <= SIGNED_64_BITS) rounded.toLong() else null
}

/**
 * [usdMicros] of US dollars in the request currency at [usdRate], floored to the micro: the value a
 * balance is planned at. Flooring never overstates what the payer holds, so a deposit is never sized
 * from a balance the wallet can't spend. Null when the result is past signed 64 bits.
 */
fun fiatMicrosFromUsd(usdMicros: Long, usdRate: Rational): Long? {
    val product = BigInteger.valueOf(usdMicros) * usdRate.numerator
    if (product.bitLength() > SIGNED_128_BITS) return null
    val floored = product.divide(usdRate.denominator)
    return if (floored.bitLength() <= SIGNED_64_BITS) floored.toLong() else null
}

/**
 * A positive decimal as an exact, reduced fraction.
 *
 * The wire carries a rate as a double. [fromBits] reads the shortest decimal that round-trips it and
 * reduces that, so both apps size a deposit from the same fraction; iOS's `Decimal(Double)` is not that
 * decimal and can sit a cent away on a long rate.
 */
class Rational private constructor(val numerator: BigInteger, val denominator: BigInteger) {

    override fun equals(other: Any?): Boolean =
        other is Rational && numerator == other.numerator && denominator == other.denominator

    override fun hashCode(): Int = 31 * numerator.hashCode() + denominator.hashCode()

    override fun toString(): String = "$numerator/$denominator"

    companion object {
        /** Digits a plain decimal rate may carry in all, so a typed or stored rate stays small. */
        const val MAX_DIGITS = 24

        /**
         * Digits either part of a stored fraction may carry: the most a signed 128-bit value has, which
         * is as large as a rate whose suggestion is available can be.
         */
        const val MAX_FRACTION_DIGITS = 39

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
            return reduced(numerator, BigInteger.TEN.pow(fraction.length))
        }

        /**
         * The fraction [toString] wrote ("13712/10000" reduced to "857/625"), or a plain decimal as
         * [parse] reads it. Null when either part isn't a positive whole number of at most
         * [MAX_FRACTION_DIGITS] digits.
         */
        fun parseFraction(text: String): Rational? {
            val parts = text.split('/')
            if (parts.size == 1) return parse(text)
            if (parts.size != 2) return null
            if (parts.any { it.isEmpty() || it.length > MAX_FRACTION_DIGITS || !it.all { c -> c in '0'..'9' } }) return null
            val numerator = BigInteger(parts[0])
            val denominator = BigInteger(parts[1])
            if (numerator.signum() <= 0 || denominator.signum() <= 0) return null
            return reduced(numerator, denominator)
        }

        /**
         * The fraction for the double with these IEEE-754 [bits]: its shortest round-trip decimal, read
         * exactly and reduced to lowest terms. Null when it isn't finite and above zero. Does not call
         * the platform's number printing, whose digits differ between JDK and ART releases.
         *
         * This is the conversion alone and has no size limit; a rate the app uses goes through
         * [fromRate].
         */
        fun fromBits(bits: Long): Rational? {
            val decimal = shortestDecimal(bits)?.stripTrailingZeros() ?: return null
            val unscaled = decimal.unscaledValue()
            val scale = decimal.scale()
            return if (scale >= 0) {
                reduced(unscaled, BigInteger.TEN.pow(scale))
            } else {
                reduced(unscaled * BigInteger.TEN.pow(-scale), BigInteger.ONE)
            }
        }

        /** [fromBits] of [value]'s bits. */
        fun fromDouble(value: Double): Rational? = fromBits(value.toRawBits())

        /**
         * The USD rate for the wire double [value]: [fromDouble], or null when either part of the
         * fraction is past signed 128 bits, which is what iOS's `UsdRate` accepts. A rate that comes out
         * always fits a route's [MAX_FRACTION_DIGITS] digits, so it survives the trip to the deposit
         * screen and back.
         */
        fun fromRate(value: Double): Rational? {
            // A decimal exponent past the limit can't fit 128 bits: don't build 10^308 to find that out.
            val scale = (shortestDecimal(value.toRawBits()) ?: return null).stripTrailingZeros().scale()
            if (scale > MAX_FRACTION_DIGITS || -scale > MAX_FRACTION_DIGITS) return null
            return fromDouble(value)?.takeIf {
                it.numerator.bitLength() <= SIGNED_128_BITS && it.denominator.bitLength() <= SIGNED_128_BITS
            }
        }

        private fun reduced(numerator: BigInteger, denominator: BigInteger): Rational {
            val divisor = numerator.gcd(denominator)
            return Rational(numerator / divisor, denominator / divisor)
        }
    }
}

/** `⌈numerator / denominator⌉` for a non-negative numerator and positive denominator. */
private fun ceilDiv(numerator: BigInteger, denominator: BigInteger): BigInteger =
    (numerator + denominator - BigInteger.ONE) / denominator
