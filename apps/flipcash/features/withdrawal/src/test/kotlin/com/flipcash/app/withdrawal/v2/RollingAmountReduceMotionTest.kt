package com.flipcash.app.withdrawal.v2

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.text.TextStyle
import com.getcode.theme.DesignSystem
import com.getcode.util.resources.LocalSystemSettings
import com.getcode.util.resources.SettingsHelper
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * F8: with the animator scale at 0 the changed digits swap at once, as one piece of text. At any other
 * scale the amount is drawn digit by digit so the changed ones can roll.
 */
@RunWith(RobolectricTestRunner::class)
class RollingAmountReduceMotionTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private fun settings(scale: Float) = object : SettingsHelper {
        override fun getGlobalIntSettingsValue(key: String): Int? = null
        override fun getGlobalFloatSettingsValue(key: String): Float? = scale
    }

    private fun show(scale: Float) {
        composeTestRule.setContent {
            CompositionLocalProvider(LocalSystemSettings provides settings(scale)) {
                DesignSystem {
                    RollingAmount(
                        text = "$9.80",
                        rollFrom = "$9.73",
                        rollsUp = true,
                        style = TextStyle.Default,
                        color = Color.Unspecified,
                    )
                }
            }
        }
    }

    @Test
    fun reduceMotionSwapsTheValueAsOneText() {
        show(scale = 0f)
        composeTestRule.onAllNodesWithText("$9.80").assertCountEquals(1)
    }

    @Test
    fun withMotionTheAmountIsDrawnPerDigitButReadAsOneAmount() {
        show(scale = 1f)
        // Read once, whole, by accessibility and by tests that look for the amount.
        composeTestRule.onAllNodesWithText("$9.80").assertCountEquals(1)
        // Drawn per digit: the unchanged digit is its own text, which the one-text swap has none of.
        composeTestRule.onAllNodesWithText("9", useUnmergedTree = true).assertCountEquals(1)
    }

    @Test
    fun reduceMotionHasNoPerDigitTexts() {
        show(scale = 0f)
        composeTestRule.onAllNodesWithText("9", useUnmergedTree = true).assertCountEquals(0)
    }
}
