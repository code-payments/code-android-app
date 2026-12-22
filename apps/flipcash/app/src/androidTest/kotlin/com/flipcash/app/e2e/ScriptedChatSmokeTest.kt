package com.flipcash.app.e2e

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasText as hasTextMatcher
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.performTextInput
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Test

@OptIn(ExperimentalTestApi::class)
class ScriptedChatSmokeTest : ScriptedUiTest("chat-send-retry") {
    @Test
    fun chatSendRetry() {
        launch()
        walkOnboarding()

        // Money shows the static, polled balance.
        click(tag = "nav_wallet", what = "Money tab")
        // The header draws the figure one character per text node, so join them before comparing.
        await("Money balance") { hasTag("money_balance") }
        if (!waitFor(stepTimeoutMs) { balanceShown() == expectedBalance }) {
            saveScreenshot("step-failed.png")
            throw AssertionError("Money balance shows '${balanceShown()}', expected $expectedBalance")
        }

        // The group chat: the peer's message, then a failed send and its retry.
        click(tag = "nav_chats", what = "Groups tab")
        await("Scripted Group row") { hasText("Scripted Group") }
        clickText("Scripted Group", "Scripted Group row")
        await("peer message") { hasText("Welcome") }

        // The tag sits on the composer's container; the editable field is a node inside it.
        compose.onNode(
            hasSetTextAction() and hasAnyAncestor(hasTestTag("chat_message_input")),
            useUnmergedTree = true,
        ).performTextInput(MESSAGE_TEXT)
        click(tag = "chat_send_icon", what = "send")
        await("failed receipt") { hasText(FAILED_RECEIPT) }
        // One outgoing bubble, marked failed, and nothing yet marked delivered.
        assertOutgoing(bubbles = 1, failedReceipts = 1, deliveredReceipts = 0, stage = "after the failed send")

        // The receipt opens the "Message Not Sent" sheet; its Retry button resends.
        clickText(FAILED_RECEIPT, "failed receipt")
        await("sheet Retry") { hasText("Retry") }
        // Exactly the one failed send so far: the app did not resend on its own. The gate is
        // closed until now, so a second send before this tap would already have failed the run.
        val sends = ScriptedMode.loggedCalls(SEND_MESSAGE)
        if (sends != 1) {
            saveScreenshot("step-failed.png")
            throw AssertionError("before the retry tap the log holds $sends SendMessage calls, expected 1")
        }
        tapRetry()
        await("delivered receipt") { hasText(DELIVERED_RECEIPT) }
        await("failed receipt to clear") { !hasText(FAILED_RECEIPT) }
        // The same bubble, now delivered: the retry did not add a second one.
        assertOutgoing(bubbles = 1, failedReceipts = 0, deliveredReceipts = 1, stage = "after the retry")
    }

    /** The outgoing bubble and its receipts, counted outside the composer, which may still hold text. */
    private fun assertOutgoing(bubbles: Int, failedReceipts: Int, deliveredReceipts: Int, stage: String) {
        val actual = Triple(
            count(hasTextMatcher(MESSAGE_TEXT) and !hasAnyAncestor(hasTestTag("chat_message_input")) and !hasSetTextAction()),
            count(hasTextMatcher(FAILED_RECEIPT)),
            count(hasTextMatcher(DELIVERED_RECEIPT)),
        )
        if (actual == Triple(bubbles, failedReceipts, deliveredReceipts)) return
        saveScreenshot("step-failed.png")
        throw AssertionError(
            "$stage: expected $bubbles bubble, $failedReceipts failed and $deliveredReceipts delivered receipts, " +
                "saw ${actual.first}, ${actual.second} and ${actual.third}",
        )
    }

    private fun count(matcher: SemanticsMatcher): Int =
        compose.onAllNodes(matcher).fetchSemanticsNodes(atLeastOneRootRequired = false).size

    /**
     * Invokes the Retry button's own click action on the UI thread. The node and its action are
     * resolved while the responder's gate is still closed; the gate opens inside the UI runnable,
     * at the click, and the test fails if the action is missing, returns false or throws.
     */
    private fun tapRetry() {
        await("sheet Retry") { hasText("Retry") }
        val click = compose.onAllNodesWithText("Retry")[0].fetchSemanticsNode()
            .config.getOrNull(SemanticsActions.OnClick)?.action
        if (click == null) {
            saveScreenshot("step-failed.png")
            throw AssertionError("sheet Retry has no click action")
        }
        ScriptedMode.retryTap(
            dispatch = { run -> InstrumentationRegistry.getInstrumentation().runOnMainSync { run() } },
            click = click,
        )
    }

    private companion object {
        const val MESSAGE_TEXT = "Scripted hello"
        const val FAILED_RECEIPT = "Not Delivered. Tap to retry"
        const val DELIVERED_RECEIPT = "Delivered"
        const val SEND_MESSAGE = "flipcash.messaging.v1.Messaging/SendMessage"
    }
}
