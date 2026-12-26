package com.flipcash.app.e2e

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * $10 with nothing in Dollars, from two currencies: two sales into Dollars, then one send. Select
 * with `-e e2e_scenario withdraw-two-sales`.
 */
class ScriptedWithdrawTwoSalesTest : ScriptedWithdrawTest("withdraw-two-sales") {
    @Test
    fun sellsBothThenSends() {
        openReview("10")
        hold("review")
        swipeToWithdraw()
        assertSubmitting()
        assertReceiptAndFinish("\$9.75 USDC")

        assertEquals("two sales", 2, ScriptedMode.loggedCalls(SALE))
        assertEquals("two sale fundings", 2, ScriptedMode.loggedCalls(SALE_FUNDING))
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
