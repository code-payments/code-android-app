package com.flipcash.app.e2e

import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.isNotEnabled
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
        awaitFlowClosed()
        click("nav_wallet", "Money tab")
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

    private fun withdrawButton(enabled: Boolean): Boolean =
        compose.onAllNodes(LABEL and hasClickAction() and (if (enabled) isEnabled() else isNotEnabled()))
            .fetchSemanticsNodes(atLeastOneRootRequired = false).isNotEmpty()

    private companion object {
        val LABEL = androidx.compose.ui.test.hasText("Withdraw")
        const val ROW = "money_processing_withdrawal"
        const val SEND = "ocp.transaction.v1.Transaction/SubmitIntentSendFunding"
    }
}
