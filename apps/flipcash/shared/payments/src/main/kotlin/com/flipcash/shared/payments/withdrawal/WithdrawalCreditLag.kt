package com.flipcash.shared.payments.withdrawal

/**
 * What the credit-lag hold remembers about one finalized sale: when its sale was first read back FINALIZED, the
 * Dollars the swipe that sold it was planned over, and the net the sale was priced at. Every figure is nullable
 * because a record written by an installed build, or a corrupt one, may lack it; a missing figure makes the expected
 * Dollars unknown rather than zero. [proven] sales take no further part. A [void] sale was sent past, or was read
 * from an installed build, so its Dollars can't be summed and it holds by time alone.
 *
 * Times are milliseconds of the device's wall clock, figures are USDF quarks.
 */
data class WithdrawalLagSale(
    val id: String,
    val finalizedAtMs: Long?,
    val dollarsBefore: Long?,
    val expectedDelivered: Long?,
    val proven: Boolean = false,
    val void: Boolean = false,
)

/**
 * The credit-lag hold of `withdraw-v2-balance-wait.json` (`hold_rule`): whether a swipe that would sell is refused
 * because an earlier finalized sale's Dollars may not show in the balance yet. Pure; the vectors read it directly.
 * No sale holds a swipe past its own [WINDOW_MS], and one stays counted for [COUNTED_FOR_MS].
 */
internal object WithdrawalCreditLag {
    const val WINDOW_MS: Long = 60_000
    const val COUNTED_FOR_MS: Long = 120_000

    /** The answer of one evaluation. [next] is the records afterwards: proven sales and deleted ones are gone. */
    data class Reading(
        val hold: Boolean,
        val counted: List<String>,
        val windowOpen: List<String>,
        val ages: Map<String, Long?>,
        val expectedDollars: Long?,
        val provenNow: Boolean,
        val deleted: List<String>,
        val next: List<WithdrawalLagSale>,
    )

    /** What a send does to the records: [counted] sales are marked proven when the funded Dollars met [expectedDollars], else void. */
    data class SendReading(
        val counted: List<String>,
        val expectedDollars: Long?,
        val proven: Boolean,
        val next: List<WithdrawalLagSale>,
    )

    /** The hold on a swipe that would sell, over a successful balances read of [dollars]. */
    fun evaluate(nowMs: Long, dollars: Long, sales: List<WithdrawalLagSale>): Reading {
        val ages = sales.map { age(nowMs, it) }
        val counted = counted(sales, ages)
        val expected = expectedDollars(sales, counted)
        val provenNow = counted.any { it } && expected != null && dollars >= expected
        val proven = sales.indices.map { sales[it].proven || (provenNow && counted[it]) }
        val windowOpen = sales.indices.filter { i ->
            counted[i] && ages[i]?.let { it >= -WINDOW_MS && it < WINDOW_MS } == true
        }
        val deleted = sales.indices.filter { i ->
            !proven[i] && !counted[i] &&
                (sales[i].void || ages[i] == null || ages[i]!! >= COUNTED_FOR_MS)
        }
        val kept = sales.indices.filter { it !in deleted && !proven[it] }.map { sales[it] }
        return Reading(
            hold = windowOpen.any { !proven[it] },
            counted = sales.indices.filter { counted[it] }.map { sales[it].id },
            windowOpen = windowOpen.map { sales[it].id },
            ages = sales.indices.associate { sales[it].id to ages[it] },
            expectedDollars = expected,
            provenNow = provenNow,
            deleted = deleted.map { sales[it].id },
            next = kept,
        )
    }

    /** What a send submitted at [nowMs] on a read of [fundedDollars] does to [sales]. */
    fun atSend(nowMs: Long, fundedDollars: Long, sales: List<WithdrawalLagSale>): SendReading {
        val counted = counted(sales, sales.map { age(nowMs, it) })
        val expected = expectedDollars(sales, counted)
        val proven = counted.any { it } && expected != null && fundedDollars >= expected
        val next = sales.indices.mapNotNull { i ->
            val sale = sales[i]
            when {
                sale.proven -> null
                counted[i] -> if (proven) null else sale.copy(void = true)
                else -> null
            }
        }
        return SendReading(
            counted = sales.indices.filter { counted[it] }.map { sales[it].id },
            expectedDollars = expected,
            proven = proven,
            next = next,
        )
    }

    /** A result's held row from build 4c41cbe06e: one void sale, finalized when the result was written. */
    fun fromHeldRow(id: String, releasedAtMillis: Long): WithdrawalLagSale =
        WithdrawalLagSale(id, finalizedAtMs = releasedAtMillis, dollarsBefore = null, expectedDelivered = null, void = true)

    /** A kept attempt from build 4c41cbe06e: its sales read together as one void sale, finalized when the swipe started. */
    fun fromKeptAttempt(id: String, startedAtMillis: Long?): WithdrawalLagSale =
        WithdrawalLagSale(id, finalizedAtMs = startedAtMillis, dollarsBefore = null, expectedDelivered = null, void = true)

    private fun age(nowMs: Long, sale: WithdrawalLagSale): Long? {
        val finalized = sale.finalizedAtMs ?: return null
        return try {
            Math.subtractExact(nowMs, finalized)
        } catch (_: ArithmeticException) {
            null
        }
    }

    /** Step 2: the sales counted, from the last made to the first. */
    private fun counted(sales: List<WithdrawalLagSale>, ages: List<Long?>): BooleanArray {
        val counted = BooleanArray(sales.size)
        for (i in sales.indices.reversed()) {
            val sale = sales[i]
            if (sale.proven) continue
            val age = ages[i]
            if (age != null && age >= -WINDOW_MS && age < COUNTED_FOR_MS) {
                counted[i] = true
            } else if (!sale.void) {
                counted[i] = ((i + 1) until sales.size).any { j ->
                    counted[j] && !sales[j].void && gap(sales[j], sale)?.let { it >= -WINDOW_MS && it < COUNTED_FOR_MS } == true
                }
            }
        }
        return counted
    }

    private fun gap(later: WithdrawalLagSale, sale: WithdrawalLagSale): Long? {
        val a = later.finalizedAtMs ?: return null
        val b = sale.finalizedAtMs ?: return null
        return try {
            Math.subtractExact(a, b)
        } catch (_: ArithmeticException) {
            null
        }
    }

    /** Step 3: the Dollars the counted sales should have brought in, or null when that can't be known. */
    private fun expectedDollars(sales: List<WithdrawalLagSale>, counted: BooleanArray): Long? {
        var base = 0L
        var total = 0L
        var first = true
        for (i in sales.indices) {
            if (!counted[i]) continue
            val sale = sales[i]
            if (sale.void) return null
            val before = sale.dollarsBefore?.takeIf { it >= 0 } ?: return null
            val delivered = sale.expectedDelivered?.takeIf { it >= 0 } ?: return null
            try {
                if (first || before >= Math.addExact(base, total)) {
                    base = before
                    total = delivered
                } else {
                    base = maxOf(base, before)
                    total = Math.addExact(total, delivered)
                }
                Math.addExact(base, total)
            } catch (_: ArithmeticException) {
                return null
            }
            first = false
        }
        return if (first) null else base + total
    }
}
