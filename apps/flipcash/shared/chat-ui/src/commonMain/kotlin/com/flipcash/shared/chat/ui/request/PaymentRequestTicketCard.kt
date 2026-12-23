package com.flipcash.shared.chat.ui.request

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.layout
import kotlin.math.roundToInt
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.PathOperation
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.flipcash.app.core.ui.shimmer
import com.flipcash.core.resources.Res
import com.flipcash.core.resources.label_paymentRequest_card
import com.flipcash.core.resources.label_requestTicket_collected
import com.flipcash.services.models.UserProfile
import com.flipcash.services.models.chat.BlobAccessContext
import com.flipcash.shared.chat.ui.ChatStyle
import com.flipcash.shared.common.ui.ContactAvatar
import com.flipcash.shared.common.ui.profile.chatterName
import com.getcode.opencode.model.core.ID
import com.getcode.theme.CodeTheme
import com.getcode.theme.LocalDarkColorScheme
import com.getcode.ui.components.button.FlipcashButton
import com.getcode.ui.components.button.FlipcashButtonSize
import org.jetbrains.compose.resources.stringResource

/** The ticket card's root, which a screen reader reads as one element. */
const val PAYMENT_REQUEST_TICKET_TAG = "payment-request-ticket"

/** The ticket's Pay button, matching iOS's accessibility identifier. */
const val PAYMENT_REQUEST_TICKET_PAY_TAG = "payment-request-ticket-pay"

/** Node 12254:1929's ticket: the notch radius, the inset of everything, and the most faces drawn. */
object PaymentRequestTicketDefaults {
    val NotchRadius: Dp = 10.dp
    val Padding: Dp = 16.dp
    val FaceSize: Dp = 24.dp
    val FaceGap: Dp = 6.dp
    const val MAX_FACES = 5

    /** The gap between the head's rows (node 16439:18980's band gap). */
    val HeadGap: Dp = 6.dp
}

/** The ticket's type, from nodes 16439:18980, 16439:18986 and 15890:15002. */
object PaymentRequestTicketType {
    /** "Request": 13 Semibold. */
    val label: TextStyle
        @Composable get() = CodeTheme.typography.textSmall.copy(fontSize = 13.sp, lineHeight = 16.sp)

    /** The amount or "Closed", on the label's row: 17 Semibold. */
    val headline: TextStyle
        @Composable get() = CodeTheme.typography.textSmall.copy(fontSize = 17.sp, lineHeight = 22.sp)

    /** The title, the card's hero: 24 Semibold on a 29 line, the tray's title scale. */
    val title: TextStyle
        @Composable get() = CodeTheme.typography.displaySmall.copy(lineHeight = 29.sp)

    /** "From Sam · anyone in the group": 13 Regular. */
    val from: TextStyle
        @Composable get() = CodeTheme.typography.textSmall.copy(
            fontSize = 13.sp,
            fontWeight = FontWeight.Normal,
            lineHeight = 16.sp,
        )

    /** "Collected", on the foot's row: 14 Regular. */
    val collectedLabel: TextStyle
        @Composable get() = CodeTheme.typography.textSmall.copy(fontWeight = FontWeight.Normal)

    /** The collected total, trailing: 14 Semibold. */
    val collectedTotal: TextStyle
        @Composable get() = CodeTheme.typography.textSmall
}

/**
 * The ticket card for a collection in a private group or a tip DM: one fill with a notch cut from
 * each side at a dashed perforation. Above it the "Request" label with the amount (or "Closed" in
 * green) trailing on the same row, the title and the From line when there is one; below it the paid faces with the status, and the action.
 * Mirrors iOS `PaymentRequestTicketView`.
 *
 * [fill] is the card's colour: the chat's card fill by default, and a tray passes its own when the
 * default would vanish into the tray's surface.
 *
 * [sealedTitle] stands in for a title that hasn't been opened yet: drawn redacted, never spoken.
 * [onClick] opens the request's details; [onPay] is the Pay button's, and with it null the button
 * draws but takes no tap. The card reads as one element whose label is
 * [PaymentRequestTicket.spokenText], with Pay offered as a named action.
 *
 * [head] goes on the head's own lines, so a tray can carry them over from the step before.
 */
