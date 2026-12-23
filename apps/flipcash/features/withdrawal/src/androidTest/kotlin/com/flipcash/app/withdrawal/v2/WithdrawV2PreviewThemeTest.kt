package com.flipcash.app.withdrawal.v2

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.flipcash.app.theme.internal.FlipcashDarkColors
import com.flipcash.features.withdrawal.R
import com.getcode.manager.BottomBarManager
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * The preview activity draws under the production theme. This opens a fixture the way a person does, from
 * the activity's own picker, and reads the colours back off what the activity drew: nothing here sets
 * content or wraps a theme of its own, so it can only pass if the activity's theme is the Flipcash one.
 *
 * The generic Code theme's ground is 0xFF0F0C1F against Flipcash's 0xFF121212, a blue channel 13 steps of
 * 255 apart, so the ground is held to two steps.
 */
@RunWith(AndroidJUnit4::class)
class WithdrawV2PreviewThemeTest {

    @get:Rule
    val rule = createAndroidComposeRule<WithdrawV2PreviewActivity>()

    @Before
    fun clearTrays() = BottomBarManager.clear()

    @After
    fun clearTraysAfter() = BottomBarManager.clear()

    @Test
    fun theReviewFixtureIsDrawnInTheFlipcashDarkPalette() {
        rule.onNodeWithText(WithdrawV2Fixture.ReviewLocalCurrency.label).performScrollTo().performClick()
        val title = rule.activity.getString(R.string.withdrawV2_review_title)
        rule.waitUntil(timeoutMillis = 10_000) { rule.onAllNodesWithText(title).fetchSemanticsNodes().isNotEmpty() }
        rule.onNodeWithText(title).assertIsDisplayed()
        rule.waitForIdle()

        val card = rule.onNodeWithTag("withdraw-review-card").fetchSemanticsNode().boundsInRoot
        val screen = rule.onRoot().captureToImage().toPixelMap()
        val inside = with(rule.density) { 4.dp.roundToPx() }

        // The margin beside the card is the ground and nothing else.
        val ground = screen[(card.left / 2).toInt(), card.center.y.toInt()]
        assertNear("the ground", FlipcashDarkColors.backgroundMain, ground, GROUND_TOLERANCE)

        // 4dp inside the card's top edge is its padding: past the 1dp outline and above the first row.
        val fill = screen[card.center.x.toInt(), card.top.toInt() + inside]
        val expected = FlipcashDarkColors.backgroundRow.compositeOver(FlipcashDarkColors.backgroundMain)
        assertNear("the card", expected, fill, FILL_TOLERANCE)
    }

    private fun assertNear(what: String, expected: Color, actual: Color, tolerance: Float) {
        val near = abs(expected.red - actual.red) <= tolerance &&
            abs(expected.green - actual.green) <= tolerance &&
            abs(expected.blue - actual.blue) <= tolerance
        assertTrue("$what is ${actual.hex()}, not the Flipcash ${expected.hex()}", near)
    }

    private fun Color.hex(): String =
        "#%02X%02X%02X".format((red * 255).roundToInt(), (green * 255).roundToInt(), (blue * 255).roundToInt())

    private companion object {
        const val GROUND_TOLERANCE = 2f / 255f
        const val FILL_TOLERANCE = 4f / 255f
    }
}
