package com.getcode.ui.core

import android.view.View
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.core.graphics.Insets
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.assertEquals

/**
 * Where [bottomEdgePadding] puts a screen's last button for each way the bottom of the window can be
 * covered: the gesture handle (navigation-bar inset, nothing tappable), the 3-button bar (all of it
 * tappable), and the keyboard, with and without an `imePadding()` left under it.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w400dp-h800dp-xxhdpi")
class BottomEdgePaddingTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun `gesture navigation puts the button 20dp from the glass`() {
        show(Bars(navigation = 24.dp, tappable = 0.dp))
        assertGapUnderButton(20.dp)
    }

    @Test
    fun `3-button navigation puts the button 20dp above the bar`() {
        show(Bars(navigation = 48.dp, tappable = 48.dp))
        assertGapUnderButton(68.dp)
    }

    @Test
    fun `3-button navigation on the side leaves the bottom at 20dp`() {
        show(Bars(navigation = 0.dp, tappable = 0.dp, side = 48.dp))
        assertGapUnderButton(20.dp)
    }

    @Test
    fun `the keyboard lifts the button 20dp above it`() {
        show(Bars(navigation = 24.dp, tappable = 0.dp, ime = 320.dp))
        assertGapUnderButton(340.dp)
    }

    @Test
    fun `the keyboard lifts the button 20dp above it over the 3-button bar`() {
        show(Bars(navigation = 48.dp, tappable = 48.dp, ime = 320.dp))
        assertGapUnderButton(340.dp)
    }

    @Test
    fun `an imePadding under it does not lift the button twice`() {
        show(Bars(navigation = 24.dp, tappable = 0.dp, ime = 320.dp), imePaddingUnder = true)
        assertGapUnderButton(340.dp)
    }

    @Test
    fun `an imePadding over it does not lift the button twice`() {
        show(Bars(navigation = 24.dp, tappable = 0.dp, ime = 320.dp), imePaddingOver = true)
        assertGapUnderButton(340.dp)
    }

    @Test
    fun `under a text link the gap is 32dp`() {
        show(Bars(navigation = 24.dp, tappable = 0.dp), underTextLink = true)
        assertGapUnderButton(32.dp)
    }

    @Test
    fun `under a text link the gap is 32dp above the 3-button bar`() {
        show(Bars(navigation = 48.dp, tappable = 48.dp), underTextLink = true)
        assertGapUnderButton(80.dp)
    }

    private data class Bars(val navigation: Dp, val tappable: Dp, val ime: Dp = 0.dp, val side: Dp = 0.dp)

    private fun show(
        bars: Bars,
        imePaddingUnder: Boolean = false,
        imePaddingOver: Boolean = false,
        underTextLink: Boolean = false,
    ) {
        var view: View? = null
        composeRule.setContent {
            view = LocalView.current
            Box(Modifier.fillMaxSize().then(if (imePaddingOver) Modifier.imePadding() else Modifier)) {
                Column(
                    Modifier
                        .fillMaxSize()
                        .then(if (underTextLink) Modifier.bottomEdgePaddingUnderTextLink() else Modifier.bottomEdgePadding()),
                ) {
                    Spacer(Modifier.weight(1f))
                    Box(
                        Modifier
                            .fillMaxWidth()
                            .then(if (imePaddingUnder) Modifier.imePadding() else Modifier)
                            .height(56.dp)
                            .testTag(BUTTON),
                    )
                }
            }
        }
        composeRule.runOnIdle {
            val density = composeRule.activity.resources.displayMetrics.density
            fun px(dp: Dp) = (dp.value * density).toInt()
            ViewCompat.dispatchApplyWindowInsets(
                view!!,
                WindowInsetsCompat.Builder()
                    .setInsets(WindowInsetsCompat.Type.navigationBars(), Insets.of(0, 0, px(bars.side), px(bars.navigation)))
                    .setInsets(WindowInsetsCompat.Type.tappableElement(), Insets.of(0, 0, px(bars.side), px(bars.tappable)))
                    .setInsets(WindowInsetsCompat.Type.ime(), Insets.of(0, 0, 0, px(bars.ime)))
                    .setVisible(WindowInsetsCompat.Type.ime(), bars.ime > 0.dp)
                    .build(),
            )
        }
        composeRule.waitForIdle()
    }

    private fun assertGapUnderButton(expected: Dp) {
        val root = composeRule.onRoot().getBoundsInRoot()
        val button = composeRule.onNodeWithTag(BUTTON).getBoundsInRoot()
        assertEquals(expected.value, (root.bottom - button.bottom).value, 0.5f)
    }

    private companion object {
        const val BUTTON = "button"
    }
}
