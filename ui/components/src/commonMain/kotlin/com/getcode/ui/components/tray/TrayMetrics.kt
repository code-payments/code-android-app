package com.getcode.ui.components.tray

import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.getcode.theme.ButtonMetrics

/**
 * The tray's fixed values: iOS's `TrayMetrics` (the shared tokens' `metrics.tray`), with the
 * Android geometry: an edge-to-edge bottom sheet with M3's top corners.
 * Held to the tokens by `TrayTokenConformanceTest`.
 */
object TrayMetrics {

    // Layout

    /** The card's inner padding. */
    val Padding: Dp = 24.dp
    val IconToTitle: Dp = 12.dp
    val TitleToBody: Dp = 12.dp
    val BodyToContent: Dp = 16.dp
    val ContentToActions: Dp = 24.dp

    /** The header icon. */
    val IconSize: Dp = 64.dp

    /** The close control's drawn circle. */
    val CloseSize: Dp = 36.dp

    /** The close X's drawn extent, edge to edge. */
    val CloseGlyphSize: Dp = 12.dp
    val CloseStroke: Dp = 2.5.dp

    /** The close control's tap target: M3's 48 dp minimum, where iOS's is 44. */
    val CloseHitSize: Dp = 48.dp

    /** The X's opacity while a swipe's send is out and it can't be tapped. */
    const val CloseSendingAlpha: Float = 0.2f

    /** Between two actions: the button gap. */
    val ActionGap: Dp = ButtonMetrics.Gap

    /** The widest a card gets, centred, on a tablet or in landscape. */
    val MaxWidth: Dp = 640.dp

    // Geometry

    /** The gap the card keeps below the status bar when it is at its tallest. */
    val TopInset: Dp = 8.dp

    /**
     * The card's top corners, iOS's value. The card draws `MaterialTheme.shapes.extraLarge`, which the
     * theme sets to this; its bottom runs square into the screen's edge.
     */
    val CornerRadius: Dp = 28.dp

    // Type and ink

    /** The body ink's opacity over `textMain`. */
    const val BodyAlpha: Float = 0.6f

    // Rows

    val RowHeight: Dp = 56.dp
    val RowRadius: Dp = 16.dp
    val RowGap: Dp = 8.dp
    val RowIconSize: Dp = 22.dp
    val RowCheckSize: Dp = 20.dp
    val RowInset: Dp = 16.dp
    val RowIconGap: Dp = 12.dp

    /**
     * Above and below a custom row's body (`TrayOptionRow`'s content overload), for a body taller
     * than one line such as a title over a subtitle. Android only: iOS's rows are one line. Not in
     * the shared tokens yet.
     */
    val RowContentInset: Dp = 12.dp

    // Error fade

    /** The red's opacity at the error card's top edge. */
    const val ErrorFadeStrength: Float = 0.39f

    /** How far down the error card the red reaches before it's gone, as a share of its height. */
    const val ErrorFadeLength: Float = 0.865f

    /** How much darker the error card is than a standard one, under the red. */
    const val ErrorFadeDarkness: Float = 0.53f
}
