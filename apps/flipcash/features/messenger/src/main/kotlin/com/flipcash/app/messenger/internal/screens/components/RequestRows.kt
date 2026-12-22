package com.flipcash.app.messenger.internal.screens.components

import kotlin.time.Instant
import com.getcode.opencode.model.core.ID
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.text
import androidx.compose.ui.semantics.semantics
import androidx.compose.foundation.text.InlineTextContent
import androidx.compose.foundation.text.appendInlineContent
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.Placeholder
import androidx.compose.ui.text.PlaceholderVerticalAlign
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.tooling.preview.PreviewWrapper
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.flipcash.app.core.ui.inDisplayCurrency
import com.flipcash.app.messenger.internal.request.RequestProgressRing
import com.flipcash.app.messenger.internal.request.paidFractionAfterPayment
import com.flipcash.app.theme.FlipcashThemeWrapper
import com.flipcash.features.messenger.R
import com.flipcash.shared.chat.RequestCardState
import com.flipcash.shared.chat.models.ChatListItem
import com.flipcash.shared.chat.requestCardState
import com.flipcash.shared.chat.ui.request.LocalPaymentRequestCards
import com.getcode.opencode.model.financial.Fiat
import com.getcode.theme.CodeTheme

/**
 * A share payment, or a run of them for one request, as one centred line (node 13521:92,
 * variant Affordance=Ring; two lines, node 13534:854): "Jordan paid Alex $40 · Tahoe cabin" and
 * the request's ring as of that payment.
 *
 * [run] is newest first. The title and ring come from the request store; until the request is held
 * the row is the caption and amount alone, and it fetches the request as a card does. A request
 * that can't be shown leaves the row that way, with nothing to tap through to. A split whose title
 * is still sealed draws its ring and a redacted title, and taps through once the title opens.
 */
@Composable
internal fun SharePaymentRow(run: List<ChatListItem.SharePayment>, modifier: Modifier = Modifier) {
    val head = run.first()
    val cards = LocalPaymentRequestCards.current
    val held = cards?.requests?.get(head.requestId)
    // The receiver stands where a card's sender does: the request must be this chat's, and the
    // person paid must be the one who made it.
    val state = cards?.let {
        requestCardState(held, head.requestId in it.missing, it.chatId, head.receiverId, it.collections)
    }
    if (cards != null) {
        val absent = held == null && head.requestId !in cards.missing
        LaunchedEffect(head.requestId, absent) { if (absent) cards.onNeeded(head.requestId) }
    }
    val ready = state as? RequestCardState.Ready
    val detail = shareRowDetail(state, head.payerId, head.timestamp)

    val amount = run.sumInDisplayCurrency().formatted(Fiat.FormattingRule.Truncated)
    val template = shareTemplate(run)
    val secondary = CodeTheme.colors.textSecondary
    val amountStyle = remember(secondary) { SpanStyle(color = secondary, fontWeight = FontWeight.SemiBold) }

    SharePaymentRowLayout(
        names = template.names,
        caption = { names -> styledTemplate(template.text, names.map { it to NameStyle } + (amount to amountStyle)) },
        title = detail.title ?: detail.sealedTitle,
        titleRedacted = detail.sealedTitle != null,
        progress = detail.progress,
        onClick = ready?.let { { cards?.onOpen?.invoke(head.requestId) } },
        modifier = modifier,
    )
}

/**
 * What a share payment row adds to its caption: the request's title and its ring, either absent.
 * [sealedTitle] is the placeholder drawn redacted in the title's place while the title is sealed.
 */
internal data class ShareRowDetail(val title: String?, val progress: Float?, val sealedTitle: String? = null)

/**
 * A split's row reads " · title" and its ring as of the payment; while its title is sealed, the ring
 * and a redacted placeholder. A collection's reads neither, even with a title (its ticket shows
 * that), and with no total asked there is no fraction for a ring.
 */
