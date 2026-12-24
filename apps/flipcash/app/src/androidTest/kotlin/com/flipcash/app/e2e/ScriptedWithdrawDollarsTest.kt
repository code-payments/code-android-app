package com.flipcash.app.e2e

import org.junit.Assert.assertEquals
import org.junit.Test

/** A Dollars-only send that confirms in place. Select with `-e e2e_scenario withdraw-dollars`. */
class ScriptedWithdrawDollarsTest : ScriptedWithdrawTest("withdraw-dollars") {
    @Test
    fun sendsOnce() {
        openReview("10")
        hold("review")
        swipeToWithdraw()
        assertSubmitting()
        assertReceiptAndFinish("\$9.75 USDC")
        assertEquals("the send went out more than once", 1, ScriptedMode.loggedCalls(SEND))
        // The fee tests expect this list empty; here it must hold the send, or that check proves nothing.
        assertEquals(listOf("$SWAP ok", "$SEND ok"), moneyCallsSinceSwipe().sorted())
    }

    private companion object {
        const val SWAP = "ocp.transaction.v1.Transaction/StatefulSwapSend"
        const val SEND = "ocp.transaction.v1.Transaction/SubmitIntentSendFunding"
    }
}
