package com.flipcash.app.messenger.internal.request

import com.flipcash.services.models.paymentrequest.PaymentRequest
import com.flipcash.services.models.paymentrequest.PaymentRequestText

/**
 * The title a creator gives a group collection: required, never prefilled, trimmed, and at most
 * [MAX] Unicode scalars. The contract's `max_len` counts scalars, not UTF-16 units, so an emoji
 * is one and a title is rejected rather than cut when it is over.
 */
internal object CollectionTitle {
    const val MAX = 100

    /** [input] trimmed, or null when it is blank or longer than [MAX] scalars. */
    fun validated(input: String): String? {
        val trimmed = input.trim()
        if (trimmed.isEmpty()) return null
        if (trimmed.codePointCount(0, trimmed.length) > MAX) return null
        return trimmed
    }
}

/**
 * The title Request details shows over a group collection: its opened (decrypted) title, trimmed.
 * Null for a DM request, which sends no text, for a collection sent without one, and while the
 * sealed title hasn't opened yet or failed to, so ciphertext and a placeholder never reach the
 * screen (R26).
 */
internal fun PaymentRequest.collectionTitle(): String? {
    if (isDm) return null
    val text = collection?.text as? PaymentRequestText.Plain ?: return null
    return text.title.trim().takeIf { it.isNotEmpty() }
}
