package com.getcode.ui.components.button

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.width
import androidx.compose.material.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertHeightIsEqualTo
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import com.getcode.theme.ButtonMetrics
import com.getcode.theme.DesignSystem
import com.getcode.ui.theme.ButtonState
import com.getcode.ui.theme.CodeButton
import com.getcode.util.resources.icons.CentralIcon
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import kotlin.test.assertEquals

/**
 * The click gate: a button that is loading or succeeding never calls onClick, whatever `enabled`
 * says, for every style and for the deprecated `CodeButton` that money screens still call.
 */
@RunWith(RobolectricTestRunner::class)
@Suppress("DEPRECATION")
class FlipcashButtonTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private val styles = listOf(
        FlipcashButtonStyle.Filled,
        FlipcashButtonStyle.Subtle,
        FlipcashButtonStyle.TextLink,
        FlipcashButtonStyle.Filled05,
        FlipcashButtonStyle.Icon(CentralIcon.shareOs),
        FlipcashButtonStyle.Destructive,
        FlipcashButtonStyle.Outline,
    )

    @Test
    fun `an idle button fires once per tap`() {
        var clicks = 0
        composeTestRule.setContent {
            DesignSystem { FlipcashButton("Send", Modifier.testTag(TAG)) { clicks++ } }
        }
        button().assertIsEnabled().performClick()
        assertEquals(1, clicks)
    }

    @Test
    fun `a rapid double tap while loading fires nothing in any style`() =
        eachStyle { style, clicks ->
            FlipcashButton("Send", Modifier.testTag(TAG), style = style, enabled = true, isLoading = true) { clicks() }
        }

    @Test
    fun `a tap during success fires nothing in any style`() =
        eachStyle { style, clicks ->
            FlipcashButton("Send", Modifier.testTag(TAG), style = style, enabled = true, isSuccess = true) { clicks() }
        }

    @Test
    fun `idle to loading to success and back to idle fires once per idle tap`() {
        var clicks = 0
        var loading by mutableStateOf(false)
        var success by mutableStateOf(false)
        composeTestRule.setContent {
            DesignSystem {
                FlipcashButton("Send", Modifier.testTag(TAG), isLoading = loading, isSuccess = success) { clicks++ }
            }
        }
        button().performClick()
        assertEquals(1, clicks)

        loading = true
        composeTestRule.waitForIdle()
        doubleTap()
        assertEquals(1, clicks)

        loading = false
        success = true
        composeTestRule.waitForIdle()
        doubleTap()
        assertEquals(1, clicks)

        success = false
        composeTestRule.waitForIdle()
        button().assertIsEnabled().performClick()
        assertEquals(2, clicks)
    }

    @Test
    fun `a Bleed page's own colours keep the gate in any style`() =
        eachStyle { style, clicks ->
            FlipcashButton(
                "Leave Chat",
                Modifier.testTag(TAG),
                style = style,
                isLoading = true,
                containerColor = Color.DarkGray,
                contentColor = Color.LightGray,
            ) { clicks() }
        }

    @Test
    fun `an idle button in a Bleed page's own colours fires once per tap`() {
        var clicks = 0
        composeTestRule.setContent {
            DesignSystem {
                FlipcashButton(
                    "Share",
                    Modifier.testTag(TAG),
                    style = FlipcashButtonStyle.Outline,
                    size = FlipcashButtonSize.Compact,
                    contentColor = Color.LightGray,
                ) { clicks++ }
            }
        }
        button().assertIsEnabled().assertHeightIsEqualTo(ButtonMetrics.CompactHeight).performClick()
        assertEquals(1, clicks)
    }

    @Test
    fun `a disabled button fires nothing`() {
        var clicks = 0
        composeTestRule.setContent {
            DesignSystem { FlipcashButton("Send", Modifier.testTag(TAG), enabled = false) { clicks++ } }
        }
        doubleTap()
        assertEquals(0, clicks)
    }

    @Test
    fun `the deprecated CodeButton shares the gate in every state and overload`() {
        var clicks = 0
        var state by mutableStateOf(ButtonState.entries.first())
        composeTestRule.setContent {
            DesignSystem {
                Column {
                    CodeButton(text = "a", modifier = Modifier.testTag("text"), isLoading = true, buttonState = state) { clicks++ }
                    CodeButton(
                        text = "b",
                        modifier = Modifier.testTag("coloured"),
                        isSuccess = true,
                        buttonState = state,
                        textColor = Color.Red,
                    ) { clicks++ }
                    CodeButton(modifier = Modifier.testTag("slot"), onClick = { clicks++ }, isLoading = true, buttonState = state) {
                        Text("c")
                    }
                }
            }
        }
        ButtonState.entries.forEach { entry ->
            state = entry
            composeTestRule.waitForIdle()
            listOf("text", "coloured", "slot").forEach { tag ->
                composeTestRule.onNodeWithTag(tag).performTouchInput { click(); click() }
                composeTestRule.onNodeWithTag(tag).assertIsNotEnabled()
            }
            assertEquals(0, clicks, "CodeButton $entry fired while loading or succeeding")
        }
    }

    @Test
    fun `capsules are 56 dp, compact ones 40 dp, pills 32 dp and text links 48 dp`() {
        composeTestRule.setContent {
            DesignSystem {
                Column(Modifier.width(320.dp)) {
                    FlipcashButton("a", Modifier.fillMaxWidth().testTag("filled")) {}
                    FlipcashButton("b", Modifier.fillMaxWidth().testTag("subtle"), style = FlipcashButtonStyle.Subtle) {}
                    FlipcashButton("c", Modifier.testTag("compact"), size = FlipcashButtonSize.Compact) {}
                    FlipcashButton("e", Modifier.testTag("pill"), style = FlipcashButtonStyle.Subtle, size = FlipcashButtonSize.Pill) {}
                    FlipcashButton("d", Modifier.fillMaxWidth().testTag("link"), style = FlipcashButtonStyle.TextLink) {}
                }
            }
        }
        composeTestRule.onNodeWithTag("filled").assertHeightIsEqualTo(ButtonMetrics.Height)
        composeTestRule.onNodeWithTag("subtle").assertHeightIsEqualTo(ButtonMetrics.Height)
        composeTestRule.onNodeWithTag("compact").assertHeightIsEqualTo(ButtonMetrics.CompactHeight)
        composeTestRule.onNodeWithTag("pill").assertHeightIsEqualTo(ButtonMetrics.PillHeight)
        composeTestRule.onNodeWithTag("link").assertHeightIsEqualTo(ButtonMetrics.TextLinkHeight)
    }

    /** Shows [button] in each style in turn, double taps it and taps it through TalkBack: no clicks. */
    private fun eachStyle(button: @Composable (FlipcashButtonStyle, () -> Unit) -> Unit) {
        var clicks = 0
        var style by mutableStateOf(styles.first())
        composeTestRule.setContent {
            DesignSystem { button(style) { clicks++ } }
        }
        styles.forEach { shown ->
            style = shown
            composeTestRule.waitForIdle()
            doubleTap()
            tapThroughAccessibility()
            button().assertIsNotEnabled()
            assertEquals(0, clicks, "$shown fired")
        }
    }

    private fun button(): SemanticsNodeInteraction = composeTestRule.onNodeWithTag(TAG)

    private fun doubleTap() {
        button().performTouchInput {
            click()
            click()
        }
        composeTestRule.waitForIdle()
    }

    /** TalkBack's double tap: runs the node's click action if it exposes one. */
    private fun tapThroughAccessibility() {
        val action = button().fetchSemanticsNode().config.getOrNull(SemanticsActions.OnClick)
        composeTestRule.runOnIdle { action?.action?.invoke() }
    }

    private companion object {
        const val TAG = "button"
    }
}
