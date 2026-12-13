package com.getcode.theme

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.roundToInt
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * [deriveAccentRoles] and the fixed blue set against the spec's vectors and contrast pairs
 * (docs/specs/appearance-tray-and-device-colors.md, cases C3, C4 and C5).
 */
class AccentRolesTest {

    @Test
    fun `contrast follows WCAG 2 at 8 bits`() {
        assertEquals(21.0, contrastRatio(White, PageBlack))
        assertEquals(1.0, contrastRatio(FlatGrey, FlatGrey))
        // #777777 on white is the textbook near-miss for 4.5:1.
        assertEquals(4.47, contrastRatio(Color(0xFF777777), White).floor2())
    }

    @Test
    fun `C3 each vector produces the spec's roles and repair`() {
        for (vector in AccentRoleFixtures.vectors) {
            val label = "V${vector.id} ${vector.palette} ${if (vector.isDark) "dark" else "light"}"
            val palette = palette(vector.palette)
            val trace = traceAccentRoles(palette, vector.isDark)

            when (val note = vector.repair) {
                AccentRepairNote.None -> {
                    assertNull(trace.failedPair, label)
                    assertEquals(emptyList(), trace.repairs, label)
                }
                is AccentRepairNote.Moved -> {
                    assertNull(trace.failedPair, label)
                    val repair = trace.repairs.single()
                    assertEquals(note.role, repair.role, label)
                    assertEquals(note.toTone, repair.toTone, label)
                }
                is AccentRepairNote.Fallback -> {
                    val failed = assertNotNull(trace.failedPair, label)
                    assertEquals(note.role, failed.role, label)
                    assertEquals(AccentBackdrop.Of(note.against), failed.against, label)
                }
            }

            val expected = vector.roles
            if (expected == null) {
                assertEquals(AccentRoles.Blue.forAppearance(vector.isDark), trace.roles, label)
            } else {
                assertEquals(
                    expected.map { hex(Color(it)) },
                    AccentRoleFixtures.roleOrder.map { hex(trace.roles.of(it)) },
                    label,
                )
            }
            assertEquals(trace.roles, deriveAccentRoles(palette, vector.isDark), label)
        }
    }

    @Test
    fun `derived roles are opaque and the text pair and quote inks follow the repair`() {
        for (vector in AccentRoleFixtures.vectors.filter { it.roles != null }) {
            val roles = deriveAccentRoles(palette(vector.palette), vector.isDark)
            val label = "V${vector.id}"
            assertEquals(roles.container, roles.textContainer, label)
            assertEquals(roles.content, roles.textContent, label)
            assertEquals(roles.sentMuted, roles.quoteSnippet, label)
            assertEquals(roles.sentText, roles.quoteAmount, label)
            assertEquals(roles.sentMuted, roles.quoteToken, label)
            roles.all().forEach { assertEquals(1f, it.alpha, label) }
        }
    }

    @Test
    fun `C4 every pair of every derived vector meets its minimum`() {
        for (vector in AccentRoleFixtures.vectors.filter { it.roles != null }) {
            val roles = deriveAccentRoles(palette(vector.palette), vector.isDark)
            for (check in derivedChecks(roles, vector.isDark)) {
                assertTrue(check.ratio >= check.minimum, "V${vector.id} ${check.name}: ${check.ratio}")
            }
        }
    }

    @Test
    fun `C4 the lowest ratios across V1 to V10 are the spec's`() {
        // Spec, "Measured ratios (floored to two places)": light then dark.
        val spec = mapOf(
            "container/content" to (6.45 to 7.68),
            "container/page" to (6.45 to 10.96),
            "sentText/sentFill" to (13.21 to 7.17),
            "sentMuted/sentFill" to (7.17 to 5.43),
            "sentText/sentInset" to (15.03 to 10.11),
            "sentMuted/sentInset" to (8.22 to 7.68),
            "pillCount/pillFill" to (7.17 to 7.68),
            "pillRing/pillFill" to (5.00 to 7.68),
            "pillRing/page" to (6.45 to 10.96),
            "stripRing/stripFill" to (5.00 to 5.43),
            "stripRing/strip surface" to (6.45 to 7.72),
        )
        val wellFormed = AccentRoleFixtures.vectors.filter { it.id <= 10 }
        for (isDark in listOf(false, true)) {
            val lowest = wellFormed.filter { it.isDark == isDark }
                .flatMap { derivedChecks(deriveAccentRoles(palette(it.palette), isDark), isDark) }
                .groupBy { it.name }
                .mapValues { (_, checks) -> checks.minOf { it.ratio }.floor2() }
            for ((name, expected) in spec) {
                val want = if (isDark) expected.second else expected.first
                assertEquals(want, lowest[name], "$name ${if (isDark) "dark" else "light"}")
            }
        }
    }

