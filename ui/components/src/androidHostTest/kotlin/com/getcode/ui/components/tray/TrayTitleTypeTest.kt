package com.getcode.ui.components.tray

import androidx.activity.ComponentActivity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import com.getcode.theme.DesignSystem
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import kotlin.test.assertEquals

/** The tray's titles take iOS's `TrayMetrics` type: the page title 24 Semibold, the header's 20 Semibold. */
@RunWith(RobolectricTestRunner::class)
class TrayTitleTypeTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private enum class Step { Only }

    @Test
    fun `the page title is 24 SemiBold`() {
        composeRule.setContent {
            DesignSystem { Tray(title = "Page title", actions = listOf(TrayAction("OK") {}), onClose = {}) }
        }
        val style = styleOf("Page title")
        assertEquals(24.sp, style.fontSize)
        assertEquals(FontWeight.SemiBold, style.fontWeight)
    }

    @Test
    fun `the header title is 20 SemiBold`() {
        composeRule.setContent {
            DesignSystem {
                TrayStack(
                    flow = rememberTrayFlow(Step.Only),
                    onClose = {},
                    actions = { listOf(TrayAction("OK") {}) },
                    headerTitle = { "Header title" },
                ) { TrayPage(title = null, message = "Message") }
            }
        }
        val style = styleOf("Header title")
        assertEquals(20.sp, style.fontSize)
        assertEquals(FontWeight.SemiBold, style.fontWeight)
    }

    private fun styleOf(text: String): TextStyle {
        composeRule.waitForIdle()
        val layouts = mutableListOf<TextLayoutResult>()
        composeRule.onNodeWithText(text).fetchSemanticsNode()
            .config.getOrNull(SemanticsActions.GetTextLayoutResult)?.action?.invoke(layouts)
        return layouts.single().layoutInput.style
    }
}
