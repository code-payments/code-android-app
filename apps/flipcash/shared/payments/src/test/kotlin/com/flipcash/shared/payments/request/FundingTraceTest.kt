package com.flipcash.shared.payments.request

import com.getcode.opencode.model.financial.CurrencyCode
import com.getcode.opencode.model.financial.Fiat
import kotlin.test.Test
import kotlin.test.assertEquals

/** The lines each build type logs for a plan and for a payability check. */
class FundingTraceTest {
    private val gate = GateTrace(
        check = 2,
        checks = 10,
        amount = Fiat("20.00", CurrencyCode.USD),
        heldQuarks = 1_055_025_844_925L,
        getMintsSupply = 900_000_000_000L,
        signedSupply = 901_000_000_000L,
        signedAt = null,
        pricedQuarks = 1_055_025_000_000L,
        pricedNative = 19_999_603L,
        failure = "StaleRate",
        payable = false,
    )

    @Test
    fun `a release build's plan line holds counts and the verdict only`() {
        val fixture = PlanLogFixture()
        val traces = mutableListOf<FundingTrace>()
        fixture.funder.traced = { traces += it }

        fixture.planPayable()

        assertEquals(
            "collection plan (sheet): sources 5, left out under the minimum 1, excluded 0, legs 4, skipped 0," +
                " raised 0, source holds less 0; payable",
            traces.single().line(detailed = false),
        )
    }

    @Test
    fun `a release build's gate line holds the check and its verdict only`() {
        assertEquals("collection gate 2/10, pricing failed: StaleRate -> wait", gate.line(detailed = false))
    }

    @Test
    fun `a debug build's gate line carries every value the check read`() {
        assertEquals(
            "collection gate 2/10: held=1055025844925 quarks, getMints supply=900000000000," +
                " signed supply=901000000000 at null, priced=1055025000000 quarks / 19999603 of 20000000 USD," +
                " pricing failed: StaleRate -> wait",
            gate.line(detailed = true),
        )
    }
}
