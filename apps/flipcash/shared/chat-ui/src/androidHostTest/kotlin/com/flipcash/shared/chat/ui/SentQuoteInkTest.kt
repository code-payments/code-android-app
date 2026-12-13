package com.flipcash.shared.chat.ui

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.test.junit4.createComposeRule
import com.flipcash.app.theme.FlipcashTheme
import com.flipcash.shared.chat.models.ChatQuote
import com.flipcash.shared.chat.models.ChatQuoteSnippet
import com.getcode.theme.AccentRoleSet
import com.getcode.theme.AccentRoles
import com.getcode.theme.CodeTheme
import com.getcode.theme.LocalAccentRoles
import com.getcode.theme.accentRoles
import com.getcode.ui.utils.generateComplementaryColorPalette
import com.getcode.ui.utils.readableOnDarkGround
import com.getcode.ui.utils.readableOnLightGround
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * The quoted author's name and rule in the viewer's own sent bubble (spec D13, cases C9 and C10).
 * Each comes from the author's own palette stop, adjusted only as far as the quote's real ground
 * needs: `sentInset` over `sentFill` over the transcript. The ground is what changes with the switch,
 * so every author is checked on each one.
 */
@RunWith(RobolectricTestRunner::class)
class SentQuoteInkTest {

    @get:Rule
    val composeRule = createComposeRule()

    /**
     * Switch on (the amber vectors) and switch off (the fixed blue set), in both appearances. A flat
     * wallpaper palette resolves to the fixed blue set before chat reads it, so the blue rows cover
     * that case too: the call site cannot tell the two apart.
     */
    private val cases = listOf(
        Case("switch on, light", dark = false, roles = AmberRoles),
        Case("switch on, dark", dark = true, roles = AmberRoles),
        Case("switch off or flat palette, light", dark = false, roles = AccentRoles.Blue),
        Case("switch off or flat palette, dark", dark = true, roles = AccentRoles.Blue),
    )

    @Test
    fun `the three authors have distinct source stops`() {
        val stops = AUTHORS.map { assertNotNull(generateComplementaryColorPalette(it)) }
        assertEquals(3, stops.map { it.first }.toSet().size, "first stops")
        assertEquals(3, stops.map { it.second }.toSet().size, "middle stops")
        for (i in stops.indices) for (j in i + 1 until stops.size) {
            assertTrue(hueDistance(stops[i].first.hueDegrees(), stops[j].first.hueDegrees()) > 30f, "authors $i and $j hues")
        }
    }

    @Test
    fun `C9 each author's name and rule are their own stops, keep their hue and read on the quote ground`() {
        val quotes = AUTHORS.map { quoteBy(it) }
        val resolved = resolve(quotes)

        for ((caseIndex, case) in cases.withIndex()) {
            for ((authorIndex, quote) in quotes.withIndex()) {
                val r = resolved.getValue(caseIndex to authorIndex)
                val label = "${case.label}, author $authorIndex"
                val first = quote.accent!!
                val middle = quote.nameAccent!!
                val ground = r.ground

                if (case.dark) {
                    assertEquals(middle.readableOnDarkGround(ground), r.inks.name, "$label name source")
                    assertEquals(first.readableOnDarkGround(ground, minimum = 3.0), r.inks.rule, "$label rule source")
                    assertTrue(hueDistance(r.inks.rule.hueDegrees(), first.hueDegrees()) < 1.5f, "$label rule hue")
                } else {
                    assertEquals(middle.readableOnLightGround(), r.inks.name, "$label name source")
                    assertEquals(r.inks.name, r.inks.rule, "$label rule takes the name colour")
                    assertTrue(hueDistance(r.inks.rule.hueDegrees(), middle.hueDegrees()) < 1.5f, "$label rule hue")
                }
                assertTrue(hueDistance(r.inks.name.hueDegrees(), middle.hueDegrees()) < 1.5f, "$label name hue")
                assertReads(label, r.inks, ground)

                if (case.dark) {
                    // The same bubble over a black page, the darker of the two the spec checks.
                    val blackGround = r.roles.groundOver(Color.Black) // colour-literal: the spec's #000000 dark page, which no theme token names
                    assertReads("$label over black", r.inks, blackGround)
                    val onBlack = sentQuoteAuthorInk(middle, first, r.tertiary, blackGround, isDark = true)
                    assertReads("$label resolved on black", quoteInksOf(onBlack), blackGround)
                }
            }
        }
    }