@Composable
fun PaymentRequestTicketCard(
    ticket: PaymentRequestTicket,
    modifier: Modifier = Modifier,
    sealedTitle: String? = null,
    profileOf: (ID) -> UserProfile? = { null },
    fill: Color = CodeTheme.colors.chat.cardFill,
    onClick: (() -> Unit)? = null,
    onPay: (() -> Unit)? = null,
    bylineReveal: Float = 1f,
    head: PaymentRequestTicketHead = PaymentRequestTicketHead.None,
    waitingForPayers: Boolean = false,
) {
    val density = LocalDensity.current
    var perforationY by remember { mutableFloatStateOf(0f) }
    val shape = remember(perforationY, density) {
        TicketShape(
            perforationY = perforationY,
            notchRadius = PaymentRequestTicketDefaults.NotchRadius,
            cornerRadius = ChatStyle.cardRadius,
        )
    }
    val spoken = ticket.spokenText()
    val pay = ticket.action as? PaymentRequestTicket.Action.Pay

    Column(
        modifier = modifier
            .testTag(PAYMENT_REQUEST_TICKET_TAG)
            .clip(shape)
            .background(fill, shape)
            .then(if (onClick != null) Modifier.clickable(role = Role.Button, onClick = onClick) else Modifier)
            .semantics(mergeDescendants = true) {
                contentDescription = spoken
                role = Role.Button
                if (pay != null && onPay != null) {
                    customActions = listOf(CustomAccessibilityAction(pay.label) { onPay(); true })
                }
            },
    ) {
        TicketHead(
            ticket = ticket,
            sealedTitle = sealedTitle,
            bylineReveal = bylineReveal,
            head = head,
            modifier = Modifier
                .padding(PaymentRequestTicketDefaults.Padding)
                .onSizeChanged { size ->
                    // The notches' centres sit on the perforation's line, just under the head.
                    val padding = with(density) { PaymentRequestTicketDefaults.Padding.toPx() * 2 }
                    perforationY = size.height + padding + with(density) { 0.5.dp.toPx() }
                },
        )
        Perforation(Modifier.padding(horizontal = PaymentRequestTicketDefaults.NotchRadius + 6.dp))
        TicketFoot(
            ticket = ticket,
            profileOf = profileOf,
            onPay = onPay,
            modifier = Modifier.padding(PaymentRequestTicketDefaults.Padding),
            waitingForPayers = waitingForPayers,
        )
    }
}

/** Modifiers for the ticket head's [label], [headline] and [title] lines, each on the line itself. */
@Immutable
data class PaymentRequestTicketHead(
    val label: Modifier = Modifier,
    val headline: Modifier = Modifier,
    val title: Modifier = Modifier,
) {
    companion object {
        val None = PaymentRequestTicketHead()
    }
}

@Composable
private fun TicketHead(
    ticket: PaymentRequestTicket,
    sealedTitle: String?,
    bylineReveal: Float,
    head: PaymentRequestTicketHead,
    modifier: Modifier,
) {
    // Each line below the top row carries its own gap above it, so the byline's gap can grow with
    // the line itself (see [revealed]); a spaced Column would hold the gap open at zero height.
    val gap = PaymentRequestTicketDefaults.HeadGap
    Column(modifier = modifier.fillMaxWidth().clearAndSetSemantics {}) {
        // Keep the original split row until its two unbroken strings no longer fit.
        Layout(content = {
            Text(
                text = stringResource(Res.string.label_paymentRequest_card),
                style = PaymentRequestTicketType.label,
                color = CodeTheme.colors.textSecondary,
                maxLines = 1,
                modifier = head.label,
            )
            Text(
                text = ticket.headline.text(),
                style = PaymentRequestTicketType.headline,
                color = if (ticket.headline == PaymentRequestTicket.Headline.Closed) {
                    CodeTheme.colors.success
                } else {
                    CodeTheme.colors.textMain
                },
                maxLines = 1,
                autoSize = TextAutoSize.StepBased(minFontSize = 10.sp, maxFontSize = PaymentRequestTicketType.headline.fontSize),
                modifier = head.headline,
            )
        }) { (label, headline), constraints ->
            val width = constraints.maxWidth
            val amount = headline.measure(constraints.copy(minWidth = 0))
            val remaining = width - amount.width
            val stack = label.maxIntrinsicWidth(constraints.maxHeight) > remaining
            val name = label.measure(constraints.copy(minWidth = if (stack) 0 else remaining))
            val height = if (stack) name.height + amount.height else maxOf(name.height, amount.height)
            layout(width, height) {
                name.placeRelative(0, if (stack) 0 else Alignment.CenterVertically.align(name.height, height))
                amount.placeRelative(if (stack) 0 else remaining, if (stack) name.height else Alignment.CenterVertically.align(amount.height, height))
            }
        }
        val titleStyle = PaymentRequestTicketType.title
        when {
            ticket.title != null -> Text(
                text = ticket.title,
                style = titleStyle,
                color = CodeTheme.colors.textMain,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                // Full width, like the title field it can morph from, so an RTL title starts at the same edge.
                modifier = Modifier.padding(top = gap).fillMaxWidth().then(head.title),
            )
            // Transparent glyphs keep the sealed title's shape; only the shimmer behind them shows.
            sealedTitle != null -> Text(
                text = sealedTitle,
                style = titleStyle,
                color = Color.Transparent, // colour-literal: hides the sealed title's glyphs behind the shimmer
                maxLines = 2,
                modifier = Modifier.padding(top = gap).shimmer(RoundedCornerShape(4.dp)),
            )
        }
        // The byline belongs to a ticket in a thread: a draft being reviewed has none.
        if (ticket.from != null) {
            Text(
                text = ticket.from,
                style = PaymentRequestTicketType.from,
                color = CodeTheme.colors.textSecondary,
                modifier = Modifier.revealed(bylineReveal, gap),
            )
        }
    }
}

