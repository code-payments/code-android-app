package com.flipcash.shared.chat.ui.request

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.flipcash.core.resources.Res
import com.flipcash.core.resources.title_unnamedUser
import com.flipcash.services.models.UserProfile
import com.flipcash.services.models.chat.ChatId
import com.flipcash.services.models.paymentrequest.PaymentRequest
import com.flipcash.shared.chat.PaymentRequests
import com.flipcash.shared.chat.RequestCardState
import org.jetbrains.compose.resources.stringResource
import com.flipcash.shared.chat.requestCardState
import com.getcode.opencode.model.core.ID
import kotlin.time.Instant

/**
 * What a transcript needs to draw payment request cards: the chat they sit in, the held requests,
 * and the one-minute clock. Provided by the conversation screen; null elsewhere, where a request
 * widget draws as unsupported.
 */
class PaymentRequestCards(
    val chatId: ChatId,
    val viewerId: ID?,
    val requests: Map<ID, PaymentRequest>,
    val missing: Set<ID>,
    val now: Instant,
    /** Fetches a request the store doesn't hold; safe to call on every composition. */
    val onNeeded: (ID) -> Unit,
    val onOpen: (ID) -> Unit,
    /** Draw collections as cards, as under the Group Money flag; off, they stay unsupported. */
    val collections: Boolean = false,
    /** Each collection's paid payers, once the store has read them. */
    val payers: Map<ID, PaymentRequests.PaidPayers> = emptyMap(),
    /** Reads paid rows for group faces and closed tickets' payment dates. */
    val onPayersNeeded: (ID) -> Unit = {},
    /** Opens the Pay tray for a ticket's Pay; null, Pay opens the details as a tap does. */
    val onPay: ((ID) -> Unit)? = null,
    /** A requester's first name, or null when absent or still loading. */
    val requesterName: (ID) -> String? = { null },
    /** The requester's or a payer's profile, or null until the device knows them. */
    val profileOf: (ID) -> UserProfile? = { null },
    val viewers: Map<ID, PaymentRequests.TicketViewer> = emptyMap(),
) {
    fun stateOf(id: ID, isFromSelf: Boolean, senderId: ID?): RequestCardState = requestCardState(
        request = requests[id],
        missing = id in missing,
        chatId = chatId,
        senderId = if (isFromSelf) viewerId else senderId,
        collections = collections,
    )
}

val LocalPaymentRequestCards = compositionLocalOf<PaymentRequestCards?> { null }

/** Node 12254:1929: the card at its transcript width. */
internal object PaymentRequestBubbleDefaults {
    val WIDTH: Dp = 264.dp
}

/** Fetches [id] when the card comes on screen without it, which covers a widget scrolled into view. */
@Composable
internal fun FetchWhenAbsent(id: ID, cards: PaymentRequestCards) {
    val absent = id !in cards.requests && id !in cards.missing
    LaunchedEffect(id, absent) { if (absent) cards.onNeeded(id) }
}

/** The collection a card [RequestCardState] draws as a ticket; null for a split or no request. */
fun RequestCardState.ticketRequest(): PaymentRequest? = when (this) {
    is RequestCardState.Ready -> request
    is RequestCardState.AwaitingSeal -> request
    else -> null
}?.takeIf { it.collection != null }

/**
 * The ticket card for widget [id], whose [state] names a collection (see [ticketRequest]). It reads
 * the collection's paid payers when it comes on screen. With [interactive], Pay opens the Pay tray,
 * or the details until a tray is wired. The bubble around it takes the tap that opens the details,
 * with the long press and double tap.
 */
@Composable
fun PaymentRequestTicketBubble(
    id: ID,
    state: RequestCardState,
    cards: PaymentRequestCards,
    interactive: Boolean,
    modifier: Modifier = Modifier,
) {
    val request = state.ticketRequest() ?: return
    val count = request.payerSummary?.paidCount ?: 0
    val faces = cards.payers[id]
    val current = faces?.takeIf { it.version >= request.version }
    val caller = cards.viewers[id]?.takeIf { it.version == request.version }
    val needsDate = request.isDm && !request.isOpen(cards.now) && cards.viewerId != request.creator && count > 0
    val incomplete = current == null || current.payers.size < count
    if (!request.isDm || needsDate) {
        val needed = incomplete || current?.fromCache == true
        // After failure, retry on reappearance or the next clock tick, never on our own error.
        LaunchedEffect(id, request.version, needed, cards.now) { if (needed) cards.onPayersNeeded(id) }
    }
    val row = viewerPayerOf(current, cards.viewerId)
    val viewer = when {
        row?.isPaid == true -> row
        caller?.known == true -> caller.payer ?: cards.viewerId?.let { unpaidPayer(it) }
        !incomplete -> row
        // Payments only move from unpaid to paid, so only a paid row survives a version change.
        else -> viewerPayerOf(faces, cards.viewerId)?.takeIf { it.isPaid }
    }
    // As on iOS, leave a group requester's name empty until their profile arrives.
    val requester = cards.requesterName(request.creator) ?: when {
        !request.isDm && cards.profileOf(request.creator) == null -> ""
        else -> stringResource(Res.string.title_unnamedUser)
    }
    val ticket = request.ticket(
        viewer = cards.viewerId,
        requesterFirstName = requester,
        title = (state as? RequestCardState.Ready)?.title,
        paidPayers = faces?.payers.orEmpty().filter { it.isPaid },
        viewerPayer = viewer,
        now = cards.now,
    ) ?: return
    val waiting = caller?.readEnded != true && incomplete
    val deferDate = needsDate && waiting && (ticket.action as? PaymentRequestTicket.Action.Paid)?.paidOn == null
    PaymentRequestTicketCard(
        ticket = if (deferDate) ticket.copy(action = PaymentRequestTicket.Action.None) else ticket,
        modifier = modifier,
        waitingForPayers = deferDate || (!request.isDm && faces == null && count > 0 && waiting),
        sealedTitle = (state as? RequestCardState.AwaitingSeal)?.placeholderTitle,
        profileOf = cards.profileOf,
        onPay = if (interactive) ({ (cards.onPay ?: cards.onOpen)(id) }) else null,
    )
}

@Composable
internal fun PaymentRequestCardBody(state: RequestCardState, now: Instant) {
    when (state) {
        is RequestCardState.Ready -> PaymentRequestCardContent(state.request, state.title, now, Modifier.fillMaxWidth())
        // The bubble takes no tap until the seal lands, so nothing merges the card for TalkBack:
        // it reads as one element, "Request" with its amounts and status, and its title unsaid.
        is RequestCardState.AwaitingSeal -> PaymentRequestCardContent(
            request = state.request,
            title = null,
            now = now,
            modifier = Modifier.fillMaxWidth().semantics(mergeDescendants = true) {},
            sealedTitle = state.placeholderTitle,
        )
        else -> PaymentRequestCardContent(null, null, now, Modifier.fillMaxWidth())
    }
}
