package com.flipcash.app.tokens

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.math.BigDecimal
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * `rate_conversions` in `deposit_suggestion.json`: the wire double to the fraction both apps size a
 * deposit from. These run wherever the app does (the same class is the instrumented check on a
 * device), because the conversion is the part a platform's own number printing could change.
 */
class RationalFromBitsTest {

    private val rows = Json.parseToJsonElement(
        javaClass.getResourceAsStream("/deposit_suggestion.json")!!.bufferedReader().use { it.readText() },
    ).jsonObject.getValue("rate_conversions").jsonArray.map { it.jsonObject }

    @Test
    fun `the fixture carries every conversion row`() {
        assertEquals(12, rows.size)
    }

    @Test
    fun `every row's bits give the row's reduced fraction`() {
        for (row in rows) {
            val bits = row.getValue("bits").jsonPrimitive.content.toULong(16).toLong()
            val rate = assertNotNull(Rational.fromBits(bits), "bits ${row.getValue("bits")}")
            assertEquals(
                "${row.getValue("num").jsonPrimitive.content}/${row.getValue("den").jsonPrimitive.content}",
                rate.toString(),
                "decimal ${row.getValue("decimal").jsonPrimitive.content}",
            )
        }
    }

    @Test
    fun `a double and its bits give the same fraction`() {
        for (row in rows) {
            val bits = row.getValue("bits").jsonPrimitive.content.toULong(16).toLong()
            assertEquals(Rational.fromBits(bits), Rational.fromDouble(java.lang.Double.longBitsToDouble(bits)))
        }
    }

    @Test
    fun `a rate that is not finite and above zero has no fraction`() {
        for (bits in listOf(
            0L,
            java.lang.Double.doubleToRawLongBits(-0.0),
            java.lang.Double.doubleToRawLongBits(-1.4325),
            java.lang.Double.doubleToRawLongBits(Double.NaN),
            java.lang.Double.doubleToRawLongBits(Double.POSITIVE_INFINITY),
            java.lang.Double.doubleToRawLongBits(Double.NEGATIVE_INFINITY),
        )) {
            assertNull(Rational.fromBits(bits), "bits ${bits.toULong().toString(16)}")
        }
    }

    @Test
    fun `the extremes of the double range convert exactly`() {
        // 4.9E-324 is "5E-324" as the shortest decimal: 5 / 10^324, reduced to 1 / (2 * 10^323).
        val smallest = assertNotNull(Rational.fromBits(1L))
        assertEquals("1/2" + "0".repeat(323), smallest.toString())
    }

    @Test
    fun `the shortest decimal agrees with this JDK over many doubles`() {
        // The JDK's own printing is the shortest round-trip decimal since JDK 19, so on the host it is
        // an independent check of the bit-level search. It is a cross-check only: the app never prints.
        val random = Random(20_260_101)
        repeat(20_000) {
            val bits = random.nextLong() and Long.MAX_VALUE
            val value = java.lang.Double.longBitsToDouble(bits)
            if (!value.isFinite() || value == 0.0) return@repeat
            val ours = assertNotNull(shortestDecimal(bits), "bits ${bits.toULong().toString(16)}")
            assertEquals(0, BigDecimal(value.toString()).compareTo(ours), "bits ${bits.toULong().toString(16)} ($value)")
            assertTrue(ours.precision() <= 17, "bits ${bits.toULong().toString(16)}")
        }
    }

    @Test
    fun `the shortest decimal is also right on the awkward doubles`() {
        val awkward = listOf(
            // The JDK writes at least two digits, so it prints the smallest double as 4.9E-324 where the
            // shortest decimal is 5E-324: that one is pinned on its own in the extremes test.
            0.1, 0.3, 1e23, 2e23, Double.MIN_VALUE * 3, 2.2250738585072014E-308, Double.MAX_VALUE,
            9007199254740993.0, 4.35, 0.7301234567891234, 1.0E22, 8.41E21, 2.0E-3,
            java.lang.Double.longBitsToDouble(0x3FF0000000000001L), java.lang.Double.longBitsToDouble(0x3FEFFFFFFFFFFFFFL),
        )
        for (value in awkward) {
            val bits = java.lang.Double.doubleToRawLongBits(value)
            val ours = assertNotNull(shortestDecimal(bits), "$value")
            assertEquals(value, ours.toDouble(), "$value reads back")
            assertEquals(0, BigDecimal(value.toString()).compareTo(ours), "$value")
        }
    }
}
