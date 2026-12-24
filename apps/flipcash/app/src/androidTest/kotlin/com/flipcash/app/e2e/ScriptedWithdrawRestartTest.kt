package com.flipcash.app.e2e

import android.os.Process
import android.util.Log
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * A withdrawal funded in one process and read in the next, on the same install and the same scripted
 * server state. The tests of a class run in separate instrumentation invocations with nothing cleared
 * between them: `beforeRestart` ends by sealing the run, `afterRestart` opens the app without a login
 * trigger and without a second swipe, and `afterConsumedTicketResets` is a third invocation that must
 * find the ticket gone. Select with `-e e2e_scenario <id>` and `class#method`.
 *
 * A cold launch has no resume screen (Q48): the first tab opens, and a person looks for the withdrawal in
 * Money. So `afterRestart` asserts what Money shows, and which reads the app made, and nothing about the
 * Review, the Still Processing tray or the receipt, which belong to a screen that survived.
 * What each part proves is written to `restart-evidence.txt`: the UI proves the row and the button, the
 * fixture's timeline and the logged reads prove the withdrawal's state.
 *
 * Both main tests assert hard. A wrong scenario argument skips, which the run's XML shows as skipped.
 */
@OptIn(ExperimentalTestApi::class)
abstract class ScriptedWithdrawRestartTest(
    private val scenario: String,
    private val sales: Int,
    private val failure: Failure?,
) : ScriptedWithdrawTest(scenario) {

    /** The tray a failed withdrawal ends on, matched by its title: those trays carry no tags. */
    enum class Failure(val title: String) {
        /** 4.3c */
        SendFailed("Couldn\u2019t Complete Withdrawal"),

        /** 4.3d */
        PartialConversion("Withdrawal Couldn't Be Sent"),
    }

    @Test
    fun beforeRestart() {
        assertFalse("the first process must not be a resumed one", ScriptedMode.isResumed)
        openReview("10")
        swipeToWithdraw()
        assertSubmitting()
        await("Still Processing", timeoutMs = 60_000) { hasText(STILL_PROCESSING) }
        // Let the tray finish fading in, so the capture shows it as a person sees it.
        waitFor(1_000) { false }
        saveScreenshot("restart-before-tray.png")

        assertSent("before the restart")
        assertFalse("a receipt before the restart", hasTag(RECEIPT))
        assertEquals("Resume before the restart", 0, ScriptedMode.loggedCalls(RESUME))
        recordProcess("before")
        // Last: it seals the money calls and writes the one-shot ticket. Nothing may follow it.
        ScriptedMode.prepareRestart(InstrumentationRegistry.getInstrumentation().targetContext)
    }

    @Test
    fun afterRestart() {
        assertTrue("this process continues no earlier run", ScriptedMode.isResumed)
        val atStart = callLog()
        goOffline()
        assertOffline()
        launchResumed()
        recordProcess("after")

        // The app opens on its first tab. Nothing is tapped until it is clear that nothing opened by itself.
        await("the tab bar", timeoutMs = 30_000) { hasTag("nav_wallet") }
        saveScreenshot("restart-first-screen.png")
        assertNothingReopened("on the first screen")
        record("ui first-screen: tab bar up; no Review, 4.2, receipt, failure tray or balance error")
        assertFalse(
            "something from the earlier run opened by itself: ${reopened()}",
            waitFor(3_000) { reopened().isNotEmpty() },
        )

        // A person looks for their withdrawal in Money, through the tab. No other tap follows.
        click("nav_wallet", "Money tab")
        await("Money") { hasTag(MONEY_BALANCE) }
        assertNothingReopened("on Money")
        // Both reads after the one Resume: the lookup of the original attempt and the pending list.
        await("a GetSwap after Resume", timeoutMs = 60_000) { callLog().afterResume().countOf(GET_SWAP) > 0 }
        await("a GetPendingSwaps after Resume", timeoutMs = 60_000) {
            callLog().afterResume().countOf(GET_PENDING) > 0
        }

        if (failure == null) {
            // Finalized by the fixture on resume. An empty Money list alone proves nothing, so the reads
            // came first; the row stays gone and Withdraw stays open across one more Money lookup.
            assertMoney(pending = false, where = "after the reads of a finalized send")
            saveScreenshot("restart-money-finalized.png")
            record("ui money-finalized: row=${hasTag(ROW)} withdrawOpen=${withdrawButton(enabled = true)}")
            assertFalse(
                "Money drifted from a finalized send: ${moneyDeviation(pending = false)}",
                waitFor(HOLD_MS) { moneyDeviation(pending = false) != null },
            )
            assertMoney(pending = false, where = "after one more Money lookup")
        } else {
            await("the Processing row", timeoutMs = 60_000) { hasTag(ROW) }
            assertMoney(pending = true, where = "while the send is unresolved")
            saveScreenshot("restart-money-pending.png")
            record("ui money-pending: row=${hasTag(ROW)} withdrawHeld=${withdrawButton(enabled = false)}")
            // Money looks the withdrawal up every 10 s: hold across one unsettled lookup.
            assertFalse(
                "Money drifted from an unresolved send: ${moneyDeviation(pending = true)}",
                waitFor(HOLD_MS) { moneyDeviation(pending = true) != null },
            )
            assertMoney(pending = true, where = "after one unsettled lookup")
            val beforeRelease = callLog().afterResume()
            assertNoNewMoneyCalls(beforeRelease, "while the send is unresolved")

            ScriptedMode.releaseWithdrawal()
            // The failed state reaches the app by a read, not by the release itself.
            await("a read after the release", timeoutMs = 60_000) {
                val now = callLog().afterResume()
                now.countOf(GET_SWAP) + now.countOf(GET_PENDING) >
                    beforeRelease.countOf(GET_SWAP) + beforeRelease.countOf(GET_PENDING)
            }
            await("the Processing row to clear", timeoutMs = 60_000) { !hasTag(ROW) }
            await("Withdraw open again") { withdrawButton(enabled = true) }
            assertMoney(pending = false, where = "after the failed read")
            saveScreenshot("restart-money-failed-cleared.png")
            record("ui money-failed-cleared: row=${hasTag(ROW)} withdrawOpen=${withdrawButton(enabled = true)}")
            assertFalse(
                "Money drifted after the failed read: ${moneyDeviation(pending = false)}",
                waitFor(5_000) { moneyDeviation(pending = false) != null },
            )
        }

        // Nothing was sent, funded, signed in or logged on top of the first process's calls.
        val log = callLog()
        val after = log.afterResume()
        assertSent("after the restart")
        assertEquals("the run resumes once", 1, log.countOf(RESUME))
        assertTrue("no GetSwap after Resume", after.countOf(GET_SWAP) > 0)
        assertTrue("no GetPendingSwaps after Resume", after.countOf(GET_PENDING) > 0)
        assertNoNewMoneyCalls(after, "after Resume")
        assertEquals("a login after Resume", 0, after.countOf(LOGIN))
        assertEquals("creates changed over the restart", atStart.creates(), log.creates())
        assertEquals("intents and fundings changed over the restart", atStart.intents(), log.intents())
        recordCalls(log, after)
        assertNothingReopened("at the end")
        assertOffline()
    }

    /** The next launch after [afterRestart] spent the ticket: it starts a new run, not the old one. */
    @Test
    fun afterConsumedTicketResets() {
        assertEquals("the scenario is not armed", scenario, ScriptedMode.armedScenarioId)
        assertFalse("a spent ticket resumed the run", ScriptedMode.isResumed)
        val ticket = File(InstrumentationRegistry.getInstrumentation().targetContext.dataDir, TICKET)
        assertFalse("a ticket is left behind", ticket.exists())
        val log = callLog()
        assertEquals("the log carries the earlier run's Resume", 0, log.countOf(RESUME))
        assertEquals("the log carries the earlier run's calls", emptyList<String>(), log.filter(::isMoneyCall))
        assertEquals("the log carries the earlier run's send", 0, ScriptedMode.loggedCalls(SEND))
        record("reset: resumed=${ScriptedMode.isResumed} ticket=${ticket.exists()} resumes=${log.countOf(RESUME)} lines=${log.size}")
    }

    /**
     * The calls a run of this scenario makes once, counted over the whole log. The log carries the first
     * process's lines into the second, so a count that grew after the restart is a new money request.
     */
    private fun assertSent(where: String) {
        assertEquals("sales $where", sales, ScriptedMode.loggedCalls(SALE))
        assertEquals("sale fundings $where", sales, ScriptedMode.loggedCalls(SALE_FUNDING))
        assertEquals("sends $where", 1, ScriptedMode.loggedCalls(SEND))
        assertEquals("send fundings $where", 1, ScriptedMode.loggedCalls(SEND_FUNDING))
    }

    /** No swap or intent request after Resume, and no sign-in: the restarted app only reads. */
    private fun assertNoNewMoneyCalls(afterResume: List<String>, where: String) {
        assertEquals("a swap or intent request $where", emptyList<String>(), afterResume.filter(::isMoneyCall))
        assertEquals("a login $where", 0, afterResume.countOf(LOGIN))
    }

    /** What is on screen that belongs to the earlier process's screens, or to a balance error. */
    private fun reopened(): List<String> = buildList {
        for (tag in FLOW_TAGS) if (hasTag(tag)) add("tag $tag")
        for (text in listOf(WARNING, STILL_PROCESSING, INSUFFICIENT, *Failure.entries.map { it.title }.toTypedArray())) {
            if (hasText(text)) add("text $text")
        }
        if (compose.onAllNodesWithContentDescription(SWIPE).fetchSemanticsNodes(atLeastOneRootRequired = false).isNotEmpty()) {
            add("a swipe")
        }
    }

    private fun assertNothingReopened(where: String) {
        assertEquals("a screen from the earlier run, or a balance error, is up $where", emptyList<String>(), reopened())
    }

    /** Null while Money shows the expected state; otherwise what differs, or what was reopened. */
    private fun moneyDeviation(pending: Boolean): String? {
        val row = hasTag(ROW)
        val held = withdrawButton(enabled = false)
        val open = withdrawButton(enabled = true)
        reopened().takeIf { it.isNotEmpty() }?.let { return "reopened $it" }
        return when {
            row != pending -> "Processing row present=$row, expected $pending"
            pending && !held -> "Withdraw is not held while the send is unresolved (open=$open)"
            !pending && !open -> "Withdraw is not open (held=$held)"
            else -> null
        }
    }

    private fun assertMoney(pending: Boolean, where: String) {
        val deviation = moneyDeviation(pending)
        assertTrue("Money $where: $deviation", deviation == null)
    }

    private fun callLog(): List<String> {
        ScriptedMode.exportLog()
        val dir = checkNotNull(ScriptedMode.exportDir) { "no output directory to read the call log from" }
        return File(dir, "scripted-calls.log").readLines()
    }

    /** The lines strictly after the run's one Resume. */
    private fun List<String>.afterResume(): List<String> {
        assertEquals("the run resumes once", 1, countOf(RESUME))
        return drop(indexOfFirst { it.startsWith("$RESUME ") } + 1)
    }

    private fun List<String>.countOf(method: String) = count { it.startsWith("$method ") }

    /** Raw creates: every StatefulSwap request, whatever its outcome. */
    private fun List<String>.creates() = count { it.startsWith(CREATE_PREFIX) }

    /** Raw intents and fundings: every SubmitIntent request, whatever its outcome. */
    private fun List<String>.intents() = count { it.startsWith(INTENT_PREFIX) }

    private fun isMoneyCall(line: String) = line.startsWith(CREATE_PREFIX) || line.startsWith(INTENT_PREFIX)

    /** Public facts only: the process id and what the log held. No key, address or amount. */
    private fun recordProcess(phase: String) {
        val line = "phase=$phase pid=${Process.myPid()} resumed=${ScriptedMode.isResumed} " +
            "moneyCalls=${ScriptedMode.loggedMoneyCalls().size}"
        Log.i(TAG, "restart $line")
        ScriptedMode.exportDir?.let { File(it, "restart-process-$phase.txt").writeText("$line\n") }
    }

    /** Counts over the whole log and strictly after Resume. Method names only. */
    private fun recordCalls(log: List<String>, after: List<String>) {
        record(
            "calls resumeLine=${log.indexOfFirst { it.startsWith("$RESUME ") } + 1} lines=${log.size} " +
                "postResume: getSwap=${after.countOf(GET_SWAP)} getPendingSwaps=${after.countOf(GET_PENDING)} " +
                "creates=${after.count { it.startsWith(CREATE_PREFIX) }} " +
                "intents=${after.count { it.startsWith(INTENT_PREFIX) }} logins=${after.countOf(LOGIN)} " +
                "whole: creates=${log.creates()} intents=${log.intents()} " +
                "sales=${log.countOf(SALE)} saleFundings=${log.countOf(SALE_FUNDING)} " +
                "sends=${log.countOf(SEND)} sendFundings=${log.countOf(SEND_FUNDING)}",
        )
        record(
            "fixture resume=${if (failure == null) "finalized" else "submitting"}" +
                (failure?.let { " release=failed (${it.name})" } ?: "") +
                ": the state of the original send is proven by this timeline and the reads above, not by the UI",
        )
        val shown =
            if (failure == null) {
                "no Processing row and Withdraw enabled after the post-Resume reads"
            } else {
                "Processing row and held Withdraw while unresolved; row gone and Withdraw enabled after the release"
            }
        record("ui-proves: $shown; no receipt, tray, Review or balance error was up (Q48: no resume screen)")
    }

    private fun record(line: String) {
        Log.i(TAG, "restart $line")
        ScriptedMode.exportDir?.let { File(it, "restart-evidence.txt").appendText("$line\n") }
    }

    private companion object {
        const val RECEIPT = "withdraw-receipt-title"
        const val ROW = "money_processing_withdrawal"
        const val STILL_PROCESSING = "Still Processing"
        const val INSUFFICIENT = "Insufficient Balance"
        const val TICKET = "scripted-restart.ticket"
        const val HOLD_MS = 12_000L
        const val CREATE_PREFIX = "ocp.transaction.v1.Transaction/StatefulSwap"
        const val INTENT_PREFIX = "ocp.transaction.v1.Transaction/SubmitIntent"
        const val SALE = "ocp.transaction.v1.Transaction/StatefulSwapSale"
        const val SALE_FUNDING = "ocp.transaction.v1.Transaction/SubmitIntentSaleFunding"
        const val SEND = "ocp.transaction.v1.Transaction/StatefulSwapSend"
        const val SEND_FUNDING = "ocp.transaction.v1.Transaction/SubmitIntentSendFunding"
        const val GET_SWAP = "ocp.transaction.v1.Transaction/GetSwap"
        const val GET_PENDING = "ocp.transaction.v1.Transaction/GetPendingSwaps"
        const val RESUME = "scripted.session/Resume"
        const val LOGIN = "flipcash.account.v1.Account/Login"
    }
}

/** 10.00 in Dollars, funded and then settled by the restarted process. */
class ScriptedWithdrawRestartSuccessTest :
    ScriptedWithdrawRestartTest("withdraw-restart-success", sales = 0, failure = null)

/** 10.00 from another currency: one sale into Dollars, then the send, settled after the restart. */
class ScriptedWithdrawRestartSuccessConvertedTest :
    ScriptedWithdrawRestartTest("withdraw-restart-success-converted", sales = 1, failure = null)

/** 10.00 in Dollars, still unresolved after the restart, then failed on release. */
class ScriptedWithdrawRestartFailedTest :
    ScriptedWithdrawRestartTest(
        "withdraw-restart-failed", sales = 0, failure = ScriptedWithdrawRestartTest.Failure.SendFailed,
    )

/** One sale then the send; failed after the restart, with the conversion kept in Dollars. */
class ScriptedWithdrawRestartFailedConvertedTest :
    ScriptedWithdrawRestartTest(
        "withdraw-restart-failed-converted", sales = 1, failure = ScriptedWithdrawRestartTest.Failure.PartialConversion,
    )
