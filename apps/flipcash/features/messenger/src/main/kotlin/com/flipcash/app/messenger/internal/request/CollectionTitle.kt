package com.flipcash.app.messenger.internal.request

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
