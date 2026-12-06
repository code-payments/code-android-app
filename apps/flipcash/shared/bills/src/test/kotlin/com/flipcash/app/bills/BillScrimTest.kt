package com.flipcash.app.bills

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import com.flipcash.app.theme.FlipcashTheme
import com.getcode.navigation.scrim.ScrimController
import com.getcode.navigation.scrim.ScrimOverlay
import com.getcode.theme.LocalSystemBarIcons
import com.getcode.theme.SystemBarIconsState
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.GraphicsMode
import kotlin.math.abs
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * A bill over a light page is presented dark, as iOS presents it: its scrim (`stayDark`, as
 * [BillOverlay] raises it) is the dark appearance's 60% and the bars draw light icons while it is
 * up. A plain scrim keeps the light appearance's 30% and leaves the bars to the page.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class BillScrimTest {

    @get:Rule
    val compose = createComposeRule()

    private val bars = SystemBarIconsState(appIsDark = false)
    private val scrim = ScrimController()

    private fun hostOnLightPage() {
        compose.setContent {
            CompositionLocalProvider(LocalSystemBarIcons provides bars) {
                FlipcashTheme(darkTheme = false) {
                    Box(Modifier.fillMaxSize().background(Color.White).testTag(PAGE)) {
                        ScrimOverlay(scrim)
                    }
                }
            }
        }
        compose.waitForIdle()
    }

    private fun settle() {
        compose.mainClock.advanceTimeBy(1_000)
        compose.waitForIdle()
    }

    /** The white page's grey level at its centre, under the scrim. */
    private fun pageGrey(): Float {
        val pixels = compose.onNodeWithTag(PAGE).captureToImage().toPixelMap()
        return pixels[pixels.width / 2, pixels.height / 2].red
    }

    @Test
    fun `the bill's scrim is the dark appearance's, with light bar icons while it is up`() {
        hostOnLightPage()
        scrim.show(stayDark = true, onDismiss = {})
        settle()

        assertTrue(abs(pageGrey() - 0.4f) < 0.02f, "white under a 60% black scrim, was ${pageGrey()}")
        assertTrue(bars.lightStatusBarIcons, "dark status icons over the dark scrim")
        assertTrue(bars.lightNavigationBarIcons, "dark navigation icons over the dark scrim")

        scrim.hide()
        settle()
        assertFalse(bars.lightStatusBarIcons, "the light icons stayed after the bill left")
    }

    @Test
    fun `a plain scrim keeps the light appearance's dim and the page's bars`() {
        hostOnLightPage()
        scrim.show(onDismiss = {})
        settle()

        assertTrue(abs(pageGrey() - 0.7f) < 0.02f, "white under a 30% black scrim, was ${pageGrey()}")
        assertFalse(bars.lightStatusBarIcons)
        assertFalse(bars.lightNavigationBarIcons)
    }

    private companion object {
        const val PAGE = "page"
    }
}
