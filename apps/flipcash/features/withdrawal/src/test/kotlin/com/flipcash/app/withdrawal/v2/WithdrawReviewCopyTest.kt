package com.flipcash.app.withdrawal.v2

import org.junit.Test
import java.io.File
import com.getcode.opencode.model.financial.CurrencyCode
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
        val text = WithdrawReviewCopy.signedDifference(QuoteDrop(previousCents = 973, newCents = 950))
        assertEquals("-\$0.23", text)
        assertTrue(text.all { it.code < 128 })
    }

    @Test
    fun `a rise is written with a plus and USDC amounts always carry the dollar sign`() {
        assertEquals("+\$0.05", WithdrawReviewCopy.signedDifference(QuoteDrop(previousCents = 950, newCents = 955)))
        assertEquals("\$213.79", WithdrawReviewCopy.usdc(21_379))
        assertEquals("\$0.05", WithdrawReviewCopy.usdc(5))
    }

    @Test
    fun `the amount field's prefix names a dollar currency other than USD and leaves the rest alone`() {
        assertEquals("CA\$", WithdrawReviewCopy.dollarPrefix(CurrencyCode.CAD))
        assertEquals("AU\$", WithdrawReviewCopy.dollarPrefix(CurrencyCode.AUD))
        assertEquals(null, WithdrawReviewCopy.dollarPrefix(CurrencyCode.USD))
        assertEquals(null, WithdrawReviewCopy.dollarPrefix(CurrencyCode.EUR))
    }

    @Test
    fun `local fiat names its country, never a bare dollar sign`() {
        assertEquals("CA\$300.00", WithdrawReviewCopy.money(300_000_000, CurrencyCode.CAD))
        assertEquals("CA\$0.70", WithdrawReviewCopy.money(700_000, CurrencyCode.CAD))
        assertEquals("AU\$12.50", WithdrawReviewCopy.money(12_500_000, CurrencyCode.AUD))
        assertEquals("\$300.00", WithdrawReviewCopy.money(300_000_000, CurrencyCode.USD))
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
