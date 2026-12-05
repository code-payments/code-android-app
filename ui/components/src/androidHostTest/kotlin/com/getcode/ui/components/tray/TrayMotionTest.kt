package com.getcode.ui.components.tray

import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.VectorConverter
import androidx.compose.animation.core.spring
import kotlin.math.PI
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.test.Test
import kotlin.test.assertEquals

/** The springs follow the tokens' model, and a delayed spring holds still for its delay. */
class TrayMotionTest {

    /** `stiffness = (2π / duration)²`, the shared tokens' conversion from iOS's duration. */
    private fun stiffness(duration: Double): Int = (2 * PI / duration).pow(2).roundToInt()

    @Test
    fun `the springs are iOS's durations converted`() {
        assertEquals(stiffness(0.35), TrayMotion.Resize.stiffness.roundToInt())
        assertEquals(Spring.DampingRatioNoBouncy, TrayMotion.Resize.dampingRatio)
        assertEquals(stiffness(0.27), TrayMotion.CONTENT_IN_STIFFNESS.roundToInt())
        assertEquals(stiffness(0.20), TrayMotion.CONTENT_OUT_STIFFNESS.roundToInt())
        assertEquals(stiffness(0.17), TrayMotion.LABEL_OUT_STIFFNESS.roundToInt())
        assertEquals(stiffness(0.34), TrayMotion.LABEL_IN_STIFFNESS.roundToInt())
        assertEquals(1f - 0.1f, TrayMotion.LABEL_IN_DAMPING)
    }

    @Test
    fun `a delayed spring holds its start for the delay, then runs the spring`() {
        val inner = spring<Float>(stiffness = TrayMotion.CONTENT_IN_STIFFNESS)
        val spec = delayed(50, inner).vectorize(Float.VectorConverter)
        val plain = inner.vectorize(Float.VectorConverter)
        val from = Float.VectorConverter.convertToVector(0f)
        val to = Float.VectorConverter.convertToVector(1f)
        val still = Float.VectorConverter.convertToVector(0f)

        assertEquals(0f, spec.getValueFromNanos(40_000_000L, from, to, still).value)
        assertEquals(
            plain.getValueFromNanos(30_000_000L, from, to, still).value,
            spec.getValueFromNanos(80_000_000L, from, to, still).value,
        )
        assertEquals(
            plain.getDurationNanos(from, to, still) + 50_000_000L,
            spec.getDurationNanos(from, to, still),
        )
    }
}
