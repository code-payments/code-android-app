package com.flipcash.app.messenger

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.flipcash.app.messenger.internal.ScreenshotTheme
import com.flipcash.app.messenger.internal.request.PendingDmStart
import com.flipcash.app.messenger.internal.screens.components.ComposerInsets
import com.flipcash.app.messenger.internal.screens.components.composerBarVerticalPadding
import com.getcode.theme.CodeTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.test.assertEquals

/**
 * The pending DM drew its composer edge to edge, behind the gesture bar. It now rests where a
 * chat's composer does and follows the keyboard: the navigation bar's inset less the drop the chat
 * sinks into it with the keyboard down, the keyboard's height with it up.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w412dp-h800dp-xhdpi")
class PendingDmComposerInsetsTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private class FakeInsets(bottom: Int) : WindowInsets {
        var bottom by mutableIntStateOf(bottom)
        override fun getLeft(density: Density, layoutDirection: LayoutDirection) = 0
        override fun getTop(density: Density) = 0
        override fun getRight(density: Density, layoutDirection: LayoutDirection) = 0
        override fun getBottom(density: Density) = bottom
    }

    private val navigation = FakeInsets(bottom = NAVIGATION_PX)
    private val ime = FakeInsets(bottom = 0)
    private val insets = ComposerInsets(
        ime = ime,
        imeSource = ime,
        imeTarget = ime,
        navigation = navigation,
        compact = COMPACT,
        normal = NORMAL,
        restDrop = REST_DROP,
    )
    private var verticalPadding: Dp = 0.dp

    private fun show(
        state: PendingDmStart.State = PendingDmStart.State.Idle,
        draft: String = "Hey",
    ) {
        composeRule.setContent {
            ScreenshotTheme(dark = false) {
                verticalPadding = composerBarVerticalPadding
                PendingDmContent(
                    recipientName = "Maya",
                    state = state,
                    text = rememberTextFieldState(draft),
                    onBack = {},
                    onSend = {},
                    insets = insets,
                )
            }
        }
        composeRule.waitForIdle()
    }

    private val density get() = composeRule.activity.resources.displayMetrics.density

    /** Distance from the composer's bottom edge to the bottom of the screen. */
    private fun bottomGap(): Dp {
        val root = composeRule.onRoot().getBoundsInRoot()
        val composer = composeRule.onNodeWithTag(PENDING_DM_COMPOSER_TAG).getBoundsInRoot()
        return root.bottom - composer.bottom
    }

    private fun leftMargin(): Dp = composeRule.onNodeWithTag(PENDING_DM_COMPOSER_TAG).getBoundsInRoot().left

    private fun setKeyboard(px: Int) {
        ime.bottom = px
        composeRule.waitForIdle()
    }

    @Test
    fun `keyboard down rests the composer above the gesture bar`() {
        show()
        val rest = verticalPadding + ((NAVIGATION_PX - REST_DROP_PX) / density).dp
        assertEquals(rest.value, bottomGap().value, 0.5f)
        // Clear of the gesture bar's whole inset bar the drop the chat's composer also sinks into it.
        assert(bottomGap() >= (NAVIGATION_PX / density).dp - (REST_DROP_PX / density).dp)
    }

    @Test
    fun `keyboard down keeps the compact side margin`() {
        show()
        assertEquals(COMPACT.value, leftMargin().value, 0.5f)
    }

    @Test
    fun `keyboard up lifts the composer onto it and opens out to the normal margin`() {
        show()
        setKeyboard(KEYBOARD_PX)
        assertEquals((verticalPadding + (KEYBOARD_PX / density).dp).value, bottomGap().value, 0.5f)
        assertEquals(NORMAL.value, leftMargin().value, 0.5f)
    }

    @Test
    fun `the keyboard going up and down returns the composer to where it rested`() {
        show()
        val rest = bottomGap()
        val restMargin = leftMargin()
        setKeyboard(KEYBOARD_PX)
        setKeyboard(0)
        assertEquals(rest.value, bottomGap().value, 0.5f)
        assertEquals(restMargin.value, leftMargin().value, 0.5f)
    }

    @Test
    fun `the side margins are symmetric with the keyboard down and up`() {
        show()
        val root = composeRule.onRoot().getBoundsInRoot()
        fun rightMargin() = root.right - composeRule.onNodeWithTag(PENDING_DM_COMPOSER_TAG).getBoundsInRoot().right
        assertEquals(COMPACT.value, rightMargin().value, 0.5f)
        setKeyboard(KEYBOARD_PX)
        assertEquals(NORMAL.value, rightMargin().value, 0.5f)
    }

    @Test
    fun `a long Pay Another Way draft keeps the composer on the keyboard`() {
        val draft = "Hey, can I send you the \$10.00 another way? ".repeat(6)
        show(draft = draft)
        setKeyboard(KEYBOARD_PX)
        assertEquals((verticalPadding + (KEYBOARD_PX / density).dp).value, bottomGap().value, 0.5f)
        assertEquals(NORMAL.value, leftMargin().value, 0.5f)
    }

    @Test
    fun `the margins sit on the row around the input, not on the input`() {
        // ChatInput reads its field's width before it applies the modifier it is given, so margins
        // passed to it left the field measured wide and wrapped a draft's first line late.
        val source = java.io.File("src/main/kotlin/com/flipcash/app/messenger/PendingDmScreen.kt").readText()
        val call = source.substringAfter("ChatInput(").substringBefore("submit =")
        assertEquals(false, "composerSidePadding" in call)
        assertEquals(false, "modifier =" in call)
        val row = source.substringBefore("ChatInput(").substringAfterLast("Row(")
        assertEquals(true, "composerSidePadding(insets, hasComposer = true)" in row)
    }

    private companion object {
        // xhdpi: 2 px to the dp.
        const val NAVIGATION_PX = 96
        const val REST_DROP_PX = 16
        const val KEYBOARD_PX = 600
        val COMPACT = 24.dp
        val NORMAL = 16.dp
        val REST_DROP = 8.dp
    }
}
