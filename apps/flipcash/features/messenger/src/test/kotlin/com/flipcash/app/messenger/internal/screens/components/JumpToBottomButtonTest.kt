package com.flipcash.app.messenger.internal.screens.components

import androidx.activity.ComponentActivity
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.assertHeightIsEqualTo
import androidx.compose.ui.test.assertWidthIsEqualTo
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import com.flipcash.app.theme.FlipcashThemeWrapper
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.assertEquals

/** Chat v2's jump-to-bottom button: a 36dp circle drawn in a 48dp tap target. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w400dp-h800dp-xhdpi")
class JumpToBottomButtonTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private val button = "Jump to latest message"

    @Test
    fun `the target is 48dp around a 36dp circle`() {
        assertEquals(36.dp, JumpToBottomButtonSize)
        assertEquals(6.dp, JumpToBottomTargetOutset)
        composeRule.setContent {
            FlipcashThemeWrapper().Wrap {
                JumpToBottomButton(visible = true, unreadCount = 0, onClick = {})
            }
        }

        composeRule.onNodeWithContentDescription(button)
            .assertWidthIsEqualTo(48.dp)
            .assertHeightIsEqualTo(48.dp)
    }

    @Test
    fun `a tap outside the drawn circle but inside the target jumps`() {
        var taps = 0
        composeRule.setContent {
            FlipcashThemeWrapper().Wrap {
                JumpToBottomButton(visible = true, unreadCount = 0, onClick = { taps++ })
            }
        }

        // 3dp in from the target's edge: past the 36dp circle's, which sits 6dp in.
        composeRule.onNodeWithContentDescription(button).performTouchInput {
            click(Offset(centerX, 3.dp.toPx()))
        }

        composeRule.runOnIdle { assertEquals(1, taps) }
    }
}
