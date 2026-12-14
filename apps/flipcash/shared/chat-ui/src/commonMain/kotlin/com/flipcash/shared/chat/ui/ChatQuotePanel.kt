package com.flipcash.shared.chat.ui

import com.flipcash.core.resources.Res
import com.flipcash.core.resources.label_chat_media_photo
import com.flipcash.core.resources.label_inviteLinkPreview
import com.flipcash.shared.chat.ui.media.QuotedPhotoThumbnail
import org.jetbrains.compose.resources.stringResource
import com.flipcash.shared.chat.media.ChatMediaText
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.flipcash.shared.chat.models.ChatQuote
import com.flipcash.shared.chat.models.ChatQuoteSnippet
import com.getcode.theme.CodeTheme
import com.getcode.ui.core.addIf

/**
 * A citation of another message inside a sent bubble: a rule in the author's colour, their name, and
 * a snippet of what they said, on a tonal inset one step above the bubble: the mention pill's fill
 * in the bubble's [ink] ([MentionPill.fill]), so a quote and a mention read as one family.
 *
 * The composer's citation is [ComposerReplyStrip], not this. They look alike and were one component
 * until the composer half was matched to iOS, which grounds it in glass sampling the transcript
 * while this one is an inset — a panel inside a filled bubble cannot blur what is behind it, because
 * what is behind it is the bubble. Sharing a composable meant either carrying a mode flag or padding
 * one into the other's shape, so they are separate and each keeps its styling in its own defaults.
 */
