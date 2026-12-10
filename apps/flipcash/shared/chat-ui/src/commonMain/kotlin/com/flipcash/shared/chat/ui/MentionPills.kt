package com.flipcash.shared.chat.ui

import androidx.compose.foundation.text.InlineTextContent
import androidx.compose.foundation.text.appendInlineContent
import androidx.compose.runtime.Composable
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.Placeholder
import androidx.compose.ui.text.PlaceholderVerticalAlign
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.BaselineShift
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.getcode.theme.CodeTheme

/**
 * How a mention is drawn: a fully rounded tonal pill behind the handle, so it reads as a person
 * rather than a web link. Behaviour follows iOS's `MentionPill`; the look is Material 3 Expressive's
 * tonal container, taken from the bubble the pill sits in rather than iOS's fixed white or black.
 */
internal object MentionPill {
    /**
     * The pill's fill on a bubble whose body is [ink]: that ink at a tonal step, so a pill on a sent
     * bubble takes the sent blue's ink and one on a received bubble the grey's, in either appearance.
     * A reply's quote panel takes the same fill, so a quote and a mention read as one family.
     */
    @Composable
    fun fill(ink: Color): Color =
        ink.copy(alpha = if (CodeTheme.colors.isDark) DARK_FILL_ALPHA else LIGHT_FILL_ALPHA)

    private const val DARK_FILL_ALPHA = 0.16f
    private const val LIGHT_FILL_ALPHA = 0.10f

    /** How far the pill reaches past the handle's letters, each side. */
    val padding = 4.dp

    /**
     * How far the pill reaches below the handle's own line. Not an iOS token: iOS sizes the pill to
     * the handle's caret. Roboto's line leaves room above its tallest letters but none below `j`,
     * `y` and `_`, so a pill just the line's height sits on its descenders; this gives the bottom
     * about the room the top already has.
     */
    val descenderRoom = 2.dp

    /** The space between the pill and the neighbouring words: none, the words' own space is enough. */
    val gap = 0.dp

    /** The room held open either side of the handle: the pill's padding, then the gap. */
    val spacing = padding + gap

    /** Roboto's cap height and its line (ascent plus descent), as fractions of the size. */
    private const val CAP_HEIGHT_EM = 0.711f
    private const val LINE_EM = 1.172f

    /**
     * How far a handle rises off the body's baseline, as a fraction of its own size: enough to
     * centre its capitals on the body's, plus [nudge]. All three lengths share one unit.
     */
    fun baselineShift(bodySize: Float, mentionSize: Float, nudge: Float): Float =
        ((bodySize - mentionSize) * CAP_HEIGHT_EM / 2f + nudge) / mentionSize

    /** The pill's height for a handle [mentionSize] px tall: its own line, not the body's, plus [descenderRoom] px. */
    fun height(mentionSize: Float, descenderRoom: Float): Float = mentionSize * LINE_EM + descenderRoom

    /**
     * How far above the baseline its handle sits on the pill's centre lies: the shift, then half the
     * capitals, less half the [descenderRoom], so the extra height all goes below the letters.
     */
    fun centreAboveBaseline(bodySize: Float, mentionSize: Float, nudge: Float, descenderRoom: Float): Float =
        baselineShift(bodySize, mentionSize, nudge) * mentionSize + mentionSize * CAP_HEIGHT_EM / 2f - descenderRoom / 2f
}

/**
 * A handle's letters in a bubble whose body is [ChatStyle.body] in [ink]: [ChatStyle.mentionSize]
 * Medium in the body's own ink, raised so its capitals centre on the body's. The ink is the bubble's,
 * the same one [MentionPill.fill] tints, so the letters hold their contrast on the pill wherever it is.
 */
internal fun mentionSpanStyle(ink: Color): SpanStyle {
    val body = ChatStyle.bodySize.value
    val size = ChatStyle.mentionSize.value
    return SpanStyle(
        color = ink,
        fontSize = ChatStyle.mentionSize,
        fontWeight = FontWeight.Medium,
        baselineShift = BaselineShift(
            MentionPill.baselineShift(body, size, ChatStyle.mentionBaselineNudge.value),
        ),
        textDecoration = TextDecoration.None,
    )
}

/**
 * A text bubble's body with its links and mentions in place, and where each handle's letters sit
 * in it.
 *
 * The body is not [text] verbatim: each mention is bracketed by a placeholder [MentionPill.spacing]
 * wide, which is what makes room for the pill without drawing over the words beside it. iOS kerns
 * the neighbouring characters for the same room; Compose has no per-character kern, and a
 * placeholder of known width is the nearest thing. Its stand-in character is a no-break space, so
 * the line can still break before the leading one but never between it and the `@`, nor between
 * the handle and the trailing one.
 */