    @Test
    fun `C4 every pair of the fixed blue set meets its minimum`() {
        for (isDark in listOf(false, true)) {
            val roles = AccentRoles.Blue.forAppearance(isDark)
            for (check in blueChecks(roles, isDark)) {
                val label = "${if (isDark) "dark" else "light"} ${check.name}: ${check.ratio}"
                assertTrue(check.ratio >= check.minimum, label)
            }
        }
    }

    @Test
    fun `the fixed blue sent fill and inset composite to the design's values`() {
        // token-evidence S3 and S4. The design composites at exact alphas; Compose stores alpha in 8
        // bits (0.10 is 26/255), so a channel may land one step away.
        assertNear("D6EAFF", BlueLight.sentFill.over(White))
        assertNear("C1D5EC", BlueLight.sentInset.over(BlueLight.sentFill.over(White)))
        assertNear("0F365E", BlueDark.sentFill.over(PageDarkGrey))
        assertNear("315478", BlueDark.sentInset.over(BlueDark.sentFill.over(PageDarkGrey)))
    }

    @Test
    fun `C5 each appearance reads its own column`() {
        val roles = AccentRoles.fromPalette(palette("amber"))
        assertEquals(roles.dark, roles.forAppearance(isDark = true))
        assertEquals(roles.light, roles.forAppearance(isDark = false))
        assertEquals(hex(Color(0xFFE9C16C)), hex(roles.forAppearance(isDark = true).container))
        assertEquals(hex(Color(0xFF775A0B)), hex(roles.forAppearance(isDark = false).container))
    }

    @Test
    fun `a failed appearance falls back alone`() {
        // Amber with T100 set to T40: the light label matches its fill, and every lighter fill
        // either fails the label or the page, so light falls back. Dark reads none of T100.
        val tones = AccentRoleFixtures.palettes.getValue("amber").toMutableList()
        tones[12] = tones[4]
        val palette = AccentPalette.of(tones.map { Color(it) })!!
        val light = traceAccentRoles(palette, isDark = false)

        assertEquals(AccentRole.Container, light.failedPair?.role)
        val roles = AccentRoles.fromPalette(palette)
        assertEquals(AccentRoles.Blue.light, roles.light)
        assertEquals(deriveAccentRoles(palette("amber"), isDark = true), roles.dark)
    }

    @Test
    fun `a palette needs thirteen opaque tones`() {
        val amber = AccentRoleFixtures.palettes.getValue("amber").map { Color(it) }
        assertNotNull(AccentPalette.of(amber))
        assertNull(AccentPalette.of(amber.dropLast(1)))
        assertNull(AccentPalette.of(amber + amber.last()))
        assertNull(AccentPalette.of(amber.mapIndexed { i, c -> if (i == 4) c.copy(alpha = 0.5f) else c }))
    }

    private class Check(val name: String, val ratio: Double, val minimum: Double)

    /** The spec's pairs for a derived set, measured on their opaque grounds; dark pages both count. */
    private fun derivedChecks(roles: AccentRoleSet, isDark: Boolean): List<Check> {
        val pages = if (isDark) listOf(PageDarkGrey, PageBlack) else listOf(White)
        val strip = if (isDark) StripDark else White
        fun pair(name: String, fg: Color, bgs: List<Color>, min: Double) =
            Check(name, bgs.minOf { contrastRatio(fg, it) }, min)
        return listOf(
            pair("container/content", roles.container, listOf(roles.content), 4.5),
            pair("container/page", roles.container, pages, 3.0),
            pair("sentText/sentFill", roles.sentText, listOf(roles.sentFill), 4.5),
            pair("sentText/sentInset", roles.sentText, listOf(roles.sentInset), 4.5),
            pair("sentMuted/sentFill", roles.sentMuted, listOf(roles.sentFill), 4.5),
            pair("sentMuted/sentInset", roles.sentMuted, listOf(roles.sentInset), 4.5),
            pair("pillRing/pillFill", roles.pillRing, listOf(roles.pillFill), 3.0),
            pair("pillRing/page", roles.pillRing, pages, 3.0),
            pair("pillCount/pillFill", roles.pillCount, listOf(roles.pillFill), 4.5),
            pair("stripRing/stripFill", roles.stripRing, listOf(roles.stripFill), 3.0),
            pair("stripRing/strip surface", roles.stripRing, listOf(strip), 3.0),
        )
    }

