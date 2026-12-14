package com.flipcash.shared.chat.ui

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.LineHeightStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.getcode.theme.CodeTheme
import com.getcode.theme.accentRoles

/**
 * The chat transcript's look, iOS chat v2's `ChatStyle`: bubble shape and type, sender colours, row
 * spacing, the money card and reaction pills. Every transcript surface reads its values here, so
 * one change lands everywhere at once. Names follow the iOS constants, which key the `chat` block
 * of the shared design tokens; lengths are fixed dp, not the theme's width-scaled grid.
 *
 * Colours come from [CodeTheme]'s `chat` roles, so they follow the appearance.
 */
object ChatStyle {

    // region Bubble

    /** A bubble's corner radius, capped at half its height, so a one-line bubble is a capsule. */
    val bubbleRadius: Dp = 20.dp

    /** The inner corner where two bubbles of one sender's run meet. */
    val joinedRadius: Dp = 20.dp

    /** Text inset from a bubble's leading and trailing edges. */
    val bubblePaddingX: Dp = 14.dp

    /** Text inset from a bubble's top and bottom edges. */
    val bubblePaddingY: Dp = 10.dp

    /** The widest a bubble grows, as a share of the transcript's width. */
    const val maxWidthFraction: Float = 0.78f

    /** [body]'s size, for drawing that measures against it outside a composition (mention pills). */
    val bodySize = 17.sp

    /**
     * Message text inside a bubble: 17sp Regular on a 22sp line in the bundled Roboto, the extra
     * leading split above and below the glyphs. The composer's draft takes it too.
     */
    val body: TextStyle
        @Composable get() = CodeTheme.typography.textBody.copy(
            fontSize = bodySize,
            lineHeight = 22.sp,
            lineHeightStyle = LineHeightStyle(
                alignment = LineHeightStyle.Alignment.Center,
                trim = LineHeightStyle.Trim.None,
            ),
        )

    /** How much of a bubble's ink its muted text takes: 60% in the dark, 70% in the light. */
    val mutedTextAlpha: Float
        @Composable get() = if (CodeTheme.colors.isDark) 0.6f else 0.7f

    /** A bubble's fill for its sender: the accent role `sentFill` for the viewer's own. */
    @Composable
    fun fill(isFromSelf: Boolean): Color =
        if (isFromSelf) CodeTheme.accentRoles.sentFill else CodeTheme.colors.chat.incomingBubble.background

    /** Body text and links on a sender's bubble: the accent role `sentText` for the viewer's own. */
    @Composable
    fun text(isFromSelf: Boolean): Color =
        if (isFromSelf) CodeTheme.accentRoles.sentText else CodeTheme.colors.textMain

    /**
     * Muted text on a sender's bubble: a tombstone and the "Edited" marker. The accent role
     * `sentMuted` for the viewer's own, drawn as given.
     */
    @Composable
    fun mutedText(isFromSelf: Boolean): Color =
        if (isFromSelf) CodeTheme.accentRoles.sentMuted else text(false).copy(alpha = mutedTextAlpha)

    /**
     * The ground of a mention pill or a quote panel inside a sender's bubble: the accent role
     * `sentInset` for the viewer's own, [MentionPill.fill] of the body ink otherwise.
     */
    @Composable
    fun inset(isFromSelf: Boolean): Color =
        if (isFromSelf) CodeTheme.accentRoles.sentInset else MentionPill.fill(ink = text(false))

    // endregion

    // region Ink and fills per appearance

    /**
     * Text or a glyph at a strength per appearance: white at [dark] in the dark appearance, black at
     * [light] in light (iOS `ChatStyle.ink`). Light usually needs a stronger ink than dark to hold
     * 4.5:1, so the two are set apart.
     */
    @Composable
    fun ink(dark: Float, light: Float = dark): Color =
        CodeTheme.colors.textMain.copy(alpha = if (CodeTheme.colors.isDark) dark else light)

    /**
     * A translucent fill: white at [dark] in the dark appearance, the system grey (#787880) at
     * [light] in light. Never black at the dark alpha, which reads as a smudge on white.
     */
    @Composable
    fun wash(dark: Float, light: Float): Color = with(CodeTheme.colors) {
        chat.wash.copy(alpha = if (isDark) dark else light)
    }

    /**
     * A recessed fill, a well cut into its surface: black at [dark] in the dark appearance, the
     * system grey (#747480) at [light] in light.
     */
    @Composable
    fun recess(dark: Float, light: Float): Color = with(CodeTheme.colors) {
        chat.recess.copy(alpha = if (isDark) dark else light)
    }

    /** A card's hairline outline: white at [dark] in the dark appearance, the row separator in light. */
    @Composable
    fun hairline(dark: Float): Color = with(CodeTheme.colors) {
        if (isDark) chat.wash.copy(alpha = dark) else rowSeparator
    }

