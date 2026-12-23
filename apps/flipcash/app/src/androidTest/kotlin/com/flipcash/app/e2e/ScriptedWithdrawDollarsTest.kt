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
    }

    private companion object {
        const val SEND = "ocp.transaction.v1.Transaction/SubmitIntentSendFunding"
    }
}
