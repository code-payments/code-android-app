package com.flipcash.app.e2e

import android.view.KeyEvent
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.performClick
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * System Back on an idle Review (R.10) lands on the Address the person left, with the address they typed and
 * checked still in place, and moves no money. The Review that slides out keeps its content; with
 * `-e e2e_hold_ms` the held steps give a screen recording the pop, the keyboard and a resumed Paste to look at.
 * Select with `-e e2e_scenario withdraw-dollars`.
 */
@OptIn(ExperimentalTestApi::class)
class ScriptedWithdrawReviewBackTest : ScriptedWithdrawTest("withdraw-dollars") {
    @Test
    fun backFromAnIdleReviewKeepsTheAddressAndSendsNothingNew() {
        openReview("10")
        hold("review")
        val calls = moneyCallsAll()

        InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
        hold("review-leaving")
        await("the address step") { hasTag(ADDRESS_FIELD) && !hasText(WARNING) }
        assertTrue("the checked address was kept", hasText("Valid Solana address"))
        saveScreenshot("withdraw-address-after-back.png")
        hold("address")

        // The keyboard and a copy made while away are part of the same screen coming back.
        compose.onNode(hasSetTextAction()).performClick()
        hold("keyboard")
        assertEquals("Back moved money", calls, moneyCallsAll())

        // Next again opens a fresh Review: one funded send for the whole walk, none for the first visit.
        clickText("Next", "address Next again")
        await("Review warning again") { hasText(WARNING) }
        assertEquals("re-entering the Review sent something", 0, ScriptedMode.loggedCalls(SEND))
        saveScreenshot("withdraw-review-again.png")
        swipeToWithdraw()
        assertSubmitting()
        assertReceiptAndFinish("\$9.75 USDC")
        assertEquals("the send went out more than once", 1, ScriptedMode.loggedCalls(SEND))
    }

    private fun moneyCallsAll(): List<String> = ScriptedMode.loggedMoneyCalls()

    private companion object {
        const val SEND = "ocp.transaction.v1.Transaction/SubmitIntentSendFunding"
    }
}
