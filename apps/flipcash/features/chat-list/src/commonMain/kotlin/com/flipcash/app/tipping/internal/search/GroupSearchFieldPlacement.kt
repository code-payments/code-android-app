package com.flipcash.app.tipping.internal.search

/** Where the Groups search field is drawn, in the coordinates of the screen. */
internal data class GroupSearchFieldPlacement(
    /** The field's top edge. */
    val top: Float,
    /** 0..1. The field fades as the list carries it under the title bar. */
    val alpha: Float,
    /** Nothing of the field is drawn above this line: the bar's bottom, rising to the screen's top as the search opens. */
    val clipTop: Float,
    /** Fully scrolled out of sight, so it is also put out of reach of touches. */
    val hidden: Boolean,
)

/**
 * Places the field. Browsing, it is the list's second item (under the notice, above Archived): it
 * sits where its slot sits and goes wherever the list scrolls it, passing under the title bar like
 * the rows do. A search docks it under the status bar, whatever the scroll position.
 *
 * Positions are in pixels. [rest] is the bottom of the title bar, where the list's content starts at
 * scroll zero; [docked] is the top of the screen's content under the status bar; [rise] is the
 * search's 0..1 progress; [slotOffset] is the slot's offset within the list's content (negative
 * once scrolled past the start); [fieldHeight] is the field's block.
 *
 * The search lifts the list by the field's travel (`rest - docked`) while the notice closes, so the
 * rows stay with the field: the slot's own position is followed down to the dock. A slot that was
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
        alpha = shown + (1f - shown) * t,
        clipTop = rest * (1f - t),
        hidden = hidden,
    )
}
