package com.flipcash.shared.chat.ui

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.test.junit4.createComposeRule
import com.flipcash.app.theme.FlipcashTheme
import com.flipcash.shared.chat.models.ChatQuote
import com.flipcash.shared.chat.models.ChatQuoteSnippet
import com.getcode.theme.AccentPalette
import com.getcode.theme.AccentRoleSet
import com.getcode.theme.AccentRoles
import com.getcode.theme.CodeTheme
import com.getcode.theme.LocalAccentRoles
import com.getcode.theme.accentRoles
import com.getcode.theme.fixtures.amber.AmberTones
import com.getcode.theme.fixtures.washed.WashedTones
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
        Case("switch on, amber through deriveAccentRoles, light", dark = false, roles = DerivedAmber),
        Case("switch on, amber through deriveAccentRoles, dark", dark = true, roles = DerivedAmber),
        Case("switch on, washed (V12, repaired), dark", dark = true, roles = DerivedWashed),
    )

    @Test
    fun `V12's repaired dark column puts the quote on washed T20`() {
        val dark = DerivedWashed.dark
        assertEquals(Washed.tone(20), dark.sentInset, "sentInset")
        assertEquals(Washed.tone(30), dark.sentFill, "sentFill")
        assertEquals(Washed.tone(90), dark.sentText, "sentText")
        assertEquals(Washed.tone(90), dark.sentMuted, "sentMuted, repaired to T90")
        val r = resolve(listOf(quoteBy(AUTHORS[0]))).getValue(cases.indexOfFirst { it.roles == DerivedWashed } to 0)
        assertEquals(Washed.tone(20), r.ground, "the quote ground is the opaque inset")
    }

    /**
     * The review's V12 IDs: 1D92's name and 24AF's rule, lifted on unrounded channels, pass there and
     * fall under once packed. Drawn, each holds its minimum on V12's ground and keeps its own hue.
     */
    @Test
    fun `V12's reported name and rule hold their minimums as drawn`() {
        val ground = Washed.tone(20)
        val nameStop = assertNotNull(generateComplementaryColorPalette(idWithSuffix(0x1D92))).second
        val ruleStop = assertNotNull(generateComplementaryColorPalette(idWithSuffix(0x24AF))).first

        val onePassName = nameStop.readableOnDarkGround(ground)
        val onePassRule = ruleStop.readableOnDarkGround(ground, minimum = 3.0)
        val onePassNameRatio = contrastRatio(onePassName, ground)
        val onePassRuleRatio = contrastRatio(onePassRule, ground)
        println("V12 one pass, packed: name 1D92 %.5f, rule 24AF %.5f".format(onePassNameRatio, onePassRuleRatio))
        assertTrue(onePassNameRatio in 4.45..4.5, "1D92's name sits just under 4.5 after packing: $onePassNameRatio")
        assertTrue(onePassRuleRatio in 2.95..3.0, "24AF's rule sits just under 3 after packing: $onePassRuleRatio")

        val tertiary = resolve(listOf(quoteBy(AUTHORS[0]))).getValue(cases.indexOfFirst { it.roles == DerivedWashed } to 0).tertiary
        val name = sentQuoteAuthorInk(nameStop, null, tertiary, ground, isDark = true).name
        val rule = sentQuoteAuthorInk(null, ruleStop, tertiary, ground, isDark = true).rule
        println("V12 drawn: name 1D92 %.5f, rule 24AF %.5f".format(contrastRatio(name, ground), contrastRatio(rule, ground)))
        assertTrue(contrastRatio(name, ground) >= 4.5, "1D92 name")
        assertTrue(contrastRatio(rule, ground) >= 3.0, "24AF rule")
        assertTrue(hueDistance(name.hueDegrees(), nameStop.hueDegrees()) < 1.5f, "1D92 keeps its hue")
        assertTrue(hueDistance(rule.hueDegrees(), ruleStop.hueDegrees()) < 1.5f, "24AF keeps its hue")
    }

    @Test
    fun `the derived amber roles are the V1 and V2 rows`() {
        assertEquals(AmberRoles, DerivedAmber)
    }

    /**
     * IDs from the A3 review whose dark name or rule fell just under its minimum once the lifted colour
     * was packed to 8-bit sRGB: a lift that stops at 4.502 unrounded lands at 4.482 packed.
     */
    @Test
    fun `reported ids read on the dark grounds after 8-bit packing`() {
        val quotes = REPORTED.map { quoteBy(it) }
        val resolved = resolve(quotes)
        for ((caseIndex, case) in cases.withIndex()) {
            if (!case.dark) continue
            for ((i, quote) in quotes.withIndex()) {
                val r = resolved.getValue(caseIndex to i)
                val label = "${case.label}, id ${REPORTED_SUFFIXES[i]}"
                assertReads(label, r.inks, r.ground)
                assertTrue(hueDistance(r.inks.name.hueDegrees(), quote.nameAccent!!.hueDegrees()) < 1.5f, "$label name hue")
                assertTrue(hueDistance(r.inks.rule.hueDegrees(), quote.accent!!.hueDegrees()) < 1.5f, "$label rule hue")
            }
        }
    }

    /**
     * Every sixteen-byte ID with a two-byte suffix, on every case's ground (and, in dark, over a black
     * page): the dark name and rule hold their minimums as drawn. The light row is printed, since
     * `readableOnLightGround` aims at #CFCFCF rather than the ground.
     */
    @Test
    fun `every two-byte id reads on each sent ground as drawn`() {
        val first = resolve(listOf(quoteBy(AUTHORS[0])))
        val failures = mutableListOf<String>()
        for ((caseIndex, case) in cases.withIndex()) {
            val r = first.getValue(caseIndex to 0)
            val grounds = if (case.dark) listOf("page" to r.ground, "black" to r.roles.groundOver(Color.Black)) else listOf("page" to r.ground) // colour-literal: the spec's #000000 dark page
            for ((where, ground) in grounds) {
                var lowestName = Double.MAX_VALUE
                var lowestRule = Double.MAX_VALUE
                var short = 0
                var noOpBroken = 0
                for (suffix in 0 until 0x10000) {
                    val (stop0, stop1, _) = assertNotNull(generateComplementaryColorPalette(idWithSuffix(suffix)))
                    val ink = sentQuoteAuthorInk(stop1, stop0, r.tertiary, ground, isDark = case.dark)
                    if (case.dark) {
                        // A one-pass result that already holds as packed is drawn as it is.
                        val onePassName = stop1.readableOnDarkGround(ground)
                        val onePassRule = stop0.readableOnDarkGround(ground, minimum = 3.0)
                        if (contrastRatio(onePassName, ground) >= 4.5 && ink.name != onePassName) noOpBroken++
                        if (contrastRatio(onePassRule, ground) >= 3.0 && ink.rule != onePassRule) noOpBroken++
                        if (contrastRatio(stop0, ground) >= 3.0 && ink.rule != stop0) noOpBroken++
                    }
                    val name = contrastRatio(ink.name, ground)
                    val rule = contrastRatio(ink.rule, ground)
                    lowestName = minOf(lowestName, name)
                    lowestRule = minOf(lowestRule, rule)
                    if (name < 4.5 || rule < 3.0) {
                        short++
                        if (case.dark && failures.size < 20) failures += "${case.label} on $where, id %04X: name %.5f rule %.5f".format(suffix, name, rule)
                    }
                }
                println("sweep ${case.label} on $where: lowest name %.5f, lowest rule %.5f, %d of 65536 short".format(lowestName, lowestRule, short))
                if (case.dark) assertEquals(0, short, failures.joinToString("\n"))
                assertEquals(0, noOpBroken, "${case.label} on $where: passing colours changed")
            }
        }
    }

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

        /** The last two bytes of the review's IDs, each zero-padded to sixteen bytes. */
        val REPORTED_SUFFIXES = listOf("02D4", "0666", "1D92", "24AF", "00C2")
        val REPORTED: List<List<Byte>> = REPORTED_SUFFIXES.map { idWithSuffix(it.toInt(16)) }

        fun idWithSuffix(suffix: Int): List<Byte> = List(14) { 0.toByte() } + listOf((suffix shr 8).toByte(), suffix.toByte())

        /** Amber through the production derivation, from the spec's palette. */
        val DerivedAmber = AccentRoles.fromPalette(requireNotNull(AccentPalette.of(AmberTones.map { Color(it) })))

        /** The spec's washed palette, and V12's roles through the production derivation and repair. */
        val Washed = requireNotNull(AccentPalette.of(WashedTones.map { Color(it) }))
        val DerivedWashed = AccentRoles.fromPalette(Washed)
    }
}
