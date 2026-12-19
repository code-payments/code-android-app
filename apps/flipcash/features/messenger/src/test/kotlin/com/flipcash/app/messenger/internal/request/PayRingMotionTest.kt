package com.flipcash.app.messenger.internal.request

import kotlin.test.Test
import kotlin.test.assertEquals

class PayRingMotionTest {

    @Test
    fun `the paying arc is a 300 degree sweep`() {
        assertEquals(300f, PayRingMotion.sweep(paid = false, closeProgress = 0f))
    }

    @Test
    fun `the paid ring closes to a full circle`() {
        assertEquals(360f, PayRingMotion.sweep(paid = true, closeProgress = 1f))
    }

    @Test
    fun `the close interpolates from the paying sweep`() {
        assertEquals(330f, PayRingMotion.sweep(paid = true, closeProgress = 0.5f))
    }

    @Test
    fun `an unpaid ring never closes whatever the progress`() {
        assertEquals(300f, PayRingMotion.sweep(paid = false, closeProgress = 1f))
    }

    @Test
    fun `the ring is 104 dp with a 3 dp stroke`() {
        assertEquals(104, PayRingMotion.RingDp)
        assertEquals(3, PayRingMotion.StrokeDp)
    }
}
