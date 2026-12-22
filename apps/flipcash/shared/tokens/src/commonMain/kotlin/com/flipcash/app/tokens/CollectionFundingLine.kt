package com.flipcash.app.tokens

/**
 * Which control the Pay tray shows under the funding line (vectors' `display.slot`): a top-up
 * needs the button, since the rail's own sheet confirms it; otherwise the swipe pays.
 */
enum class CollectionFundingSlot(val wire: String) {
    SwipeToPay("swipe_to_pay"),
    PayButton("pay_button"),
    ;

    companion object {
        /** The slot named by [wire], as the vectors spell it, or null for an unknown name. */
        fun fromWire(wire: String): CollectionFundingSlot? = entries.firstOrNull { it.wire == wire }
    }
}

/**
 * The Pay tray's funding line: at most two sentences saying which balances pay, at what fee, and
 * what the top-up rail adds; plus the control under it and the short note. Mirrors iOS
 * `CollectionFundingLine`; the cases live in the shared `collection_funding.json` vectors.
 */
data class CollectionFundingLine(
    /** Vectors' `display.funding_line`: no more than two lines. */
    val lines: List<String>,
    val slot: CollectionFundingSlot,
    /** Vectors' `display.short_by`: "You’re $7.90 short", or null when the balances cover it. */
    val shortBy: String?,
    /** Vectors' `display.funding_spoken`: [lines] for the screen reader, "" when there are none. */
    val spoken: String,
    /** Vectors' `display.short_spoken`: [shortBy] for the screen reader. */
    val shortSpoken: String?,
)
