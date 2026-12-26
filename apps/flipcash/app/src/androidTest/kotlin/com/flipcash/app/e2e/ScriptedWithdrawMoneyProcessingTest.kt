package com.flipcash.app.e2e

import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.isEnabled
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Done on Still Processing leaves an unconfirmed send running. Money lists it and holds Withdraw until
 * the server settles, and nothing is submitted again on the way. Once it settles, Withdraw opens a fresh
 * Review of the same terms, with no receipt, tray or balance error left over, and nothing is sent for it.
 * Select with `-e e2e_scenario withdraw-pending`.
 */
class ScriptedWithdrawMoneyProcessingTest : ScriptedWithdrawTest("withdraw-pending") {
    @Test
    fun moneyHoldsWithdrawUntilSettled() {
        openReview("10")
        swipeToWithdraw()
        assertSubmitting()
        await("Still Processing", timeoutMs = 60_000) { hasText("Still Processing") }
        // Let the tray finish fading in, so the capture shows it as a person sees it.
        waitFor(1_000) { false }
        saveScreenshot("withdraw-money-tray.png")
        val sent = moneyCallsSinceSwipe()
        assertEquals("the send must go out once", 1, ScriptedMode.loggedCalls(SEND))

        click("withdraw-processing-done", "Done")
        // Done lands on Money by itself. Nothing is tapped between the exit and the Processing row.
        awaitMoneyAfterExit()
        await("the Processing row") { hasTag(ROW) }
        await("Withdraw held") { withdrawButton(enabled = false) }
        assertNoStaleOutcome("while Money blocks Withdraw")
        saveScreenshot("withdraw-money-processing.png")
        hold("money processing")

        // Money looks the withdrawal up every 10 s. Give it one unsettled look before the release.
        waitFor(12_000) { !hasTag(ROW) }
        assertTrue("the row left before the swap settled", hasTag(ROW))
        assertEquals("Money submitted something", sent, moneyCallsSinceSwipe())

        ScriptedMode.releaseWithdrawal()
        await("the Processing row to clear", timeoutMs = 30_000) { !hasTag(ROW) }
        await("Withdraw again") { withdrawButton(enabled = true) }
        saveScreenshot("withdraw-money-settled.png")
        hold("money settled")
        assertEquals("Money submitted something", sent, moneyCallsSinceSwipe())
        assertNoStaleOutcome("after Money unlocked Withdraw")

        // The same terms again, from Money's own button. No second swipe: the Review must be a fresh one.
        walkMoneyToReview("10", visit = "-again")
        await("an armed swipe on the fresh Review") {
            compose.onAllNodes(hasContentDescription(SWIPE) and isEnabled())
                .fetchSemanticsNodes(atLeastOneRootRequired = false).isNotEmpty()
        }
        assertNoStaleOutcome("on the fresh Review")
        saveScreenshot("withdraw-review-again-armed.png")
        hold("fresh review")
        assertEquals("the settled send must stay the only one", 1, ScriptedMode.loggedCalls(SEND))
        assertEquals("opening a fresh Review submitted something", sent, moneyCallsSinceSwipe())
        assertOffline()
    }

    /** The settled send's outcome must not follow the person back: no receipt, no tray, no balance error. */
    private fun assertNoStaleOutcome(where: String) {
        assertTrue("a stale receipt $where", !hasTag("withdraw-receipt-title"))
        assertTrue("a stale Still Processing $where", !hasText("Still Processing"))
        assertTrue("a false Insufficient Balance $where", !hasText("Insufficient Balance"))
    }

    private companion object {
        const val ROW = "money_processing_withdrawal"
        const val SEND = "ocp.transaction.v1.Transaction/SubmitIntentSendFunding"
    }
}
