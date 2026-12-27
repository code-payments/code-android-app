package com.flipcash.shared.payments.withdrawal

import com.flipcash.libs.currency.math.CurveTestInitializer
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class WithdrawalSellSizingTest {

    init {
        CurveTestInitializer.initialize()
    }

    private val free = SellMarket(SUPPLY, DECIMALS, feeBps = 0)
    private val onePercent = free.copy(feeBps = 100)

    @Test
    fun `token quarks price to USD micros, floored`() {
        assertEquals(2_000_002L, WithdrawalSellSizing.netUsdMicros(24_903_966_599, free))
        assertEquals(9_999L, WithdrawalSellSizing.netUsdMicros(124_519_708, free))
        assertEquals(10_000L, WithdrawalSellSizing.netUsdMicros(124_519_709, free))
        assertEquals(0L, WithdrawalSellSizing.netUsdMicros(0, free))
    }

    @Test
    fun `the smallest quantity covers the target and one quark less doesn't`() {
        assertEquals(805_779_486L, WithdrawalSellSizing.smallestQuantityBeforeFee(64_711, free, SUPPLY))
        assertEquals(124_519_709L, WithdrawalSellSizing.smallestQuantityBeforeFee(10_000, free, SUPPLY))
        for (market in listOf(free, onePercent)) {
            for (target in listOf(1L, 64_711L, 6_000_000L, 1_234_567_891L)) {
                val quarks = assertNotNull(WithdrawalSellSizing.smallestQuantityBeforeFee(target, market, SUPPLY))
                assertTrue(market.floorUsdMicros(quarks)!! >= target)
                assertTrue(market.floorUsdMicros(quarks - 1)!! < target)
            }
        }
    }

    @Test
    fun `holdings that fall short have no quantity`() {
        assertEquals(805_779_486L, WithdrawalSellSizing.smallestQuantityBeforeFee(64_711, free, heldQuarks = 805_779_486))
        assertNull(WithdrawalSellSizing.smallestQuantityBeforeFee(64_711, free, heldQuarks = 805_779_485))
    }

    @Test
    fun `more than the supply has no price`() {
        assertNotNull(WithdrawalSellSizing.netUsdMicros(SUPPLY, free))
        assertNull(WithdrawalSellSizing.netUsdMicros(SUPPLY + 1, free))
        assertNull(WithdrawalSellSizing.netUsdMicros(-1, free))
    }
}
