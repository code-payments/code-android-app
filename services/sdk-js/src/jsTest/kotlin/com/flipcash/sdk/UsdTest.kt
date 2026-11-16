package com.flipcash.sdk

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class UsdTest {

    @Test
    fun parsesStringsAndNumbersToWholeCents() {
        assertEquals(2500L, usd("25.00").cents)
        assertEquals(2500L, usd("25").cents)
        assertEquals(50L, usd("0.5").cents)
        assertEquals(110L, usd(1.1).cents)
        assertEquals(30L, usd(0.1 + 0.2).cents)
    }

    @Test
    fun rejectsAnythingThatIsNotAnAmount() {
        listOf<dynamic>("-1", "1.005", "1e3", "", "$1", "1,000", 1.005, -2, js("NaN"), js("Infinity"), null, undefined, true)
            .forEach { assertFailsWith<IllegalArgumentException>("$it") { usd(it) } }
    }

    @Test
    fun formatsForTemplatesAndJson() {
        assertEquals("$25.00", usd("25").toString())
        assertEquals("$0.05", usd("0.05").toString())
        assertEquals("\"1.50\"", JSON.stringify(usd("1.5")))
        assertEquals("Paid $3.00", js("(function (a) { return `Paid \${a}`; })")(usd("1.00").times(3.0)))
    }

    @Test
    fun comparesByCents() {
        assertTrue(usd("1.00").equals(usd(1)))
        assertFalse(usd("1.00").equals(usd("1.01")))
        assertFalse(usd("1.00").equals(js("({ cents: 100 })")))
        assertEquals(usd("3.50"), usd("1.25").plus(usd("2.25")))
        assertEquals(-1, usd("1").compareTo(usd("2")))
        assertFailsWith<IllegalArgumentException> { usd("1").times(1.5) }
        assertFailsWith<IllegalArgumentException> { usd("1").times(-1.0) }
    }
}
