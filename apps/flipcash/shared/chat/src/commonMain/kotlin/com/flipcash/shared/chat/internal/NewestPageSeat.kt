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

/** A stored message as the lower bound reads it: its id and the event sequence it was stored at. */
internal data class StoredRow(val id: Long, val eventSequence: Long)

/**
 * The `lowerBound` cases of `test-vectors/chat_open_sync.json`: the [seatNewestPage] input a stored
 * transcript gives a newest page.
 *
 * A row is vouched when the cursor held before the page landed covers its event sequence, since the
 * cursor only moves past events whose messages were stored. A feed preview row carries its real event
 * sequence, so one above the cursor is not vouched, and an event sequence of 0 never is.
 *
 * @return the newest vouched row below the page; 0 when rows below the page exist but none is
 *   vouched, so the hole runs to the first message; `null` when nothing is stored below the page.
 *   Pending rows (ids below 1) are never counted.
 */
internal fun storedNewestBelowPage(rows: List<StoredRow>, heldCursor: Long, pageOldest: Long): Long? {
    val below = rows.filter { it.id in 1 until pageOldest }
    if (below.isEmpty()) return null
    return below.filter { it.eventSequence in 1..heldCursor }.maxOfOrNull { it.id } ?: 0L
}
