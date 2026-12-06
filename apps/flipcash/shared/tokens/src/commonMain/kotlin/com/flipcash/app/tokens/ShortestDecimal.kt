package com.flipcash.app.tokens

import java.math.BigDecimal
import java.math.BigInteger
import java.math.MathContext
import java.math.RoundingMode

/**
 * The shortest decimal that reads back as the positive finite double with these [bits]; among the
 * decimals of that length, the one closest to the double. Null for zero, a negative, an infinity or
 * a NaN.
 *
 * Worked out exactly on the double's bits, so it never asks the platform to print a `Double`:
 * `Double.toString` differs between JDK and ART releases (2e23 is "2.0E23" on one and
 * "1.9999999999999998E23" on another), and the rate a payer's deposit is sized from must be the same
 * number on every device and on iOS.
 *
 * A decimal reads back as the double when it lies inside the span of values that round to it: half
 * the gap to each neighbour, the lower gap being half as wide at a power of two. A decimal exactly on
 * an edge counts only when the double's mantissa is even, because parsing ties to even.
 */
internal fun shortestDecimal(bits: Long): BigDecimal? {
    val exponentField = ((bits ushr 52) and 0x7FF).toInt()
    if (bits < 0 || exponentField == 0x7FF) return null
    val fraction = bits and ((1L shl 52) - 1)
    if (exponentField == 0 && fraction == 0L) return null

    val mantissa = if (exponentField == 0) fraction else fraction or (1L shl 52)
    val exponent = if (exponentField == 0) -1074 else exponentField - 1075

    val value = BigDecimal(BigInteger.valueOf(mantissa)).multiply(powerOfTwo(exponent))
    val upperHalfGap = powerOfTwo(exponent - 1)
    val lowerHalfGap = if (fraction == 0L && exponentField > 1) powerOfTwo(exponent - 2) else upperHalfGap
    val low = value.subtract(lowerHalfGap)
    val high = value.add(upperHalfGap)
    val edgesCount = mantissa % 2 == 0L

    fun readsBack(candidate: BigDecimal): Boolean =
        if (edgesCount) candidate >= low && candidate <= high else candidate > low && candidate < high

    for (digits in 1..MAX_SIGNIFICANT_DIGITS) {
        val down = value.round(MathContext(digits, RoundingMode.FLOOR))
        val up = value.round(MathContext(digits, RoundingMode.CEILING))
        val downReads = readsBack(down)
        val upReads = readsBack(up)
        when {
            downReads && upReads -> {
                val toDown = value.subtract(down)
                val toUp = up.subtract(value)
                val closer = toDown.compareTo(toUp)
                return when {
                    closer < 0 -> down
                    closer > 0 -> up
                    down.unscaledValue().testBit(0) -> up
                    else -> down
                }
            }
            downReads -> return down
            upReads -> return up
        }
    }
    // A double is always the nearest 17-digit decimal to itself, so the loop returns by now.
    return value.round(MathContext(MAX_SIGNIFICANT_DIGITS, RoundingMode.HALF_EVEN))
}

/** Digits that tell any two doubles apart. */
private const val MAX_SIGNIFICANT_DIGITS = 17

/** `2^power`, exact: a negative power is `5^-power / 10^-power`. */
private fun powerOfTwo(power: Int): BigDecimal =
    if (power >= 0) {
        BigDecimal(BigInteger.ONE.shiftLeft(power))
    } else {
        BigDecimal(BigInteger.valueOf(5).pow(-power), -power)
    }
