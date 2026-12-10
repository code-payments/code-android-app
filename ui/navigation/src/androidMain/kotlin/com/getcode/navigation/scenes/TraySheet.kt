package com.getcode.navigation.scenes

import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.imeAnimationSource
import androidx.compose.foundation.layout.imeAnimationTarget
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.dismiss
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import com.composeunstyled.BottomSheetState
import com.composeunstyled.SheetDetent
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first

/**
 * Lets a tray card lock its host sheet against drag-down, scrim taps and accessibility dismiss
 * while a swipe action's send is in flight. Provided by `InWindowTraySheet` and tray-backed
 * `ModalBottomSheetSceneStrategy` entries.
 */
val LocalTraySheetDismissLock = staticCompositionLocalOf<((Boolean) -> Unit)?> { null }

/**
 * Takes a tray's host sheet down and brings it back up around a change of tray, as a queued tray
 * taking the current one's place does: the sheet slides down as a dismiss does, `swap` runs once it
 * is hidden, and the sheet slides up to the new card as an open does. Returns when the sheet has
 * settled. Nothing reaches the sheet meanwhile and no dismissal is requested. `swap` always runs
 * unless the caller is cancelled, even when another move of the sheet cuts a slide short (see
 * [cycleTray]). Provided by `InWindowTraySheet` and tray-backed `ModalBottomSheetSceneStrategy`
 * entries.
 */
val LocalTraySheetCycle = staticCompositionLocalOf<(suspend (swap: () -> Unit) -> Unit)?> { null }

/**
 * The hosts' side of [LocalTraySheetCycle]: slides this sheet down, runs [swap] while it is
 * hidden, and slides it up to [restingDetent].
 *
 * Another move of the sheet can cut either slide short, such as the host animating it back to
 * rest when it presents the route again. On the way down the cycle waits for that move to settle
 * and goes down again, so the outgoing tray never stays up. A move that took the sheet down itself
 * was a close (a caller's `hide`, a replacing route), so the cycle swaps the next tray in behind it
 * and leaves the sheet down. On the way up, wherever the other move left the sheet stands.
 */
internal suspend fun BottomSheetState.cycleTray(restingDetent: () -> SheetDetent, swap: () -> Unit) {
    while (!animateUncut(SheetDetent.Hidden)) {
        if (currentDetent == SheetDetent.Hidden) {
            swap()
            return
        }
    }
    swap()
    // Let the swapped-in card compose and record its height before the sheet rises to it.
    withFrameNanos { }
    animateUncut(restingDetent())
}

/** Animates to [detent]. False if another move of the sheet cut it short, once that move has settled. */
private suspend fun BottomSheetState.animateUncut(detent: SheetDetent): Boolean {
    try {
        animateTo(detent)
        return true
    } catch (e: CancellationException) {
        // The caller itself was cancelled: stop here.
        currentCoroutineContext().ensureActive()
    }
    snapshotFlow { isIdle }.first { it }
    return false
}

/**
 * Where a tray's card sits on its sheet. `ui/components`'s `TrayMetrics` holds the same values (its
 * conformance test checks them); this module can't see it.
 */
object TraySheetDefaults {
    /** The gap the card keeps below the status bar when it is at its tallest. */
    val TopInset: Dp = 8.dp

    /** The widest a card gets, centred. */
    val MaxWidth: Dp = 640.dp
}

/**
 * A tray's layer on its sheet: [content] (the card) on the screen's bottom edge of a sheet that
 * draws no surface, edge to edge and centred up to [TraySheetDefaults.MaxWidth]. The card runs down
 * behind the navigation bar and keeps its own contents above it.
 *
 * The keyboard lifts the card by an offset, outside the measure, so the sheet's detent never
 * follows the keyboard's animation frame by frame; the card's navigation bar strip stays behind the
 * keyboard. The card is capped so that, lifted, its top still sits [TraySheetDefaults.TopInset]
 * below the status bar; the cap reads the keyboard's height at
 * the ends of its animation only, so it changes once per show or hide, and a card taller than it
 * scrolls its page. A tap beside the card calls [onTapOutside]; one on the card never does.
 * [onDismiss] is the card's accessibility dismiss action, for TalkBack, Switch Access and Voice
 * Access; it returns whether the tray started closing.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun TraySheetLayer(
    wrapContent: WrapContentDetent,
    onTapOutside: (() -> Unit)?,
    onDismiss: (() -> Boolean)?,
    content: @Composable () -> Unit,
) {
    val currentOnTapOutside by rememberUpdatedState(onTapOutside)
    val ime = WindowInsets.ime
    val imeSource = WindowInsets.imeAnimationSource
    val imeTarget = WindowInsets.imeAnimationTarget
    val navigation = WindowInsets.navigationBars
    val sideInsets = navigation.union(WindowInsets.displayCutout).only(WindowInsetsSides.Horizontal)
    val statusBars = WindowInsets.statusBars
    val containerHeight = LocalWindowInfo.current.containerSize.height
    Box(
        modifier = with(wrapContent) { Modifier.fillMaxWidth().content(alignBottom = true) }
            .pointerInput(Unit) { detectTapGestures { currentOnTapOutside?.invoke() } }
            .windowInsetsPadding(sideInsets)
            .offset {
                IntOffset(0, -(ime.getBottom(this) - navigation.getBottom(this)).coerceAtLeast(0))
            },
        contentAlignment = Alignment.BottomCenter,
    ) {
        Box(
            Modifier
                .widthIn(max = TraySheetDefaults.MaxWidth)
                .fillMaxWidth()
                .layout { measurable, constraints ->
                    val keyboard = maxOf(imeSource.getBottom(this), imeTarget.getBottom(this))
                    val cap = trayCardMaxHeight(
                        containerHeight = containerHeight,
                        statusBarsTop = statusBars.getTop(this),
                        keyboardLift = (keyboard - navigation.getBottom(this)).coerceAtLeast(0),
                        topInset = TraySheetDefaults.TopInset.roundToPx(),
                    )
                    val maxHeight = minOf(constraints.maxHeight, cap).coerceAtLeast(constraints.minHeight)
                    val placeable = measurable.measure(constraints.copy(maxHeight = maxHeight))
                    layout(placeable.width, placeable.height) { placeable.place(0, 0) }
                }
                // Swallows taps on the card so they never reach the tap-outside handler.
                .pointerInput(Unit) { detectTapGestures { } }
                .then(
                    if (onDismiss != null) Modifier.semantics { dismiss { onDismiss() } } else Modifier
                ),
        ) {
            content()
        }
    }
}

/**
 * The tallest a tray's card may be, in pixels, so that sitting on the screen's bottom edge and
 * lifted by [keyboardLift], its top stays [topInset] below [statusBarsTop].
 */
internal fun trayCardMaxHeight(
    containerHeight: Int,
    statusBarsTop: Int,
    keyboardLift: Int,
    topInset: Int,
): Int = (containerHeight - statusBarsTop - keyboardLift - topInset).coerceAtLeast(0)
