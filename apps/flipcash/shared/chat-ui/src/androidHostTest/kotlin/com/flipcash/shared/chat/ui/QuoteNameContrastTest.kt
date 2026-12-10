package com.flipcash.shared.chat.ui

import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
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
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.test.assertTrue
import kotlin.time.Instant

/**
 * A reply's quoted author name reads on its panel in the dark appearance. A purple author's raw
 * palette stop sat at about 1.6:1 on the panel inside a dark sent bubble, so "You" all but vanished
 * on the viewer's own replies.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w402dp-h600dp-xxhdpi")
class QuoteNameContrastTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun `a purple author's name reads on a dark sent bubble's quote`() = assertNameReads(isFromSelf = true)

    @Test
    fun `a purple author's name reads on a dark received bubble's quote`() = assertNameReads(isFromSelf = false)

    private fun assertNameReads(isFromSelf: Boolean) {
        val item = ChatListItem.ContentBubble(
            messageId = 42,
            contentIndex = 0,
            content = MessageContent.Reply(repliedMessageId = 1L, content = listOf(MessageContent.Text("reply"))),
            isFromSelf = isFromSelf,
            timestamp = Instant.fromEpochSeconds(1_000),
            quote = ChatQuote(
                messageId = 1L,
                authorName = AUTHOR,
                snippet = ChatQuoteSnippet.Text("the quoted message"),
                // The palette's start and middle stops for a purple hue, as generateComplementaryColorPalette builds them.
                accent = Color.hsv(245f, 0.75f, 0.85f),
                nameAccent = Color.hsv(265f, 0.75f * 0.95f, 0.85f),
            ),
        )
        composeRule.setContent {
            FlipcashTheme(darkTheme = true) {
                Box(Modifier.background(CodeTheme.colors.backgroundMain).padding(16.dp)) {
                    ContentBubble(item = item, position = BubblePosition.Solo)
                }
            }
        }
        composeRule.waitForIdle()

        val panel = composeRule.onNodeWithTag(REPLY_QUOTE_TAG, useUnmergedTree = true)
        val panelBounds = panel.fetchSemanticsNode().boundsInRoot
        val nameBounds = composeRule.onNodeWithText(AUTHOR, useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        val pixels = panel.captureToImage().toPixelMap()

        // The panel's ground is its most common colour: the text and the rule are a small share of it.
        val ground = (0 until pixels.height).flatMap { y -> (0 until pixels.width).map { x -> pixels[x, y] } }
            .groupingBy { it }.eachCount().maxBy { it.value }.key
        val left = (nameBounds.left - panelBounds.left).toInt().coerceAtLeast(0)
        val top = (nameBounds.top - panelBounds.top).toInt().coerceAtLeast(0)
        val right = (nameBounds.right - panelBounds.left).toInt().coerceAtMost(pixels.width)
        val bottom = (nameBounds.bottom - panelBounds.top).toInt().coerceAtMost(pixels.height)
        // The glyphs' solid cores carry the name's own colour; their edges blend into the ground.
        val best = (top until bottom).maxOf { y -> (left until right).maxOf { x -> contrast(pixels[x, y], ground) } }
        println("quote name contrast (isFromSelf=$isFromSelf): $best:1")

        assertTrue(best >= MIN_CONTRAST, "the quoted name is $best:1 on its panel")
    }

    private fun contrast(a: Color, b: Color): Double {
        val la = luminance(a)
        val lb = luminance(b)
        return (max(la, lb) + 0.05) / (min(la, lb) + 0.05)
    }

    private fun luminance(c: Color): Double {
        fun linear(v: Float) = if (v <= 0.04045f) v / 12.92 else ((v + 0.055) / 1.055).pow(2.4)
        return 0.2126 * linear(c.red) + 0.7152 * linear(c.green) + 0.0722 * linear(c.blue)
    }

    private companion object {
        const val AUTHOR = "You"

        /** WCAG's 4.5:1, less a hair for the name's colour being rounded to 8 bits on the way to the screen. */
        const val MIN_CONTRAST = 4.4
    }
}