internal fun shareRowDetail(state: RequestCardState?, payer: ID?, sentAt: Instant): ShareRowDetail = when (state) {
    is RequestCardState.Ready -> ShareRowDetail(
        title = state.title.takeIf { it.isNotBlank() && state.request.split != null },
        progress = state.request.split?.paidFractionAfterPayment(payer, sentAt),
    )
    is RequestCardState.AwaitingSeal -> state.request.split?.let { split ->
        ShareRowDetail(title = null, progress = split.paidFractionAfterPayment(payer, sentAt), sealedTitle = state.placeholderTitle)
    } ?: ShareRowDetail(title = null, progress = null)
    else -> ShareRowDetail(title = null, progress = null)
}

/** The run's amounts as the viewer reads them, added up. */
@Composable
private fun List<ChatListItem.SharePayment>.sumInDisplayCurrency(): Fiat {
    var quarks = 0L
    var currency = first().amount.currencyCode
    forEach { payment ->
        key(payment.messageId, payment.contentIndex) {
            val shown = payment.amount.inDisplayCurrency()
            quarks += shown.quarks
            currency = shown.currencyCode
        }
    }
    return Fiat(quarks, currency)
}

/** A caption's string, with the names that fill its leading `%s`; the amount fills the last. */
private class CaptionTemplate(val text: String, val names: List<String>)

@Composable
private fun shareTemplate(run: List<ChatListItem.SharePayment>): CaptionTemplate {
    val head = run.first()
    if (run.size > 1) {
        val others = run.count { !it.isFromSelf }
        return when {
            others < run.size ->
                CaptionTemplate(pluralStringResource(R.plurals.label_sharePayment_selfAndOthers, others, others, "%1\$s"), emptyList())
            head.receiverIsViewer ->
                CaptionTemplate(pluralStringResource(R.plurals.label_sharePayment_peopleToViewer, run.size, run.size, "%1\$s"), emptyList())
            else ->
                CaptionTemplate(pluralStringResource(R.plurals.label_sharePayment_people, run.size, run.size, "%1\$s"), emptyList())
        }
    }
    val receiver = head.receiverName
    return when {
        // "You" and "you" fill name slots so they take the names' weight, as the design draws them.
        head.isFromSelf ->
            CaptionTemplate(stringResource(R.string.label_sharePayment_noReceiver), listOf(stringResource(R.string.title_you)))
        head.receiverIsViewer -> CaptionTemplate(
            stringResource(R.string.label_sharePayment),
            listOf(head.payerName, stringResource(R.string.label_sharePayment_viewerAsReceiver)),
        )
        receiver == null -> CaptionTemplate(stringResource(R.string.label_sharePayment_noReceiver), listOf(head.payerName))
        else -> CaptionTemplate(stringResource(R.string.label_sharePayment), listOf(head.payerName, receiver))
    }
}

/**
 * The share payment row for given text, which is all a preview or a test has. [caption] builds the
 * caption and amount from the names; [title] and [progress] null draw neither the
 * " · title" nor the ring. [titleRedacted] draws [title] as a placeholder bar that is never read.
 */
@Composable
internal fun SharePaymentRowLayout(
    names: List<String>,
    caption: (names: List<String>) -> AnnotatedString,
    title: String?,
    progress: Float?,
    onClick: (() -> Unit)?,
    modifier: Modifier = Modifier,
    titleRedacted: Boolean = false,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .then(if (onClick != null) Modifier.clickable(role = Role.Button, onClick = onClick) else Modifier)
            .padding(vertical = SYSTEM_ROW_VERTICAL_PADDING)
            .rowSemantics(spokenWhenRedacted = { caption(names) }.takeIf { titleRedacted }),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        BoxWithConstraints(
            modifier = Modifier.widthIn(max = SYSTEM_TEXT_MAX_WIDTH),
            contentAlignment = Alignment.Center,
        ) {
            RequestRowCaption(
                names = names,
                caption = caption,
                title = title,
                progress = progress,
                maxWidth = maxWidth,
                titleStyle = if (titleRedacted) redactedTitleStyle() else null,
            )
        }
    }
}

