package com.flipcash.app.tokens

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test
import org.junit.runner.RunWith
import java.math.BigDecimal

/**
 * Every `rate_conversions` row of `deposit_suggestion.json` on a device: the wire double's bits to
 * the shortest decimal and to the reduced fraction a deposit is sized from. ART prints some doubles
 * differently from the JDK (2e23 is "2.0E23" on one and "1.9999999999999998E23" on another), so this
 * is the run that shows the conversion does not depend on the platform's own number printing.
 *
 * The fixture is the shared vector file, packed as an asset; `RationalFromBitsTest` runs the same
 * rows on the host.
 */
@RunWith(AndroidJUnit4::class)
class RationalFromBitsDeviceTest {

    @Test
    fun every_conversion_row_matches_on_device() {
        val json = InstrumentationRegistry.getInstrumentation().context.assets
            .open("deposit_suggestion.json").bufferedReader().use { it.readText() }
        val rows = JSONObject(json).getJSONArray("rate_conversions")
        assertEquals("rows in the fixture", 12, rows.length())

        for (i in 0 until rows.length()) {
            val row = rows.getJSONObject(i)
            val bitsText = row.getString("bits")
            val bits = bitsText.toULong(16).toLong()
            val decimal = row.getString("decimal")

            val shortest = shortestDecimal(bits)
            assertNotNull("no shortest decimal for bits $bitsText", shortest)
            assertEquals(
                "shortest decimal for bits $bitsText",
                0,
                BigDecimal(decimal).compareTo(shortest!!),
            )
            val rate = Rational.fromBits(bits)
            assertNotNull("no fraction for bits $bitsText", rate)
            assertEquals(
                "fraction for bits $bitsText (decimal $decimal)",
                "${row.getString("num")}/${row.getString("den")}",
                rate!!.toString(),
            )
        }
    }
}
