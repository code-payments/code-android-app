package com.flipcash.app.messenger.internal.request

/** The parts of the request tray's pages that carry over a step (see `TraySharedElements`). */
internal enum class RequestSharedPart {
    /** The amount's value: the keypad's, the title card's (without "each"), a tip DM ticket's. */
    Value,

    /** The "Request" label. */
    Label,

    /** A group's headline, "$5.00 each". */
    Headline,

    /** The typed title. */
    Title,

    /** The title card's band, which grows into the ticket. */
    Surface,
}

/**
 * What a page on [step] shares with [other], the step it is changing to or from: the amount
 * between the keypad and the next page that shows it, and the ticket's head between the title card
 * and the review. Nothing at rest ([other] null) or between pages with nothing in common.
 */
internal fun requestSharedParts(step: RequestCreateStep, other: RequestCreateStep?): Set<RequestSharedPart> =
    when (setOf(step, other)) {
        setOf(RequestCreateStep.Amount, RequestCreateStep.Title),
        setOf(RequestCreateStep.Amount, RequestCreateStep.Review),
        -> setOf(RequestSharedPart.Value)
        setOf(RequestCreateStep.Title, RequestCreateStep.Review) -> setOf(
            RequestSharedPart.Label,
            RequestSharedPart.Headline,
            RequestSharedPart.Title,
            RequestSharedPart.Surface,
        )
        else -> emptySet()
    }

/**
 * The key a part is shared under. A part that carries content keys on it, so a page that shows
 * something else (another amount, another title) matches nothing and is not morphed.
 */
internal sealed interface RequestShareKey {
    data class Value(val amount: String) : RequestShareKey
    data object Label : RequestShareKey
    data class Headline(val text: String) : RequestShareKey
    data class Title(val text: String) : RequestShareKey {
        companion object {
            /** The key for a typed [title], trimmed as the draft keeps it; null when it is blank. */
            fun of(title: String): Title? = title.trim().takeIf { it.isNotEmpty() }?.let(::Title)
        }
    }
    data object Surface : RequestShareKey
}

/** [headline] around its [value]: the text before it, the value, and the text after ("each"). */
internal data class SplitHeadline(val before: String, val value: String, val after: String)

/** Splits [headline] at [value], so the value alone can move; null when it doesn't contain it. */
internal fun splitHeadline(headline: String, value: String): SplitHeadline? {
    if (value.isEmpty()) return null
    val at = headline.indexOf(value)
    if (at < 0) return null
    return SplitHeadline(
        before = headline.substring(0, at),
        value = value,
        after = headline.substring(at + value.length),
    )
}
