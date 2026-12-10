package com.flipcash.app.core.ui

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import com.flipcash.app.core.navigation.NavBarButton
import com.flipcash.app.theme.FlipcashPreview
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The tab bar is M3 Expressive's ShortNavigationBar: its tabs fill the bar top to bottom and the
 * bar is never shorter than the stock 64 dp, whatever the window's width class. This replaces the
 * design's 58 dp bar with 5 dp above and below the tabs (redesign plan §0): chrome follows M3E.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34])
class NavigationBarHeightTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    @Test
    @Config(qualifiers = "w400dp-h800dp-mdpi")
    fun `the tabs fill a stock-height bar on a phone`() = assertBarHeight()

    @Test
    @Config(qualifiers = "w320dp-h800dp-mdpi")
    fun `the tabs fill a stock-height bar on a compact phone`() = assertBarHeight()

    @Test
    @Config(qualifiers = "w700dp-h1000dp-mdpi")
    fun `the tabs fill a stock-height bar on a tablet`() = assertBarHeight()

    private fun assertBarHeight() {
        composeRule.setContent {
            FlipcashPreview {
                Box(Modifier.fillMaxWidth().testTag(HOST)) {
                    NavigationBar(
                        state = rememberNavigationBarState(selectedTab = NavBarButton.Chats),
                        onButtonClick = {},
                    )
                }
            }
        }
        val bar = composeRule.onNodeWithTag(HOST).getUnclippedBoundsInRoot()
        val tab = composeRule.onNodeWithTag("nav_chats").getUnclippedBoundsInRoot()
        assertEquals(0f, (tab.top - bar.top).value, 0.5f, "above the tabs")
        assertEquals(0f, (bar.bottom - tab.bottom).value, 0.5f, "below the tabs")
        assertTrue((bar.bottom - bar.top).value >= 64f - 0.5f, "bar height ${bar.bottom - bar.top}")
    }

    private companion object {
        const val HOST = "host"
    }
}
