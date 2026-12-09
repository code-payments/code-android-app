package com.flipcash.shared.chat.ui.request

import com.flipcash.core.resources.Res
import com.flipcash.core.resources.label_collectionPaid
import com.flipcash.core.resources.label_dmRequest_notPaid
import com.flipcash.core.resources.label_dmRequest_paid
import com.flipcash.core.resources.label_paymentRequest_card
import com.flipcash.core.resources.label_requestClosed
import com.flipcash.core.resources.label_requestDaysLeft
import com.flipcash.core.resources.label_requestEachAmount
import com.flipcash.core.resources.label_requestExpired
import com.flipcash.core.resources.label_requestHoursLeft
import com.flipcash.core.resources.label_requestMinutesLeft
import com.flipcash.core.resources.label_requestPaidInFull
import com.flipcash.core.resources.label_requestProgress
import androidx.compose.animation.Crossfade
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.clearAndSetSemantics
import org.jetbrains.compose.resources.pluralStringResource
import org.jetbrains.compose.resources.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.flipcash.app.core.ui.inDisplayCurrency
import com.flipcash.app.core.ui.shimmer
import com.flipcash.services.models.paymentrequest.PaymentRequest
import com.flipcash.services.models.paymentrequest.StatusLine
import com.flipcash.services.models.paymentrequest.amountEach
import com.flipcash.services.models.paymentrequest.collectionPaid
import com.flipcash.services.models.paymentrequest.dmPaid
import com.flipcash.services.models.paymentrequest.ViewerStanding
import com.flipcash.services.models.paymentrequest.statusLine
import com.getcode.opencode.model.financial.Fiat
import com.getcode.theme.CodeTheme
import kotlinx.coroutines.delay
import kotlin.time.Clock
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant

/**
 * The time, ticking once a minute, for status lines and the ended state. One ticker per screen:
 * pass its value down rather than calling this per card.
 */
@Composable
fun rememberMinuteClock(): Instant {
    var now by remember { mutableStateOf(Clock.System.now()) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(1.minutes)
            now = Clock.System.now()
        }
    }
    return now
}

/** A request amount as the viewer reads it: in their display currency, whole amounts without ".00". */
@Composable
fun Fiat.requestText(): String = inDisplayCurrency().formatted(Fiat.FormattingRule.Truncated)

@Composable
fun StatusLine.text(): String = when (this) {
    is StatusLine.DaysLeft -> pluralStringResource(Res.plurals.label_requestDaysLeft, days, days)
    is StatusLine.HoursLeft -> pluralStringResource(Res.plurals.label_requestHoursLeft, hours, hours)
    is StatusLine.MinutesLeft -> pluralStringResource(Res.plurals.label_requestMinutesLeft, minutes, minutes)
    StatusLine.PaidInFull -> stringResource(Res.string.label_requestPaidInFull)
    StatusLine.Closed -> stringResource(Res.string.label_requestClosed)
    StatusLine.Expired -> stringResource(Res.string.label_requestExpired)
}

/** "$20 paid, $520 requested" for a split; "$20 paid" for a collection, which asks no total. */
@Composable
fun PaymentRequest.progressText(): String {
    // A DM request has one payer: "Paid" or "Not paid yet", never a running total.
    if (isDm) {
        return stringResource(if (dmPaid) Res.string.label_dmRequest_paid else Res.string.label_dmRequest_notPaid)
    }
    collectionPaid?.let { return stringResource(Res.string.label_collectionPaid, it.requestText()) }
    val split = split ?: return ""
    return stringResource(Res.string.label_requestProgress, split.paid.requestText(), split.requested.requestText())
}

/** "$10 each": a collection's title, since it carries no text of its own. Null for a split. */
@Composable
fun PaymentRequest.collectionTitle(): String? {
    val each = collection?.amountEach ?: return null
    // One payer: "$10", with no "each".
    if (isDm) return each.requestText()
    return stringResource(Res.string.label_requestEachAmount, each.requestText())
}

