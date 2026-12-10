package com.getcode.ui.components.tray

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/** Mirrors iOS's `TrayQueueTests` and `TrayActionSwipeTests`. */
class TrayQueueTest {

    @Test
    fun `the X on the root swaps in the next queued tray instead of dismissing`() {
        val flow = TrayFlow(root = "bob", upcoming = listOf("carol"))
        var dismissed = false

        flow.close { dismissed = true }

        assertFalse(dismissed)
        assertEquals(listOf("carol"), flow.path)
        assertTrue(flow.upcoming.isEmpty())
        assertEquals(1, flow.generation)
    }

    @Test
    fun `the X on the last tray dismisses the sheet`() {
        val flow = TrayFlow(root = "bob", upcoming = listOf("carol"))
        var dismissals = 0

        flow.close { dismissals += 1 }
        flow.close { dismissals += 1 }

        assertEquals(1, dismissals)
        assertEquals("carol", flow.current)
    }

    @Test
    fun `the X still goes back a step before closing the tray`() {
        val flow = TrayFlow(root = "bob", upcoming = listOf("carol"))
        flow.push("bob-fee")

        flow.close {}

        assertEquals(listOf("bob"), flow.path)
        assertEquals(0, flow.generation)
    }

    @Test
    fun `finishing from a later step replaces the whole path with the next tray's root`() {
        val flow = TrayFlow(root = "bob", upcoming = listOf("carol"))
        flow.push("bob-fee")

        flow.finish {}

        assertEquals(listOf("carol"), flow.path)
        assertFalse(flow.canGoBack)
        assertEquals(TrayFlow.Direction.Forward, flow.direction)
    }

    @Test
    fun `a tray queued later shows after the ones already waiting`() {
        val flow = TrayFlow(root = "bob", upcoming = listOf("carol"))
        flow.enqueue("dave")

        flow.finish {}
        flow.finish {}

        assertEquals("dave", flow.current)
    }

    @Test
    fun `the same step in a later tray has a new identity`() {
        val flow = TrayFlow(root = "bob", upcoming = listOf("bob"))
        val before = TrayStepIdentity(generation = flow.generation, step = flow.current)

        flow.finish {}

        assertNotEquals(before, TrayStepIdentity(generation = flow.generation, step = flow.current))
    }

    @Test
    fun `a swipe takes the primary's place`() {
        val swipe = TrayAction.swipe(title = "Swipe to Invite", action = {})
        val primary = TrayAction("Send") {}

        assertEquals(TrayAction.Role.Swipe, swipe.role)
        assertEquals(primary.slot, swipe.slot)
    }

    @Test
    fun `a tap can't ask for the swipe role`() {
        val action = TrayAction("Send", role = TrayAction.Role.Swipe) {}

        assertEquals(TrayAction.Role.Primary, action.role)
    }

    @Test
    fun `each failure is new, so the same copy shakes again`() {
        val first = TrayAction.Failure(title = "Try Again", announcement = "Couldn't send invite. Try again.")
        val second = TrayAction.Failure(title = "Try Again", announcement = "Couldn't send invite. Try again.")

        assertNotEquals(first, second)
    }
}
