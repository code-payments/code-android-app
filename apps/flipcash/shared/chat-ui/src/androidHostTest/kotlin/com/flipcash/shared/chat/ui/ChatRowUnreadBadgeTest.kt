package com.flipcash.shared.chat.ui

import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertHeightIsEqualTo
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.flipcash.app.theme.FlipcashTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.test.assertTrue

/**
 * The chat row's [UnreadBadge] at the cap: textHeading's single line with 2dp above and below makes
 * the design's 18dp pill, and at a large font scale the pill grows with its line instead of
 * clipping the count. Native graphics, so text measures with the real face.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34])
class ChatRowUnreadBadgeTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun `99+ sits in an 18dp pill and fits inside it`() {
        val pill = render(fontScale = 1f).assertHeightIsEqualTo(18.dp).getBoundsInRoot()
        val label = composeRule.onNodeWithText("99+").getBoundsInRoot()
        assertTrue(label.left >= pill.left && label.right <= pill.right, "label $label overflows pill $pill")
        assertTrue(label.top >= pill.top && label.bottom <= pill.bottom, "label $label overflows pill $pill")
    }

    @Test
    fun `at font scale 2 the pill grows to hold the label`() {
        val pill = render(fontScale = 2f).getBoundsInRoot()
        val label = composeRule.onNodeWithText("99+").getBoundsInRoot()
        assertTrue(pill.bottom - pill.top > 18.dp, "pill $pill did not grow")
        assertTrue(label.left >= pill.left && label.right <= pill.right, "label $label overflows pill $pill")
        assertTrue(label.top >= pill.top && label.bottom <= pill.bottom, "label $label overflows pill $pill")
    }

    private fun render(fontScale: Float): SemanticsNodeInteraction {
        composeRule.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale)) {
                FlipcashTheme {
                    UnreadBadge(count = 150, modifier = Modifier.testTag(BADGE))
                }
            }
        }
        composeRule.waitForIdle()
        return composeRule.onNodeWithTag(BADGE)
    }

    private companion object {
        const val BADGE = "badge"
    }
}
