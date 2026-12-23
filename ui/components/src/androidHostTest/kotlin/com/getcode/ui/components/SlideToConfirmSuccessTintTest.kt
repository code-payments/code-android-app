package com.getcode.ui.components

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PixelMap
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.dp
import com.getcode.theme.CodeTheme
import com.getcode.theme.DesignSystem
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.math.abs
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/**
 * Two things read from the pixels of the parked thumb: the success check's colour, and that the loading
 * spinner is drawn and turns. The glyph is not in the semantics, so pixels are the only way to see it.
 *
 * The success check is `textMain` unless a caller passes [successTint]. Withdraw v2 passes the theme's
 * success colour; every other swipe must still draw the check as it always has. Read from the pixels of
 * the parked thumb, since the glyph's tint is not in the semantics.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SlideToConfirmSuccessTintTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private var main: Color = Color.Unspecified
    private var success: Color = Color.Unspecified

    /** [tint] is read inside the composition, where the theme's colours exist; null leaves the default. */
    private fun show(tint: (@Composable () -> Color)? = null): PixelMap {
        composeTestRule.setContent {
            DesignSystem {
                main = CodeTheme.colors.textMain
                success = CodeTheme.colors.textSuccess
                Box(Modifier.width(320.dp)) {
                    val modifier = Modifier.testTag(TAG)
                    if (tint == null) {
                        SlideToConfirm(onConfirm = {}, modifier = modifier, isSuccess = true, label = "Swipe")
                    } else {
                        SlideToConfirm(
                            onConfirm = {},
                            modifier = modifier,
                            isSuccess = true,
                            successTint = tint(),
                            label = "Swipe",
                        )
                    }
                }
            }
        }
        composeTestRule.waitForIdle()
        return composeTestRule.onNodeWithTag(TAG).captureToImage().toPixelMap()
    }

    private fun PixelMap.count(of: Color, tolerance: Float = 0.08f): Int {
        var n = 0
        for (x in 0 until width) for (y in 0 until height) {
            val c = this[x, y]
            if (abs(c.red - of.red) <= tolerance && abs(c.green - of.green) <= tolerance && abs(c.blue - of.blue) <= tolerance) n++
        }
        return n
    }

    @Test
    fun `the check is textMain by default and nothing on the control is green`() {
        val pixels = show()
        assertTrue(pixels.count(main) > 0, "the default check is drawn in textMain")
        assertEquals(0, pixels.count(success), "no success green without the opt-in")
    }

    @Test
    fun `a caller that passes successTint gets a check in that colour`() {
        val pixels = show { CodeTheme.colors.textSuccess }
        assertTrue(pixels.count(success) > 0, "the opted-in check is drawn in the success colour")
    }

    private fun showLoading(): PixelMap {
        composeTestRule.setContent {
            DesignSystem {
                Box(Modifier.width(320.dp)) {
                    SlideToConfirm(onConfirm = {}, modifier = Modifier.testTag(TAG), isLoading = true, label = "Swipe")
                }
            }
        }
        composeTestRule.mainClock.advanceTimeByFrame()
        return frame()
    }

    private fun frame(): PixelMap = composeTestRule.onNodeWithTag(TAG).captureToImage().toPixelMap()

    /**
     * The spinner's pixels as a set of coordinates, so two frames can be told apart cell by cell. The
     * thumb is the second most common colour after the track; the glyph is whatever inside the thumb's
     * box, less a margin for its anti-aliased rim, is not that colour.
     */
    private fun PixelMap.glyph(): Set<Int> {
        val counts = HashMap<Color, Int>()
        for (x in 0 until width) for (y in 0 until height) counts.merge(this[x, y], 1, Int::plus)
        val thumb = counts.entries.sortedByDescending { it.value }[1].key
        var left = width; var right = 0; var top = height; var bottom = 0
        for (x in 0 until width) for (y in 0 until height) if (this[x, y] == thumb) {
            left = minOf(left, x); right = maxOf(right, x); top = minOf(top, y); bottom = maxOf(bottom, y)
        }
        val margin = 24
        val cells = HashSet<Int>()
        for (x in left + margin..right - margin) for (y in top + margin..bottom - margin) {
            val c = this[x, y]
            if (abs(c.red - thumb.red) > 0.08f || abs(c.green - thumb.green) > 0.08f || abs(c.blue - thumb.blue) > 0.08f) {
                cells += y * width + x
            }
        }
        return cells
    }

    // Motion on, the compose clock driven by hand at 60 fps for 1.6 s, a capture every fourth frame. The
    // indeterminate arc grows from a round-capped dot to most of a ring and shrinks back as it turns, so the
    // glyph is on screen in every capture but is only a few dozen pixels at the short end of the cycle.
    @Test
    @Config(qualifiers = "+xxhdpi")
    fun `a parked loading thumb draws a spinner that turns while the clock runs`() {
        composeTestRule.mainClock.autoAdvance = false
        val frames = mutableListOf(showLoading().glyph())
        repeat(25) {
            repeat(4) { composeTestRule.mainClock.advanceTimeBy(16) }
            frames += frame().glyph()
        }
        println("spinner-pixels per capture: ${frames.map { it.size }}")
        assertTrue(frames.all { it.size >= 20 }, "the spinner has pixels in every capture: ${frames.map { it.size }}")
        assertTrue(frames.maxOf { it.size } >= 500, "the arc opens to most of a ring: ${frames.maxOf { it.size }} pixels")
        val distinct = frames.toSet().size
        println("spinner distinct pictures: $distinct of ${frames.size}")
        assertTrue(distinct >= 10, "the spinner turns: $distinct distinct pictures in ${frames.size} captures")
    }

    // The control: the same thumb with the clock held. A held clock sits at the first frame, where the arc is
    // at its shortest, so a still dot can come from the test clock alone: this is that picture. It repeats
    // itself, and the same thumb moves once the clock runs.
    @Test
    @Config(qualifiers = "+xxhdpi")
    fun `with the clock frozen the spinner is the same picture every time`() {
        composeTestRule.mainClock.autoAdvance = false
        val first = showLoading().glyph()
        val again = List(5) { frame().glyph() }
        assertTrue(first.size in 20..100, "a held clock shows the short arc, a dot: ${first.size} pixels")
        assertTrue(again.all { it == first }, "a held clock draws one picture")
        repeat(20) { composeTestRule.mainClock.advanceTimeBy(16) }
        assertNotEquals(first, frame().glyph(), "the same thumb moves once the clock runs")
    }

    private companion object {
        const val TAG = "swipe"
    }
}
