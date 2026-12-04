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

/**
 * The tab bar keeps the design's 5 dp above and below its tabs, so it is 58 dp tall on a device
 * (redesign plan §0), whatever the window's width class.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34])
class NavigationBarHeightTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    @Test
    @Config(qualifiers = "w400dp-h800dp-mdpi")
    fun `the bar keeps 5dp above and below its tabs on a phone`() = assertBarHeight()

    @Test
    @Config(qualifiers = "w320dp-h800dp-mdpi")
    fun `the bar keeps 5dp above and below its tabs on a compact phone`() = assertBarHeight()

    @Test
    @Config(qualifiers = "w700dp-h1000dp-mdpi")
    fun `the bar keeps 5dp above and below its tabs on a tablet`() = assertBarHeight()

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
        // The tab's own height rides on the host's font metrics; the bar's padding does not.
        assertEquals(5f, (tab.top - bar.top).value, 0.5f, "above the tabs")
        assertEquals(5f, (bar.bottom - tab.bottom).value, 0.5f, "below the tabs")
    }

    private companion object {
        const val HOST = "host"
    }
}
