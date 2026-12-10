package com.getcode.ui.components

import com.getcode.theme.SwipeMetrics
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Mirrors iOS's `SwipeCommitTests`: success hold ordering, cancellation, in-flight, and failures. */
class SwipeCommitTest {

    private class Recorder {
        val events = mutableListOf<String>()
        val washedDuringHold = mutableListOf<Boolean>()
        val phaseDuringHold = mutableListOf<SwipeCommit.Phase>()
        val holdsTrayDuringHold = mutableListOf<Boolean>()
        lateinit var commit: SwipeCommit
        var sleepError: Throwable? = null

        fun makeCommit(): SwipeCommit {
            val c = SwipeCommit { millis ->
                events.add("hold $millis")
                washedDuringHold.add(commit.isWashed)
                phaseDuringHold.add(commit.phase)
                holdsTrayDuringHold.add(commit.holdsTray)
                sleepError?.let { throw it }
            }
            commit = c
            return c
        }
    }

    private class OtherError : Exception()

    @Test
    fun `the check holds for a second before the completion runs, and a second after`() = runTest {
        val recorder = Recorder()
        val commit = recorder.makeCommit()
        var phaseDuringCompletion: SwipeCommit.Phase? = null

        commit.send(
            retries = false,
            action = { recorder.events.add("action") },
            completion = {
                recorder.events.add("completion")
                phaseDuringCompletion = commit.phase
            },
        )

        assertEquals(
            listOf(
                "action",
                "hold ${SwipeMetrics.SuccessHoldMillis}",
                "completion",
                "hold ${SwipeMetrics.SuccessRestMillis}",
            ),
            recorder.events,
        )
        assertEquals(SwipeCommit.Phase.Success, phaseDuringCompletion)
        assertEquals(SwipeCommit.Phase.Normal, commit.phase)
    }

    @Test
    fun `a hold cut short skips the completion`() = runTest {
        val recorder = Recorder()
        recorder.sleepError = CancellationException("cancelled")
        val commit = recorder.makeCommit()

        commit.send(
            retries = false,
            action = {},
            completion = { recorder.events.add("completion") },
        )

        assertFalse(recorder.events.contains("completion"))
        assertEquals(SwipeCommit.Phase.Normal, commit.phase)
    }

    @Test
    fun `the send counts as in flight while it runs and while its check shows`() = runTest {
        val recorder = Recorder()
        val commit = recorder.makeCommit()
        var inFlightDuringAction = false

        commit.send(
            retries = false,
            action = { inFlightDuringAction = commit.isInFlight },
            completion = null,
        )

        assertTrue(inFlightDuringAction)
        assertTrue(recorder.phaseDuringHold.all { it == SwipeCommit.Phase.Success })
        assertFalse(commit.isInFlight)
    }

    @Test
    fun `with a retry, a failed send returns the thumb to rest under the retry title`() = runTest {
        val recorder = Recorder()
        val commit = recorder.makeCommit()

        commit.send(retries = true, action = { throw SwipeControlFailure() }, completion = null)

        assertEquals(SwipeCommit.Phase.Normal, commit.phase)
        assertTrue(commit.offersRetry)
        assertEquals(1, commit.failures)
        assertEquals(listOf(SwipeCommit.Phase.Normal), recorder.phaseDuringHold)
        assertEquals(listOf(true), recorder.washedDuringHold)
        assertFalse(commit.isWashed)
    }

    @Test
    fun `without a retry, a failed send shows the cross for the hold, then resets`() = runTest {
        val recorder = Recorder()
        val commit = recorder.makeCommit()

        commit.send(retries = false, action = { throw SwipeControlFailure() }, completion = null)

        assertEquals(listOf(SwipeCommit.Phase.Failure), recorder.phaseDuringHold)
        assertEquals(SwipeCommit.Phase.Normal, commit.phase)
        assertFalse(commit.offersRetry)
        assertEquals(1, commit.failures)
    }

    @Test
    fun `any other error resets silently`() = runTest {
        val recorder = Recorder()
        val commit = recorder.makeCommit()

        commit.send(retries = true, action = { throw OtherError() }, completion = null)

        assertTrue(recorder.events.isEmpty())
        assertEquals(SwipeCommit.Phase.Normal, commit.phase)
        assertEquals(0, commit.failures)
        assertFalse(commit.offersRetry)
    }

    @Test
    fun `a send that succeeds after a failure drops the retry title`() = runTest {
        val recorder = Recorder()
        val commit = recorder.makeCommit()

        commit.send(retries = true, action = { throw SwipeControlFailure() }, completion = null)
        commit.send(retries = true, action = {}, completion = null)

        assertFalse(commit.offersRetry)
        assertEquals(1, commit.failures)
    }

    @Test
    fun `a send holds its tray only until its action returns, so its completion can move the tray on`() = runTest {
        val recorder = Recorder()
        val commit = recorder.makeCommit()
        var heldDuringAction = false
        var heldDuringCompletion = true

        commit.send(
            retries = false,
            action = { heldDuringAction = commit.holdsTray },
            completion = { heldDuringCompletion = commit.holdsTray },
        )

        assertTrue(heldDuringAction)
        assertFalse(heldDuringCompletion)
        assertFalse(commit.holdsTray)
    }

    @Test
    fun `with a retry, a failed send holds its tray until a send succeeds`() = runTest {
        assertFailureHoldsTrayUntilSuccess(retries = true, phaseDuringFailure = SwipeCommit.Phase.Normal)
    }

    @Test
    fun `without a retry, a failed send holds its tray through the cross and after, until a send succeeds`() = runTest {
        assertFailureHoldsTrayUntilSuccess(retries = false, phaseDuringFailure = SwipeCommit.Phase.Failure)
    }

    private suspend fun assertFailureHoldsTrayUntilSuccess(retries: Boolean, phaseDuringFailure: SwipeCommit.Phase) {
        val recorder = Recorder()
        val commit = recorder.makeCommit()
        var heldDuringCompletion = true

        commit.send(retries = retries, action = { throw SwipeControlFailure() }, completion = null)
        assertEquals(listOf(phaseDuringFailure), recorder.phaseDuringHold)
        assertEquals(listOf(true), recorder.holdsTrayDuringHold, "the failure's hold let the tray go")
        assertEquals(SwipeCommit.Phase.Normal, commit.phase)
        assertTrue(commit.holdsTray, "a failed send let its tray go once the thumb was back at rest")

        recorder.holdsTrayDuringHold.clear()
        commit.send(retries = retries, action = {}, completion = { heldDuringCompletion = commit.holdsTray })
        assertEquals(listOf(false, false), recorder.holdsTrayDuringHold, "the check held the tray")
        assertFalse(heldDuringCompletion)
        assertFalse(commit.holdsTray)
    }
}
