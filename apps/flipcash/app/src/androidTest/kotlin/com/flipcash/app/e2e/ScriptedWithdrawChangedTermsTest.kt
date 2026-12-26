package com.flipcash.app.e2e

import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.isEnabled
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The CAD rate moves from 1.4 to 1.6 on Review, so the new amount must be accepted before the
 * swipe. Until then nothing was sold or sent, the swipe is not armed, and a later emission must not
 * erase Accept New Amount. After Accept a fresh swipe sells once and sends once for $8.50. Select
 * with `-e e2e_scenario withdraw-changed-terms`.
 */
class ScriptedWithdrawChangedTermsTest : ScriptedWithdrawTest("withdraw-changed-terms") {
    @Test
    fun newAmountIsAcceptedThenSent() {
        openReview("14", currency = "CAD" to "Canadian Dollar")
        hold("review before the rate moves")

        ScriptedMode.releaseWithdrawal()
        await("Accept New Amount") { hasText(ACCEPT) }
        assertTrue("the swipe is armed on a dropped quote", !armedSwipe())
        saveScreenshot("withdraw-accept-new-amount.png")
        assertNothingMoved("before Accept")

        // A refresh landing after the drop must leave the unapproved baseline and Accept alone.
        settle(2_500)
        assertTrue("Accept New Amount was erased by a later emission", hasText(ACCEPT))
        assertTrue("the swipe armed without an approval", !armedSwipe())
        hold("accept new amount")

        clickText(ACCEPT, "Accept New Amount")
        swipeToWithdraw()
        assertSubmitting()
        assertReceiptAndFinish("\$8.50 USDC")

        assertEquals("one sale", 1, ScriptedMode.loggedCalls(SALE))
        assertEquals("one sale funding", 1, ScriptedMode.loggedCalls(SALE_FUNDING))
        assertEquals("one send", 1, ScriptedMode.loggedCalls(SEND))
        assertEquals("one send funding", 1, ScriptedMode.loggedCalls(SEND_FUNDING))
        assertTrue("Insufficient Balance appeared", !hasText("Insufficient Balance"))
    }

    private fun armedSwipe(): Boolean =
        compose.onAllNodes(hasContentDescription(SWIPE) and isEnabled())
            .fetchSemanticsNodes(atLeastOneRootRequired = false).isNotEmpty()

    private fun assertNothingMoved(stage: String) {
        for (rpc in listOf(SALE, SALE_FUNDING, SEND, SEND_FUNDING)) {
            assertEquals("$rpc ran $stage", 0, ScriptedMode.loggedCalls(rpc))
        }
    }

    /** Lets the frame clock and the wall clock move together, so a periodic refresh can land. */
    private fun settle(millis: Long) {
        val end = System.currentTimeMillis() + millis
        while (System.currentTimeMillis() < end) {
            compose.mainClock.advanceTimeBy(16)
            Thread.sleep(16)
        }
    }

    private companion object {
        const val ACCEPT = "Accept New Amount"
        const val SALE = "ocp.transaction.v1.Transaction/StatefulSwapSale"
        const val SALE_FUNDING = "ocp.transaction.v1.Transaction/SubmitIntentSaleFunding"
        const val SEND = "ocp.transaction.v1.Transaction/StatefulSwapSend"
        const val SEND_FUNDING = "ocp.transaction.v1.Transaction/SubmitIntentSendFunding"
    }
}
