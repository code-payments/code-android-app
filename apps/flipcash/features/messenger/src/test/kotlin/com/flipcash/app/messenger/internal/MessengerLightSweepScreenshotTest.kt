package com.flipcash.app.messenger.internal

import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.dp
import com.flipcash.app.messenger.internal.link.ComposerLinkPreviewState
import com.flipcash.app.messenger.internal.pins.PinBar
import com.flipcash.app.messenger.internal.screens.ReactorsSheet
import com.flipcash.app.messenger.internal.screens.components.ComposerLinkCard
import com.flipcash.app.messenger.internal.screens.components.GatedTranscriptPlaceholder
import com.flipcash.app.messenger.internal.screens.components.JumpToBottomButton
import com.flipcash.app.messenger.internal.screens.components.PinnedMessageBar
import com.flipcash.app.messenger.internal.screens.components.ReturnToChatChip
import com.flipcash.app.theme.FlipcashTheme
import com.flipcash.shared.chat.reactions.ReactionBoost
import com.flipcash.shared.chat.reactions.ReactionPill
import com.getcode.theme.CodeTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/**
 * Renders the messenger pieces the light sweep (PR 15b) touched that no other screenshot covers,
 * in both appearances: the pin bar, the return chip, jump-to-bottom, the gated placeholder, the
 * composer's link card and the reactors sheet. Not an assertion test; the dark files must not
 * change with the sweep.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [32], qualifiers = "w400dp-h900dp-xhdpi")
class MessengerLightSweepScreenshotTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun rendersChrome() = render("messenger_light_sweep_chrome.png", dark = true) { Chrome() }

    @Test
    fun rendersChromeLight() = render("messenger_light_sweep_chrome_light.png", dark = false) { Chrome() }

    @Test
    fun rendersReactors() = render("messenger_light_sweep_reactors.png", dark = true) { Reactors() }

    @Test
    fun rendersReactorsLight() = render("messenger_light_sweep_reactors_light.png", dark = false) { Reactors() }

    @androidx.compose.runtime.Composable
    private fun Chrome() {
        PinnedMessageBar(bar = PinBar.Fetching, quote = null, spoken = null, onTap = {}, onOpenList = {})
        ReturnToChatChip(title = "Ballers", onClick = {})
        JumpToBottomButton(visible = true, unreadCount = 3, onClick = {})
        ComposerLinkCard(
            state = ComposerLinkPreviewState.Loading(url = "https://flipcash.com", host = "flipcash.com"),
            onRemove = {},
        )
        ComposerLinkCard(
            state = ComposerLinkPreviewState.Ready(
                url = "https://flipcash.com",
                host = "flipcash.com",
                title = "Flipcash",
                description = "Instant, global, private payments.",
                image = null,
                imageUploading = false,
            ),
            onRemove = {},
        )
        GatedTranscriptPlaceholder()
    }

    @androidx.compose.runtime.Composable
    private fun Reactors() {
        ReactorsSheet(
            pills = listOf(
                ReactionPill(emoji = "🔥", count = 3, selfReacted = true, pending = false),
                ReactionPill(emoji = "😂", count = 2, selfReacted = false, pending = false),
                ReactionPill(emoji = "💸", count = 1, selfReacted = false, pending = false, boost = ReactionBoost(total = 500)),
            ),
            rows = emptyList(),
            loading = true,
            hasMore = false,
            onLoadMore = {},
            onOpenProfile = {},
            onDismiss = {},
        )
    }

    private fun render(fileName: String, dark: Boolean, content: @androidx.compose.runtime.Composable () -> Unit) {
        composeRule.mainClock.autoAdvance = false
        composeRule.setContent {
            FlipcashTheme(darkTheme = dark) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(CodeTheme.colors.backgroundMain)
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    content()
                }
            }
        }
        repeat(30) { composeRule.mainClock.advanceTimeByFrame() }
        val root: View = composeRule.activity.findViewById(android.R.id.content)
        val bitmap = Bitmap.createBitmap(root.width, root.height, Bitmap.Config.ARGB_8888)
        root.draw(Canvas(bitmap))
        val file = File(File("build/screenshots").apply { mkdirs() }, fileName)
        file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        println("SCREENSHOT_WRITTEN: ${file.absolutePath} (${bitmap.width}x${bitmap.height})")
    }
}