/**
 * Opens this line, and the [gap] above it, [reveal] of the way (0 to 1), for the send flight: the
 * draft grows into the thread's ticket, which has a byline the draft lacked. The line is measured
 * and drawn at its final width and place, top-down, and only the space it takes and its alpha
 * change, so the text never re-wraps or slides while the lines below make room.
 */
private fun Modifier.revealed(reveal: Float, gap: Dp): Modifier {
    val open = reveal.coerceIn(0f, 1f)
    if (open >= 1f) return padding(top = gap)
    return layout { measurable, constraints ->
        val gapPx = gap.roundToPx()
        val placeable = measurable.measure(constraints)
        val height = ((gapPx + placeable.height) * open).roundToInt()
        layout(placeable.width, height) { placeable.place(0, gapPx) }
    }
        .clipToBounds()
        .graphicsLayer { alpha = open }
}

@Composable
private fun TicketFoot(
    ticket: PaymentRequestTicket,
    profileOf: (ID) -> UserProfile?,
    onPay: (() -> Unit)?,
    modifier: Modifier,
    waitingForPayers: Boolean,
) {
    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().heightIn(min = if (waitingForPayers && ticket.status is PaymentRequestTicket.Status.Group) PaymentRequestTicketDefaults.FaceSize else 0.dp)
                .clearAndSetSemantics {},
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val status = ticket.status
            // Measure the label first. The weighted space keeps it trailing even if the lookup fails.
            if (status is PaymentRequestTicket.Status.Group && status.paidCount > 0) {
                BoxWithConstraints(Modifier.weight(1f)) {
                    val slots = with(LocalDensity.current) {
                        val size = PaymentRequestTicketDefaults.FaceSize.roundToPx()
                        val gap = PaymentRequestTicketDefaults.FaceGap.roundToPx()
                        (1..PaymentRequestTicketDefaults.MAX_FACES).count { n ->
                            n * size + (n - 1) * gap <= constraints.maxWidth
                        }
                    }
                    if (slots > 0 && status.paidPayers.isNotEmpty()) {
                        PaidFaces(status, slots, profileOf)
                    }
                }
            }
            Text(
                text = status.text(),
                style = PaymentRequestTicketType.from,
                color = CodeTheme.colors.textSecondary,
            )
        }
        when (val action = ticket.action) {
            is PaymentRequestTicket.Action.Pay -> FlipcashButton(
                text = action.label,
                size = FlipcashButtonSize.Compact,
                enabled = onPay != null,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag(PAYMENT_REQUEST_TICKET_PAY_TAG)
                    .semantics(mergeDescendants = true) { role = Role.Button },
                onClick = { onPay?.invoke() },
            )
            is PaymentRequestTicket.Action.Paid -> {
                val isOpen = ticket.headline != PaymentRequestTicket.Headline.Closed
                Row(
                    modifier = Modifier.clearAndSetSemantics {},
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        imageVector = Icons.Filled.CheckCircle,
                        contentDescription = null,
                        tint = if (isOpen) CodeTheme.colors.success else CodeTheme.colors.textSecondary,
                        modifier = Modifier.size(18.dp),
                    )
                    Text(
                        text = action.text(),
                        style = CodeTheme.typography.textMedium,
                        color = if (isOpen) CodeTheme.colors.textMain else CodeTheme.colors.textSecondary,
                    )
                }
            }
            is PaymentRequestTicket.Action.Collected -> Row(
                modifier = Modifier.fillMaxWidth().clearAndSetSemantics {},
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = stringResource(Res.string.label_requestTicket_collected),
                    style = PaymentRequestTicketType.collectedLabel,
                    color = CodeTheme.colors.textSecondary,
                    modifier = Modifier.weight(1f),
                )
                Text(
                    text = action.total,
                    style = PaymentRequestTicketType.collectedTotal,
                    color = CodeTheme.colors.textMain,
                    maxLines = 1,
                )
            }
            PaymentRequestTicket.Action.None -> {
                if (waitingForPayers) {
                    Text(
                        text = ticket.headline.text(),
                        style = CodeTheme.typography.textMedium,
                        maxLines = 1,
                        modifier = Modifier.heightIn(min = 18.dp).alpha(0f).clearAndSetSemantics {},
                    )
                }
            }
        }
    }
}

