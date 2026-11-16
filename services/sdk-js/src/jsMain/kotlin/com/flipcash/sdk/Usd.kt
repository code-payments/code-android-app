package com.flipcash.sdk

/**
 * A US dollar amount, held as whole cents so it is never compared as a float. Build one with [usd].
 * `${amount}` reads `$25.00`; `JSON.stringify` writes `"25.00"`.
 */
@JsExport
class Usd internal constructor(internal val cents: Long) {

    /** True when [other] is a [Usd] of the same number of cents. */
    override fun equals(other: Any?): Boolean = other is Usd && other.cents == cents

    override fun hashCode(): Int = cents.hashCode()

    /** This amount [count] times; [count] must be a whole number, 0 or more. */
    fun times(count: Double): Usd {
        require(count >= 0 && count % 1.0 == 0.0 && count <= MAX_COUNT) { "times() takes a whole number from 0 to $MAX_COUNT, got $count" }
        return Usd(Checked.multiplyExact(cents, count.toLong()))
    }

    fun plus(other: Usd): Usd = Usd(Checked.addExact(cents, other.cents))

    /** -1, 0 or 1 as this amount is less than, equal to or greater than [other]. */
    fun compareTo(other: Usd): Int = cents.compareTo(other.cents)

    override fun toString(): String = "$" + decimal()

    fun toJSON(): String = decimal()

    internal fun decimal(): String = "${cents / 100}.${(cents % 100).toString().padStart(2, '0')}"

    private companion object {
        const val MAX_COUNT = 1_000_000.0
    }
}

/**
 * A [Usd] from `"25.00"`, `"25"`, `"0.5"` or a number with at most two decimal places. Throws on
 * anything else, including negatives, so a malformed amount never reaches a payment.
 */
@JsExport
fun usd(value: dynamic): Usd {
    val text: String = when (jsTypeOf(value)) {
        "string" -> value.unsafeCast<String>().trim()
        "number" -> {
            val number = value.unsafeCast<Double>()
            require(number.isFinite()) { "usd() takes a finite amount" }
            val cents = kotlin.math.round(number * 100)
            require(kotlin.math.abs(cents - number * 100) < 1e-6) { "usd() takes at most two decimal places, got $number" }
            return fromCents(cents.toLong())
        }
        else -> throw IllegalArgumentException("usd() takes a string like \"25.00\" or a number")
    }
    val match = AMOUNT.matchEntire(text) ?: throw IllegalArgumentException("usd() takes an amount like \"25.00\", got \"$text\"")
    val dollars = match.groupValues[1].toLong()
    val fraction = match.groupValues[2].padEnd(2, '0')
    return fromCents(Checked.addExact(Checked.multiplyExact(dollars, 100L), fraction.toLong()))
}

private val AMOUNT = Regex("""(\d{1,12})(?:\.(\d{1,2}))?""")

private fun fromCents(cents: Long): Usd {
    require(cents >= 0) { "usd() takes an amount of 0 or more" }
    return Usd(cents)
}

/** Kotlin/JS has no java.lang.Math; overflow checks for the two operations [Usd] needs. */
private object Checked {
    fun multiplyExact(a: Long, b: Long): Long {
        val result = a * b
        require(a == 0L || (result / a == b && result >= 0)) { "amount is too large" }
        return result
    }

    fun addExact(a: Long, b: Long): Long {
        val result = a + b
        require(result >= a) { "amount is too large" }
        return result
    }
}
