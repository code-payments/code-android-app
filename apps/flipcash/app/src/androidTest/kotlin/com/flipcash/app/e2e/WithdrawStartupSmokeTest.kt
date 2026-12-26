package com.flipcash.app.e2e

import android.content.Context
import android.net.ConnectivityManager
import android.util.Log
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import com.flipcash.app.MainActivity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Startup of the strict `withdraw-dollars` scenario on a device with no network. It reaches Money
 * and checks the seeded balance and the in-process connectivity, and never opens the withdrawal.
 * Select with `-e e2e_scenario withdraw-dollars`.
 */
class WithdrawStartupSmokeTest : ScriptedUiTest("withdraw-dollars") {
    @Test
    fun startsOfflineOnMoney() {
        // An assertion, not an assumption: an online device must fail, not skip.
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val manager = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        assertNull("the device has a network; run this on an offline device", manager.activeNetwork)

        launch()
        walkOnboarding()
        await("Money tab") { hasText("Money") }
        clickText("Money", "Money tab")
        await("Money balance") { hasTag("money_balance") }
        if (!waitFor(stepTimeoutMs) { balanceShown() == expectedBalance }) {
            saveScreenshot("step-failed.png")
            throw AssertionError("Money balance shows '${balanceShown()}', expected $expectedBalance")
        }

        // The device still has no network, so a connected app can only be reaching the scripted server.
        assertNull("the device gained a network during the run", manager.activeNetwork)
        val observer = mainActivity().networkObserver
        assertTrue("the app reports no connection", observer.isConnected)
        assertTrue("the app's connectivity state reports no connection", observer.state.value.connected)

        // Nothing was opened or sent: the withdrawal's own calls are absent from the log.
        for (method in WITHDRAWAL_CALLS) {
            assertEquals("$method was called", 0, ScriptedMode.loggedCalls(method))
        }

        Log.i(TAG, "withdraw startup: on Money, balance $expectedBalance, connected, no withdrawal call")
        // Held on Money so the screen can be captured from outside; nothing is clicked meanwhile.
        waitFor(HOLD_MS) { false }
    }

    private fun mainActivity(): MainActivity {
        var found: MainActivity? = null
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            found = ActivityLifecycleMonitorRegistry.getInstance()
                .getActivitiesInStage(Stage.RESUMED)
                .filterIsInstance<MainActivity>()
                .firstOrNull()
        }
        return checkNotNull(found) { "MainActivity is not resumed" }
    }

    private companion object {
        const val TAG = "WithdrawStartupSmoke"
        const val HOLD_MS = 30_000L

        val WITHDRAWAL_CALLS = listOf(
            "ocp.transaction.v1.Transaction/CanWithdrawToAccount",
            "ocp.transaction.v1.Transaction/StatefulSwapSend",
            "ocp.transaction.v1.Transaction/SubmitIntentSendFunding",
        )
    }
}
