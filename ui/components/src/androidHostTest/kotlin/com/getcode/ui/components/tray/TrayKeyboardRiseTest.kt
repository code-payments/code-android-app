package com.getcode.ui.components.tray

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.test.junit4.createComposeRule
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * A step that raises the keyboard shrinks the card, and the keyboard lifts it about 0.17 s later.
 * Left alone the card's top drops with the shrink and then rises with the lift. With the page's
 * cue the surface holds the old height less the lift so far, so the top only ever rises.
 */
@RunWith(RobolectricTestRunner::class)
class TrayKeyboardRiseTest {

    @get:Rule
    val composeRule = createComposeRule()

    private val resize = TrayResizeState()
    private var lift by mutableFloatStateOf(0f)

    private val big = 1_000
    private val small = 700

    private fun open() {
        composeRule.mainClock.autoAdvance = false
        resize.imeLift = { lift }
        resize.record(big)
        composeRule.setContent {
            LaunchedEffect(resize) { resize.run(tween(350, easing = FastOutSlowInEasing)) }
        }
        repeat(3) { composeRule.mainClock.advanceTimeByFrame() }
    }

    private fun step(to: Int) {
        resize.record(to)
        Snapshot.sendApplyNotifications()
    }

    /** The card's top edge, measured up from the card's bottom edge on the screen. */
    private fun top() = resize.surfaceHeight() + lift

    @Test
    fun `without a cue the card drops before the keyboard lifts it`() {
        open()
        step(small)
        composeRule.mainClock.advanceTimeBy(160)

        assertTrue(top() < big - 100, "the surface did not shrink ahead of the keyboard")
    }

    @Test
    fun `with a cue the top never drops while the keyboard comes`() {
        open()
        resize.expectKeyboard()
        step(small)

        var lowest = Float.MAX_VALUE
        var clock = 0L
        while (clock <= 1_200) {
            // The keyboard starts 170 ms in and rises 300 px over 250 ms.
            lift = ((clock - 170).coerceIn(0, 250) / 250f) * 300f
            lowest = minOf(lowest, top())
            Snapshot.sendApplyNotifications()
            composeRule.mainClock.advanceTimeBy(16)
            clock += 16
        }

        assertTrue(lowest >= big - 1f, "the top dropped to ${big - lowest} px below where it started")
        assertEquals(small.toFloat(), resize.surfaceHeight())
        assertEquals(small, resize.held)
    }

    @Test
    fun `a keyboard that covers less than the shrink leaves one monotonic drop`() {
        open()
        resize.expectKeyboard()
        step(small)

        var previous = Float.MAX_VALUE
        var worstRise = 0f
        var clock = 0L
        while (clock <= 1_000) {
            // The keyboard starts 170 ms in and rises only 200 px of the 300 px shrink.
            lift = ((clock - 170).coerceIn(0, 250) / 250f) * 200f
            val top = top()
            worstRise = maxOf(worstRise, top - previous)
            previous = top
            Snapshot.sendApplyNotifications()
            composeRule.mainClock.advanceTimeBy(16)
            clock += 16
        }

        assertTrue(worstRise <= 0.5f, "the top rose by $worstRise px")
        assertEquals(small.toFloat(), resize.surfaceHeight())
        assertEquals(small, resize.held)
        assertEquals((small + 200).toFloat(), top())
    }

    @Test
    fun `with a cue and no keyboard the card eases down once the grace lapses`() {
        open()
        resize.expectKeyboard()
        step(small)

        composeRule.mainClock.advanceTimeBy(300)
        assertTrue(resize.surfaceHeight() > small + 100, "the surface did not wait for the keyboard")
        assertEquals(big, resize.held)

        composeRule.mainClock.advanceTimeBy(1_500)
        assertEquals(small.toFloat(), resize.surfaceHeight())
        assertEquals(small, resize.held)
    }

    @Test
    fun `a cue that no resize takes does not clamp a later one`() {
        open()
        resize.expectKeyboard()
        Snapshot.sendApplyNotifications()
        composeRule.mainClock.advanceTimeBy(1_200)
        step(small)
        composeRule.mainClock.advanceTimeBy(160)

        assertTrue(top() < big - 100, "a stale cue held the surface")
    }
}
