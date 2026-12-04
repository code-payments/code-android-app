package com.flipcash.app.tipping.internal.components

import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.Density
import com.flipcash.app.theme.FlipcashTheme
import com.flipcash.app.tipping.internal.ChatSelectionActions
import com.flipcash.shared.chat.ChatMuteToggle
import com.flipcash.shared.chat.ChatReadToggle
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import kotlin.test.assertEquals

/**
 * Select mode's actions bar, in the tab bar's place: there only in select mode, disabled with
 * nothing selected, and wired to the actions the selection offers. A render of it is written to
 * `build/screenshots/` to set beside iOS's edit-mode bar.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w400dp-h800dp-mdpi")
class ChatSelectionBottomBarTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private val selection = mutableStateOf<ChatSelectionActions?>(null)
    private val taps = mutableListOf<String>()

    private fun show(
        archiveAction: SelectionArchiveAction = SelectionArchiveAction.Archive,
        dark: Boolean = true,
        fontScale: Float = 1f,
    ) {
        composeRule.setContent {
            val density = LocalDensity.current
            FlipcashTheme(darkTheme = dark) {
                CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale)) {
                Box(Modifier.fillMaxWidth().testTag(ROOT)) {
                    ChatSelectionBottomBar(
                        selectionActions = selection.value,
                        archiveAction = archiveAction,
                        onRead = { taps += "read" },
                        onMute = { taps += "mute" },
                        onUnmute = { taps += "unmute" },
                        onArchive = { taps += "archive" },
                    )
                }
                }
            }
        }
        composeRule.waitForIdle()
    }

    @Test
    fun `the bar is there only in select mode`() {
        show()
        composeRule.onNodeWithTag(BAR).assertDoesNotExist()

        selection.value = ChatSelectionActions(count = 0, read = ChatReadToggle.MarkRead, mute = ChatMuteToggle.Mute)
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(BAR).assertExists()

        selection.value = null
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(BAR).assertDoesNotExist()
    }

    @Test
    fun `with nothing selected the actions sit disabled`() {
        show()
        selection.value = ChatSelectionActions(count = 0, read = ChatReadToggle.MarkRead, mute = ChatMuteToggle.Mute)
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("action_mark_selection_read").assertIsNotEnabled()
        composeRule.onNodeWithTag("action_mute_selection").assertIsNotEnabled()
        composeRule.onNodeWithTag("action_archive_selection").assertIsNotEnabled()
    }

    @Test
    fun `each action does what the selection offers`() {
        show(archiveAction = SelectionArchiveAction.Unarchive)
        selection.value = ChatSelectionActions(count = 2, read = ChatReadToggle.MarkUnread, mute = ChatMuteToggle.Unmute)
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("action_mark_selection_unread").assertIsEnabled().performClick()
        composeRule.onNodeWithTag("action_unmute_selection").performClick()
        composeRule.onNodeWithTag("action_unarchive_selection").performClick()

        assertEquals(listOf("read", "unmute", "archive"), taps.toList())
    }

    @Test
    @Config(qualifiers = "w320dp-h800dp-mdpi")
    fun `the bar is the tab bar's 58dp on a compact phone`() {
        show()
        selection.value = ChatSelectionActions(count = 1, read = ChatReadToggle.MarkRead, mute = ChatMuteToggle.Mute)
        composeRule.waitForIdle()
        val bounds = composeRule.onNodeWithTag(BAR).getUnclippedBoundsInRoot()
        assertEquals(58f, (bounds.bottom - bounds.top).value, 0.5f)
    }

    @Test
    fun selectionActionsBar_dark() = render("dark")

    @Test
    fun selectionActionsBar_light() = render("light", dark = false)

    @Test
    fun selectionActionsBar_fontScale2() = render("dark_fontScale2", fontScale = 2f)

    private fun render(name: String, dark: Boolean = true, fontScale: Float = 1f) {
        show(dark = dark, fontScale = fontScale)
        selection.value = ChatSelectionActions(count = 2, read = ChatReadToggle.MarkRead, mute = ChatMuteToggle.Mute)
        composeRule.waitForIdle()

        val image = composeRule.onNodeWithTag(ROOT).captureToImage()
        val file = File(File("build/screenshots").apply { mkdirs() }, "chat_selection_actions_bar_$name.png")
        file.outputStream().use { image.asAndroidBitmap().compress(Bitmap.CompressFormat.PNG, 100, it) }
        println("SCREENSHOT_WRITTEN: ${file.absolutePath} (${image.width}x${image.height})")
    }

    private companion object {
        const val ROOT = "root"
        const val BAR = "chat_selection_actions"
    }
}
