package com.flipcash.app.e2e

import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.isDisplayed
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeRight
import org.junit.Test

class ScriptedRequestPaySmokeTest : ScriptedUiTest("request-pay") {
    @Test
    fun paySamsRequest() {
        launch()
        walkOnboarding()
        click(tag = "nav_wallet", what = "Money tab")
        await("Money balance $expectedBalance") { balanceShown() == expectedBalance }

        click(tag = "nav_chats", what = "Groups tab")
        clickText("Scripted Group", "Scripted Group row")
        val ticket = hasTestTag("payment-request-ticket") and hasContentDescription("From Sam", substring = true)
        val open = ticket and
            hasContentDescription("Nobody's paid yet", substring = true) and
            hasContentDescription("Pay \$10.00", substring = true)
        await("Sam's open request") {
            compose.onNode(open, useUnmergedTree = true).isDisplayed()
        }
        click(tag = "payment-request-ticket-pay", what = "Pay \$10.00")
        val swipe = compose.onNode(hasTestTag("pay-tray-swipe"), useUnmergedTree = true)
        await("Pay Sam tray") { visible("Pay Sam") && swipe.isDisplayed() }
        swipe.performTouchInput { swipeRight(startX = width * 0.09f, endX = width * 0.96f, durationMillis = 450) }

        await("Paying Sam") { visible("Paying Sam") && visible("Usually a few seconds") }
        ScriptedMode.releasePayment()
        // The tray dismisses 1 s after Paid shows (PaymentSuccessHoldDuration). Check both lines
        // before doing any other work.
        await("Paid confirmation") { visible("Paid") && visible("Payment sent") }
        val paid = ticket and hasContentDescription("1 paid", substring = true) and
            hasContentDescription("You paid \$10.00", substring = true) and
            !hasContentDescription("Pay \$10.00", substring = true)
        await("paid ticket without Pay") {
            !hasText("Payment sent") && compose.onNode(paid, useUnmergedTree = true).isDisplayed() &&
                !hasTag("payment-request-ticket-pay")
        }
    }

    private fun visible(text: String) = compose.onNodeWithText(text, useUnmergedTree = true).isDisplayed()
}
