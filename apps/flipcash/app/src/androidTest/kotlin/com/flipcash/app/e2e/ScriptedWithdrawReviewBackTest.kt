package com.flipcash.app.e2e

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.view.KeyEvent
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText as nodeHasText
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.isNotEnabled
import androidx.compose.ui.test.performClick
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * System Back on an idle Review (R.10) lands on the Address the person left, with the address they typed and
 * checked still in place, and moves no money. The Review that slides out keeps its content; with
 * `-e e2e_hold_ms` the held steps give a screen recording the pop and the open keyboard to look at.
 * It then clears the field, copies the address while the app is in front, sends the app home and brings it
 * back, and expects Paste to have turned on by the resume alone (F3) before pasting the address and sending.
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

        // The keyboard comes up on the screen that came back.
        compose.onNode(hasSetTextAction()).performClick()
        hold("keyboard")
        assertEquals("Back moved money", calls, moneyCallsAll())

        // Paste on the returned Address: with nothing copied it is off, a copy alone does not turn it on, and
        // the app coming back to the front does.
        clickText("Clear", "address Clear")
        await("a Paste that is off, with nothing copied") { pasteChip(enabled = false) }
        copyToClipboard(ADDRESS)
        assertTrue("the copy alone turned Paste on", pasteChip(enabled = false))
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_HOME)
        hold("away")
        val context = instrumentation.targetContext
        val launcher = checkNotNull(context.packageManager.getLaunchIntentForPackage(context.packageName)) {
            "no launcher intent"
        }
        context.startActivity(launcher.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED))
        await("Paste turned on by the app coming back") { pasteChip(enabled = true) }
        saveScreenshot("withdraw-paste-on-after-resume.png")
        hold("resumed")
        compose.onAllNodes(nodeHasText("Paste") and hasClickAction() and isEnabled())[0].performClick()
        await("the pasted address checked") { hasText("Valid Solana address") }
        assertEquals("Paste moved money", calls, moneyCallsAll())
        saveScreenshot("withdraw-address-pasted.png")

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

    private fun pasteChip(enabled: Boolean): Boolean =
        compose.onAllNodes(nodeHasText("Paste") and hasClickAction() and (if (enabled) isEnabled() else isNotEnabled()))
            .fetchSemanticsNodes(atLeastOneRootRequired = false).isNotEmpty()

    private fun copyToClipboard(text: String) {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        instrumentation.runOnMainSync {
            val manager = instrumentation.targetContext.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            manager.setPrimaryClip(ClipData.newPlainText("address", text))
        }
    }

    private companion object {
        const val SEND = "ocp.transaction.v1.Transaction/SubmitIntentSendFunding"
    }
}
