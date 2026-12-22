package com.getcode.opencode.model.financial

import com.getcode.solana.keys.Mint
import kotlin.random.Random
import kotlin.random.nextInt
import kotlin.random.nextLong
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * Adding and subtracting token amounts, checked over generated inputs.
 *
 * The seed is fixed, so a failure reproduces.
 */
class LocalFiatPropertyTest {

    private val random = Random(SEED)

    @Test
    fun adding_then_subtracting_gives_back_both_amounts() = repeat(CASES) {
        val rate = Rate(random.nextDouble(0.1, 20_000.0), CurrencyCode.entries.random(random))
        val amount = anyAmount(rate)
        val other = anyAmount(rate)

        val sum = LocalFiat(
            underlyingTokenAmount = Fiat(amount.underlyingTokenAmount.quarks + other.underlyingTokenAmount.quarks, CurrencyCode.USD),
            nativeAmount = Fiat(amount.nativeAmount.quarks + other.nativeAmount.quarks, rate.currency),
            rate = rate,
            mint = Mint.usdf,
        )
        assertEquals(sum, amount + other, "amount=$amount other=$other")
        assertEquals(amount, sum - other, "amount=$amount other=$other")
    }

    /** The two sides are drawn apart, so one can be zero while the other is not. */
    private fun anyAmount(rate: Rate) = LocalFiat(
        underlyingTokenAmount = Fiat(anyQuarks(), CurrencyCode.USD),
        nativeAmount = Fiat(anyQuarks(), rate.currency),
        rate = rate,
        mint = Mint.usdf,
    )

    private fun anyQuarks(): Long = when (random.nextInt(4)) {
        0 -> random.nextLong(0L..1L)
        else -> random.nextLong(0L..(1L shl random.nextInt(1..50)))
    }

    private companion object {
        const val SEED = 20261222
        const val CASES = 1_000
    }
}
