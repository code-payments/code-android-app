package com.flipcash.app.e2e

import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.isEnabled
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A Dollars-only withdrawal of $10 whose withdrawal fee cannot be read at the swipe. It must stop at
 * the known pre-send failure (3.6): the retry line, a swipe that is armed again, no receipt, no tray,
 * no sale, no send. Select with `-e e2e_scenario withdraw-flat-fee-unavailable`.
 */
class ScriptedWithdrawFlatFeeUnavailableTest : ScriptedWithdrawTest("withdraw-flat-fee-unavailable") {
    @Test
    fun stopsAtTheRetryLineWhenTheFeeCannotBeRead() {
        openReview("10")
        hold("review before the swipe")

        ScriptedMode.releaseWithdrawal()
        swipeToWithdraw()

        assertRetryNotice()
        hold("the retry line")
        val seen = FORBIDDEN.filter { hasText(it) }
        assertTrue("shown after a swipe that did not go through: $seen", seen.isEmpty())
        assertFalse("a receipt appeared", hasTag("withdraw-receipt-title"))
        assertFalse("a tray opened", hasText("Try Again") || hasText("Check Status"))

        for (rpc in MONEY_MOVING) {
            assertEquals("$rpc must not run on a swipe that did not go through", 0, ScriptedMode.loggedCalls(rpc))
        }
    }

    private companion object {
        val FORBIDDEN = listOf(
            "Insufficient Balance", "Updated", "Updating quote…", "Accept New Amount",
            "Receive amount changed", "Still Processing", "Try Again",
        )
        val MONEY_MOVING = listOf(
            "ocp.transaction.v1.Transaction/SubmitIntentSendFunding",
            "ocp.transaction.v1.Transaction/StatefulSwapSend",
            "ocp.transaction.v1.Transaction/StatefulSwapStart",
        )
    }
}
