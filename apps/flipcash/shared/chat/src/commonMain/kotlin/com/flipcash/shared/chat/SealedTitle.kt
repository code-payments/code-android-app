package com.flipcash.shared.chat

import com.flipcash.services.models.paymentrequest.PaymentRequest
import com.flipcash.services.models.paymentrequest.PaymentRequestText

/**
 * The redacted text a request's title is laid out with until the chat's key opens it, so the card
 * or row keeps its size when the title lands. Only ever drawn redacted, never shown or read aloud.
 */
object SealedTitle {
    /** What sealing adds to the text's encoded bytes: the AEAD tag. */
    internal const val SEAL_OVERHEAD = 16

    /** The longest placeholder drawn, past which a card's two title lines are full anyway. */
    internal const val PLACEHOLDER_CAP = 100

    /**
     * The longest placeholder that fits one line of the split card's title: `textLarge` in the
     * 190dp beside the glyph (the 264dp card, less its 12dp padding each side, the 34dp glyph and
     * its 8dp gap). iOS's card fits 21. Pinned by `SealedTitleLineTest` in
     * `:apps:flipcash:shared:chat-ui`.
     */
    const val ONE_LINE_PLACEHOLDER_LENGTH = 20

    /**
     * The most text bytes a one-line card title can take: a full line of ordinary words in a
     * two-byte script. iOS's wider line takes 34. Pinned by `SealedTitleLineTest` in
     * `:apps:flipcash:shared:chat-ui`.
     */
    const val ONE_LINE_TEXT_BYTES = 32

    /**
     * A run of placeholder words for [request]'s sealed title, sized from the ciphertext so the line
     * count usually holds when the title arrives: as long as the text's bytes while they fit one
     * line, one line long while they could still be a one-line title in a multi-byte script or with
     * a description, and as long as the bytes past that. Null unless the split's or collection's
     * text is sealed.
     */
    fun placeholderFor(request: PaymentRequest): String? {
        val text = request.split?.text ?: request.collection?.text
        val sealed = text as? PaymentRequestText.Encrypted ?: return null
        // The sealed text is the title's field (tag, varint length, UTF-8 bytes) and, when set, the
        // description's, with no padding; these bytes count both.
        val encoded = sealed.ciphertext.size - SEAL_OVERHEAD
        val textBytes = encoded - if (encoded - 2 < 128) 2 else 3
        val length = if (textBytes <= ONE_LINE_TEXT_BYTES) {
            textBytes.coerceIn(1, ONE_LINE_PLACEHOLDER_LENGTH)
        } else {
            textBytes.coerceAtMost(PLACEHOLDER_CAP)
        }
        return placeholder(length)
    }

    /** A short run of placeholder words for a card still loading, when no sealed text sizes it. */
    val FILLER: String = placeholder(13)

    /** [length] characters of placeholder words. */
    fun placeholder(length: Int): String {
        // Five-letter words wrap like ordinary words do.
        val words = "xxxxx ".repeat(length / 6 + 1).take(length)
        return if (words.endsWith(" ")) words.dropLast(1) + "x" else words
    }
}