    @Test
    fun `C10 a quote with no palette meets both minimums in its fallback colour`() {
        val quote = ChatQuote(
            messageId = 1L,
            authorName = "No id",
            snippet = ChatQuoteSnippet.Text("quoted"),
            accent = null,
            nameAccent = null,
        )
        val resolved = resolve(listOf(quote))
        for ((caseIndex, case) in cases.withIndex()) {
            val r = resolved.getValue(caseIndex to 0)
            val expectedName = if (case.dark) r.tertiary.readableOnDarkGround(r.ground) else r.tertiary.readableOnLightGround()
            assertEquals(expectedName, r.inks.name, "${case.label} name falls back to tertiary")
            assertReads(case.label, r.inks, r.ground)
            if (case.dark) assertReads("${case.label} over black", r.inks, r.roles.groundOver(Color.Black)) // colour-literal: the spec's #000000 dark page
        }
    }

    @Test
    fun `C10 a dark first stop that already holds 3 to 1 is drawn unchanged`() {
        val quote = quoteBy(YELLOW_AUTHOR)
        val first = quote.accent!!
        val resolved = resolve(listOf(quote))
        for ((caseIndex, case) in cases.withIndex()) {
            if (!case.dark) continue
            val r = resolved.getValue(caseIndex to 0)
            assertTrue(contrastRatio(first, r.ground) >= 3.0, "${case.label}: the raw stop passes, so the case applies")
            assertEquals(first, r.inks.rule, "${case.label} rule")
        }
    }

    @Test
    fun `the rule's minimum stops a lift at 3 to 1, short of the name's 4_5`() {
        val first = assertNotNull(generateComplementaryColorPalette(AUTHORS[0])).first
        // The fixed blue set on the dark theme's own page.
        val ground = resolve(listOf(quoteBy(AUTHORS[0]))).getValue(cases.indexOfFirst { it.dark && it.roles == AccentRoles.Blue } to 0).ground
        assertTrue(contrastRatio(first, ground) < 3.0, "the raw stop needs lifting")

        val rule = first.readableOnDarkGround(ground, minimum = 3.0)
        val name = first.readableOnDarkGround(ground)
        assertTrue(contrastRatio(rule, ground) >= 3.0)
        assertTrue(contrastRatio(rule, ground) < contrastRatio(name, ground))
        assertNotEquals(rule, name)
    }

    private fun assertReads(label: String, inks: QuoteInks, ground: Color) {
        val name = contrastRatio(inks.name, ground)
        val rule = contrastRatio(inks.rule, ground)
        assertTrue(name >= 4.5, "$label: name ${"%.2f".format(name)}:1 on ground")
        assertTrue(rule >= 3.0, "$label: rule ${"%.2f".format(rule)}:1 on ground")
    }

    private fun quoteInksOf(author: QuoteAuthorInk) =
        QuoteInks(Color.Unspecified, Color.Unspecified, Color.Unspecified, Color.Unspecified, author.name, author.rule)

    /** Resolves [ChatQuote.sentQuoteInks] for every case and quote in one composition. */
    private fun resolve(quotes: List<ChatQuote>): Map<Pair<Int, Int>, Resolved> {
        val out = mutableMapOf<Pair<Int, Int>, Resolved>()
        composeRule.setContent {
            cases.forEachIndexed { caseIndex, case ->
                FlipcashTheme(darkTheme = case.dark) {
                    CompositionLocalProvider(LocalAccentRoles provides case.roles) {
                        val roles = CodeTheme.accentRoles
                        val page = CodeTheme.colors.backgroundMain
                        val tertiary = CodeTheme.colors.tertiary
                        quotes.forEachIndexed { quoteIndex, quote ->
                            out[caseIndex to quoteIndex] = Resolved(quote.sentQuoteInks(), roles, roles.groundOver(page), tertiary)
                        }
                    }
                }
            }
        }
        composeRule.waitForIdle()
        return out
    }

    private fun AccentRoleSet.groundOver(page: Color): Color = sentInset.compositeOver(sentFill.compositeOver(page))

    private fun quoteBy(author: List<Byte>): ChatQuote {
        val (first, middle, _) = assertNotNull(generateComplementaryColorPalette(author))
        return ChatQuote(
            messageId = 1L,
            authorName = "Author",
            snippet = ChatQuoteSnippet.Text("quoted"),
            accent = first,
            nameAccent = middle,
        )
    }

    private data class Case(val label: String, val dark: Boolean, val roles: AccentRoles)

    private data class Resolved(val inks: QuoteInks, val roles: AccentRoleSet, val ground: Color, val tertiary: Color)

    private companion object {
        /** Sixteen-byte ids whose palettes start at hues 305 (magenta), 55 (yellow) and 212 (blue). */
        val AUTHORS: List<List<Byte>> = listOf(List(16) { 0.toByte() }, List(16) { 1.toByte() }, List(16) { 4.toByte() })

        /** The yellow author: a first stop light enough to hold 3:1 raw on both dark grounds. */
        val YELLOW_AUTHOR: List<Byte> = AUTHORS[1]
    }
}
