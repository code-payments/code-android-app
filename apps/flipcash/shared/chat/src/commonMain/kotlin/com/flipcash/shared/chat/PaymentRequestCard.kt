package com.flipcash.shared.chat

import com.flipcash.services.models.chat.ChatId
import com.flipcash.services.models.paymentrequest.PaymentRequest
import com.flipcash.services.models.paymentrequest.PaymentRequestText
import com.getcode.opencode.model.core.ID

/** What a payment request widget message draws as. */
sealed interface RequestCardState {
    /** The request isn't held yet: the card's frame with placeholders. */
    data object Loading : RequestCardState

    /** Drawn as the chat's unsupported-message bubble. */
    data object Unsupported : RequestCardState

    /**
     * A split or group collection whose title the chat's key hasn't opened yet. Only the title is sealed, so the card
     * draws the request's amounts and status as they are and lays the title out redacted with
     * [placeholderTitle], sized to the sealed text, so only the words change when it opens.
     */
    data class AwaitingSeal(val request: PaymentRequest, val placeholderTitle: String) : RequestCardState

    /**
     * [title] is the request's as typed: a split's, or a group collection's, which may be empty. A
     * DM collection has none, so its card reads its amount instead.
     */
    data class Ready(val request: PaymentRequest, val title: String) : RequestCardState
}

/**
 * The card for a widget naming [request], sent by [senderId] in [chatId]. [missing] is true once a
 * fetch for it came back DENIED or NOT_FOUND.
 *
 * A request from another chat, or one the sender didn't create, is unsupported: anyone can paste a
 * request id into a widget, and the card must not lend that request the chat's or sender's name.
 *
 * A collection draws only when [collections] is on, as it is under the Group Money flag; otherwise
 * it stays unsupported, as it was before collections could be drawn.
 */
fun requestCardState(
    request: PaymentRequest?,
    missing: Boolean,
    chatId: ChatId,
    senderId: ID?,
    collections: Boolean = false,
): RequestCardState {
    if (missing) return RequestCardState.Unsupported
    request ?: return RequestCardState.Loading
    // A DM request draws whatever the Group Money flag says: the flag gates group collections only.
    val dm = request.kind as? PaymentRequest.Kind.DmCollection
    if (dm != null) {
        if (dm.chatId != chatId) return RequestCardState.Unsupported
        if (senderId == null || request.creator != senderId) return RequestCardState.Unsupported
        return RequestCardState.Ready(request, title = "")
    }
    val collection = request.kind as? PaymentRequest.Kind.GroupCollection
    if (collection != null && collections) {
        if (collection.chatId != chatId) return RequestCardState.Unsupported
        if (senderId == null || request.creator != senderId) return RequestCardState.Unsupported
        // A collection's title is optional; its ticket reads the amount when there is none.
        return titledState(request, collection.collection.text, untitledWhenUnreadable = true)
    }
    val kind = request.kind as? PaymentRequest.Kind.GroupSplit ?: return RequestCardState.Unsupported
    if (kind.chatId != chatId) return RequestCardState.Unsupported
    if (senderId == null || request.creator != senderId) return RequestCardState.Unsupported
    return titledState(request, kind.split.text, untitledWhenUnreadable = false)
}

/**
 * [request]'s card for its [text]: ready with an open title, awaiting the seal while the chat's key
 * hasn't opened it, and otherwise unsupported, or ready untitled when [untitledWhenUnreadable].
 */
private fun titledState(
    request: PaymentRequest,
    text: PaymentRequestText,
    untitledWhenUnreadable: Boolean,
): RequestCardState {
    val unreadable = if (untitledWhenUnreadable) RequestCardState.Ready(request, title = "") else RequestCardState.Unsupported
    return when (text) {
        is PaymentRequestText.Plain -> RequestCardState.Ready(request, text.title)
        is PaymentRequestText.Encrypted ->
            if (text.scheme == PaymentRequestText.SCHEME_CHAT_KEY_XCHACHA20POLY1305) {
                RequestCardState.AwaitingSeal(request, SealedTitle.placeholderFor(request) ?: SealedTitle.FILLER)
            } else {
                unreadable
            }
        PaymentRequestText.Undecryptable -> unreadable
    }
}
