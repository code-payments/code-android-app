package com.getcode.navigation.scenes

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertTopPositionInRootIsEqualTo
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * A tray's content after its card shrinks, in the frame before [WrapContentDetent.Track] moves the
 * sheet's anchors.
 *
 * compose-unstyled's `Sheet` is still at the old detent's height then. It measures its content
 * with `minHeight = 0` and that height as the max, and places it at its own top. If the content
 * reports only its own height, the card is drawn at the old, taller top for one frame, with scrim
 * showing below it. On a device that frame comes when the card's resize spring settles and its
 * held height drops.
 */
@RunWith(RobolectricTestRunner::class)
class WrapContentDetentAlignBottomTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    @Test
    fun `bottom-aligned content stays on the sheet's bottom edge when the sheet is taller`() {
        val detent = WrapContentDetent()
        composeTestRule.setContent {
            StaleSheet(height = 356.dp) {
                with(detent) {
                    Box(Modifier.fillMaxWidth().content(alignBottom = true)) {
                        Box(Modifier.fillMaxWidth().height(316.dp).testTag(Card))
                    }
                }
            }
        }

        composeTestRule.onNodeWithTag(Card).assertTopPositionInRootIsEqualTo(40.dp)
        // The detent still follows the card, not the sheet it fills, so the sheet can come down to it.
        assertEquals(316.dp, detent.detent.calculateDetentHeight(1000.dp, 356.dp))
    }

    /** Stands in for the library's `Sheet` at a stale detent: fixed height, content at its top. */
    @Composable
    private fun StaleSheet(height: Dp, content: @Composable () -> Unit) {
        Layout(content) { measurables, constraints ->
            val heightPx = height.roundToPx()
            val placeable = measurables.single().measure(
                Constraints(
                    minWidth = constraints.maxWidth,
                    maxWidth = constraints.maxWidth,
                    minHeight = 0,
                    maxHeight = heightPx,
                ),
            )
            layout(constraints.maxWidth, heightPx) { placeable.place(0, 0) }
        }
    }

    private companion object {
        const val Card = "card"
    }
}
