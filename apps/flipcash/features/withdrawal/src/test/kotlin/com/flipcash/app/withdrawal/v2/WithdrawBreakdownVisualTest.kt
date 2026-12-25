package com.flipcash.app.withdrawal.v2

import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PixelMap
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import com.flipcash.app.theme.FlipcashTheme
import com.flipcash.app.theme.internal.FlipcashDarkColors
import com.getcode.opencode.model.financial.CurrencyCode
import com.getcode.theme.CodeTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.math.abs
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The breakdown's rows draw one card between them: filled and outlined like the Review's card, rounded at
 * its two ends only, with one hairline where two rows meet. These read the pixels each row puts down.
 *
 * Left at mdpi, so a dp is a pixel and the 1dp outline is the first row or column of each capture.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w400dp-h800dp-mdpi")
class WithdrawBreakdownVisualTest {

    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()

    private val ground = FlipcashDarkColors.backgroundMain
    private val fill = FlipcashDarkColors.backgroundRow.compositeOver(ground)

    private fun row(n: Int, partial: Boolean = false) = BreakdownRow(
        source = "tok-$n",
        name = "Coin $n",
        usedMicros = 1_000_000L * (n + 1),
        balanceMicros = 4_000_000L * (n + 1),
        partial = partial,
        image = null,
    )

    /** Shows [count] rows and returns each row's pixels, top to bottom. */
    private fun rows(count: Int): List<PixelMap> {
        rule.setContent {
            FlipcashTheme(darkTheme = true) {
                Box(modifier = Modifier.fillMaxSize().background(CodeTheme.colors.backgroundMain)) {
                    WithdrawBreakdownContent(
                        rows = List(count) { row(it, partial = it == count - 1) },
                        currencyCode = CurrencyCode.USD,
                        onBack = {},
                        bottomInsets = WindowInsets(0, 0, 0, 0),
                    )
                }
            }
        }
        rule.waitForIdle()
        val nodes = rule.onAllNodesWithTag(BREAKDOWN_ROW_TAG)
        val bounds = nodes.fetchSemanticsNodes().map { it.boundsInRoot }
        assertEquals(count, bounds.size, "every row is on screen")
        bounds.zipWithNext { above, below ->
            assertEquals(above.bottom, below.top, "a gap between two rows would cut the card")
        }
        return List(count) { nodes[it].captureToImage().toPixelMap() }
    }

    private fun Color.near(other: Color, tolerance: Float = 0.03f) =
        abs(red - other.red) <= tolerance && abs(green - other.green) <= tolerance && abs(blue - other.blue) <= tolerance

    private fun PixelMap.assertFill(x: Int, y: Int, what: String) =
        assertTrue(this[x, y].near(fill), "$what is backgroundRow over the ground at $x,$y, not ${this[x, y]}")

    private fun PixelMap.assertLine(x: Int, y: Int, what: String) =
        assertTrue(this[x, y].red > fill.red + 0.04f, "$what is lighter than the fill at $x,$y, not ${this[x, y]}")

    private fun PixelMap.assertGround(x: Int, y: Int, what: String) =
        assertTrue(this[x, y].near(ground, 0.02f), "$what is the ground at $x,$y, not ${this[x, y]}")

    @Test
    fun twoRowsAreOneOutlinedCardWithOneHairlineBetweenThem() {
        val (top, bottom) = rows(2)
        val midX = top.width / 2
        val midY = top.height / 2

        // Both rows are filled, and outlined down both sides.
        top.assertFill(midX, 6, "the first row")
        bottom.assertFill(midX, 6, "the last row")
        for ((name, slice) in listOf("first" to top, "last" to bottom)) {
            slice.assertLine(0, midY, "the $name row's left edge")
            slice.assertLine(slice.width - 1, midY, "the $name row's right edge")
        }

        // The card closes across the top of the first row and the bottom of the last, with round corners.
        top.assertLine(midX, 0, "the card's top edge")
        top.assertGround(0, 0, "outside the top-left corner")
        top.assertGround(top.width - 1, 0, "outside the top-right corner")
        bottom.assertLine(midX, bottom.height - 1, "the card's bottom edge")
        bottom.assertGround(0, bottom.height - 1, "outside the bottom-left corner")
        bottom.assertGround(bottom.width - 1, bottom.height - 1, "outside the bottom-right corner")

        // Where they meet the sides run straight through and one hairline crosses, drawn by the row above.
        top.assertLine(0, top.height - 1, "the first row's side at the seam")
        top.assertLine(midX, top.height - 1, "the hairline between the rows")
        bottom.assertFill(midX, 0, "the last row under the hairline")
        bottom.assertLine(0, 0, "the last row's side at the seam")
    }

    @Test
    fun aRowBetweenTheEndsHasSidesAndAHairlineAndNoCorners() {
        val middle = rows(3)[1]
        val midX = middle.width / 2

        middle.assertFill(midX, 0, "the middle row's top")
        middle.assertFill(midX, 6, "the middle row")
        middle.assertLine(0, 0, "its left side at the top")
        middle.assertLine(0, middle.height - 1, "its left side at the bottom")
        middle.assertLine(middle.width - 1, 0, "its right side at the top")
        middle.assertLine(midX, middle.height - 1, "the hairline under it")
    }

    @Test
    fun aSingleRowIsAWholeCard() {
        val only = rows(1).single()
        val midX = only.width / 2

        only.assertFill(midX, 6, "the row")
        only.assertLine(midX, 0, "the card's top edge")
        only.assertLine(midX, only.height - 1, "the card's bottom edge")
        only.assertGround(0, 0, "outside the top-left corner")
        only.assertGround(0, only.height - 1, "outside the bottom-left corner")
    }
}