/**
 * The row as one element to TalkBack. With a redacted title, [spokenWhenRedacted] is all it reads:
 * the placeholder is never read, and the row has no action while its title is sealed.
 */
private fun Modifier.rowSemantics(spokenWhenRedacted: (() -> AnnotatedString)?): Modifier =
    if (spokenWhenRedacted == null) {
        semantics(mergeDescendants = true) {}
    } else {
        clearAndSetSemantics { text = spokenWhenRedacted() }
    }

/** A sealed title: a bar the size of its placeholder's words, with the words themselves clear. */
@Composable
private fun redactedTitleStyle(): SpanStyle {
    val bar = CodeTheme.colors.textSecondary.copy(alpha = 0.25f)
    return remember(bar) { SpanStyle(color = Color.Transparent, background = bar) }
}

/**
 * A marked-paid or closed row: the system row's text, with names semibold but not links, since the
 * whole row taps through to Request details. A marked-paid row ends with the request's ring as of
 * that mark.
 *
 * While the title is sealed it is drawn redacted and the row has no tap; one whose title failed to
 * open reads without it ("Alex closed"), also with no tap.
 */
@Composable
internal fun RequestNoticeRow(item: ChatListItem.RequestNotice, modifier: Modifier = Modifier) {
    val cards = LocalPaymentRequestCards.current
    val template = noticeTemplate(item)
    val redacted = item.title == null && item.sealedTitle != null
    val titleStyle = if (redacted) redactedTitleStyle() else null
    RequestNoticeRowLayout(
        names = template.names,
        caption = { names, title -> styledTemplate(template.text, (names + listOfNotNull(title)).mapIndexed { i, text ->
            text to if (i < names.size) NameStyle else titleStyle
        }) },
        // A closed row's title is part of its sentence; a marked-paid row's follows the dot.
        title = item.title ?: item.sealedTitle,
        titleInCaption = item.kind is ChatListItem.RequestNotice.Kind.Closed,
        progress = (item.kind as? ChatListItem.RequestNotice.Kind.MarkedPaid)?.progress,
        // Request details open from a row only once its title is known.
        onClick = cards?.takeIf { item.title != null }?.let { { it.onOpen(item.requestId) } },
        modifier = modifier,
        titleRedacted = redacted,
    )
}

@Composable
private fun noticeTemplate(item: ChatListItem.RequestNotice): CaptionTemplate {
    val creator = item.creatorName
    return when (val kind = item.kind) {
        ChatListItem.RequestNotice.Kind.Closed ->
            if (creator == null) CaptionTemplate(stringResource(R.string.label_requestClosed_byViewer), emptyList())
            else CaptionTemplate(stringResource(R.string.label_requestClosed_by), listOf(creator))

        is ChatListItem.RequestNotice.Kind.MarkedPaid -> {
            val marked = kind.marked
            val single = marked.singleOrNull()
            val others = marked.count { !it.isViewer }
            when {
                single != null && creator == null ->
                    CaptionTemplate(stringResource(R.string.label_requestMarkedPaid_byViewer), listOf(single.name))
                single != null && single.isViewer ->
                    CaptionTemplate(stringResource(R.string.label_requestMarkedPaid_viewer), listOf(creator.orEmpty()))
                single != null ->
                    CaptionTemplate(stringResource(R.string.label_requestMarkedPaid), listOf(creator.orEmpty(), single.name))
                creator == null -> CaptionTemplate(
                    pluralStringResource(R.plurals.label_requestMarkedPaid_peopleByViewer, marked.size, marked.size),
                    emptyList(),
                )
                others < marked.size -> CaptionTemplate(
                    pluralStringResource(R.plurals.label_requestMarkedPaid_viewerAndOthers, others, "%1\$s", others),
                    listOf(creator),
                )
                else -> CaptionTemplate(
                    pluralStringResource(R.plurals.label_requestMarkedPaid_people, marked.size, "%1\$s", marked.size),
                    listOf(creator),
                )
            }
        }
    }
}

