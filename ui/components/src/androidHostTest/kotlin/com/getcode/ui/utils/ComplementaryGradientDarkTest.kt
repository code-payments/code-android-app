package com.getcode.ui.utils

import androidx.compose.ui.graphics.Color
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** [readableOnDarkGround]: a palette stop lifted until a name in it reads on a dark ground. */
class ComplementaryGradientDarkTest {

    @Test
    fun `every hue's name reads at 4_5 to 1 on dark grounds up to a lit quote panel`() {
        // From black up to about the luminance of a quote panel inside a dark sent bubble.
        for (ground in listOf(0.0, 0.03, 0.06, 0.1)) {
            for (hue in 0 until 360) {
                // The palette's middle stop: saturation 0.75 x 0.95, value 0.85.
                val middle = Color.hsv(hue.toFloat(), 0.75f * 0.95f, 0.85f)
                val (r, g, b) = liftedForDarkGround(
                    middle.red.toDouble(), middle.green.toDouble(), middle.blue.toDouble(), ground,
                )
                val ratio = contrast(relativeLuminance(r, g, b), ground)
                assertTrue("hue $hue on $ground is $ratio:1", ratio >= 4.5)
            }
        }
    }

    @Test
    fun `a name that already reads is left as it is`() {
        val middle = Color.hsv(60f, 0.75f * 0.95f, 0.85f)
        val ground = Color.hsv(0f, 0f, 0.05f)
        assertEquals(middle, middle.readableOnDarkGround(ground))
    }

    @Test
    fun `lifting keeps the colour's alpha and leans it toward white, not another hue`() {
        val middle = Color.hsv(265f, 0.75f * 0.95f, 0.85f)
        val lifted = middle.readableOnDarkGround(Color.hsv(215f, 0.6f, 0.4f))
        assertEquals(middle.alpha, lifted.alpha, 0f)
        // Blue stays the strongest channel and red stays above green.
        assertTrue(lifted.blue >= lifted.red && lifted.red >= lifted.green)
        assertTrue(lifted.red > middle.red && lifted.green > middle.green)
    }
}
