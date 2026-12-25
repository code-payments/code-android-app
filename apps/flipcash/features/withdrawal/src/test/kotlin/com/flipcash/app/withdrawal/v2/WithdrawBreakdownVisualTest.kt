package com.flipcash.app.withdrawal.v2

import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PixelMap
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
 * The breakdown's rows are plain (3.7): no card fill, no outline, no hairline between rows. These read the
 * pixels each row puts down: every point the row's text and icon do not reach is the screen's own ground.
 *
 * Left at mdpi, so a dp is a pixel.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w400dp-h800dp-mdpi")
class WithdrawBreakdownVisualTest {

    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()

    private val ground = FlipcashDarkColors.backgroundMain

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
                        totalMicros = 10_000_000,
                        currencyCode = CurrencyCode.USD,
                        onBack = {},
                        bottomInsets = WindowInsets(0, 0, 0, 0),
                    )
                }
            }
        }
        rule.waitForIdle()
        val nodes = rule.onAllNodesWithTag(BREAKDOWN_ROW_TAG)
        assertEquals(count, nodes.fetchSemanticsNodes().size, "every row is on screen")
        return List(count) { nodes[it].captureToImage().toPixelMap() }
    }

    private fun Color.near(other: Color, tolerance: Float = 0.02f) =
        abs(red - other.red) <= tolerance && abs(green - other.green) <= tolerance && abs(blue - other.blue) <= tolerance

    private fun PixelMap.assertGround(x: Int, y: Int, what: String) =
        assertTrue(this[x, y].near(ground), "$what is the ground at $x,$y, not ${this[x, y]}")

    @Test
    fun rowsDrawNoCardNoOutlineAndNoHairline() {
        val slices = rows(3)
        slices.forEachIndexed { i, slice ->
            val midX = slice.width / 2
            val midY = slice.height / 2
            // Empty parts of the row: the corners, the middle of each edge, and the gap between name and amount.
            slice.assertGround(0, 0, "row $i top-left corner")
            slice.assertGround(slice.width - 1, 0, "row $i top-right corner")
            slice.assertGround(0, slice.height - 1, "row $i bottom-left corner")
            slice.assertGround(slice.width - 1, slice.height - 1, "row $i bottom-right corner")
            slice.assertGround(midX, 0, "row $i top edge")
            slice.assertGround(midX, slice.height - 1, "row $i bottom edge (no hairline)")
            slice.assertGround(0, midY, "row $i left edge")
            slice.assertGround(slice.width - 1, midY, "row $i right edge")
            slice.assertGround(midX, midY, "row $i body (no fill)")
        }
    }
}
