package com.flipcash.app.messenger.internal.invites

import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import com.flipcash.app.theme.FlipcashTheme
import com.flipcash.app.theme.internal.FlipcashDarkColors
import com.getcode.manager.BottomBarAction
import com.getcode.manager.BottomBarManager
import com.getcode.manager.BottomBarManager.BottomBarMessageType
import com.getcode.ui.components.bars.BottomBarView
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.math.abs

/**
 * A banner bar (Revoke Link's destructive bar, an info bar) keeps its fill and White title in both
 * appearances, so its filled action stays the dark scheme's white capsule with a visible label in
 * light mode too, never light mode's black capsule on the banner.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w400dp-h800dp-mdpi")
class BannerBarActionColorsTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun `an info bar's action is a white capsule in light mode`() = assertWhiteCapsule(BottomBarMessageType.INFO, dark = false)

    @Test
    fun `a destructive bar's action is a white capsule in light mode`() = assertWhiteCapsule(BottomBarMessageType.DESTRUCTIVE, dark = false)

    @Test
    fun `an info bar's action is a white capsule in dark mode`() = assertWhiteCapsule(BottomBarMessageType.INFO, dark = true)

    private fun assertWhiteCapsule(type: BottomBarMessageType, dark: Boolean) {
        val message = BottomBarManager.BottomBarMessage(
            title = "Revoke this link?",
            actions = listOf(BottomBarAction(text = "Revoke Link", testTag = TAG)),
            showCancel = true,
            type = type,
        )
        composeRule.mainClock.autoAdvance = false
        composeRule.setContent {
            FlipcashTheme(darkTheme = dark) {
                BottomBarView(bottomBarMessage = message, onShown = {}, onClose = {}, onBackPressed = {})
            }
        }
        repeat(30) { composeRule.mainClock.advanceTimeByFrame() }
        val pixels = composeRule.onNodeWithTag(TAG).captureToImage().toPixelMap()

        val fill = pixels[pixels.width / 8, pixels.height / 2]
        val white = FlipcashDarkColors.action
        assertTrue(
            "$type capsule fill: expected $white, was $fill",
            abs(fill.red - white.red) <= TOLERANCE && abs(fill.green - white.green) <= TOLERANCE &&
                abs(fill.blue - white.blue) <= TOLERANCE,
        )
        var labelPixels = 0
        for (x in pixels.width / 4 until pixels.width * 3 / 4) {
            for (y in 4 until pixels.height - 4) {
                if (abs(pixels[x, y].luminance() - fill.luminance()) > 0.3f) labelPixels++
            }
        }
        assertTrue("$type capsule label is not visible on its fill", labelPixels > 20)
    }

    private companion object {
        const val TAG = "banner-action"
        const val TOLERANCE = 2f / 255f
    }
}
