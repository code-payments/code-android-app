package com.flipcash.app.tipping.internal.search

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class GroupSearchFieldPlacementTest {
    private val rest = 200f
    private val docked = 80f
    private val height = 120f

    private fun place(rise: Float, slotOffset: Float) =
        groupSearchFieldPlacement(rest, docked, rise, slotOffset, height)

    @Test
    fun `at rest the field sits on its slot`() {
        val p = place(rise = 0f, slotOffset = 50f)
        assertEquals(250f, p.top)
        assertEquals(1f, p.alpha)
        assertFalse(p.hidden)
    }

    @Test
    fun `scrolling carries the field past the bar instead of pinning it`() {
        val partly = place(rise = 0f, slotOffset = -60f)
        assertEquals(140f, partly.top)
        assertEquals(0.5f, partly.alpha)
        assertEquals(rest, partly.clipTop)

        val gone = place(rise = 0f, slotOffset = -height)
        assertTrue(gone.hidden)
        assertEquals(0f, gone.alpha)
        assertTrue(gone.top + height < 0f, "out of the screen, so out of reach of touches")
    }

    @Test
    fun `the search docks the field whether the slot is on screen or scrolled away`() {
        assertEquals(docked, place(rise = 1f, slotOffset = 0f).top)
        assertEquals(docked, place(rise = 1f, slotOffset = 30f - 400f).top)
        assertEquals(1f, place(rise = 1f, slotOffset = -400f).alpha)
        assertEquals(0f, place(rise = 1f, slotOffset = -400f).clipTop)
    }

    @Test
    fun `the field stays on its slot while the search lifts the list`() {
        for (rise in listOf(0.25f, 0.5f, 0.75f)) {
            val lift = (rest - docked) * rise
            assertEquals(rest + 40f - lift, place(rise, slotOffset = 40f).top, 0.001f)
        }
    }

    @Test
    fun `a scrolled field comes down to the dock without jumping`() {
        val tops = (0..10).map { place(it / 10f, slotOffset = -300f).top }
        assertTrue(tops.zipWithNext().all { (a, b) -> b >= a }, "moves one way: $tops")
        assertEquals(docked, tops.last())
    }
}
