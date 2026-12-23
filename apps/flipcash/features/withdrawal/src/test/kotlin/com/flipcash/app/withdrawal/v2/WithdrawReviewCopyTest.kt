package com.flipcash.app.withdrawal.v2

import org.junit.Test
import java.io.File
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class WithdrawReviewCopyTest {

    @Test
    fun `rate writes basis points as a percentage`() {
        assertEquals("1%", WithdrawReviewCopy.rate(100))
        assertEquals("1.5%", WithdrawReviewCopy.rate(150))
        assertEquals("1.25%", WithdrawReviewCopy.rate(125))
    }

    @Test
    fun `the callout difference uses an ASCII hyphen`() {
        val text = WithdrawReviewCopy.signedDifference(QuoteDrop(9_730_000, 9_500_000), "USD")
        assertEquals("-\$0.23", text)
        assertTrue(text.all { it.code < 128 })
    }

    @Test
    fun `rolling cells keep the decimal point and align the whole part from the right`() {
        val cells = RollingAmountPlan.cells("\$9.98", "\$10.02")
        assertEquals("\$10.02", cells.map { it.to }.joinToString(""))
        assertFalse(cells.first().changed)
        assertTrue(cells.first { it.to == '.' }.let { !it.changed && it.from == '.' })
        // The new leading 1 has nothing to roll from; 9 rolls into 0, and both fraction digits change.
        val whole = cells.filter { it.to.isDigit() }
        assertEquals(listOf(null, '9', '9', '8'), whole.map { it.from })
        // Only changed cells roll: "$9.98" to "$9.99" rolls one digit.
        val one = RollingAmountPlan.cells("\$9.98", "\$9.99")
        assertEquals(1, one.count { it.changed })
        assertEquals(
            listOf(9, 5),
            listOf(RollingAmountPlan.cells("\$999.99", "\$1,000.00").size, RollingAmountPlan.cells("\$999.99", "\$1,000.00").count { it.to == '0' }),
        )
    }

    @Test
    fun `quote copy has one ellipsis character and no three dots`() {
        val xml = File("src/main/res/values/strings.xml").readText()
        val updating = Regex("""name="withdrawV2_review_updating">([^<]*)<""").find(xml)!!.groupValues[1]
        assertEquals("Updating quote…", updating)
        assertFalse(updating.contains("..."))
    }
}
