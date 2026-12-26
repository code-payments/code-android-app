package com.flipcash.app.e2e

import android.content.Context
import android.net.ConnectivityManager
import android.os.ParcelFileDescriptor
import android.util.Log
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.isNotEnabled
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeRight
import androidx.test.platform.app.InstrumentationRegistry
import com.flipcash.app.FlipcashApp
import com.getcode.opencode.model.financial.Currency
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue

/**
 * Drives the production Withdraw v2 flow against the strict in-process server, entered the way a person
 * enters it: the Money tab and its Withdraw button. One subclass per scenario, because the scenario is an
 * instrumentation argument and a wrong one must skip as a whole class.
 *
 * Every step is a matched tag or text, never a coordinate. The swipe replays a finger sequence.
 */
@OptIn(ExperimentalTestApi::class)
abstract class ScriptedWithdrawTest(scenario: String) : ScriptedUiTest(scenario) {
    private var moneyCallsBeforeSwipe: Int? = null

    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()

    /** Held so a screen can be captured from outside; nothing is clicked meanwhile. */
    protected fun hold(what: String) {
        val millis = InstrumentationRegistry.getArguments().getString("e2e_hold_ms")?.toLongOrNull() ?: return
        Log.i(TAG, "holding $millis ms on $what")
        // The compose rule drives the frame clock, so animations only move while the test advances it.
        // Advancing it in step with the wall clock keeps a held screen looking as it does to a person.
        val end = System.currentTimeMillis() + millis
        while (System.currentTimeMillis() < end) {
            compose.mainClock.advanceTimeBy(16)
            Thread.sleep(16)
        }
    }

    /**
     * Airplane mode on the disposable emulator, so the app can only reach the scripted server. The
     * shell command runs through the instrumentation, on the device the run already owns.
     */
    protected fun goOffline() {
        val fd = instrumentation.uiAutomation.executeShellCommand("cmd connectivity airplane-mode enable")
        ParcelFileDescriptor.AutoCloseInputStream(fd).use { it.readBytes() }
        val manager = instrumentation.targetContext
            .getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val deadline = System.currentTimeMillis() + 20_000
        while (manager.activeNetwork != null && System.currentTimeMillis() < deadline) Thread.sleep(250)
    }

    /** An assertion, not an assumption: an online device must fail, not skip. */
    protected fun assertOffline() {
        val manager = instrumentation.targetContext
            .getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        assertNull("the device has a network; run this on an offline device", manager.activeNetwork)
    }

    /**
     * Signs in, opens Withdraw from Money's own button and enters [digits] and the scenario's address,
     * ending on Review. Money's Withdraw is the only way in: no debug entry, no deep link.
     */
    protected fun openReview(digits: String, currency: Pair<String, String>? = null) {
        goOffline()
        assertOffline()
        launch()
        walkOnboarding()
        await("Money tab") { hasTag("nav_wallet") }
        currency?.let { (code, name) -> choosePreferredCurrency(code, name) }

        click("nav_wallet", "Money tab")
        await("Money") { hasTag(MONEY_BALANCE) }
        walkMoneyToReview(digits)
    }

    /**
     * From Money, taps Withdraw and walks amount and address to Review. [visit] names the screenshots, so
     * a second walk in one test keeps its own captures.
     */
    protected fun walkMoneyToReview(digits: String, visit: String = "") {
        await("Money's Withdraw") { withdrawButton(enabled = true) }
        compose.onAllNodes(WITHDRAW and hasClickAction() and isEnabled())[0].performClick()
        await("amount entry") { hasTag("keypad_0") }
        for (digit in digits) click("keypad_$digit", "keypad $digit")
        saveScreenshot("withdraw-amount$visit.png")
        clickText("Next", "amount Next")

        await("address field") { hasTag(ADDRESS_FIELD) }
        // The tag sits on the field's wrapper; the node that takes text is its child.
        val field = compose.onNode(hasSetTextAction())
        field.performTextInput(ADDRESS)
        // Tab moves focus off the field; losing focus is when a typed address is checked.
        field.performKeyInput { pressKey(Key.Tab) }
        await("a valid address") { hasText("Valid Solana address") }
        saveScreenshot("withdraw-address$visit.png")
        clickText("Next", "address Next")

        await("Review warning") { hasText(WARNING) }
        saveScreenshot("withdraw-review$visit.png")
        assertOffline()
    }

    /**
     * Picks the amount-entry currency the way the region picker does, through the same controller call,
     * because a scenario priced in another currency is only read in it once the person has chosen it.
     */
    private fun choosePreferredCurrency(code: String, name: String) {
        val app = instrumentation.targetContext.applicationContext as FlipcashApp
        runBlocking { app.preferredCurrencyController.get().updateSelection(Currency(code = code, name = name)) }
    }

