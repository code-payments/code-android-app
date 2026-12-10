package com.getcode.ui.components

import androidx.activity.ComponentActivity
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import com.getcode.theme.DesignSystem
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.math.abs
import kotlin.test.assertTrue

/**
 * Every top bar puts its controls' circles on the 16dp keyline at both ends, as the tab bar does
 * (TabTopAppBar) and iOS's bar buttons do: an M3 IconButton, whose 40dp circle sits 4dp inside its
 * 48dp target, and a bare 40dp [CircularIconButton] alike.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w400dp-h800dp-mdpi")
class AppBarKeylineTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private fun setBar(glass: Boolean) {
        composeRule.setContent {
            DesignSystem {
                AppBarWithTitle(
                    title = { },
                    leftIcon = {
                        if (glass) {
                            CircularIconButton(modifier = AppBarDefaults.ControlFrame, onClick = {}, testTag = START) { Icon(Icons.Outlined.Add, null) }
                        } else {
                            AppBarDefaults.IconAction(onClick = {}, testTag = START) { Icon(Icons.Outlined.Add, null) }
                        }
                    },
                    rightContents = {
                        if (glass) {
                            CircularIconButton(modifier = AppBarDefaults.ControlFrame, onClick = {}, testTag = END) { Icon(Icons.Outlined.Add, null) }
                        } else {
                            AppBarDefaults.IconAction(onClick = {}, testTag = END) { Icon(Icons.Outlined.Add, null) }
                        }
                    },
                )
            }
        }
    }

    private fun bounds(tag: String) = composeRule.onNodeWithTag(tag).getBoundsInRoot()

    private fun assertNear(expected: Dp, actual: Dp, what: String) =
        assertTrue(abs((expected - actual).value) < 1f, "$what: expected $expected, was $actual")

    /** How far a control's drawn circle sits inside its laid-out bounds. */
    private fun circleInset(width: Dp) = (width - CircleSize) / 2

    @Test
    fun `icon buttons' circles sit on the keyline at both ends`() {
        setBar(glass = false)
        val start = bounds(START)
        val end = bounds(END)
        assertNear(Keyline, start.left + circleInset(start.right - start.left), "start circle's inset")
        assertNear(Keyline, SCREEN_WIDTH - (end.right - circleInset(end.right - end.left)), "end circle's inset")
    }

    @Test
    fun `round glass buttons' circles sit on the keyline at both ends`() {
        setBar(glass = true)
        val start = bounds(START)
        val end = bounds(END)
        assertNear(Keyline, start.left + circleInset(start.right - start.left), "start circle's inset")
        assertNear(Keyline, SCREEN_WIDTH - (end.right - circleInset(end.right - end.left)), "end circle's inset")
    }

    @Test
    fun `a title with nothing before it stays on the keyline`() {
        composeRule.setContent {
            DesignSystem {
                AppBarWithTitle(title = { Text("Title", Modifier.testTag(TITLE)) })
            }
        }
        assertNear(16.dp, bounds(TITLE).left, "title's start")
    }

    @Test
    fun `a title after a control starts past the control's target`() {
        composeRule.setContent {
            DesignSystem {
                AppBarWithTitle(
                    title = { Text("Title", Modifier.testTag(TITLE)) },
                    leftIcon = { AppBarDefaults.IconAction(onClick = {}, testTag = START) { Icon(Icons.Outlined.Add, null) } },
                )
            }
        }
        // The circle on the keyline, the 4dp to its 48dp target's end, and M3's 4dp gap to the title.
        assertNear(Keyline + CircleSize + 4.dp + 4.dp, bounds(TITLE).left, "title's start")
    }

    private companion object {
        const val START = "start"
        const val END = "end"
        val SCREEN_WIDTH = 400.dp
        val CircleSize = 40.dp
        const val TITLE = "title"
        val Keyline = 16.dp
    }
}