internal class MentionedText(
    val text: AnnotatedString,
    /** Each handle's letters, `@` included, in [text]'s offsets. The pills are drawn from these. */
    val handles: List<TextRange>,
)

internal const val MENTION_SPACING_SLOT = "mentionSpacing"

private const val MENTION_SPACING_STAND_IN = " "

internal fun buildMentionedText(
    text: String,
    mentions: List<DetectedMention>,
    linkStyle: SpanStyle,
    mentionStyle: SpanStyle,
    onMentionClick: ((String) -> Unit)?,
): MentionedText {
    val ordered = mentions.sortedBy { it.start }
    val handles = mutableListOf<TextRange>()
    val body = buildAnnotatedString {
        var cursor = 0
        ordered.forEach { mention ->
            // Out of order or overlapping only if the caller handed over ranges from other text.
            if (mention.start < cursor || mention.end > text.length) return@forEach
            append(text, cursor, mention.start)
            val tapStart = length
            appendInlineContent(MENTION_SPACING_SLOT, MENTION_SPACING_STAND_IN)
            val handleStart = length
            append(text, mention.start, mention.end)
            handles += TextRange(handleStart, length)
            appendInlineContent(MENTION_SPACING_SLOT, MENTION_SPACING_STAND_IN)
            // Over the spacing as well as the letters, so the whole pill takes the tap.
            if (onMentionClick == null) {
                addStyle(mentionStyle, handleStart, length)
            } else {
                addLink(
                    LinkAnnotation.Clickable(
                        tag = mention.username,
                        styles = TextLinkStyles(style = mentionStyle),
                    ) { onMentionClick(mention.username) },
                    start = tapStart,
                    end = length,
                )
            }
            cursor = mention.end
        }
        append(text, cursor, text.length)

        // A link never overlaps a mention -- detection drops the mention -- so each link moves by
        // the two placeholders of every mention before it.
        detectUrls(text).forEach { link ->
            val shift = 2 * ordered.count { it.start < link.start }
            addLink(
                LinkAnnotation.Url(url = link.url, styles = TextLinkStyles(style = linkStyle)),
                start = link.start + shift,
                end = link.end + shift,
            )
        }
    }
    return MentionedText(body, handles)
}

/** The placeholder either side of a handle, for the body's `inlineContent`. */
internal fun mentionSpacingContent(density: Density): Pair<String, InlineTextContent> =
    MENTION_SPACING_SLOT to InlineTextContent(
        Placeholder(
            width = with(density) { MentionPill.spacing.toSp() },
            height = 1.sp,
            placeholderVerticalAlign = PlaceholderVerticalAlign.TextBottom,
        ),
    ) { }

/**
 * The pill behind each line [handle] covers: its letters plus [padding] each side, [height] tall and
 * centred [centreAboveBaseline] above the line's baseline, so it fits the handle's own type rather
 * than the body's line. A handle that wraps gets a pill per line, as on iOS.
 */
internal fun TextLayoutResult.mentionPillRects(
    handle: TextRange,
    padding: Float,
    height: Float,
    centreAboveBaseline: Float,
): List<Pair<Offset, Size>> {
    if (handle.collapsed || handle.end > layoutInput.text.length) return emptyList()
    val firstLine = getLineForOffset(handle.start)
    val lastLine = getLineForOffset(handle.end - 1)
    return (firstLine..lastLine).mapNotNull { line ->
        val from = maxOf(handle.start, getLineStart(line))
        val until = minOf(handle.end, getLineEnd(line, visibleEnd = true))
        if (from >= until) return@mapNotNull null
        val left = getBoundingBox(from).left - padding
        val right = getBoundingBox(until - 1).right + padding
        val top = getLineBaseline(line) - centreAboveBaseline - height / 2f
        Offset(left, top) to Size(right - left, height)
    }
}

/** Draws a capsule of [fill] ([MentionPill.fill]) behind each of [handles], sized to [ChatStyle.mentionSize] in a [ChatStyle.body] line. */
internal fun DrawScope.drawMentionPills(layout: TextLayoutResult, handles: List<TextRange>, fill: Color) {
    val padding = MentionPill.padding.toPx()
    val bodyPx = ChatStyle.bodySize.toPx()
    val mentionPx = ChatStyle.mentionSize.toPx()
    val room = MentionPill.descenderRoom.toPx()
    val height = MentionPill.height(mentionPx, room)
    val centre = MentionPill.centreAboveBaseline(bodyPx, mentionPx, ChatStyle.mentionBaselineNudge.toPx(), room)
    val radius = CornerRadius(height / 2f)
    handles.forEach { handle ->
        layout.mentionPillRects(handle, padding, height, centre).forEach { (topLeft, size) ->
            drawRoundRect(color = fill, topLeft = topLeft, size = size, cornerRadius = radius)
        }
    }
}