    protected fun swipeToWithdraw() {
        val swipe = hasContentDescription(SWIPE) and isEnabled()
        await("an armed swipe") { compose.onAllNodes(swipe).fetchSemanticsNodes().isNotEmpty() }
        // Sign-in opens the accounts with a SubmitIntent, so only what follows the first swipe counts.
        if (moneyCallsBeforeSwipe == null) moneyCallsBeforeSwipe = ScriptedMode.loggedMoneyCalls().size
        compose.onNode(swipe).performTouchInput {
            swipeRight(startX = width * 0.09f, endX = width * 0.96f, durationMillis = 450)
        }
    }

    /** The swap and intent calls the server saw since the first swipe, scripted or not. */
    protected fun moneyCallsSinceSwipe(): List<String> =
        ScriptedMode.loggedMoneyCalls().drop(checkNotNull(moneyCallsBeforeSwipe) { "nothing was swiped" })

    protected fun assertSubmitting() {
        await("Submitting withdrawal") { hasTag("withdraw-submitting") }
        saveScreenshot("withdraw-submitting.png")
    }

    /** Asserts the receipt for [amount] to the scenario's address, then leaves the flow. */
    protected fun assertReceiptAndFinish(amount: String) {
        await("the receipt") { hasTag("withdraw-receipt-title") && hasTag("withdraw-receipt-destination") }
        assertEquals("Withdrawal Sent", textOf("withdraw-receipt-title"))
        assertEquals(amount, textOf("withdraw-receipt-amount"))
        val destination = compose.onNode(hasTestTag("withdraw-receipt-destination"), useUnmergedTree = true)
            .fetchSemanticsNode().config.getOrNull(SemanticsProperties.ContentDescription).orEmpty()
        assertTrue("destination reads $destination", destination == listOf("Sent on Solana to $ADDRESS"))
        assertTrue("a swipe is still on the receipt", compose.onAllNodesWithContentDescription(SWIPE)
            .fetchSemanticsNodes(atLeastOneRootRequired = false).isEmpty())
        saveScreenshot("withdraw-receipt.png")
        hold("receipt")
        compose.onNode(hasTestTag("withdraw-receipt-done"), useUnmergedTree = true).performClick()
        awaitMoneyAfterExit()
        assertOffline()
    }

    /** Whether Money's Withdraw button is on screen and [enabled]. Exact text: the tile reads "Withdraw Dollars". */
    protected fun withdrawButton(enabled: Boolean): Boolean =
        compose.onAllNodes(WITHDRAW and hasClickAction() and (if (enabled) isEnabled() else isNotEnabled()))
            .fetchSemanticsNodes(atLeastOneRootRequired = false).isNotEmpty()

    /**
     * Leaving Withdraw lands on Money by itself. Nothing is tapped here: this waits for Money's balance, so a
     * test that taps the tab afterwards would be proving the tab, not the exit. The flow's own nodes are gone.
     */
    protected fun awaitMoneyAfterExit() {
        await("Money, with the flow gone, after leaving Withdraw") {
            hasTag(MONEY_BALANCE) && FLOW_TAGS.none { hasTag(it) } && !hasText("Still Processing")
        }
    }

    /**
     * 3.6, after a swipe that did not go through: the retry line sits above the irreversible
     * warning, nothing says Submitting, and a new gesture is armed. Nothing was sent.
     */
    protected fun assertRetryNotice() {
        await("the retry line") { hasTag("withdraw-retry-notice") }
        assertEquals(RETRY, textOf("withdraw-retry-notice"))
        val notice = compose.onNode(hasTestTag("withdraw-retry-notice")).fetchSemanticsNode().boundsInRoot
        val warning = compose.onNode(androidx.compose.ui.test.hasText(WARNING)).fetchSemanticsNode().boundsInRoot
        assertTrue("the retry line $notice is not above the warning $warning", notice.bottom <= warning.top)
        assertTrue("Submitting stayed up after a failed swipe", !hasTag("withdraw-submitting") && !hasText("Submitting withdrawal…"))
        await("an armed swipe on the fresh terms") {
            compose.onAllNodes(hasContentDescription(SWIPE) and isEnabled())
                .fetchSemanticsNodes(atLeastOneRootRequired = false).isNotEmpty()
        }
        saveScreenshot("withdraw-retry-notice.png")
    }

    private fun textOf(tag: String): String =
        compose.onNode(hasTestTag(tag), useUnmergedTree = true).fetchSemanticsNode()
            .config.getOrNull(SemanticsProperties.Text).orEmpty().joinToString("") { it.text }

    protected companion object {
        const val TAG = "ScriptedWithdrawTest"
        const val ADDRESS_FIELD = "withdraw_address_field"
        const val ADDRESS = "9Rue1JwJedqLRxVNnBa9xQMopvGMjBNJPwbfdnV3b36d"
        const val WARNING = "Withdrawals are irreversible once sent"
        const val SWIPE = "Swipe to Withdraw"
        const val MONEY_BALANCE = "money_balance"
        val WITHDRAW = androidx.compose.ui.test.hasText("Withdraw")
        val FLOW_TAGS = listOf(
            "keypad_0", ADDRESS_FIELD, "withdraw-submitting", "withdraw-receipt-title", "withdraw-receipt-done",
            "withdraw-processing-done",
        )
        const val RETRY = "Swipe didn't go through. Swipe again to retry."
    }
}
