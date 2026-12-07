package com.getcode.opencode.utils

import kotlin.test.Test
import kotlin.test.assertEquals

class LongTest {

    @Test
    fun flooredRoundsDown() {
        assertEquals(1000L, 1500L.floored)
    }
}
