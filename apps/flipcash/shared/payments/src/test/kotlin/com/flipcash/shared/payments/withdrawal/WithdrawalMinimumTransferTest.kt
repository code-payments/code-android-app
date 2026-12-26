package com.flipcash.shared.payments.withdrawal

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class WithdrawalMinimumTransferTest {

    private val dollars = "dollars"

    @Test
    fun `a partial last row of a few micros is reported and never raised to the minimum`() {
        // The vector "mixed-one-micro-from-second-currency": Dollars $5.00, Jeffy sells 50 micros.
        val plan = WithdrawalPlanner.plan(
            amountMicros = 5_000_050L,
            minorDigits = 2,
            flatFeeMicros = 250_000L,
            dollarsId = dollars,
            balances = listOf(
                WithdrawalBalance(dollars, 5_000_000L, null),
                WithdrawalBalance("jeffy", 5_000_000L, null),
            ),
        )
        // $5.00005 is not a whole cent, but the planner is raw arithmetic over micros.
        assertEquals(WithdrawalStatus.Ok, plan.status)
        val below = WithdrawalMinimumTransfer.legsBelowMinimum(plan, minorDigits = 2)
        assertEquals(listOf("jeffy"), below.map { it.source })
        assertTrue(below.single().soldMicros < WithdrawalMinimumTransfer.minimumMicros(2))
        // The plan itself is untouched: the raw leg is still the sub-minor sale.
        assertEquals(50L, plan.legs.last().soldMicros)
    }

    @Test
    fun `a sale of exactly one minor unit passes and Dollars are never converted`() {
        val plan = WithdrawalPlanner.plan(
            amountMicros = 1_000_000L,
            minorDigits = 2,
            flatFeeMicros = 250_000L,
            dollarsId = dollars,
            balances = listOf(WithdrawalBalance(dollars, 1_000_000L, null)),
        )
        assertTrue(WithdrawalMinimumTransfer.legsBelowMinimum(plan, 2).isEmpty())
    }

    @Test
    fun `sellable drops a non-Dollars balance under one minor unit and keeps Dollars at the dust floor`() {
        val balances = listOf(
            WithdrawalBalance(dollars, 5_000L, null),
            WithdrawalBalance("small", 9_999L, null),
            WithdrawalBalance("exact", 10_000L, null),
        )
        assertEquals(
            listOf(dollars, "exact"),
            WithdrawalMinimumTransfer.sellable(balances, minorDigits = 2, dollarsId = dollars).map { it.id },
        )
    }
}
