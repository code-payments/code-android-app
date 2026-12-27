package com.flipcash.app.backupkey

import android.view.View
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.core.graphics.Insets
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.flipcash.app.core.backup.AccessKeyBackupPromptModel.ButtonState
import com.getcode.theme.DesignSystem
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.assertEquals
import kotlin.test.assertTrue

private const val Save = "Save Access Key to Photos"
private const val Link = "Took a Screenshot Instead?"

/** The prompt's last action sits at the house bottom gap, with and without the screenshot link. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w411dp-h891dp-xxhdpi")
class AccessKeyBackupActionsTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun `without the link Save sits 32dp from the glass in gesture navigation`() {
        render(showsLink = false, navigation = 24.dp, tappable = 0.dp)
        assertEquals(32f, gapBelow(Save), 0.5f)
        composeRule.onAllNodesWithText(Link).assertCountEquals(0)
    }

    @Test
    fun `without the link Save sits 20dp above the 3-button bar`() {
        render(showsLink = false, navigation = 48.dp, tappable = 48.dp)
        assertEquals(48f + 20f, gapBelow(Save), 0.5f)
    }

    @Test
    fun `the link takes the bottom gap and Save sits 12dp above it`() {
        render(showsLink = true, navigation = 24.dp, tappable = 0.dp)
        assertEquals(32f, gapBelow(Link), 0.5f)
        assertEquals(32f + 48f + 12f, gapBelow(Save), 0.5f)
    }

    @Test
    fun `the link sits 32dp above the 3-button bar`() {
        render(showsLink = true, navigation = 48.dp, tappable = 48.dp)
        assertEquals(48f + 32f, gapBelow(Link), 0.5f)
    }

    @Test
    fun `Save glides up when the link appears`() {
        var showsLink by mutableStateOf(false)
        render({ showsLink }, navigation = 24.dp, tappable = 0.dp)

        composeRule.mainClock.autoAdvance = false
        composeRule.runOnUiThread { showsLink = true }
        val gaps = List(20) {
            composeRule.mainClock.advanceTimeByFrame()
            gapBelow(Save)
        }
        assertTrue(gaps.count { it in 34f..90f } >= 3, "Save jumped: $gaps")

        composeRule.mainClock.autoAdvance = true
        assertEquals(32f + 48f + 12f, gapBelow(Save), 0.5f)
    }

    private fun gapBelow(text: String): Float {
        val button = composeRule.onNode(hasClickAction() and hasText(text)).getUnclippedBoundsInRoot()
        return (composeRule.onRoot().getUnclippedBoundsInRoot().bottom - button.bottom).value
    }

    private fun render(showsLink: Boolean, navigation: Dp, tappable: Dp) =
        render({ showsLink }, navigation, tappable)

    private fun render(showsLink: () -> Boolean, navigation: Dp, tappable: Dp) {
        var view: View? = null
        composeRule.setContent {
            view = LocalView.current
            DesignSystem {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.BottomCenter) {
                    AccessKeyBackupActions(
                        showsLink = showsLink(),
                        buttonState = ButtonState.Normal,
                        onSave = {},
                        onTookScreenshot = {},
                    )
                }
            }
        }
        composeRule.runOnIdle {
            val density = composeRule.activity.resources.displayMetrics.density
            fun bottom(dp: Dp) = Insets.of(0, 0, 0, (dp.value * density).toInt())
            ViewCompat.dispatchApplyWindowInsets(
                view!!,
                WindowInsetsCompat.Builder()
                    .setInsets(WindowInsetsCompat.Type.navigationBars(), bottom(navigation))
                    .setInsets(WindowInsetsCompat.Type.tappableElement(), bottom(tappable))
                    .build(),
            )
        }
        composeRule.waitForIdle()
    }
}