/** Reserve the last slot for overflow only when the full count exceeds the available slots. */
@Composable
private fun PaidFaces(status: PaymentRequestTicket.Status.Group, slots: Int, profileOf: (ID) -> UserProfile?) {
    val overflow = status.paidCount > slots
    val faces = status.paidPayers.take(if (overflow) slots - 1 else status.paidCount)
    Row(horizontalArrangement = Arrangement.spacedBy(PaymentRequestTicketDefaults.FaceGap)) {
        faces.forEach { userId ->
            Box(Modifier.size(PaymentRequestTicketDefaults.FaceSize)) {
                val face = Modifier.size(PaymentRequestTicketDefaults.FaceSize).clip(CircleShape)
                val profile = profileOf(userId)
                val name = chatterName(profile?.displayName, profile?.username, fallback = "")
                when {
                    profile == null -> ContactAvatar(photoUri = null, displayName = "", modifier = face)
                    name.isEmpty() -> ContactAvatar(userProfile = profile, modifier = face)
                    else -> ContactAvatar(
                        image = profile.profilePicture,
                        displayName = name,
                        access = BlobAccessContext.profile(userId),
                        modifier = face,
                    )
                }
                Icon(
                    imageVector = Icons.Filled.CheckCircle,
                    contentDescription = null,
                    tint = CodeTheme.colors.success,
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .offset(x = 2.dp, y = 2.dp)
                        .size(10.dp)
                        .background(CodeTheme.colors.backgroundMain, CircleShape),
                )
            }
        }
        if (overflow) PaidOverflow(status.paidCount - faces.size)
    }
}

@Composable
private fun PaidOverflow(count: Int) {
    val size = PaymentRequestTicketDefaults.FaceSize
    val colors = LocalDarkColorScheme.current
    // Match ContactAvatar's monogram at any font scale, shrinking longer counts to fit.
    val fontSize = with(LocalDensity.current) { (size * 0.38f).toSp() }
    Box(
        modifier = Modifier.size(size).background(colors.surfaceContainerHighest, CircleShape),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = "+$count",
            modifier = Modifier.padding(horizontal = 2.dp),
            style = CodeTheme.typography.textSmall.copy(fontSize = fontSize, lineHeight = fontSize),
            color = colors.textMain,
            maxLines = 1,
            autoSize = TextAutoSize.StepBased(minFontSize = fontSize * 0.5f, maxFontSize = fontSize),
        )
    }
}

/** The dashed line between a ticket's head and foot. */
@Composable
private fun Perforation(modifier: Modifier) {
    val color = CodeTheme.colors.textSecondary.copy(alpha = 0.4f)
    Canvas(modifier.fillMaxWidth().height(1.dp)) {
        val dash = 4.dp.toPx()
        drawLine(
            color = color,
            start = Offset(0f, size.height / 2),
            end = Offset(size.width, size.height / 2),
            strokeWidth = 1.dp.toPx(),
            pathEffect = PathEffect.dashPathEffect(floatArrayOf(dash, dash)),
        )
    }
}

/** A rounded rectangle with a semicircle cut from each side at [perforationY], in pixels. */
internal class TicketShape(
    private val perforationY: Float,
    private val notchRadius: Dp,
    private val cornerRadius: Dp,
) : Shape {
    override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density): Outline {
        val corner = with(density) { cornerRadius.toPx() }
        val body = Path().apply {
            addRoundRect(RoundRect(Rect(Offset.Zero, size), CornerRadius(corner)))
        }
        if (perforationY <= 0f) return Outline.Generic(body)
        val radius = with(density) { notchRadius.toPx() }
        val notches = Path().apply {
            addOval(Rect(Offset(0f, perforationY), radius))
            addOval(Rect(Offset(size.width, perforationY), radius))
        }
        return Outline.Generic(Path().apply { op(body, notches, PathOperation.Difference) })
    }

    override fun equals(other: Any?): Boolean = other is TicketShape &&
        other.perforationY == perforationY &&
        other.notchRadius == notchRadius &&
        other.cornerRadius == cornerRadius

    override fun hashCode(): Int = (perforationY.hashCode() * 31 + notchRadius.hashCode()) * 31 + cornerRadius.hashCode()
}
