package com.flipcash.shared.chat.ui.media

import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.unit.IntSize
import kotlin.test.Test
import kotlin.test.assertEquals

class AttachCardGeometryTest {
    @Test
    fun `card is 58 percent of the screen, rounded`() {
        assertEquals(1393f, cardHeight(screenHeightPx = 2402f, fallbackPx = 480f))
    }

    @Test
    fun `an unmeasured screen falls back`() {
        assertEquals(480f, cardHeight(screenHeightPx = 0f, fallbackPx = 480f))
    }

    @Test
    fun `card stands inset from the sides and above the bottom inset`() {
        val rect = cardRect(width = 1200f, height = 2400f, insetPx = 30f, bottomInsetPx = 80f, heightPx = 1392f)
        assertEquals(30f, rect.left)
        assertEquals(1170f, rect.right)
        assertEquals(2320f, rect.bottom)
        assertEquals(928f, rect.top)
    }

    @Test
    fun `card never grows taller than the room above the bottom inset`() {
        val rect = cardRect(width = 1200f, height = 400f, insetPx = 30f, bottomInsetPx = 80f, heightPx = 1000f)
        assertEquals(0f, rect.top)
        assertEquals(320f, rect.bottom)
    }

    // Seeker: 1200 x 2670, 12dp = 36px, nav bar 72px. The card does not depend on the keyboard.
    @Test
    fun `card spans the full width with equal insets and covers the composer`() {
        val rect = cardRect(width = 1200f, height = 2670f, insetPx = 24f, bottomInsetPx = 24f + 72f, heightPx = cardHeight(2670f, 480f))
        assertEquals(24f, rect.left)
        assertEquals(1200f - 24f, rect.right)
        assertEquals(2670f - 96f, rect.bottom)
        assertEquals(1549f, rect.height)
    }

    @Test
    fun `menu tracks the leading button corner as the keyboard moves in either direction`() {
        for (bottom in listOf(760f, 472f, 360f, 622f)) {
            val plus = Rect(40f, bottom - 30f, 70f, bottom)
            val size = IntSize(240, 140)
            assertEquals(Rect(40f, bottom - 140f, 280f, bottom), attachMenuRect(plus, size, rtl = false))
            val mirrored = Rect(342f, bottom - 30f, 372f, bottom)
            assertEquals(Rect(132f, bottom - 140f, 372f, bottom), attachMenuRect(mirrored, size, rtl = true))
        }
    }
}
