package com.flipcash.app.tipping.internal.search

/** Where the Groups search field is drawn, in the coordinates of the screen. */
internal data class GroupSearchFieldPlacement(
    /** The field's top edge. */
    val top: Float,
    /** Nothing of the field is drawn above this line: the bar's bottom, rising to the screen's top as the search opens. */
    val clipTop: Float,
    /** Fully scrolled out of sight, so it is also put out of reach of touches. */
    val hidden: Boolean,
)

/**
 * Places the field. Browsing, it is a list row under the tab's title (above the notice and
 * Archived): it sits where its slot sits and goes wherever the list scrolls it, passing under the title bar like
 * the rows do. A search docks it under the status bar, whatever the scroll position.
 *
 * Positions are in pixels. [rest] is where the list's content starts at scroll zero: the title
 * bar's own row, where the title rests beside the bar's actions; [docked] is the top of the screen's content under the status bar; [rise] is the
 * search's 0..1 progress; [slotOffset] is the slot's offset within the list's content (negative
 * once scrolled past the start); [fieldHeight] is the field's block. The title's row above the slot
 * closes as the search rises, so at the dock the slot's offset is the scroll's alone.
 *
 * The search lifts the list by the field's travel (`rest - docked`), so the rows stay with the
 * field: the slot's own position is followed to the dock. A slot that was
 * scrolled up out of view cannot be followed there, so it blends from where it was to the dock.
 */
internal fun groupSearchFieldPlacement(
    rest: Float,
    docked: Float,
    rise: Float,
    slotOffset: Float,
    fieldHeight: Float,
): GroupSearchFieldPlacement {
    val t = rise.coerceIn(0f, 1f)
    val slotTop = rest + slotOffset
    val lift = (rest - docked).coerceAtLeast(0f) * t
    val follows = slotTop - lift
    val blends = slotTop + (docked - slotTop) * t
    val shown = if (fieldHeight <= 0f) 1f else ((slotTop + fieldHeight - rest) / fieldHeight).coerceIn(0f, 1f)
    val hidden = t == 0f && shown == 0f
    return GroupSearchFieldPlacement(
        top = if (hidden) -2f * fieldHeight else maxOf(follows, blends),
        clipTop = rest * (1f - t),
        hidden = hidden,
    )
}
