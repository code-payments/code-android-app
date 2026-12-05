package com.getcode.ui.components.tray

import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.getcode.navigation.scenes.TraySheetDefaults
import com.getcode.theme.ButtonMetrics
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * Holds [TrayMetrics] to the shared tokens' `metrics.tray` (each metric's Android value where it
 * records one), and the navigation seam's [TraySheetDefaults] to [TrayMetrics].
 *
 * The tokens are the copy PR 02 pinned in shared/theme, read by path so there is one pinned copy.
 */
class TrayTokenConformanceTest {

    private val tray: String = File("../../apps/flipcash/shared/theme/src/commonTest/resources/design-tokens.json")
        .readText()
        .let { json -> json.substring(json.indexOf("\n    \"tray\": {")) }

    @Test
    fun `tray metrics match the tokens`() {
        val mismatches = buildList {
            compare("padding", TrayMetrics.Padding)
            compare("iconToTitle", TrayMetrics.IconToTitle)
            compare("titleToBody", TrayMetrics.TitleToBody)
            compare("bodyToContent", TrayMetrics.BodyToContent)
            compare("contentToActions", TrayMetrics.ContentToActions)
            compare("iconSize", TrayMetrics.IconSize)
            compare("closeSize", TrayMetrics.CloseSize)
            compare("closeGlyphSize", TrayMetrics.CloseGlyphSize)
            compare("closeStroke", TrayMetrics.CloseStroke)
            compare("actionHeight", ButtonMetrics.Height)
            compare("actionGap", TrayMetrics.ActionGap)
            compare("rowHeight", TrayMetrics.RowHeight)
            compare("rowRadius", TrayMetrics.RowRadius)
            compare("rowGap", TrayMetrics.RowGap)
            compare("rowIconSize", TrayMetrics.RowIconSize)
            val opacity = tokenValue("bodyOpacity")
            if (opacity != TrayMetrics.BodyAlpha) add("bodyOpacity ${TrayMetrics.BodyAlpha}, token $opacity")
        }
        assertEquals(emptyList(), mismatches)
    }

    /**
     * The tokens' 44 is iOS's tap target; Android keeps M3's 48 dp minimum (implementation.md,
     * Buttons). Record it in the tokens as an `android` value in the next plugin PR.
     */
    @Test
    fun `the close target is M3's minimum, not iOS's 44`() {
        assertEquals(44f, tokenValue("closeHitSize"))
        assertEquals(48.dp, TrayMetrics.CloseHitSize)
    }

    @Test
    fun `the seam places the card with the tray's own geometry`() {
        assertEquals(TrayMetrics.TopInset, TraySheetDefaults.TopInset)
        assertEquals(TrayMetrics.MaxWidth, TraySheetDefaults.MaxWidth)
    }

    private fun MutableList<String>.compare(name: String, actual: Dp) {
        val token = tokenValue(name)
        if (actual.value != token) add("$name ${actual.value}, token $token")
    }

    /** The metric's Android value where the token records one, else its shared value. */
    private fun tokenValue(name: String): Float {
        val entry = tray.substring(tray.indexOf("\"TrayMetrics.$name\": {"))
        val block = entry.substring(0, entry.indexOf("\n      }"))
        val android = Regex("\"android\": \\{[^}]*\"value\": ([0-9.]+)").find(block)
        val shared = Regex("\"value\": ([0-9.]+)").find(block)
        return (android ?: shared)!!.groupValues[1].toFloat()
    }
}
