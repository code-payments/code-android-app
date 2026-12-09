package com.flipcash.shared.chat.ui

import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.dp
import com.getcode.theme.DesignSystem
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.math.abs
import kotlin.test.assertTrue

/**
 * A mention's pill leaves even room above and below its handle's letters, so the handle doesn't
 * read as squeezed into it. Drawn the way a text bubble draws its body: [buildMentionedText],
 * [mentionSpanStyle] and [drawMentionPills] on a [ChatStyle.body] line.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w402dp-h600dp-xxhdpi")
class MentionPillClearanceTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    // colour-literal: test fixtures, chosen so letters, pill and page separate by channel.
    private val page = Color.White
    private val letters = Color.Red
    private val pill = Color.Blue

    @Test
    fun `the pill clears the handle's letters above and below`() = assertEvenClearance()

    /** The room is in dp and the letters in sp, so a large text size is where the two drift apart. */
    @Test
    @Config(fontScale = 2f)
    fun `the pill stays even around the letters at twice the text size`() = assertEvenClearance()

    private fun assertEvenClearance() {
        // `f` and `@` reach highest, `j` and `_` lowest.
        val text = "hi @jeff_2 there"
        composeRule.setContent {
            DesignSystem {
                val built = buildMentionedText(
                    text = text,
                    mentions = detectMentions(text, emptyList()),
                    linkStyle = SpanStyle(),
                    mentionStyle = mentionSpanStyle().copy(color = letters),
                    onMentionClick = null,
                )
                val density = LocalDensity.current
                var layout by remember { mutableStateOf<TextLayoutResult?>(null) }
                Box(Modifier.background(page).padding(24.dp)) {
                    Text(
                        text = built.text,
                        inlineContent = mapOf(mentionSpacingContent(density)),
                        style = ChatStyle.body,
                        color = page,
                        onTextLayout = { layout = it },
                        modifier = Modifier
                            .testTag(TAG)
                            .drawBehind { layout?.let { drawMentionPills(it, built.handles, pill) } },
                    )
                }
            }
        }
        composeRule.waitForIdle()

        val pixels = composeRule.onNodeWithTag(TAG).captureToImage().toPixelMap()
        var pillTop = Int.MAX_VALUE
        var pillBottom = Int.MIN_VALUE
        var glyphTop = Int.MAX_VALUE
        var glyphBottom = Int.MIN_VALUE
        for (y in 0 until pixels.height) for (x in 0 until pixels.width) {
            val c = pixels[x, y]
            // Letters blend red into the pill and the page; the pill's own soft edge has red equal to green.
            if (c.red - c.green > 0.25f) {
                glyphTop = minOf(glyphTop, y); glyphBottom = maxOf(glyphBottom, y)
            } else if (c.blue > 0.5f && c.red < 0.5f) {
                pillTop = minOf(pillTop, y); pillBottom = maxOf(pillBottom, y)
            }
        }
        val px = composeRule.activity.resources.displayMetrics.density
        val above = (glyphTop - pillTop) / px
        val below = (pillBottom - glyphBottom) / px
        println("mention pill clearance: above=${above}dp below=${below}dp pill=${(pillBottom - pillTop + 1) / px}dp")

        assertTrue(above >= MIN_CLEARANCE_DP, "only ${above}dp between the pill's top and the handle's letters")
        assertTrue(below >= MIN_CLEARANCE_DP, "only ${below}dp between the handle's letters and the pill's bottom")
        assertTrue(abs(above - below) <= MAX_IMBALANCE_DP, "lopsided: ${above}dp above the letters, ${below}dp below")
    }

    private companion object {
        const val TAG = "mention_body"

        /** Enough that the letters don't touch the pill's edge at any density. */
        const val MIN_CLEARANCE_DP = 1.5f

        /** The pill sits evenly on the letters, not on its descenders or its capitals. */
        const val MAX_IMBALANCE_DP = 1f
    }
}