@Composable
fun ChatQuotePanel(
    quote: ChatQuote,
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null,
    onLongClick: (() -> Unit)? = null,
    onDoubleClick: (() -> Unit)? = null,
    /** A solid fill under the inset, for a panel that sits on a photo rather than a filled bubble. */
    ground: Color? = null,
    /** Overrides the panel's own corners, for a panel nested in something other than a text bubble. */
    shape: Shape? = null,
    /** The ink the snippet, amount and token take at their alphas: the bubble's body colour. */
    ink: Color = CodeTheme.colors.textMain,
    /**
     * The author's name darkened to read on a pale bubble, for the light appearance. In light the
     * rule takes it too, as the raw stop all but vanishes on a pale bubble there (iOS).
     */
    lightName: Color? = null,
    /**
     * The author's name lifted to read on this panel in the dark appearance, where the raw stop can
     * sink into a sent bubble's blue. Only the name takes it; the rule keeps the raw stop.
     */
    darkName: Color? = null,
    /**
     * Every colour of a panel inside the viewer's own sent bubble, drawn as given. Null for a panel
     * anywhere else, which keeps [ink], [lightName] and [darkName].
     */
    inks: QuoteInks? = null,
) {
    val accent = quote.accent ?: CodeTheme.colors.tertiary
    val adapted = lightName?.takeIf { !CodeTheme.colors.isDark }
    val name = inks?.name ?: adapted ?: darkName?.takeIf { CodeTheme.colors.isDark } ?: quote.nameAccent ?: accent
    val rule = inks?.rule ?: adapted ?: accent
    val snippetColor = inks?.snippet ?: ink.copy(alpha = ChatStyle.mutedTextAlpha)
    val amountColor = inks?.amount ?: ink.copy(alpha = QuotePanelDefaults.amountAlpha)
    val tokenColor = inks?.token ?: ink.copy(alpha = QuotePanelDefaults.tokenAlpha)
    val photo = (quote.snippet as? ChatQuoteSnippet.Photo)?.takeIf { !it.redacted }

    Row(
        // Intrinsic minimum, so the rule can fill a height the text column decides. Without it a
        // fillMaxHeight child in an unbounded Row measures to zero.
        modifier = modifier
            .clip(shape ?: QuotePanelDefaults.shape)
            .addIf(ground != null) { Modifier.background(ground!!) }
            // A tonal step from the bubble rather than the author's hue: the name carries who it is,
            // and the same inset under a mention keeps the bubble's insets one family.
            .background(inks?.inset ?: MentionPill.fill(ink))
            // Long-press comes down with the tap: the panel sits inside the bubble, so a press
            // it takes for its own target is a press the row behind it never sees.
            .addIf(onClick != null || onLongClick != null) {
                Modifier.combinedClickable(
                    onLongClick = onLongClick,
                    onDoubleClick = onDoubleClick,
                    onClick = { onClick?.invoke() },
                    // The row's select plays the tick; a second, platform haptic doubles it.
                    hapticFeedbackEnabled = false,
                )
            }
            .height(IntrinsicSize.Min),
        horizontalArrangement = Arrangement.spacedBy(QuotePanelDefaults.gap),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // Square and flush to the panel's leading edge; the panel's own clip is what rounds it.
        Box(
            modifier = Modifier
                .width(QuotePanelDefaults.accentWidth)
                .fillMaxHeight()
                .background(rule),
        )

        Column(
            modifier = Modifier
                .padding(
                    // The thumbnail's own gap replaces the trailing one when it follows the text.
                    end = if (photo != null) 0.dp else QuotePanelDefaults.trailingPadding,
                    top = QuotePanelDefaults.verticalPadding,
                    bottom = QuotePanelDefaults.verticalPadding,
                ),
        ) {
            Text(
                text = quote.authorName,
                style = CodeTheme.typography.textHeading,
                color = name,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            when (val snippet = quote.snippet) {
                // Two lines, not one: one truncates most quoted sentences mid-clause.
                // The quoted text is shown as a line, not a bubble, so an invite link in it reads
                // "Invite link" rather than leaking its fragment, which is the group's key.
                is ChatQuoteSnippet.Text -> Text(
                    text = labelInviteLinks(snippet.body, stringResource(Res.string.label_inviteLinkPreview)),
                    // Caption in the bubble's own ink at ChatStyle's muted alpha, as iOS mutes a
                    // quote's snippet. The theme's secondary is a blue-grey, a second hue on a sent
                    // bubble's blue.
                    style = CodeTheme.typography.caption,
                    color = snippetColor,
                    maxLines = QuotePanelDefaults.snippetMaxLines,
                    overflow = TextOverflow.Ellipsis,
                )

                is ChatQuoteSnippet.Photo -> Text(
                    text = ChatMediaText.preview(
                        snippet.caption?.let { labelInviteLinks(it, stringResource(Res.string.label_inviteLinkPreview)) },
                        stringResource(Res.string.label_chat_media_photo),
                    ),
                    style = CodeTheme.typography.caption,
                    color = snippetColor,
                    maxLines = QuotePanelDefaults.snippetMaxLines,
                    overflow = TextOverflow.Ellipsis,
                )

                // A quoted payment shows what identifies it, not just a number.
                is ChatQuoteSnippet.Cash -> {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(QuotePanelDefaults.cashGap),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = cashInDisplayCurrency(snippet.amount, snippet.settledUsd).formatted(),
                            style = CodeTheme.typography.caption,
                            color = amountColor,
                            maxLines = 1,
                        )
                        Text(
                            text = snippet.tokenName,
                            style = CodeTheme.typography.caption,
                            color = tokenColor,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }

        // At the trailing edge, centred on the panel, as iOS places it.
        if (photo != null) {
            // Its 5dp corner is the panel's 10dp less the 5dp gap it sits in: concentric too.
            QuotedPhotoThumbnail(photo, Modifier.padding(end = QuotePanelDefaults.cashGap))
        }
    }
}

/**
 * The colours of a [ChatQuotePanel] inside the viewer's own sent bubble. [inset], [snippet], [amount]
 * and [token] are the accent roles `sentInset`, `quoteSnippet`, `quoteAmount` and `quoteToken`.
 * [name] and [rule] are the author's own palette stops made readable on the panel's real ground, so
 * each author keeps their colour whatever the bubble is.
 */
@Immutable
data class QuoteInks(
    val inset: Color,
    val snippet: Color,
    val amount: Color,
    val token: Color,
    val name: Color,
    val rule: Color,
)

/**
 * The panel's measurements. Its typography and its accent come from iOS; its shape and its padding
 * come from the bubble it sits in, because those are what read as wrong against the bubble's own
 * edge rather than against the iOS panel. The rest are iOS's, and have no token to come from.
 */
private object QuotePanelDefaults {
    /**
     * Concentric with the bubble: an inner corner whose arc is the outer one less the gap between
     * them holds that gap constant all the way round the turn (20 less 10, so 10dp). That only means
     * anything because [BubbleDefaults.surroundInset] is the same gap on all three sides the panel
     * touches. iOS's inset is 9, so its panel corner is 11; the 1dp difference follows the inset and
     * is not a separate value to match. It used to be floored at the bubble's joined corner, which is also 20dp, so the
     * panel drew as a capsule inside the bubble's rounded rectangle.
     */
    val shape: Shape
        @Composable get() = RoundedCornerShape(BubbleDefaults.cornerLarge - BubbleDefaults.surroundInset)

    /**
     * One step in from the bubble's own padding on each axis. Matching the bubble exactly is what
     * makes the panel read as nested, but at the panel's size it also leaves the two short lines
     * swimming — a citation is glanced at, so it wants to be denser than the body it sits above.
     * A step down the same grid keeps the relationship without the slack.
     */
    val gap: Dp
        @Composable get() = CodeTheme.dimens.staticGrid.x2
    val trailingPadding: Dp
        @Composable get() = CodeTheme.dimens.staticGrid.x2
    val verticalPadding: Dp
        @Composable get() = CodeTheme.dimens.staticGrid.x1

    val cashGap: Dp
        @Composable get() = CodeTheme.dimens.staticGrid.x1

    /** The accent bar is a rule, not a gutter, so it takes the theme's thick border. */
    val accentWidth: Dp
        @Composable get() = CodeTheme.dimens.thickBorder

    /** A quoted amount's share of the ink: 75% in dark, 85% in light. */
    val amountAlpha: Float
        @Composable get() = if (CodeTheme.colors.isDark) 0.75f else 0.85f

    /** A quoted amount's token: 35% in dark, 65% in light. */
    val tokenAlpha: Float
        @Composable get() = if (CodeTheme.colors.isDark) 0.35f else 0.65f
    const val snippetMaxLines = 2
}
