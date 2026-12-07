package com.getcode.opencode.utils

import kotlin.test.Test
import kotlin.test.assertTrue
import kotlin.test.assertEquals
import kotlin.test.assertNull

class StringExtensionsTest {

    // --- toLocaleAwareDoubleOrNull ---

    @Test
    fun parseValidNumber() {
        val result = "123.456".toLocaleAwareDoubleOrNull()
        assertEquals(123.456, result!!, 0.001)
    }

    @Test
    fun parseIntegerString() {
        val result = "42".toLocaleAwareDoubleOrNull()
        assertEquals(42.0, result!!, 0.001)
    }

    @Test
    fun parseInvalidStringReturnsNull() {
        assertNull("not_a_number".toLocaleAwareDoubleOrNull())
    }

    @Test
    fun parseEmptyStringReturnsNull() {
        assertNull("".toLocaleAwareDoubleOrNull())
    }

    // --- base58 ---

    @Test
    fun base58EncodesString() {
        val result = "hello".base58
        assertTrue(result.isNotEmpty())
    }
}
