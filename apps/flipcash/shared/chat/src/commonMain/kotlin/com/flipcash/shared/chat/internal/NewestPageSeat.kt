package com.flipcash.shared.chat.internal

/**
 * Message ids the server holds between two stored stretches of a transcript, none of them stored.
 * Both bounds are exclusive: the hole is `after + 1 until before`. An [after] of 0 means the hole
 * runs down to the chat's first message.
 */
internal data class HistoryGap(val after: Long, val before: Long)

/** Where a newest page leaves the transcript: a hole below it, if any, and the cursor to store. */
internal data class NewestPageSeat(val gap: HistoryGap?, val cursor: Long)

/**
 * The shared seat rule, the `seat` cases of `test-vectors/chat_open_sync.json`. Paging back reads
 * below the oldest stored row, so a newest page that lands above a hole in stored history has to
 * record the hole before its cursor moves, or the hole is never fetched.
 *
 * @param storedNewest the newest stored message id below the page that stored history reaches
 *   unbroken, or `null` when nothing is stored below the page. 0 stands for stored rows below the
 *   page that the cursor does not vouch for, so the hole runs to the chat's first message.
 * @param pageOldest the page's oldest message id.
 * @param pageNewest the page's newest event sequence, the cursor it carries.
 * @param cursor the cursor stored before the page landed.
 */
internal fun seatNewestPage(
    storedNewest: Long?,
    pageOldest: Long,
    pageNewest: Long,
    cursor: Long,
): NewestPageSeat {
    val gap = storedNewest
        ?.takeIf { it + 1 < pageOldest }
        ?.let { HistoryGap(after = it, before = pageOldest) }
    return NewestPageSeat(gap = gap, cursor = maxOf(cursor, pageNewest))
}