    /**
     * The amount or count beside a boost: the boost gold at half in the dark appearance, the full
     * (deeper) gold in light, where any fade falls under 4.5:1 (iOS `ChatStyle.boostCount`).
     */
    val boostCount: Color
        @Composable get() = with(CodeTheme.colors) {
            if (isDark) reactionBoost.copy(alpha = 0.5f) else reactionBoost
        }

    // endregion

    // region Group names and avatars

    /** A group author's name above their first bubble, in Regular. */
    val authorNameSize = 12.sp

    /** Between a group author's name and the first bubble of their run (iOS's column spacing). */
    val authorNameGap: Dp = 4.dp

    /** The avatar beside a group author's first bubble. */
    val authorAvatarSize: Dp = 28.dp

    /** The leading column an incoming row of a group gives its author's avatar: the avatar and an 8dp gap. */
    val authorGutterWidth: Dp = 36.dp

    /** The hairline ring around a transcript avatar. */
    val avatarStrokeWidth: Dp = 1.dp

    // endregion

    // region Swipe to reply and mentions

    /** The reply arrow a swiped row uncovers. */
    val replyIconSize: Dp = 24.dp

    /** An `@handle`'s size, a step under the body's, in SemiBold. */
    val mentionSize = 12.5.sp

    /** How far a handle rises past centring its capitals on the body's. */
    val mentionBaselineNudge = 0.5.sp

    // endregion

    // region Spacing

    /** Between two bubbles of one sender's run. */
    val runGap: Dp = 4.dp

    /** Between two messages of one sender that the grouping window broke apart, and around a date. */
    val momentGap: Dp = 10.dp

    /** Between two speakers. */
    val speakerGap: Dp = 16.dp

    /** The transcript's side margin. */
    val rowInset: Dp = 16.dp

    // endregion

    // region Money card

    /** The money card's corner radius, on every corner: it is its own object, not a bubble in a run. */
    val cardRadius: Dp = 22.dp

    /** The money card's width, narrowed only when the row can't hold it. */
    val cardWidth: Dp = 240.dp

    /** The money card's leading and trailing inset. */
    val cardPaddingX: Dp = 16.dp

    /** Above the money card's caption. */
    val cardPaddingTop: Dp = 14.dp

    /** Below the counterpart, to the card's foot or to the Send Back row. */
    val cardPaddingBottom: Dp = 22.dp

    /** Between the caption, the money block and the counterpart. */
    val cardBlockGap: Dp = 14.dp

    /** The token's icon, beside its name under the amount. */
    val cardBadgeSize: Dp = 20.dp

    /** The card's labels. */
    val cardLabelSize = 13.sp

    /** The card's amount, in Medium; long amounts step down to [cardAmountMinSize]. */
    val cardAmountSize = 34.sp

    /** The smallest a long amount steps down to before the card gives way. */
    val cardAmountMinSize = 20.sp

    /** The money card's outline: [cardRadius] on every corner. */
    val cardShape: Shape = RoundedCornerShape(cardRadius)

    /** The card's caption, total and counterpart: [cardLabelSize] Regular. */
    val cardLabel: TextStyle
        @Composable get() = CodeTheme.typography.caption.copy(
            fontSize = cardLabelSize,
            fontWeight = FontWeight.Normal,
            lineHeight = 17.sp,
        )

    /** The token's name beside its icon: [cardLabelSize] SemiBold. */
    val cardToken: TextStyle
        @Composable get() = cardLabel.copy(fontWeight = FontWeight.SemiBold)

    /** The card's amount: [cardAmountSize] Medium in tabular digits, on the display roles' 1.25 line. */
    val cardAmount: TextStyle
        @Composable get() = CodeTheme.typography.displayMedium.copy(
            fontSize = cardAmountSize,
            fontWeight = FontWeight.Medium,
        )

    // endregion

    // region Reactions

    /** A reaction pill's height. */
    val pillHeight: Dp = 32.dp

    /** Between a pill's leading edge and its emoji. */
    val pillLeadingPadding: Dp = 10.dp

    /** Between a pill's count and its trailing edge; the count's reserved room carries the rest. */
    val pillTrailingPadding: Dp = 2.dp

    /** Between pills, and between the message and its pills. */
    val pillGap: Dp = 4.dp

    /** Between a pill's emoji and its count. */
    val pillInnerGap: Dp = 4.dp

    /** The most digits a pill's count reserves room for. */
    const val pillCountRoom: Int = 2

    /** A pill's emoji size. */
    val pillEmojiSize = 13.sp

    /** A pill's count size, in SemiBold. */
    val pillCountSize = 13.sp

    /** The ring around a reaction the viewer added. */
    val pillRingWidth: Dp = 1.75.dp

    /** The bare add-reaction glyph at the end of the row. */
    val addReactionIconSize: Dp = 19.3.dp

    // endregion
}
