package com.getcode.ui.components.tray

import androidx.compose.runtime.snapshots.Snapshot
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Mirrors iOS's `TrayHandOffTests`. Each test launches [TrayHandOff.advance] where `TrayStack`'s
 * effect would, on a change of the flow's generation, and drives the sheet's cycle with a fake
 * that swaps at once.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class TrayHandOffTest {

    private val swapAtOnce: suspend (swap: () -> Unit) -> Unit = { swap -> swap() }

    @Test
    fun `a tray its send holds stays up when the queue moves on`() = runTest {
        val flow = TrayFlow("bob")
        val handOff = TrayHandOff(flow.generation)

        handOff.isHeldBySend = true
        flow.replace("carol")
        backgroundScope.launch { handOff.advance(flow, swapAtOnce) }
        settle()

        assertEquals(0, handOff.presentedGeneration, "bob's tray was let go while its send held it")
        assertFalse(handOff.isCycling)
    }

    @Test
    fun `the X on a held tray lets it go to the queued tray, and closes nothing past it`() = runTest {
        val flow = TrayFlow("bob", upcoming = listOf("dave"))
        val handOff = TrayHandOff(flow.generation)
        var dismissals = 0

        handOff.isHeldBySend = true
        flow.replace("carol")
        backgroundScope.launch { handOff.advance(flow, swapAtOnce) }
        settle()
        handOff.close(flow) { dismissals += 1 }
        settle()

        assertPresents(handOff, flow, "carol")
        assertEquals(listOf("carol"), flow.path)
        assertEquals(listOf("dave"), flow.upcoming)
        assertEquals(0, dismissals)
    }

    @Test
    fun `the X on the presented tray closes it to the next queued tray`() = runTest {
        val flow = TrayFlow("bob", upcoming = listOf("carol"))
        val handOff = TrayHandOff(flow.generation)
        var dismissals = 0

        handOff.close(flow) { dismissals += 1 }
        backgroundScope.launch { handOff.advance(flow, swapAtOnce) }
        settle()

        assertPresents(handOff, flow, "carol")
        assertEquals(0, dismissals)
    }

    @Test
    fun `one X on a tray its failed send holds closes it to the next queued tray`() = runTest {
        val flow = TrayFlow("bob", upcoming = listOf("carol", "dave"))
        val handOff = TrayHandOff(flow.generation)
        var dismissals = 0

        handOff.isHeldBySend = true
        handOff.close(flow) { dismissals += 1 }
        // TrayStack advances when the flow's generation changes.
        backgroundScope.launch { handOff.advance(flow, swapAtOnce) }
        settle()

        assertPresents(handOff, flow, "carol")
        assertEquals(listOf("dave"), flow.upcoming)
        assertEquals(0, dismissals)
    }

    @Test
    fun `the X's back step doesn't release the hold`() = runTest {
        val flow = TrayFlow("bob", upcoming = listOf("carol"))
        val handOff = TrayHandOff(flow.generation)

        flow.push("bob-confirm")
        handOff.isHeldBySend = true
        handOff.close(flow) {}
        flow.replace("dave")
        backgroundScope.launch { handOff.advance(flow, swapAtOnce) }
        settle()

        // Only an X that moves the sheet to another tray releases it. On screen, the back step also
        // drops the failed step's swipe, and its hold with it; this checks the release alone.
        assertEquals(0, handOff.presentedGeneration, "the back step released the hold")
        assertFalse(handOff.isCycling)
    }

    @Test
    fun `the X does nothing while a hand-off runs`() = runTest {
        val flow = TrayFlow("bob", upcoming = listOf("carol", "dave"))
        val handOff = TrayHandOff(flow.generation)
        val sheetDown = CompletableDeferred<Unit>()

        flow.finish {}
        backgroundScope.launch {
            handOff.advance(flow) { swap ->
                sheetDown.await()
                swap()
            }
        }
        settle()
        assertTrue(handOff.isCycling)
        handOff.close(flow) {}
        sheetDown.complete(Unit)
        settle()

        assertEquals(listOf("carol"), flow.path)
        assertEquals(listOf("dave"), flow.upcoming)
        assertFalse(handOff.isCycling)
    }

    /** Delivers state changes to the hand-off's wait, as a frame does, and runs what they wake. */
    private fun TestScope.settle() {
        repeat(3) {
            Snapshot.sendApplyNotifications()
            runCurrent()
        }
    }

    private fun assertPresents(handOff: TrayHandOff, flow: TrayFlow<String>, root: String) {
        assertEquals(flow.generation, handOff.presentedGeneration, "the hand-off never ran")
        assertEquals(root, flow.current)
        assertFalse(handOff.isCycling)
    }
}