    /**
     * The fixed set's pairs (spec, "Fixed blue set"), each translucent colour composited layer by
     * layer at 8 bits: page, fill, inset, ink. In dark each pair counts its lower ratio over the
     * two page greys. A glyph button needs 3:1, a text button 4.5:1. No exemptions: D1 approved
     * every correction.
     */
    private fun blueChecks(roles: AccentRoleSet, isDark: Boolean): List<Check> {
        val pages = if (isDark) listOf(PageDarkGrey, PageBlack) else listOf(White)
        val strip = if (isDark) StripDark else White
        fun lowest(name: String, min: Double, ratio: (page: Color) -> Double) =
            Check(name, pages.minOf(ratio), min)
        fun inkOnInset(ink: Color, page: Color): Double {
            val fill = roles.sentFill.over(page)
            val inset = roles.sentInset.over(fill)
            return contrastRatio(ink.over(inset), inset)
        }
        val stripFill = roles.stripFill.over(strip)
        return listOf(
            lowest("glyph container/content", 3.0) { contrastRatio(roles.content, roles.container) },
            lowest("glyph container/page", 3.0) { contrastRatio(roles.container, it) },
            lowest("text container/content", 4.5) { contrastRatio(roles.textContent, roles.textContainer) },
            lowest("sentText/sentFill", 4.5) { contrastRatio(roles.sentText.over(roles.sentFill.over(it)), roles.sentFill.over(it)) },
            lowest("sentMuted/sentFill", 4.5) { contrastRatio(roles.sentMuted.over(roles.sentFill.over(it)), roles.sentFill.over(it)) },
            lowest("sentText/sentInset", 4.5) { inkOnInset(roles.sentText, it) },
            lowest("quoteSnippet/sentInset", 4.5) { inkOnInset(roles.quoteSnippet, it) },
            lowest("quoteAmount/sentInset", 4.5) { inkOnInset(roles.quoteAmount, it) },
            lowest("quoteToken/sentInset", 4.5) { inkOnInset(roles.quoteToken, it) },
            lowest("pillRing/pillFill", 3.0) { contrastRatio(roles.pillRing, roles.pillFill.over(it)) },
            lowest("pillRing/page", 3.0) { contrastRatio(roles.pillRing, it) },
            lowest("pillCount/pillFill", 4.5) { contrastRatio(roles.pillCount, roles.pillFill.over(it)) },
            Check("stripRing/stripFill", contrastRatio(roles.stripRing, stripFill), 3.0),
            Check("stripRing/strip surface", contrastRatio(roles.stripRing, strip), 3.0),
        )
    }

    private fun palette(id: String): AccentPalette =
        AccentPalette.of(AccentRoleFixtures.palettes.getValue(id).map { Color(it) })!!

    private fun AccentRoleSet.of(role: AccentRole): Color = when (role) {
        AccentRole.Container -> container
        AccentRole.Content -> content
        AccentRole.SentFill -> sentFill
        AccentRole.SentInset -> sentInset
        AccentRole.SentText -> sentText
        AccentRole.SentMuted -> sentMuted
        AccentRole.PillFill -> pillFill
        AccentRole.PillRing -> pillRing
        AccentRole.PillCount -> pillCount
        AccentRole.StripFill -> stripFill
        AccentRole.StripRing -> stripRing
    }

    private fun AccentRoleSet.all(): List<Color> = listOf(
        container, content, textContainer, textContent, sentFill, sentInset, sentText, sentMuted,
        pillFill, pillRing, pillCount, stripFill, stripRing, quoteSnippet, quoteAmount, quoteToken,
    )

    private companion object {
        val PageBlack = Color(0xFF000000)
        val FlatGrey = Color(0xFF808080)
        val PageDarkGrey = Color(0xFF121212)
        val StripDark = Color(0xFF303030)
        val BlueLight = AccentRoles.Blue.light
        val BlueDark = AccentRoles.Blue.dark

        /** [this] drawn source-over onto opaque [ground], rounded to 8 bits per channel. */
        fun Color.over(ground: Color): Color {
            val top = toArgb()
            val bottom = ground.toArgb()
            val a = (top ushr 24) / 255.0
            fun channel(shift: Int): Int {
                val t = (top shr shift) and 0xFF
                val b = (bottom shr shift) and 0xFF
                return (t * a + b * (1 - a)).roundToInt()
            }
            return Color(red = channel(16), green = channel(8), blue = channel(0))
        }

        fun hex(color: Color): String =
            (color.toArgb() and 0xFFFFFF).toString(16).uppercase().padStart(6, '0')

        fun assertNear(expected: String, actual: Color) {
            val want = expected.toInt(16)
            val got = actual.toArgb() and 0xFFFFFF
            val close = listOf(16, 8, 0).all { abs(((want shr it) and 0xFF) - ((got shr it) and 0xFF)) <= 1 }
            assertTrue(close, "expected $expected, got ${hex(actual)}")
        }

        fun Double.floor2(): Double = floor(this * 100) / 100
    }
}
