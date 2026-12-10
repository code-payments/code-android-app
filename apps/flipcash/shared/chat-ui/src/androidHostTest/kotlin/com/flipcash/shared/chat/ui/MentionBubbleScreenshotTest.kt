package com.flipcash.shared.chat.ui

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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.dp
import com.flipcash.app.theme.FlipcashTheme
import com.flipcash.services.models.chat.MessageContent
import com.flipcash.shared.chat.models.ChatListItem
import com.flipcash.shared.chat.models.ChatQuote
import com.flipcash.shared.chat.models.ChatQuoteSnippet
import com.getcode.theme.CodeTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import kotlin.time.Instant

/**
 * Renders mention pills and reply quotes on sent and received bubbles, in both appearances: the
 * tonal pill in each bubble's own ink, and a purple "You" quote name on a dark sent bubble. Not an
 * assertion test; [MentionPillClearanceTest] and [QuoteNameContrastTest] hold the measurable parts.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w402dp-h560dp-xxhdpi")
class MentionBubbleScreenshotTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun rendersDark() = render(dark = true, fileName = "mention_bubbles_dark.png")

    @Test
    fun rendersLight() = render(dark = false, fileName = "mention_bubbles_light.png")

    private fun text(id: Long, body: String, isFromSelf: Boolean, quote: ChatQuote? = null) =
        ChatListItem.ContentBubble(
            messageId = id,
            contentIndex = 0,
            content = if (quote == null) {
                MessageContent.Text(body)
            } else {
                MessageContent.Reply(repliedMessageId = quote.messageId, content = listOf(MessageContent.Text(body)))
            },
            isFromSelf = isFromSelf,
            timestamp = Instant.fromEpochSeconds(1_000),
            quote = quote,
            mentions = detectMentions(body, emptyList()),
        )

    private fun render(dark: Boolean, fileName: String) {
        // The palette's start and middle stops for a purple hue, as generateComplementaryColorPalette builds them.
        val you = ChatQuote(
            messageId = 1L,
            authorName = "You",
            snippet = ChatQuoteSnippet.Text("Grouped run three"),
            accent = Color.hsv(245f, 0.75f, 0.85f),
            nameAccent = Color.hsv(265f, 0.75f * 0.95f, 0.85f),
        )
        val them = you.copy(
            messageId = 2L,
            authorName = "Verify B",
            snippet = ChatQuoteSnippet.Text("Member check-in"),
            accent = Color.hsv(70f, 0.75f, 0.85f),
            nameAccent = Color.hsv(90f, 0.75f * 0.95f, 0.85f),
        )
        val items = listOf(
            text(10, "@verify_b_2 hi", isFromSelf = true),
            text(11, "@verify_b_2 quote and mention check", isFromSelf = true, quote = you),
            text(12, "hey @jeff_2 are you around?", isFromSelf = false),
            text(13, "@cold_test yes, @jeff_2 too", isFromSelf = false, quote = them),
            text(14, "round2 reply check", isFromSelf = true, quote = you),
        )
        composeRule.mainClock.autoAdvance = false
        composeRule.setContent {
            FlipcashTheme(darkTheme = dark) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(CodeTheme.colors.backgroundMain)
                        .padding(vertical = 16.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    items.forEach { ContentBubble(item = it, position = BubblePosition.Solo) }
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