@Composable
internal fun RequestNoticeRowLayout(
    names: List<String>,
    caption: (names: List<String>, title: String?) -> AnnotatedString,
    title: String?,
    titleInCaption: Boolean,
    progress: Float?,
    onClick: (() -> Unit)?,
    modifier: Modifier = Modifier,
    titleRedacted: Boolean = false,
) {
    // A closed row with no title is its sentence with the title's argument left empty.
    val withoutTitle = { fitted: List<String> ->
        if (titleInCaption) caption(fitted, "").trimmed() else caption(fitted, null)
    }
    Row(
        modifier = modifier
            .fillMaxWidth()
            .then(if (onClick != null) Modifier.clickable(role = Role.Button, onClick = onClick) else Modifier)
            .padding(vertical = SYSTEM_ROW_VERTICAL_PADDING)
            .rowSemantics(spokenWhenRedacted = { withoutTitle(names) }.takeIf { titleRedacted }),
        horizontalArrangement = Arrangement.Center,
    ) {
        BoxWithConstraints(
            modifier = Modifier.widthIn(max = SYSTEM_TEXT_MAX_WIDTH),
            contentAlignment = Alignment.Center,
        ) {
            val titleStyle = if (titleRedacted) redactedTitleStyle() else null
            if (title == null) {
                RequestRowCaption(
                    names = names,
                    caption = withoutTitle,
                    title = null,
                    progress = progress,
                    maxWidth = maxWidth,
                )
            } else if (titleInCaption) {
                // The title is an argument of the sentence, so it moves to the second line with it.
                RequestRowCaption(
                    names = names + title,
                    caption = { fitted -> caption(fitted.dropLast(1), fitted.last()) },
                    title = null,
                    progress = progress,
                    maxWidth = maxWidth,
                    titleAmongNames = true,
                    titleStyle = titleStyle,
                )
            } else {
                RequestRowCaption(
                    names = names,
                    caption = { fitted -> caption(fitted, null) },
                    title = title,
                    progress = progress,
                    maxWidth = maxWidth,
                    titleStyle = titleStyle,
                )
            }
        }
    }
}

/**
 * The text and ring both rows share, fitted to [maxWidth] (spec "Too wide"): `<caption> · <title>
 * <ring>` on one line when it fits, otherwise the caption and amount over the title and ring, each
 * centred. Nothing is shortened. A line still too wide on its own wraps at a word break, centred,
 * with the ring after the title's last word.
 *
 * [titleAmongNames] says the last of [names] is a title inside the caption's sentence: it moves to
 * the second line, as a title after the dot does. [titleStyle] styles the title wherever it is drawn
 * apart from the caption; a title among the names takes its style from [caption].
 */
@Composable
private fun RequestRowCaption(
    names: List<String>,
    caption: (names: List<String>) -> AnnotatedString,
    title: String?,
    progress: Float?,
    maxWidth: Dp,
    titleAmongNames: Boolean = false,
    titleStyle: SpanStyle? = null,
) {
    val style = systemRowTextStyle()
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current
    val ringSpace = if (progress != null) RING_SIZE + RING_GAP else 0.dp
    val twoLines = remember(names, caption, title, maxWidth, ringSpace, style, density, titleAmongNames) {
        val available = with(density) { (maxWidth - ringSpace).toPx() }
        val oneLine = if (titleAmongNames) caption(names) else oneLine(caption(names), title)
        // With no title there is nothing to move to a second line.
        (titleAmongNames || title != null) && measurer.widthOf(oneLine, style) > available
    }
    val color = CodeTheme.colors.textSecondary
    if (twoLines) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            // The sentence without its title, when the title is one of its arguments.
            val lineOne = if (titleAmongNames) caption(names.dropLast(1) + "").trimmed() else caption(names)
            Text(lineOne, style = style, color = color, textAlign = TextAlign.Center)
            TitleAndRing(
                title = (if (titleAmongNames) names.last() else title).orEmpty(),
                titleStyle = titleStyle,
                progress = progress,
                style = style,
                color = color,
            )
        }
    } else {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(RING_GAP)) {
            Text(
                text = if (titleAmongNames) caption(names) else oneLine(caption(names), title, titleStyle),
                modifier = Modifier.weight(1f, fill = false),
                style = style,
                color = color,
                textAlign = TextAlign.Center,
            )
            if (progress != null) RowRing(progress)
        }
    }
}

