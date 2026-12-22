package com.flipcash.app.e2e

import org.junit.Test

/** Select with -e e2e_scenario scripted-base. The default invocation runs chat instead. */
class ScriptedBaseSmokeTest : ScriptedUiTest("scripted-base") {
    @Test
    fun baseBalance() {
        launch()
        walkOnboarding()
        await("Money tab") { hasText("Money") }
        clickText("Money", "Money tab")
        await("Money balance") { hasTag("money_balance") }
        if (!waitFor(stepTimeoutMs) { balanceShown() == expectedBalance }) {
            saveScreenshot("step-failed.png")
            throw AssertionError("Money balance shows '${balanceShown()}', expected $expectedBalance")
        }
        click("nav_chats", "Groups tab")
        await("Groups list") { hasTag("chat_list") }
    }
}
