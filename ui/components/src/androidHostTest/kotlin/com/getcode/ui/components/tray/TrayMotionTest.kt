package com.getcode.ui.components.tray

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Which way the shared axis runs: back when the old step has left the path or the new one sits before it. */
class TrayMotionTest {

    private enum class Step { Root, Middle, Last }

    @Test
    fun `a push runs the axis forward`() {
        val flow = TrayFlow(Step.Root)
        flow.push(Step.Middle)

        assertFalse(flow.isBack(Step.Root, Step.Middle))
    }

    @Test
    fun `a pop runs the axis back`() {
        val flow = TrayFlow(Step.Root)
        flow.push(Step.Middle)
        flow.back()

        assertTrue(flow.isBack(Step.Middle, Step.Root))
    }

    @Test
    fun `a back scrub runs the axis back before the step changes`() {
        val flow = TrayFlow(Step.Root)
        flow.push(Step.Middle)
        flow.push(Step.Last)

        // The gesture seeks toward the previous step while both are still on the path.
        assertTrue(flow.isBack(Step.Last, Step.Middle))
    }
}
