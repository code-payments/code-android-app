package com.getcode.ui.components.tray

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.dp
import com.getcode.theme.DesignSystem
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.GraphicsMode
import kotlin.math.abs
import kotlin.test.assertTrue

/** The header's mark sits at the card's top left, on its padding, as iOS's does. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class TrayHeaderLayoutTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun `the icon sits on the card's padding at the left`() {
        val iconPx = with(composeRule.density) { TrayMetrics.IconSize.toPx() }
        val marker = object : Painter() {
            override val intrinsicSize = Size(iconPx, iconPx)
            override fun DrawScope.onDraw() = drawRect(Color.Red)
        }
        composeRule.setContent {
            DesignSystem {
                Tray(
                    title = "Title",
                    actions = listOf(TrayAction("OK") {}),
                    onClose = {},
                    icon = TrayIcon.Image(marker),
                    modifier = Modifier.width(396.dp).testTag(CARD),
                )
            }
        }
        composeRule.waitForIdle()

        val pixels = composeRule.onNodeWithTag(CARD).captureToImage().toPixelMap()
        val redColumns = (0 until pixels.width).filter { x ->
            (0 until pixels.height).any { y -> pixels[x, y].isMarker() }
        }
        val padding = with(composeRule.density) { TrayMetrics.Padding.toPx() }
        assertTrue(redColumns.isNotEmpty(), "the icon was not drawn")
        assertTrue(abs(redColumns.first() - padding) <= 1f, "icon starts at ${redColumns.first()}, padding is $padding")
        assertTrue(abs(redColumns.size - iconPx) <= 1f, "icon is ${redColumns.size} px wide, not $iconPx")
    }

    @Test
    fun `a tray with no icon, header title or X collapses its header`() {
        composeRule.setContent {
            DesignSystem {
                TrayStack(
                    flow = rememberTrayFlow(Unit),
                    onClose = null,
                    actions = { emptyList() },
                    modifier = Modifier.width(396.dp).testTag(CARD),
                ) {
                    TrayPage(title = null) {
                        Box(Modifier.fillMaxWidth().height(48.dp).testTag(BODY))
                    }
                }
            }
        }
        composeRule.waitForIdle()

        val card = composeRule.onNodeWithTag(CARD).getBoundsInRoot()
        val body = composeRule.onNodeWithTag(BODY).getBoundsInRoot()
        val topGap = body.top - card.top
        assertTrue(
            abs((topGap - TrayMetrics.Padding).value) <= 1f,
            "body starts $topGap below card top, expected ${TrayMetrics.Padding}",
        )
        val cardHeight = card.bottom - card.top
        val expectedHeight = TrayMetrics.Padding * 2 + 48.dp
        assertTrue(
            abs((cardHeight - expectedHeight).value) <= 1f,
            "card height is $cardHeight, expected $expectedHeight",
        )
    }

    private fun Color.isMarker() = red > 0.9f && green < 0.1f && blue < 0.1f

    private companion object {
        const val CARD = "card"
        const val BODY = "body"
    }
}
