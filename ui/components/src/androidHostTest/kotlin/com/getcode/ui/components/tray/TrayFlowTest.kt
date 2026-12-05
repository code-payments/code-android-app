package com.getcode.ui.components.tray

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** iOS's `TrayFlowTests`: the path, the direction, and what the X does on each step. */
class TrayFlowTest {

    private val flow = TrayFlow("education")

    @Test
    fun `a new flow shows its root with nothing to go back to`() {
        assertEquals(listOf("education"), flow.path)
        assertEquals("education", flow.current)
        assertFalse(flow.canGoBack)
        assertEquals(TrayFlow.Direction.Forward, flow.direction)
    }

    @Test
    fun `pushing moves forward to the new step`() {
        flow.push("address")

        assertEquals(listOf("education", "address"), flow.path)
        assertEquals("address", flow.current)
        assertTrue(flow.canGoBack)
        assertEquals(TrayFlow.Direction.Forward, flow.direction)
    }

    @Test
    fun `going back returns to the previous step and records the direction`() {
        flow.push("address")
        flow.push("confirm")
        flow.back()

        assertEquals("address", flow.current)
        assertEquals(TrayFlow.Direction.Back, flow.direction)
    }

    @Test
    fun `the X goes back a step from the second step on`() {
        var dismissed = false
        flow.push("address")
        flow.close { dismissed = true }

        assertEquals("education", flow.current)
        assertEquals(TrayFlow.Direction.Back, flow.direction)
        assertFalse(dismissed)
    }

    @Test
    fun `the X dismisses on the root`() {
        var dismissed = false
        flow.close { dismissed = true }

        assertTrue(dismissed)
        assertEquals(listOf("education"), flow.path)
    }

    @Test
    fun `going back on the root does nothing`() {
        flow.back()

        assertEquals(listOf("education"), flow.path)
        assertEquals(TrayFlow.Direction.Forward, flow.direction)
    }
}
