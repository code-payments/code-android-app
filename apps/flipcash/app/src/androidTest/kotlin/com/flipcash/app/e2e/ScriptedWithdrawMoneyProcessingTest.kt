package com.flipcash.app.e2e

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Done on Still Processing leaves an unconfirmed send running. Money lists it and holds Withdraw until
 * the server settles, and nothing is submitted again on the way.
 * Select with `-e e2e_scenario withdraw-pending`.
 */
class ScriptedWithdrawMoneyProcessingTest : ScriptedWithdrawTest("withdraw-pending") {
    @Test
    fun moneyHoldsWithdrawUntilSettled() {
        openReview("10")
        swipeToWithdraw()
        assertSubmitting()
        await("Still Processing", timeoutMs = 60_000) { hasText("Still Processing") }
        val sent = moneyCallsSinceSwipe()
        assertEquals("the send must go out once", 1, ScriptedMode.loggedCalls(SEND))

        click("withdraw-processing-done", "Done")
        // Done lands on Money by itself. Nothing is tapped between the exit and the Processing row.
        awaitMoneyAfterExit()
        await("the Processing row") { hasTag(ROW) }
        await("Withdraw held") { withdrawButton(enabled = false) }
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
        assertOffline()
    }

    private companion object {
        const val ROW = "money_processing_withdrawal"
        const val SEND = "ocp.transaction.v1.Transaction/SubmitIntentSendFunding"
    }
}
