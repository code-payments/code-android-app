package com.flipcash.shared.chat.ui

import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.dp
import com.flipcash.app.theme.FlipcashTheme
import com.flipcash.services.models.chat.MessageContent
import com.flipcash.shared.chat.models.ChatListItem
import com.flipcash.shared.chat.models.ChatQuote
import com.flipcash.shared.chat.models.ChatQuoteSnippet
import com.flipcash.shared.chat.reactions.ReactionBoost
import com.flipcash.shared.chat.reactions.ReactionPill
import com.flipcash.shared.chat.reactions.ReactionStrip
import com.getcode.theme.AccentRoles
import com.getcode.theme.CodeTheme
import com.getcode.theme.LocalAccentRoles
import com.getcode.theme.accentRoles
import com.getcode.ui.utils.generateComplementaryColorPalette
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Instant

/**
 * The chat surfaces that take their colour from the accent roles, and the ones that must not. Amber
 * roles are opaque, so a fill pixel equals its role exactly; the fixed blue set is translucent and
 * is only compared against itself.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
// SDK 32: the strip's glass builds a RuntimeShader on 33 and up, which Robolectric cannot construct.
@Config(sdk = [32], qualifiers = "w402dp-h1200dp-xxhdpi")
class AccentRolesChatSurfacesTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun `ChatStyle draws sent surfaces from the roles and leaves received ones alone`() {
        val seen = mutableMapOf<String, List<Color>>()
        composeRule.setContent {
            for (dark in listOf(false, true)) {
                for ((name, roles) in listOf("blue" to AccentRoles.Blue, "amber" to AmberRoles)) {
                    Themed(roles, dark) {
                        seen["$name-$dark-self"] = listOf(ChatStyle.fill(true), ChatStyle.text(true), ChatStyle.mutedText(true), ChatStyle.inset(true))
                        seen["$name-$dark-other"] = listOf(ChatStyle.fill(false), ChatStyle.text(false), ChatStyle.mutedText(false), ChatStyle.inset(false))
                        seen["$name-$dark-roles"] = CodeTheme.accentRoles.let { listOf(it.sentFill, it.sentText, it.sentMuted, it.sentInset) }
                    }
                }
            }
        }
        composeRule.waitForIdle()

        for (dark in listOf(false, true)) {
            assertEquals(seen.getValue("amber-$dark-roles"), seen.getValue("amber-$dark-self"), "dark=$dark sent")
            assertEquals(seen.getValue("blue-$dark-roles"), seen.getValue("blue-$dark-self"), "dark=$dark sent, switch off")
            assertEquals(seen.getValue("blue-$dark-other"), seen.getValue("amber-$dark-other"), "dark=$dark received")
        }
    }

    @Test
    fun `C7 light, incoming bubbles, others' pills and an unhighlighted strip are the same under any roles`() = assertUnchanged(dark = false)

    @Test
    fun `C7 dark, incoming bubbles, others' pills and an unhighlighted strip are the same under any roles`() = assertUnchanged(dark = true)

    private fun assertUnchanged(dark: Boolean) {
        composeRule.setContent {
            Column {
                Themed(AccentRoles.Blue, dark) { UnchangedScene("blue") }
                Themed(AccentRoles.Blue, dark) { UnchangedScene("control") }
                Themed(AmberRoles, dark) { UnchangedScene("amber") }
            }
        }
        composeRule.waitForIdle()

        // Two identical blue renders at different heights already differ by a few antialiased text
        // pixels, so amber is held to that control plus STRAY. A role leaking into a fill, ring or
        // ink would change hundreds of pixels.
        val results = SECTIONS.map { section ->
            val blue = capture("blue-$section")
            val control = blue.differingFrom(capture("control-$section"))
            val amber = blue.differingFrom(capture("amber-$section"))
            println("C7 dark=$dark $section: $amber pixels differ under amber, $control between two blue renders")
            Triple(section, control, amber)
        }
        for ((section, control, amber) in results) {
            assertTrue(amber <= control + STRAY, "dark=$dark $section: $amber pixels changed with the roles, $control in the control")
        }
    }

    private fun List<Color>.differingFrom(other: List<Color>): Int {
        assertEquals(size, other.size, "both panes have the same size")
        return indices.count { this[it] != other[it] }
    }

    @Test
    fun `a sent bubble fills with sentFill and its quote with sentInset, light`() = sentBubble(dark = false)

    @Test
    fun `a sent bubble fills with sentFill and its quote with sentInset, dark`() = sentBubble(dark = true)

    private fun sentBubble(dark: Boolean) {
        val roles = AmberRoles.forAppearance(dark)
        setSingle(dark) { ContentBubble(item = bubble(isFromSelf = true), position = BubblePosition.Solo) }

        val quote = capture(REPLY_QUOTE_TAG)
        assertTrue(quote.mostCommon().near(roles.sentInset, 2), "dark=$dark quote ground ${quote.mostCommon()} vs ${roles.sentInset}")
        val pane = capture(PANE)
        assertTrue(pane.count { it.near(roles.sentFill, 2) } > 500, "dark=$dark bubble fill")
    }

    @Test
    fun `the viewer's own pill takes pillFill, pillRing and pillCount, light`() = ownPill(dark = false)

    @Test
    fun `the viewer's own pill takes pillFill, pillRing and pillCount, dark`() = ownPill(dark = true)

    private fun ownPill(dark: Boolean) {
        val roles = AmberRoles.forAppearance(dark)
        setSingle(dark) { PillRow(listOf(ReactionPill(emoji = OWN, count = 12, selfReacted = true, pending = false))) }

        val pill = capture("reaction_pill_$OWN")
        assertTrue(pill.mostCommon().near(roles.pillFill, 2), "dark=$dark fill ${pill.mostCommon()} vs ${roles.pillFill}")
        assertTrue(pill.count { it.near(roles.pillRing, 2) } > 50, "dark=$dark ring")
        // Dark V2 gives pillCount and pillRing the same value, so only the light run tells the count apart.
        if (roles.pillCount != roles.pillRing) assertTrue(pill.count { it.near(roles.pillCount, 2) } > 5, "dark=$dark count")
    }

    @Test
    fun `a paid pill the viewer reacted to stays gold, light`() = paidPill(dark = false)

    @Test
    fun `a paid pill the viewer reacted to stays gold, dark`() = paidPill(dark = true)

    private fun paidPill(dark: Boolean) {
        val roles = AmberRoles.forAppearance(dark)
        var gold = Color.Unspecified
        setSingle(dark) {
            gold = CodeTheme.colors.reactionBoost
            PillRow(listOf(ReactionPill(emoji = OWN, count = 3, selfReacted = true, pending = false, boost = ReactionBoost(500), selfBoosted = true)))
        }

        val pill = capture("reaction_pill_$OWN")
        // A count, not `any`: an antialiased emoji edge can land on an amber value, while a real fill or ring covers hundreds of pixels.
        assertTrue(pill.count { it.near(roles.pillFill, 1) } < STRAY, "dark=$dark no amber fill")
        assertTrue(pill.count { it.near(roles.pillRing, 1) } < STRAY, "dark=$dark no amber ring")
        assertTrue(pill.count { it.near(gold, 2) } > 50, "dark=$dark gold ring")
    }

    @Test
    fun `the strip's highlighted entry takes stripFill and stripRing, the rest do not, light`() = strip(dark = false)

    @Test
    fun `the strip's highlighted entry takes stripFill and stripRing, the rest do not, dark`() = strip(dark = true)

    private fun strip(dark: Boolean) {
        val roles = AmberRoles.forAppearance(dark)
        setSingle(dark) {
            QuickReactionStrip(
                entries = listOf(ReactionStrip.Entry(emoji = OWN, highlighted = true), ReactionStrip.Entry(emoji = OTHER, highlighted = false)),
                onToggle = {},
                onOpenPicker = {},
            )
        }

        val highlighted = capture("quick_reaction_$OWN")
        assertTrue(highlighted.count { it.near(roles.stripFill, 2) } > 100, "dark=$dark strip fill")
        assertTrue(highlighted.count { it.near(roles.stripRing, 2) } > 20, "dark=$dark strip ring")
        for (tag in listOf("quick_reaction_$OTHER", "quick_reaction_plus")) {
            val pixels = capture(tag)
            assertTrue(pixels.count { it.near(roles.stripFill, 1) || it.near(roles.stripRing, 1) } < STRAY, "dark=$dark $tag")
        }
    }

    @Composable
    private fun UnchangedScene(pane: String) {
        Column {
            Box(Modifier.testTag("$pane-bubble")) {
                ContentBubble(item = bubble(isFromSelf = false), position = BubblePosition.Solo)
            }
            Box(Modifier.testTag("$pane-pills")) {
                PillRow(
                    listOf(
                        ReactionPill(emoji = OTHER, count = 2, selfReacted = false, pending = false),
                        ReactionPill(emoji = PAID, count = 1, selfReacted = false, pending = false, boost = ReactionBoost(500)),
                    ),
                )
            }
            Box(Modifier.testTag("$pane-strip")) {
                QuickReactionStrip(
                    entries = listOf(ReactionStrip.Entry(emoji = OWN, highlighted = false), ReactionStrip.Entry(emoji = OTHER, highlighted = false)),
                    onToggle = {},
                    onOpenPicker = {},
                )
            }
        }
    }

    @Composable
    private fun PillRow(pills: List<ReactionPill>) {
        ReactionPillRow(pills = pills, canReact = true, onToggle = {}, onPillLongClick = {}, onOpenPicker = {})
    }

    @Composable
    private fun Themed(roles: AccentRoles, dark: Boolean, modifier: Modifier = Modifier, content: @Composable () -> Unit) {
        FlipcashTheme(darkTheme = dark) {
            CompositionLocalProvider(LocalAccentRoles provides roles) {
                Box(modifier.width(400.dp).background(CodeTheme.colors.backgroundMain).padding(8.dp)) { content() }
            }
        }
    }

    /** Renders one pane under the amber roles. */
    private fun setSingle(dark: Boolean, content: @Composable () -> Unit) {
        composeRule.setContent { Themed(AmberRoles, dark, Modifier.testTag(PANE)) { content() } }
        composeRule.waitForIdle()
    }

    private fun capture(tag: String): List<Color> {
        val map = composeRule.onNodeWithTag(tag, useUnmergedTree = true).captureToImage().toPixelMap()
        return (0 until map.height).flatMap { y -> (0 until map.width).map { x -> map[x, y] } }
    }

    private fun List<Color>.mostCommon(): Color = groupingBy { it }.eachCount().maxBy { it.value }.key

    private fun bubble(isFromSelf: Boolean) = ChatListItem.ContentBubble(
        messageId = 42,
        contentIndex = 0,
        content = MessageContent.Reply(repliedMessageId = 1L, content = listOf(MessageContent.Text("see https://example.com"))),
        isFromSelf = isFromSelf,
        timestamp = Instant.fromEpochSeconds(1_000),
        quote = ChatQuote(
            messageId = 1L,
            authorName = "Author",
            snippet = ChatQuoteSnippet.Text("the quoted message"),
            accent = AUTHOR_PALETTE.first,
            nameAccent = AUTHOR_PALETTE.second,
        ),
    )

    private companion object {
        const val PANE = "pane"
        val SECTIONS = listOf("bubble", "pills", "strip")

        /** The quoted author's palette, derived as the view model derives it, from a sixteen-byte id. */
        val AUTHOR_PALETTE = requireNotNull(generateComplementaryColorPalette(List(16) { 4.toByte() }))
        const val OWN = "👍"
        const val OTHER = "😂"
        const val PAID = "🔥"

        /** Fewer matching pixels than this is antialiasing, not a fill or a ring. */
        const val STRAY = 20
    }
}
