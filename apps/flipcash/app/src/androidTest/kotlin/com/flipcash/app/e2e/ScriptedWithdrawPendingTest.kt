package com.flipcash.app.e2e

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

/**
 * A Dollars-only send that stays unconfirmed. After 30 s the Still Processing tray opens; Check
 * Status only polls, so it stays up until the server settles, and then the receipt shows.
 * Select with `-e e2e_scenario withdraw-pending`.
 */
class ScriptedWithdrawPendingTest : ScriptedWithdrawTest("withdraw-pending") {
    @Test
    fun staysPendingUntilSettled() {
        openReview("10")
        swipeToWithdraw()
        assertSubmitting()
        hold("submitting")

        await("Still Processing", timeoutMs = 60_000) { hasText("Still Processing") }
        saveScreenshot("withdraw-processing.png")
        hold("processing")
        assertEquals("the send must go out once", 1, ScriptedMode.loggedCalls(SEND))

        // Unsettled: Check Status polls and the tray comes back, with no receipt and no new send.
        click("withdraw-processing-check", "Check Status")
        await("the tray again") { hasText("Still Processing") }
        assertFalse("receipt before the swap settled", hasTag("withdraw-receipt-title"))
        assertEquals("Check Status must not submit", 1, ScriptedMode.loggedCalls(SEND))

        ScriptedMode.releaseWithdrawal()
        click("withdraw-processing-check", "Check Status")
        assertReceiptAndFinish("\$9.75 USDC")
        assertEquals("the send went out more than once", 1, ScriptedMode.loggedCalls(SEND))
    }

    private companion object {
        const val SEND = "ocp.transaction.v1.Transaction/SubmitIntentSendFunding"
    }
}
