package com.getcode.ui.components.tray

import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import com.getcode.theme.DesignSystem
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.GraphicsMode
import kotlin.math.abs
import kotlin.test.assertEquals

/** A send that no swipe control on screen is running still shuts and dims the close button. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class TraySendInFlightTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private var sendInFlight by mutableStateOf(false)

    private enum class Step { Only }

    /**
     * The close button's pixels, and the surface's colour just beside it: one sRGB channel, which is
     * the space the alpha blends in.
     */
    private fun closeButton(): Pair<List<Float>, Float> {
        val card = composeRule.onNodeWithTag(CARD).fetchSemanticsNode().boundsInRoot
        val close = composeRule.onNodeWithContentDescription("Close").fetchSemanticsNode().boundsInRoot
            .translate(-card.left, -card.top)
        val map = composeRule.onNodeWithTag(CARD).captureToImage().toPixelMap()
        val pixels = (close.left.toInt() until close.right.toInt()).flatMap { x ->
            (close.top.toInt() until close.bottom.toInt()).map { y -> map[x, y].red }
        }
        val beside = close.left.toInt() - 4
        return pixels to map[beside, close.center.y.toInt()].red
    }

    @Test
    fun `a send in flight disables Close and draws it at a fifth`() {
        composeRule.setContent {
            DesignSystem {
                TrayStack(
                    flow = rememberTrayFlow(Step.Only),
                    onClose = {},
                    modifier = Modifier.testTag(CARD),
                    sendInFlight = sendInFlight,
                    actions = { emptyList() },
                    headerTitle = { it.name },
                ) {
                    TrayPage(title = null, message = "Message")
                }
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithContentDescription("Close").assertIsEnabled()
        val (open, surface) = closeButton()

        sendInFlight = true
        composeRule.waitForIdle()
        composeRule.onNodeWithContentDescription("Close").assertIsNotEnabled()
        val (shut, _) = closeButton()

        // The mark is the pixel furthest from the surface; dimmed, a fifth of that distance is left.
        val mark = open.indices.maxBy { abs(open[it] - surface) }
        val left = (shut[mark] - surface) / (open[mark] - surface)
        assertEquals(TrayMetrics.CloseSendingAlpha, left, 0.05f)
    }

    private companion object {
        const val CARD = "tray"
    }
}
