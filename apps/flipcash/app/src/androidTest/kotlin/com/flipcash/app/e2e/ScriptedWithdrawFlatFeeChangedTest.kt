package com.flipcash.app.e2e

import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.isEnabled
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A Dollars-only withdrawal of $10 from $25 whose flat fee goes from $0.25 to $0.50 before the
 * swipe. It must stop at the known pre-send failure (3.6), refresh Review in place to the new fee
 * and $9.50 USDC, and wait for a new gesture: no pill, no Accept New Amount, no Insufficient
 * Balance, no sale, no send. Select with `-e e2e_scenario withdraw-flat-fee-changed`.
 */
class ScriptedWithdrawFlatFeeChangedTest : ScriptedWithdrawTest("withdraw-flat-fee-changed") {
    @Test
    fun refreshesInPlaceAndWaitsForANewSwipe() {
        openReview("10")
        assertTrue("old fee", hasText("$0.25"))
        assertTrue("old receive", hasText("$9.75"))
        hold("review before the fee change")

        ScriptedMode.releaseWithdrawal()
        swipeToWithdraw()

        // The refreshed card, with nothing from the mixed-currency or balance trays on the way.
        val seen = mutableListOf<String>()
        await("the refreshed fee and $9.50") {
            FORBIDDEN.filterTo(seen) { hasText(it) }
            hasText("$9.50") && hasText("$0.50")
        }
        saveScreenshot("withdraw-fee-changed-review.png")
        hold("refreshed review")
        FORBIDDEN.filterTo(seen) { hasText(it) }
        assertTrue("shown after a fee-only change: ${seen.distinct()}", seen.isEmpty())
        assertFalse("old figure still on Review", hasText("$9.75"))
        assertFalse("the submitting state stayed up", hasTag("withdraw-submitting"))
        assertRetryNotice()

        // Fresh terms arm the swipe again, but nothing goes out without a new gesture.
        await("an armed swipe on the fresh terms") {
            compose.onAllNodes(hasContentDescription(SWIPE) and isEnabled())
                .fetchSemanticsNodes(atLeastOneRootRequired = false).isNotEmpty()
        }
        for (rpc in MONEY_MOVING) {
            assertEquals("$rpc must not run on a fee-only change", 0, ScriptedMode.loggedCalls(rpc))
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