// What each placeholder line holds while its text loads. An empty caption line measured 2dp taller
// than one holding text, so a placeholder shrank when its card filled in; a space measures as text.
private const val PlaceholderLine = " "

/** The paid fraction as a thin bar; grey once the request has ended. */
@Composable
fun RequestProgressBar(fraction: Float, ended: Boolean, modifier: Modifier = Modifier) {
    val shape = RoundedCornerShape(1.5.dp)
    val shown by animateFloatAsState(fraction, RequestMotion.change(), label = "request progress")
    val fill by animateColorAsState(
        if (ended) CodeTheme.colors.textSecondary else CodeTheme.colors.success,
        RequestMotion.change(),
        label = "request progress fill",
    )
    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(3.dp)
            .background(CodeTheme.colors.rowSeparator, shape),
    ) {
        if (shown > 0f) {
            Box(
                modifier = Modifier
                    .fillMaxHeight()
                    .fillMaxWidth(shown.coerceIn(0f, 1f))
                    .background(fill, shape),
            )
        }
    }
}

/** Tags a split's "$" glyph, which TalkBack skips, so tests can find it without its text. */
const val REQUEST_GLYPH_TAG = "request_glyph"

/**
 * The request card's contents (frames 07 and 08): label, title, progress line, bar and status
 * line. A split leads with its glyph. A collection (frame 1.13) has no glyph and no bar, stacks its
 * lines down the leading edge and dims to half once it has ended, as on iOS. [title] null draws the
 * placeholders while the request loads, in the split's layout with its glyph for either kind, since
 * the kind isn't known until the request is held. The caller supplies the surface: a chat bubble
 * in the transcript, a full-width card in the expanded deck. [detailModifier] goes on the pieces
 * the deck pill has no counterpart for (label, bar, status line), so the deck can fade them apart
 * from the card. [standing], given in the deck, which holds only splits, puts the viewer's part at
 * the footer's trailing end and the paid badge on the split's glyph. [sealedTitle], given with a
 * split whose title the chat's key hasn't opened, draws everything else as it is and lays the title
 * out redacted with that text, so only the words change when it opens; it is never read aloud.
 */
