package com.flipcash.app.e2e

import android.app.Activity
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
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import com.flipcash.app.MainActivity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * System Back on an idle Review (R.10) lands on the Address the person left, with the address they typed and
 * checked still in place, and moves no money. The Review that slides out keeps its content; with
 * `-e e2e_hold_ms` the held steps give a screen recording the pop and the open keyboard to look at.
 * It then clears the field, copies the address while the app is in front, sends the app home and brings it
 * back, and expects Paste to have turned on by the resume alone (F3) before pasting the address and sending.
 *
 * The run leaves the address on the system clipboard, which outlives the app's install, so the test empties
 * the clipboard before the app opens. Home is handled after the key call returns, so the test waits for the
 * activity to stop before it brings the app back, and for it to resume with window focus before it looks at
 * Paste.
 * Select with `-e e2e_scenario withdraw-dollars`.
 */
@OptIn(ExperimentalTestApi::class)
class ScriptedWithdrawReviewBackTest : ScriptedWithdrawTest("withdraw-dollars") {
    @Test
    fun backFromAnIdleReviewKeepsTheAddressAndSendsNothingNew() {
        // Before the app opens: the Address reads whether anything is copied when it is first composed.
        clearClipboard()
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

        // Paste on the returned Address: with nothing copied it is off, and it is on after the app has been
        // away and come back with an address copied.
        clickText("Clear", "address Clear")
        await("a Paste that is off, with nothing copied") { pasteChip(enabled = false) }
        copyToClipboard(ADDRESS)
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val app = resumedMainActivity()
        instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_HOME)
        // A relaunch sent while the app is still on top is delivered to it and dropped, and Home then covers it.
        await("the app stopped behind Home") { stageOf(app) == Stage.STOPPED }
        saveScreenshot("withdraw-away-home.png")
        hold("away")
        val context = instrumentation.targetContext
        val launcher = checkNotNull(context.packageManager.getLaunchIntentForPackage(context.packageName)) {
            "no launcher intent"
        }
        context.startActivity(launcher.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED))
        await("the app back in front") { resumedWithFocus(app) }
        await("Paste on after the app returned") { pasteChip(enabled = true) }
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

    /** Empties the system clipboard without reading it. Writing needs no window focus, so this works before launch. */
    private fun clearClipboard() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        instrumentation.runOnMainSync {
            val manager = instrumentation.targetContext.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            manager.clearPrimaryClip()
        }
    }

    private fun resumedMainActivity(): MainActivity {
        var found: MainActivity? = null
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            found = ActivityLifecycleMonitorRegistry.getInstance()
                .getActivitiesInStage(Stage.RESUMED)
                .filterIsInstance<MainActivity>()
                .firstOrNull()
        }
        return checkNotNull(found) { "MainActivity is not resumed" }
    }

    /** The lifecycle monitor only answers on the main thread. */
    private fun stageOf(activity: Activity): Stage {
        var stage: Stage? = null
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            stage = ActivityLifecycleMonitorRegistry.getInstance().getLifecycleStageOf(activity)
        }
        return checkNotNull(stage) { "no lifecycle stage for the activity" }
    }

    private fun resumedWithFocus(activity: Activity): Boolean {
        var front = false
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            front = ActivityLifecycleMonitorRegistry.getInstance().getLifecycleStageOf(activity) == Stage.RESUMED &&
                activity.hasWindowFocus()
        }
        return front
    }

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
