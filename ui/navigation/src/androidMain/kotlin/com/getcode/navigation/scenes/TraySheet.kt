package com.getcode.navigation.scenes

import android.content.Context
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
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.dismiss
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Density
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
 * The keyboard under a tray's sheet, in pixels of lift: how far [TraySheetLayer] raises the card
 * for it. Provided by `InWindowTraySheet` and tray-backed `ModalBottomSheetSceneStrategy` entries,
 * so a card can resize with the keyboard instead of beside it.
 */
@Stable
interface TraySheetKeyboard {

    /**
     * The lift the keyboard's current show or hide started from; equal to [targetLift] while the
     * keyboard is at rest. Changes once per show or hide, so a measure may read it.
     */
    val sourceLift: Int

    /** The lift the keyboard is heading to, or rests at. Changes once per show or hide. */
    val targetLift: Int

    /** The lift right now. It changes on every frame of a show or hide: never read it in a measure. */
    val lift: Int

    /**
     * Set by content that keeps its own top below the status bar while it is lifted. The layer
     * then measures it at the height it may have with the keyboard away, however far the keyboard
     * is up, and the content caps what it shows by [targetLift] and [lift] itself.
     */
    var fitsItself: Boolean

    /**
     * The lift a keyboard that is about to show is expected to reach, in pixels: what the last one
     * reached, or a share of the screen before any has. Changes at most once per show.
     */
    val expectedLift: Int

    /**
     * The lifts a keyboard about to show may reach. A single lift ([expectedLift]) once a real
     * keyboard has shown; wider before, when [expectedLift] is only a guess. A card raising itself
     * ahead of the keyboard picks within it the lift that cannot carry its top past where the
     * keyboard will leave it.
     */
    val expectedLiftRange: IntRange get() = expectedLift..expectedLift

    /**
     * Set by a card that raises itself ahead of a keyboard it has asked for: the lift it wants, now.
     * The layer lifts the card by the taller of this and [lift], so the card rides up to where the
     * keyboard will be before the keyboard has started, and the keyboard then arrives under it. It
     * is read in the layer's offset, on every frame, so it may read animated state.
     */
    var anticipatedLift: () -> Int
}

/** How far [TraySheetLayer] lifts the card right now: the keyboard's lift, or the card's own, if taller. */
val TraySheetKeyboard.raisedBy: Int get() = maxOf(lift, anticipatedLift())

/**
 * The lift the last keyboard reached, so that the next card to raise itself for one knows how far
 * before it shows. Set by every layer; a keyboard only grows by changing input method, which one
 * show later corrects.
 */
private object LastKeyboardLift {
    var value: Int = 0

    private const val PREFS = "tray_keyboard"
    private const val KEY_DP = "last_lift_dp"

    /** Takes the lift the last run's keyboard reached, once per process, so a cold launch's first show is no guess. */
    fun restore(context: Context, density: Density) {
        if (value > 0) return
        val dp = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getFloat(KEY_DP, 0f)
        if (dp > 0f) value = (dp * density.density).toInt()
    }

    /** Keeps the lift across launches, in dp so a change of display size does not strand a pixel count. */
    fun remember(context: Context, density: Density, lift: Int) {
        if (lift <= 0 || lift == value) return
        value = lift
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putFloat(KEY_DP, lift / density.density).apply()
    }
}

/** The enclosing tray sheet's keyboard, or null outside a tray sheet. */
val LocalTraySheetKeyboard = staticCompositionLocalOf<TraySheetKeyboard?> { null }

private class WindowTraySheetKeyboard(
    private val ime: WindowInsets,
    private val imeSource: WindowInsets,
    private val imeTarget: WindowInsets,
    private val navigation: WindowInsets,
    private val density: Density,
    private val containerHeight: Int,
) : TraySheetKeyboard {
    override val sourceLift: Int get() = lift(imeSource)
    override val targetLift: Int get() = lift(imeTarget)
    override val lift: Int get() = lift(ime)
    override var fitsItself: Boolean by mutableStateOf(false)

    // Short of a real keyboard's share of the screen, so that a wrong guess is corrected upward:
    // the card rising a little more as the keyboard arrives, never dropping back.
    override val expectedLift: Int
        get() = LastKeyboardLift.value.takeIf { it > 0 } ?: (containerHeight * FIRST_SHOW_SHARE).toInt()

    // A real keyboard has shown before: that lift, exactly. Otherwise the span a phone's keyboard
    // spans (a shorter or taller one than the guess), so the card picks a lift that cannot overshoot.
    override val expectedLiftRange: IntRange
        get() = LastKeyboardLift.value.takeIf { it > 0 }?.let { it..it }
            ?: ((containerHeight * MIN_SHARE).toInt()..(containerHeight * MAX_SHARE).toInt())

    override var anticipatedLift: () -> Int = { 0 }

    // The card's navigation bar strip stays behind the keyboard, so the bar's height is no lift.
    private fun lift(keyboard: WindowInsets): Int =
        (keyboard.getBottom(density) - navigation.getBottom(density)).coerceAtLeast(0)

    private companion object {
        const val FIRST_SHOW_SHARE = 0.30f
        const val MIN_SHARE = 0.26f
        const val MAX_SHARE = 0.42f
    }
}

/**
 * The keyboard lift [TraySheetLayer] takes off its content's height. Content that fits itself gets
 * none taken off. For the rest it is the taller end of a show or hide, so the content shrinks
 * before the keyboard arrives and grows back only once it has gone.
 */
internal fun TraySheetKeyboard.cappedLift(): Int = if (fitsItself) 0 else maxOf(sourceLift, targetLift)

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
 * scrolls its page. Content that sets [TraySheetKeyboard.fitsItself] on [LocalTraySheetKeyboard]
 * is capped as if the keyboard were away, and keeps its top below the status bar itself.
 * A tap beside the card calls [onTapOutside]; one on the card never does.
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
    val density = LocalDensity.current
    val context = LocalContext.current
    remember(context, density) { LastKeyboardLift.restore(context, density) }
    val containerHeight = LocalWindowInfo.current.containerSize.height
    val keyboard: TraySheetKeyboard = remember(ime, imeSource, imeTarget, navigation, density, containerHeight) {
        WindowTraySheetKeyboard(ime, imeSource, imeTarget, navigation, density, containerHeight)
    }
    LaunchedEffect(keyboard) {
        snapshotFlow { keyboard.targetLift }.collect { LastKeyboardLift.remember(context, density, it) }
    }
    val sideInsets = navigation.union(WindowInsets.displayCutout).only(WindowInsetsSides.Horizontal)
    val statusBars = WindowInsets.statusBars
    Box(
        modifier = with(wrapContent) { Modifier.fillMaxWidth().content(alignBottom = true) }
            .pointerInput(Unit) { detectTapGestures { currentOnTapOutside?.invoke() } }
            .windowInsetsPadding(sideInsets)
            .offset { IntOffset(0, -keyboard.raisedBy) },
        contentAlignment = Alignment.BottomCenter,
    ) {
        Box(
            Modifier
                .widthIn(max = TraySheetDefaults.MaxWidth)
                .fillMaxWidth()
                .layout { measurable, constraints ->
                    val cap = trayCardMaxHeight(
                        containerHeight = containerHeight,
                        statusBarsTop = statusBars.getTop(this),
                        keyboardLift = keyboard.cappedLift(),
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
            CompositionLocalProvider(LocalTraySheetKeyboard provides keyboard, content = content)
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
