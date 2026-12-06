package com.getcode.buildlogic.colours

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ColourLiteralsTest {

    private fun matches(text: String) = ColourLiterals.scan("ui/components/src/commonMain/kotlin/A.kt", text).map { it.match }

    @Test
    fun `finds hex, numeric and named colour literals`() {
        val text = """
            val a = Color(0xFF2C2C2C)
            val b = Color(red = 44, green = 42, blue = 65)
            val c = Color.White.copy(alpha = 0.5f)
            val d = White10
            val e = BrandDark
        """.trimIndent()
        assertEquals(
            listOf("Color(0xFF2C2C2C)", "Color(red = 44, green = 42, blue = 65)", "Color.White", "White10", "BrandDark"),
            matches(text),
        )
    }

    @Test
    fun `reports the line number`() {
        val found = ColourLiterals.scan("x/src/main/A.kt", "val a = 1\nval b = Color.Black\n")
        assertEquals(2, found.single().line)
    }

    @Test
    fun `lets slots, transparent and non-literal constructors through`() {
        val text = """
            val a = CodeTheme.colors.textMain
            val b = Color.Transparent
            val c = Color.Unspecified
            val d = Color(argb)
            val e = WhiteSpace
        """.trimIndent()
        assertEquals(emptyList(), matches(text))
    }

    @Test
    fun `honours the marker on the line or the line above`() {
        val text = """
            val a = Color.Black // colour-literal: a mask; only its alpha counts
            // colour-literal: brand art
            val b = Color(0xFF0B2D17)
            val c = Color(0xFF053209)
        """.trimIndent()
        assertEquals(listOf("Color(0xFF053209)"), matches(text))
    }

    @Test
    fun `skips comments, KDoc and imports`() {
        val text = """
            import com.getcode.theme.White10
            // Color.White was the old value
            /**
             * Draws Color(0xFF000000) in dark.
             */
            /* Color.Black */
            val a = 1 // was Color.White
        """.trimIndent()
        assertEquals(emptyList(), matches(text))
    }

    @Test
    fun `exempts the theme modules, stay-dark surfaces and test sources`() {
        assertTrue(ColourLiterals.isExempt("ui/theme/src/commonMain/kotlin/Color.kt"))
        assertTrue(ColourLiterals.isExempt("apps/flipcash/shared/theme/src/commonMain/kotlin/A.kt"))
        assertTrue(ColourLiterals.isExempt("apps/flipcash/shared/bills/src/main/kotlin/Bill.kt"))
        assertTrue(ColourLiterals.isExempt("ui/components/src/androidHostTest/kotlin/A.kt"))
        assertTrue(ColourLiterals.isExempt("apps/flipcash/core/src/test/kotlin/A.kt"))
        assertTrue(ColourLiterals.isExempt("ui/components/src/commonMain/res/a.xml"))
        assertFalse(ColourLiterals.isExempt("ui/components/src/commonMain/kotlin/A.kt"))
        assertFalse(ColourLiterals.isExempt("apps/flipcash/features/tokens/src/main/kotlin/A.kt"))
        assertTrue(
            ColourLiterals.isExempt("apps/flipcash/shared/chat-ui/src/commonMain/kotlin/com/flipcash/shared/chat/ui/media/A.kt"),
        )
    }

    @Test
    fun `exempts the staff log console and the time-to-pay sheet, not their neighbours or the bill editor`() {
        // The currency creator draws the bill editor's controls on the page, which follows the appearance.
        assertFalse(ColourLiterals.isExempt("apps/flipcash/features/bill-customization/src/main/kotlin/A.kt"))
        assertTrue(ColourLiterals.isExempt("apps/flipcash/features/device-logs/src/main/kotlin/A.kt"))
        val request = "apps/flipcash/features/messenger/src/main/kotlin/com/flipcash/app/messenger/internal/request/"
        assertTrue(ColourLiterals.isExempt(request + "TimeToPaySheet.kt"))
        assertFalse(ColourLiterals.isExempt(request + "RequestDeck.kt"))
    }

    @Test
    fun `describes a literal as an error when the check is strict`() {
        val found = ColourLiteral("ui/components/src/commonMain/kotlin/A.kt", 3, "Color.White")
        assertTrue(found.describe(error = true).startsWith("e: ui/components/src/commonMain/kotlin/A.kt:3: "))
        assertTrue(found.describe().startsWith("w: "))
    }

    @Test
    fun `checks a ui theme package that lives outside the theme module`() {
        assertFalse(ColourLiterals.isExempt("ui/components/src/commonMain/kotlin/com/getcode/ui/theme/CodeSwitch.kt"))
        assertFalse(ColourLiterals.isExempt("apps/flipcash/core-ui/src/commonMain/kotlin/com/getcode/ui/resources/A.kt"))
    }
}