/**
 * The title, wrapping at word breaks and centred, with the ring inline after its last word so it
 * goes where the last line ends. A word joiner keeps the ring from breaking onto a line of its own.
 */
@Composable
private fun TitleAndRing(title: String, titleStyle: SpanStyle?, progress: Float?, style: TextStyle, color: Color) {
    if (progress == null) {
        Text(styled(title, titleStyle), style = style, color = color, textAlign = TextAlign.Center)
        return
    }
    val density = LocalDensity.current
    val ring = remember(density) {
        with(density) {
            mapOf(
                RING_CONTENT_ID to InlineTextContent(
                    Placeholder((RING_SIZE + RING_GAP).toSp(), RING_SIZE.toSp(), PlaceholderVerticalAlign.TextCenter),
                ) { Box(Modifier.padding(start = RING_GAP)) { RowRing(progress) } },
            )
        }
    }
    val text = remember(title, titleStyle) {
        buildAnnotatedString {
            append(styled(title, titleStyle))
            append(WORD_JOINER)
            appendInlineContent(RING_CONTENT_ID, "ring")
        }
    }
    Text(text, inlineContent = ring, style = style, color = color, textAlign = TextAlign.Center)
}

private const val RING_CONTENT_ID = "ring"
private const val WORD_JOINER = "\u2060"

private fun oneLine(caption: AnnotatedString, title: String?, titleStyle: SpanStyle? = null): AnnotatedString =
    if (title == null) caption else buildAnnotatedString {
        append(caption)
        append(" · ")
        append(styled(title, titleStyle))
    }

private fun styled(text: String, style: SpanStyle?): AnnotatedString =
    if (style == null) AnnotatedString(text) else AnnotatedString(text, style)

/** [this] without the blanks an empty argument leaves at either end. */
private fun AnnotatedString.trimmed(): AnnotatedString {
    val start = text.indexOfFirst { !it.isWhitespace() }
    return if (start < 0) AnnotatedString("") else subSequence(start, text.indexOfLast { !it.isWhitespace() } + 1)
}

private fun TextMeasurer.widthOf(text: AnnotatedString, style: TextStyle): Int =
    measure(text, style = style, maxLines = 1, softWrap = false).size.width

/** The deck's ring at the row's line height, always in the open request's green: it shows a past moment. */
@Composable
private fun RowRing(progress: Float) {
    val scale = RING_SIZE / DECK_RING_SIZE
    RequestProgressRing(
        fraction = progress,
        accent = CodeTheme.colors.success,
        closed = false,
        size = RING_SIZE,
        stroke = 2.dp * scale,
        glyphStyle = CodeTheme.typography.caption.let { it.copy(fontSize = it.fontSize * scale, lineHeight = it.fontSize * scale) },
    )
}

/**
 * [template] with its `%N$s` filled from [args] in order, each in its style. Built here, not by
 * `String.format`, so each argument can be styled where the translation puts it.
 */
internal fun styledTemplate(template: String, args: List<Pair<String, SpanStyle?>>): AnnotatedString =
    buildAnnotatedString {
        var cursor = 0
        PLACEHOLDER.findAll(template).forEach { match ->
            append(template, cursor, match.range.first)
            val (text, style) = args.getOrNull(match.groupValues[1].toInt() - 1) ?: (match.value to null)
            if (style != null) withStyle(style) { append(text) } else append(text)
            cursor = match.range.last + 1
        }
        append(template, cursor, template.length)
    }

private val PLACEHOLDER = Regex("""%(\d+)\$[sd]""")
private val NameStyle = SpanStyle(fontWeight = FontWeight.SemiBold)

private val RING_SIZE = 14.dp
private val RING_GAP = 4.dp

