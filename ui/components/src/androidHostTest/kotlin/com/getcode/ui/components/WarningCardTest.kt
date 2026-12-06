package com.getcode.ui.components

import androidx.compose.foundation.layout.width
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertHeightIsEqualTo
import androidx.compose.ui.test.assertWidthIsEqualTo
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import com.getcode.theme.DesignSystem
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import kotlin.test.assertEquals

@RunWith(RobolectricTestRunner::class)
class WarningCardTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private var clicks = 0
    private var dismissals = 0

    private fun show(width: Int = 360) {
        composeTestRule.setContent {
            DesignSystem {
                WarningCard(
                    modifier = Modifier.width(width.dp).testTag("card"),
                    title = "Notifications are off",
                    subtitle = "Turn them on",
                    dismissLabel = "Dismiss",
                    onClick = { clicks++ },
                    onDismiss = { dismissals++ },
                )
            }
        }
    }

    @Test
    fun `the X takes a 44dp target whatever the grid preset is`() {
        show()
        composeTestRule.onNodeWithTag("warning_card_dismiss")
            .assertWidthIsEqualTo(44.dp)
            .assertHeightIsEqualTo(44.dp)
    }

    @Test
    fun `the X sits 12dp in from the trailing edge`() {
        show()
        val card = composeTestRule.onNodeWithTag("card").getBoundsInRoot()
        val x = composeTestRule.onNodeWithTag("warning_card_dismiss").getBoundsInRoot()
        assertEquals(12f, (card.right - x.right).value, 0.5f)
    }

    @Test
    fun `a tap on the X dismisses and never reaches the card`() {
        show()
        composeTestRule.onNodeWithTag("warning_card_dismiss").performClick()
        assertEquals(1, dismissals)
        assertEquals(0, clicks)
    }

    @Test
    fun `a tap on the text opens the card and does not dismiss`() {
        show()
        composeTestRule.onNodeWithText("Notifications are off").performClick()
        assertEquals(1, clicks)
        assertEquals(0, dismissals)
    }

    // The house checklist-card row, as the iOS WarningCard lays it out.
    @Test
    fun `the glyph sits 16dp in from the card's leading and top edges in a 24dp frame`() {
        show()
        val card = composeTestRule.onNodeWithTag("card").getBoundsInRoot()
        val glyph = composeTestRule.onNodeWithTag("warning_card_glyph", useUnmergedTree = true).getBoundsInRoot()
        assertEquals(16f, (glyph.left - card.left).value, 0.5f)
        assertEquals(16f, (glyph.top - card.top).value, 0.5f)
        assertEquals(24f, (glyph.right - glyph.left).value, 0.5f)
        assertEquals(24f, (glyph.bottom - glyph.top).value, 0.5f)
    }

    @Test
    fun `the text starts 12dp after the glyph, level with its top`() {
        show()
        val glyph = composeTestRule.onNodeWithTag("warning_card_glyph", useUnmergedTree = true).getBoundsInRoot()
        val title = composeTestRule.onNodeWithText("Notifications are off", useUnmergedTree = true).getBoundsInRoot()
        assertEquals(12f, (title.left - glyph.right).value, 0.5f)
        assertEquals(glyph.top.value, title.top.value, 0.5f)
    }

    @Test
    fun `the subtitle sits 4dp below the title and 16dp above the card's bottom edge`() {
        show()
        val card = composeTestRule.onNodeWithTag("card").getBoundsInRoot()
        val title = composeTestRule.onNodeWithText("Notifications are off", useUnmergedTree = true).getBoundsInRoot()
        val subtitle = composeTestRule.onNodeWithText("Turn them on", useUnmergedTree = true).getBoundsInRoot()
        assertEquals(4f, (subtitle.top - title.bottom).value, 0.5f)
        assertEquals(16f, (card.bottom - subtitle.bottom).value, 0.5f)
    }

    @Test
    fun `the X is centred on the card's height`() {
        show()
        val card = composeTestRule.onNodeWithTag("card").getBoundsInRoot()
        val x = composeTestRule.onNodeWithTag("warning_card_dismiss").getBoundsInRoot()
        assertEquals(((card.top + card.bottom) / 2).value, ((x.top + x.bottom) / 2).value, 0.5f)
    }
}