@Composable
fun PaymentRequestCardContent(
    request: PaymentRequest?,
    title: String?,
    now: Instant,
    modifier: Modifier = Modifier,
    glyphModifier: Modifier = Modifier,
    titleModifier: Modifier = Modifier,
    amountsModifier: Modifier = Modifier,
    detailModifier: Modifier = Modifier,
    standing: ViewerStanding? = null,
    sealedTitle: String? = null,
) {
    val sealed = request != null && title == null && sealedTitle != null
    val loading = request == null || (title == null && !sealed)
    val ended = request != null && !request.isOpen(now)
    val glyphFill by animateColorAsState(
        if (ended) CodeTheme.colors.textSecondary else CodeTheme.colors.success,
        RequestMotion.change(),
        label = "request glyph fill",
    )
    val titleStyle = CodeTheme.typography.textLarge
    val titleColor = CodeTheme.colors.textMain
    val progressStyle = CodeTheme.typography.textSmall
    val progressColor = CodeTheme.colors.textMain.copy(alpha = 0.75f)
    // A collection asks no total, so its card leads with what's been paid and "$10 each" is the
    // quiet line (frame 1.13). The placeholders keep the split's layout, glyph and line styles.
    val leadsWithPaid = !loading && request.collection != null
    // iOS sets a collection's label and status line in its small text style, which is textSmall
    // here. A split and the placeholders keep the caption they shipped with.
    val quietStyle = if (leadsWithPaid) CodeTheme.typography.textSmall else CodeTheme.typography.caption
    val dim = animateFloatAsState(
        if (leadsWithPaid && ended) 0.5f else 1f,
        RequestMotion.change(),
        label = "request ended dim",
    )
    Column(
        // iOS dims an ended collection's whole card to half; its surface stays as it was.
        modifier = modifier.graphicsLayer { alpha = dim.value },
        verticalArrangement = Arrangement.spacedBy(CodeTheme.dimens.grid.x2),
    ) {
        if (leadsWithPaid) {
            // A collection draws no glyph: "Request", "$10 each" and "$20 paid" stack down the
            // card's leading edge, as on iOS.
            Text(
                text = stringResource(Res.string.label_paymentRequest_card),
                style = quietStyle,
                color = CodeTheme.colors.textSecondary,
                modifier = detailModifier,
            )
            Text(
                text = request?.collectionTitle().orEmpty(),
                style = progressStyle,
                color = CodeTheme.colors.textSecondary,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = titleModifier,
            )
        } else {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(CodeTheme.dimens.grid.x2),
            ) {
                Box(
                    modifier = glyphModifier
                        .size(34.dp)
                        .background(glyphFill, CircleShape),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = "$",
                        style = CodeTheme.typography.textLarge,
                        color = Color.Black, // colour-literal: glyph on a coloured disc
                        // Decorative: the card reads as "Request", its title, amounts and status.
                        modifier = Modifier.testTag(REQUEST_GLYPH_TAG).clearAndSetSemantics {},
                    )
                    PaidBadge(glyph = 34.dp, ended = ended, paid = standing is ViewerStanding.Paid)
                }
                Column {
                    Text(
                        text = stringResource(Res.string.label_paymentRequest_card),
                        style = CodeTheme.typography.caption,
                        color = CodeTheme.colors.textSecondary,
                        modifier = detailModifier,
                    )
                    when {
                        loading -> Text(
                            text = PlaceholderLine,
                            style = titleStyle,
                            color = titleColor,
                            maxLines = 2,
                            modifier = Modifier.width(120.dp).shimmer(RoundedCornerShape(4.dp)),
                        )
                        // The placeholder's words are laid out unseen, so the line count and height
                        // are the title's; only the shimmer behind them shows.
                        sealed -> Text(
                            text = sealedTitle.orEmpty(),
                            style = titleStyle,
                            color = Color.Transparent,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            modifier = titleModifier
                                .clearAndSetSemantics {}
                                .shimmer(RoundedCornerShape(4.dp)),
                        )
                        else -> Text(
                            text = title.orEmpty(),
                            style = titleStyle,
                            color = titleColor,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            modifier = titleModifier,
                        )
                    }
                }
            }
        }
        Text(
            text = if (loading) PlaceholderLine else request?.progressText().orEmpty(),
            style = if (leadsWithPaid) titleStyle else progressStyle,
            color = if (leadsWithPaid) titleColor else progressColor,
            modifier = if (loading) Modifier.width(160.dp).shimmer(RoundedCornerShape(4.dp)) else amountsModifier,
        )
        // A collection asks no total, so it has no fraction to fill. The placeholder draws the bar.
        if (!leadsWithPaid) {
            RequestProgressBar(fraction = request?.split?.paidFraction ?: 0f, ended = ended, modifier = detailModifier)
        }
        val status = request?.takeUnless { loading }?.statusLine(now)?.text()
        val viewer = standing?.takeUnless { loading }?.text()
        // An open collection has no deadline to count down, so it draws no empty line under its total.
        if (request?.collection != null && !loading && status == null && viewer == null) return@Column
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(CodeTheme.dimens.grid.x2),
        ) {
            Text(
                text = if (loading) PlaceholderLine else status.orEmpty(),
                style = quietStyle,
                color = CodeTheme.colors.textSecondary,
                modifier = if (loading) Modifier.width(100.dp).shimmer(RoundedCornerShape(4.dp)) else detailModifier,
            )
            if (viewer != null) {
                Spacer(Modifier.weight(1f))
                // The viewer's part cross-fades when it changes, as a share turns paid.
                Crossfade(targetState = viewer, animationSpec = RequestMotion.change(), modifier = detailModifier, label = "viewer standing") { text ->
                    Text(
                        text = text,
                        style = CodeTheme.typography.caption,
                        color = when (standing) {
                            is ViewerStanding.Paid, is ViewerStanding.Owes -> CodeTheme.colors.success
                            else -> CodeTheme.colors.textSecondary
                        },
                        maxLines = 1,
                    )
                }
            }
        }
    }
}
