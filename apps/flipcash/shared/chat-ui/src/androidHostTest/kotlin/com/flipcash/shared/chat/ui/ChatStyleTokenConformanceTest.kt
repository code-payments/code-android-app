package com.flipcash.shared.chat.ui

import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import com.getcode.theme.DesignSystem
import org.json.JSONObject
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * [ChatStyle] holds the values the shared design tokens give iOS chat v2's `ChatStyle`: every key in
 * the tokens' `chat` block, and the bubble body type, which the tokens keep under typography.
 */
@RunWith(RobolectricTestRunner::class)
class ChatStyleTokenConformanceTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private val tokens = JSONObject(
        // Gradle runs host tests from the module directory; the tokens live with the theme's tests.
        File("../theme/src/commonTest/resources/design-tokens.json").readText()
    )

    /** Each token key's Android value, in the token's unit: dp for lengths, sp for type. */
    private val android: Map<String, Float> = mapOf(
        "ChatStyle.bubbleRadius" to ChatStyle.bubbleRadius.v,
        "ChatStyle.joinedRadius" to ChatStyle.joinedRadius.v,
        "ChatStyle.bubblePaddingX" to ChatStyle.bubblePaddingX.v,
        "ChatStyle.bubblePaddingY" to ChatStyle.bubblePaddingY.v,
        "ChatStyle.maxWidthFraction" to ChatStyle.maxWidthFraction,
        "ChatStyle.authorNameSize" to ChatStyle.authorNameSize.v,
        "ChatStyle.avatarStrokeWidth" to ChatStyle.avatarStrokeWidth.v,
        "ChatStyle.authorAvatarSize" to ChatStyle.authorAvatarSize.v,
        "ChatStyle.replyIconSize" to ChatStyle.replyIconSize.v,
        "ChatStyle.mentionSize" to ChatStyle.mentionSize.v,
        "ChatStyle.mentionBaselineNudge" to ChatStyle.mentionBaselineNudge.v,
        "ChatStyle.runGap" to ChatStyle.runGap.v,
        "ChatStyle.momentGap" to ChatStyle.momentGap.v,
        "ChatStyle.speakerGap" to ChatStyle.speakerGap.v,
        "ChatStyle.rowInset" to ChatStyle.rowInset.v,
        "ChatPhotoBubbleLayout.authorGutterWidth" to ChatStyle.authorGutterWidth.v,
        "ChatStyle.cardRadius" to ChatStyle.cardRadius.v,
        "ChatStyle.cardWidth" to ChatStyle.cardWidth.v,
        "ChatStyle.cardPaddingX" to ChatStyle.cardPaddingX.v,
        "ChatStyle.cardPaddingTop" to ChatStyle.cardPaddingTop.v,
        "ChatStyle.cardPaddingBottom" to ChatStyle.cardPaddingBottom.v,
        "ChatStyle.cardBlockGap" to ChatStyle.cardBlockGap.v,
        "ChatStyle.cardBadgeSize" to ChatStyle.cardBadgeSize.v,
        "ChatStyle.cardLabelSize" to ChatStyle.cardLabelSize.v,
        "ChatStyle.cardAmountSize" to ChatStyle.cardAmountSize.v,
        "ChatStyle.pillHeight" to ChatStyle.pillHeight.v,
        "ChatStyle.pillLeadingPadding" to ChatStyle.pillLeadingPadding.v,
        "ChatStyle.pillTrailingPadding" to ChatStyle.pillTrailingPadding.v,
        "ChatStyle.pillGap" to ChatStyle.pillGap.v,
        "ChatStyle.pillInnerGap" to ChatStyle.pillInnerGap.v,
        "ChatStyle.pillEmojiSize" to ChatStyle.pillEmojiSize.v,
        "ChatStyle.pillCountSize" to ChatStyle.pillCountSize.v,
        "ChatStyle.pillRingWidth" to ChatStyle.pillRingWidth.v,
        "ChatStyle.addReactionIconSize" to ChatStyle.addReactionIconSize.v,
    )

    /** Keys read in a composition, which [android] can't hold. */
    private val composed = setOf("ChatStyle.mutedTextOpacity")

    @Test
    fun `every chat token has its value in ChatStyle`() {
        val values = tokens.getJSONObject("chat").getJSONObject("values")
        val mismatches = mutableListOf<String>()
        values.keys().forEach { key ->
            if (key in composed) return@forEach
            val ours = android[key]
            if (ours == null) {
                mismatches += "$key: not in ChatStyle"
                return@forEach
            }
            val expected = values.getJSONObject(key).getDouble("value").toFloat()
            if (kotlin.math.abs(expected - ours) > 0.001f) mismatches += "$key: token $expected, ChatStyle $ours"
        }
        assertTrue(mismatches.isEmpty(), mismatches.joinToString("\n"))
    }

    @Test
    fun `the bubble body and muted text take the tokens' values`() {
        val body = tokens.getJSONObject("typography").getJSONObject("noAndroidName")
            .getJSONObject("ChatStyle.body").getJSONObject("value")
        val muted = tokens.getJSONObject("chat").getJSONObject("values").getJSONObject("ChatStyle.mutedTextOpacity")

        lateinit var style: TextStyle
        var mutedDark = 0f
        composeTestRule.setContent {
            DesignSystem {
                style = ChatStyle.body
                mutedDark = ChatStyle.mutedTextAlpha
            }
        }
        composeTestRule.waitForIdle()

        assertEquals(body.getDouble("size").toFloat(), style.fontSize.value)
        assertEquals(body.getDouble("lineHeight").toFloat(), style.lineHeight.value)
        assertEquals(FontWeight(body.getInt("weight")), style.fontWeight)
        assertEquals(muted.getDouble("value").toFloat(), mutedDark)
    }

    private val Dp.v: Float get() = value
    private val TextUnit.v: Float get() = value
}
