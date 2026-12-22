package com.flipcash.app.e2e

import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import org.junit.Test

class ScriptedRequestPaySmokeTest : ScriptedUiTest("request-pay") {
    @Test
    fun openRequestPayTray() {
        launch()
        walkOnboarding()
        click(tag = "nav_wallet", what = "Money tab")
        await("Money balance $expectedBalance") { balanceShown() == expectedBalance }
        saveScreenshot("request-balance.png")

        click(tag = "nav_chats", what = "Groups tab")
        clickText("Scripted Group", "Scripted Group row")
        val ticket = hasTestTag("payment-request-ticket") and
            hasContentDescription("Nobody's paid yet", substring = true) and
            hasContentDescription("Pay \$10.00", substring = true)
        await("Sam's open request") {
            compose.onAllNodes(ticket, useUnmergedTree = true)
                .fetchSemanticsNodes(atLeastOneRootRequired = false).size == 1
        }
        saveScreenshot("request-open.png")
        click(tag = "payment-request-ticket-pay", what = "Pay \$10.00")
        await("Pay Sam tray") { hasText("Pay Sam") && hasTag("pay-tray-swipe") }
        saveScreenshot("request-pay.png")
    }
}
