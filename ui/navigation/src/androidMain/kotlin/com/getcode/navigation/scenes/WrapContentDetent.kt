package com.getcode.navigation.scenes

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.constrainHeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.isSpecified
import com.composeunstyled.BottomSheetState
import com.composeunstyled.SheetDetent
import kotlinx.coroutines.flow.drop
import kotlin.math.roundToInt

/** The most of its container a wrap-content sheet may take: the same as [Expanded]. */
internal const val WrapContentMaxFraction = 0.925f

/**
 * Resting detent for a sheet that hugs its content: the height the content asked for, never more
 * than [WrapContentMaxFraction] of the container.
 *
 * compose-unstyled lays a sheet out to its detent height, not to the content. A detent that
 * returns the `sheetHeight` the library hands it puts the sheet in the library's content-height
 * mode, where the sheet's measure writes the content's height into its state and reads it back in
 * the same pass. Every scene sits in a `SharedTransitionLayout`, so the sheet is measured twice a
 * frame; content whose height animates (an `AnimatedContent` with a `SizeTransform`) reports one
 * height to the lookahead pass and another to the main pass, each write invalidates the other,
 * and the frame never finishes. That was the host Invite sheet's ANR.
 *
 * This detent never reads `sheetHeight`, so the library treats it as fixed. [content] records the
 * content's own height after layout, and [Track] re-resolves the detents when it changes, a frame
 * later rather than inside the measure pass.
 */
@Stable
internal class WrapContentDetent {
    private var contentHeight by mutableStateOf(Dp.Unspecified)

    val detent = SheetDetent("wrap-content") { containerHeight, _ ->
        val max = containerHeight * WrapContentMaxFraction
        // Unmeasured (or measured against a window that had no size yet), it opens toward the
        // cap; the first real layout pulls it in to the content. Zero would sit on Hidden.
        if (contentHeight.isSpecified && contentHeight > 0.dp) contentHeight.coerceAtMost(max) else max
    }

    /**
     * Measures the sheet's content at its natural height, up to the cap, and records it. The
     * content is laid out at the top of whatever height the sheet currently has, so it is clipped
     * while the sheet catches up with it rather than squeezed. With [alignBottom] (a tray, whose
     * sheet draws no surface) it fills the sheet's height and sits on its bottom edge instead, so the
     * card never moves while its detent does. When the content grows it overhangs the top for the
     * frame before the sheet catches up. When it shrinks, it stays on the bottom edge of the still
     * taller sheet: the sheet offers `minHeight = 0` and places its content at its own top, so
     * reporting the shorter height would draw the card at the old top for that frame.
     *
     * The recorded height is always the content's own, never the filled height, so the detent can
     * still come down to it.
     */
    @Composable
    fun Modifier.content(alignBottom: Boolean = false): Modifier {
        val density = LocalDensity.current
        val maxHeightPx = (LocalWindowInfo.current.containerSize.height * WrapContentMaxFraction)
            .roundToInt()
        return layout { measurable, constraints ->
            val placeable = measurable.measure(
                constraints.copy(minHeight = 0, maxHeight = maxHeightPx.coerceAtLeast(0))
            )
            val height = if (alignBottom && constraints.hasBoundedHeight) {
                constraints.maxHeight
            } else {
                constraints.constrainHeight(placeable.height)
            }
            layout(placeable.width, height) {
                placeable.place(0, if (alignBottom) height - placeable.height else 0)
            }
        }.onSizeChanged { contentHeight = with(density) { it.height.toDp() } }
    }

    /** Moves [state]'s anchors whenever the content's recorded height changes. */
    @Composable
    fun Track(state: BottomSheetState) {
        LaunchedEffect(state) {
            // The first value is whatever the sheet's opening measure already resolved; only
            // later changes need the anchors moved.
            snapshotFlow { contentHeight }
                .drop(1)
                .collect { state.invalidateDetents() }
        }
    }
}

@Composable
internal fun rememberWrapContentDetent(): WrapContentDetent = remember { WrapContentDetent() }
