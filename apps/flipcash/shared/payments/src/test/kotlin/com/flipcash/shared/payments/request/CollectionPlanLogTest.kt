package com.flipcash.shared.payments.request

import com.getcode.solana.keys.base58
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * The plan line each build type logs. A release build's trace lines reach crash reports as
 * breadcrumbs, so there it must not list the wallet.
 */
class CollectionPlanLogTest {
    private val fixture = PlanLogFixture()

    @Test
    fun `a release build's plan line names no currency and carries no balance or amount`() {
        fixture.funder.detailedTrace = false

        fixture.planPayable()

        val line = fixture.logged.single()
        assertTrue(line.startsWith("collection plan (sheet): "), line)
        assertTrue(line.endsWith("; payable"), line)
        fixture.tokens.forEach { assertFalse(it.symbol in line, "named ${it.symbol}: $line") }
        assertFalse(Regex("""\d{3,}""").containsMatchIn(line), "logged a balance or amount: $line")
        assertFalse("=" in line, "logged a value: $line")
    }

    @Test
    fun `a debug build's plan line lists each source, leg and left-out balance by symbol`() {
        fixture.funder.detailedTrace = true

        fixture.planPayable()

        val line = fixture.logged.single()
        assertTrue(line.startsWith("collection plan (sheet): 15000000 USD in USDF, minimum 10000;"), line)
        assertTrue("sources USDF=10870000 C1=5000 C2=20000 C3=1200000 C4=6000000;" in line, line)
        assertTrue("left out under the minimum: C1=5000;" in line, line)
        assertTrue("legs USDF=10870000 C2=20000 C3=1200000 C4=" in line, line)
        assertTrue(line.endsWith("; payable"), line)
        fixture.tokens.forEach { assertFalse(it.address.base58() in line, "logged an address: $line") }
    }
}
