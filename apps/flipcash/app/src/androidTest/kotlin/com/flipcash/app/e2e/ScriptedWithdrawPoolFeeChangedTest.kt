package com.flipcash.app.e2e

import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.isEnabled
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A mixed withdrawal of $10 from $4 and Jeffy whose pool sell fee goes from 100 to 101 bps before the
 * swipe. Both rounded fees read $0.06, so the old approval is not valid but nothing on screen says
 * why. It must stop at 3.6 with the retry line and wait for a new gesture: no tray, no Accept New
 * Amount, no Insufficient Balance, no sale, no send. Select with
 * `-e e2e_scenario withdraw-pool-fee-changed`.
 */
class ScriptedWithdrawPoolFeeChangedTest : ScriptedWithdrawTest("withdraw-pool-fee-changed") {
    @Test
    fun stopsAtTheRetryLineWhenOnlyThePoolFeeMoved() {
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
        assertFalse("the old fee still reads as approved", hasText("Receive amount changed"))
        assertEquals("a swipe that did not go through moved money", emptyList<String>(), moneyCallsSinceSwipe())
    }

    private companion object {
        val FORBIDDEN = listOf(
            "Insufficient Balance", "Accept New Amount",
            "Receive amount changed", "Still Processing", "Try Again",
        )
    }
}