/** The size the deck's ring is drawn for; a row's ring scales its stroke and glyph from it. */
private val DECK_RING_SIZE = 26.dp

@Preview
@PreviewWrapper(FlipcashThemeWrapper::class)
@Composable
private fun Preview_RequestRows() {
    val amount = SpanStyle(color = CodeTheme.colors.textSecondary, fontWeight = FontWeight.SemiBold)
    fun caption(template: String, sum: String) = { names: List<String> ->
        styledTemplate(template, names.map { it to NameStyle } + (sum to amount))
    }
    Column(modifier = Modifier.padding(horizontal = CodeTheme.dimens.inset)) {
        SharePaymentRowLayout(listOf("You"), caption("%1\$s paid %2\$s", "$40"), "Tahoe cabin", 0.35f, {})
        SharePaymentRowLayout(listOf("Jordan", "you"), caption("%1\$s paid %2\$s %3\$s", "$40"), "Tahoe cabin", 0.7f, {})
        SharePaymentRowLayout(listOf("Jordan", "Alex"), caption("%1\$s paid %2\$s %3\$s", "$40"), "Tahoe cabin", 1f, {})
        SharePaymentRowLayout(emptyList(), caption("7 people paid %1\$s", "$140"), "Tahoe cabin", 0.7f, {})
        SharePaymentRowLayout(listOf("Jordan", "Alex"), caption("%1\$s paid %2\$s %3\$s", "$40"), "Tahoe cabin weekend", 0.5f, {})
        SharePaymentRowLayout(listOf("Christopher", "Alex"), caption("%1\$s paid %2\$s %3\$s", "$40"), "Tahoe cabin", 0.5f, {})
        SharePaymentRowLayout(
            listOf("Maximilian", "Alexandra"), caption("%1\$s paid %2\$s %3\$s", "$12,500.00"), "Tahoe cabin weekend", 0.5f, {},
        )
        SharePaymentRowLayout(listOf("Jordan", "Alex"), caption("%1\$s paid %2\$s %3\$s", "$40"), "Tahoe cabin weekend with everyone", 0.5f, {})
        SharePaymentRowLayout(
            listOf("Maximilian-Alexander", "Alexandra-Josephine"), caption("%1\$s paid %2\$s %3\$s", "$12,500.00"),
            "Tahoe cabin weekend with everyone", 0.5f, {},
        )
        SharePaymentRowLayout(listOf("Jordan", "Alex"), caption("%1\$s paid %2\$s %3\$s", "$40"), null, null, null)
        RequestNoticeRowLayout(
            names = listOf("Alex", "Sam"),
            caption = { names, _ -> styledTemplate("%1\$s marked %2\$s as paid", names.map { it to NameStyle }) },
            title = "Tahoe cabin",
            titleInCaption = false,
            progress = 0.7f,
            onClick = {},
        )
        RequestNoticeRowLayout(
            names = listOf("Maximilian-Alexander", "Sam"),
            caption = { names, _ -> styledTemplate("%1\$s marked %2\$s as paid", names.map { it to NameStyle }) },
            title = "Tahoe cabin weekend with everyone",
            titleInCaption = false,
            progress = 0.7f,
            onClick = {},
        )
        RequestNoticeRowLayout(
            names = listOf("Alex"),
            caption = { names, title -> styledTemplate("%1\$s closed %2\$s", (names + listOfNotNull(title)).mapIndexed { i, t -> t to NameStyle.takeIf { i == 0 } }) },
            title = "Tahoe cabin",
            titleInCaption = true,
            progress = null,
            onClick = {},
        )
        RequestNoticeRowLayout(
            names = listOf("Maximilian-Alexander"),
            caption = { names, title -> styledTemplate("%1\$s closed %2\$s", (names + listOfNotNull(title)).mapIndexed { i, t -> t to NameStyle.takeIf { i == 0 } }) },
            title = "Tahoe cabin weekend with everyone from the old office",
            titleInCaption = true,
            progress = null,
            onClick = {},
        )
    }
}
