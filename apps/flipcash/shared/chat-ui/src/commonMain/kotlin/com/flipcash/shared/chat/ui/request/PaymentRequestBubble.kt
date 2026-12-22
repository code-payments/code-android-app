package com.flipcash.shared.chat.ui.request

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.alpha
import com.flipcash.app.core.ui.shimmer
import com.flipcash.shared.chat.ui.ChatStyle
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
    /** A requester's first name for a ticket's From line; null reads as the unnamed user. */
    val requesterName: (ID) -> String? = { null },
    /** A paid member's profile, for the ticket's faces; null draws a blank face. */
    val profileOf: (ID) -> UserProfile? = { null },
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
    val count = request.payerSummary?.paidCount
    val paid = cards.payers[id]?.takeIf { it.version >= request.version }
    val needsDate = !request.isOpen(cards.now) && cards.viewerId != request.creator &&
        (request.payerSummary?.paidCount ?: 0) > 0
    if (!request.isDm || needsDate) {
        // Keyed on the whole map, as iOS re-maps on any change: a read that failed is asked for
        // again the next time any ticket's payers land. The view model drops repeats while one runs.
        val needed = paid == null || paid.fromCache
        LaunchedEffect(id, request.version, needed, cards.payers) { if (needed) cards.onPayersNeeded(id) }
    }
    val ticket = request.ticket(
        viewer = cards.viewerId,
        requesterFirstName = cards.requesterName(request.creator) ?: stringResource(Res.string.title_unnamedUser),
        title = (state as? RequestCardState.Ready)?.title,
        paidPayers = paid?.payers.orEmpty().filter { it.isPaid },
        viewerPayer = paid?.let { list ->
            viewerPayerOf(list, cards.viewerId)?.takeIf { it.isPaid || (count ?: 0) <= list.payers.size }
        },
        now = cards.now,
    ) ?: return
    // Until we know who paid, measure a paid foot but expose no partial ticket or Pay action.
    val pending = !request.isDm && paid == null && (count ?: 0) > 0
    PaymentRequestTicketCard(
        ticket = ticket,
        modifier = if (pending) {
            modifier.shimmer(RoundedCornerShape(ChatStyle.cardRadius)).alpha(0f)
        } else modifier,
        waitingForPayers = pending,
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
