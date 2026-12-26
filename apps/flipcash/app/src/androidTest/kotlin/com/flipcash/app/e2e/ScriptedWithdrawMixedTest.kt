package com.flipcash.app.e2e

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * $10 from $4 in Dollars and Jeffy: one sale into Dollars, then one send. The sale and the send each
 * run once, no extra send, and nothing says Insufficient Balance. Select with
 * `-e e2e_scenario withdraw-mixed`.
 */
class ScriptedWithdrawMixedTest : ScriptedWithdrawTest("withdraw-mixed") {
    @Test
    fun sellsThenSends() {
        openReview("10")
        hold("review")
        swipeToWithdraw()
        assertSubmitting()
        assertReceiptAndFinish("\$9.75 USDC")

        assertEquals("one sale", 1, ScriptedMode.loggedCalls(SALE))
        assertEquals("one sale funding", 1, ScriptedMode.loggedCalls(SALE_FUNDING))
        assertEquals("one send", 1, ScriptedMode.loggedCalls(SEND))
        assertEquals("one send funding", 1, ScriptedMode.loggedCalls(SEND_FUNDING))
        assertTrue("Insufficient Balance appeared", !hasText("Insufficient Balance"))
    }

    private companion object {
        const val SALE = "ocp.transaction.v1.Transaction/StatefulSwapSale"
        const val SALE_FUNDING = "ocp.transaction.v1.Transaction/SubmitIntentSaleFunding"
        const val SEND = "ocp.transaction.v1.Transaction/StatefulSwapSend"
        const val SEND_FUNDING = "ocp.transaction.v1.Transaction/SubmitIntentSendFunding"
    }
}
