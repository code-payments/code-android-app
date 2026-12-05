package com.flipcash.shared.chat.ui

import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp

/**
 * The avatar column an incoming row of a group reserves beside its bubble: the author's avatar and
 * the gap after it ([ChatStyle.authorGutterWidth]).
 */
val SenderGutterWidth: Dp = ChatStyle.authorGutterWidth

/**
 * How wide, in px, a photo bubble draws in a transcript on a screen [screenWidthPx] wide, worked out
 * without composing it, so a prefetch can pick the blob the bubble will ask for.
 *
 * Follows the layout the transcript composes: the list insets each row by [ChatStyle.rowInset], an
 * incoming row of a group gives [SenderGutterWidth] to the avatar column, and the bubble takes
 * [transcriptBubbleMaxWidth] of what is left. Each length rounds to whole px as layout rounds it.
 * `PhotoPrefetchRenditionTest` checks the result against the composed row.
 */
fun photoBubbleWidthPx(screenWidthPx: Int, density: Float, groupIncoming: Boolean): Int =
    with(Density(density)) {
        val inset = ChatStyle.rowInset
        var rowPx = screenWidthPx - 2 * inset.roundToPx()
        if (groupIncoming) rowPx -= SenderGutterWidth.roundToPx()
        transcriptBubbleMaxWidth(rowPx.toDp(), inset, fillsWidth = true).roundToPx()
    }
