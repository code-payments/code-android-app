package com.getcode.navigation.scenes

import androidx.activity.compose.PredictiveBackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.shape.ZeroCornerSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.dialog
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.lerp
import com.composeunstyled.BottomSheetState
import com.composeunstyled.Sheet
import com.composeunstyled.SheetDetent
import com.composeunstyled.UnstyledBottomSheet
import com.composeunstyled.rememberBottomSheetState
import com.getcode.theme.CodeTheme
import com.getcode.theme.PredictiveBackEasing
import com.getcode.theme.SystemBarIcons
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlin.coroutines.cancellation.CancellationException

/**
 * State of an [InWindowBottomSheet]. Create with [rememberInWindowSheetState].
 *
 * [isLocked] is read live: while it is true the sheet can't be closed by a drag, the scrim, back
 * or [dismiss]. [hide] ignores it, so a flow that locks the sheet for the length of a send can
 * still take it down once the send is done.
 */
@Stable
class InWindowSheetState internal constructor(
    internal val isLocked: () -> Boolean,
    private val scope: CoroutineScope,
) {
    internal lateinit var sheet: BottomSheetState

    internal val wrapContent = WrapContentDetent()

    private var hidesRunning by mutableIntStateOf(0)
    private var hiddenByCaller by mutableStateOf(false)
    private var dismissing by mutableStateOf(false)
    private var cyclesRunning by mutableIntStateOf(0)

    /** True while a [hide] runs or once one has closed the sheet: no dismiss request follows. */
    internal val hidingByCaller: Boolean get() = hidesRunning > 0 || hiddenByCaller

    /** True while [cycle] takes the sheet down and back up: its stop at hidden is no dismissal. */
    internal val isCycling: Boolean get() = cyclesRunning > 0

    /**
     * True while [hide] or [dismiss] slides the sheet down, or [cycle] takes it down and back up.
     * The close is committed: nothing reaches the sheet until it settles, so a catch or a second
     * tap can't cut it short.
     */
    internal val isClosing: Boolean get() = hidesRunning > 0 || dismissing || cyclesRunning > 0

    /**
     * Slides the sheet down as a dismiss does, runs [swap] once it is hidden, and slides it up to
     * its content's height as an open does; returns when it has settled. Like [hide] it ignores the
     * lock, and it never calls `onDismissRequest`.
     */
    internal suspend fun cycle(swap: () -> Unit) {
        cyclesRunning++
        try {
            sheet.animateTo(SheetDetent.Hidden)
            swap()
            // Let the swapped-in content compose and record its height before the sheet rises to it.
            withFrameNanos { }
            sheet.animateTo(wrapContent.detent)
        } finally {
            cyclesRunning--
        }
    }

    /** Slides the sheet down and returns when it has settled. Does not call `onDismissRequest`. */
    suspend fun hide() {
        hidesRunning++
        try {
            sheet.animateTo(SheetDetent.Hidden)
            hiddenByCaller = true
        } finally {
            hidesRunning--
        }
    }

    /**
     * Closes the sheet as the scrim and back do: slides it down, and `onDismissRequest` follows
     * once, when it settles. Returns false, doing nothing, while locked or already closing, so a
     * second tap adds nothing.
     */
    fun dismiss(): Boolean {
        if (isLocked() || isClosing || sheet.targetDetent == SheetDetent.Hidden) return false
        dismissing = true
        scope.launch {
            try {
                sheet.animateTo(SheetDetent.Hidden)
            } finally {
                dismissing = false
            }
        }
        return true
    }
}

@Composable
fun rememberInWindowSheetState(isLocked: () -> Boolean = { false }): InWindowSheetState {
    val locked = rememberUpdatedState(isLocked)
    val scope = rememberCoroutineScope()
    val state = remember { InWindowSheetState({ locked.value() }, scope) }
    state.sheet = rememberBottomSheetState(
        initialDetent = SheetDetent.Hidden,
        detents = listOf(SheetDetent.Hidden, state.wrapContent.detent),
        confirmDetentChange = { detent ->
            detent != SheetDetent.Hidden || state.hidingByCaller || state.isCycling || !state.isLocked()
        },
    )
    return state
}

/**
 * A bottom sheet drawn inside the composition that hosts it, not in a window of its own.
 *
 * Material's `ModalBottomSheet` is a separate window, so anything the Activity window draws, such
 * as a bottom bar, is covered by it. This one is an ordinary layer of the host's content: fill
 * the route with it (it takes the whole parent), and what the route's entry decorator draws after
 * the content, the bar included, lands above it.
 *
 * Opens to its content height, capped at the same fraction the navigation sheets use. A drag
 * down past the threshold, a tap on the scrim ([dismissOnScrimTap]), back or
 * [InWindowSheetState.dismiss] closes it, and [onDismissRequest] runs once when it has settled;
 * none of them does anything while the state is locked. While it is up it is a dialog to
 * TalkBack, and nothing beneath it takes touches or TalkBack's focus.
 */
@Composable
fun InWindowBottomSheet(
    state: InWindowSheetState,
    onDismissRequest: () -> Unit,
    modifier: Modifier = Modifier,
    containerColor: Color = CodeTheme.colors.backgroundMain,
    dismissOnScrimTap: Boolean = true,
    gesturesEnabled: Boolean = true,
    content: @Composable () -> Unit,
) {
    InWindowSheet(
        state = state,
        onDismissRequest = onDismissRequest,
        modifier = modifier,
        dismissOnScrimTap = dismissOnScrimTap,
        gesturesEnabled = gesturesEnabled,
        sheetModifier = Modifier
            .clip(MaterialTheme.shapes.extraLarge.copy(bottomStart = ZeroCornerSize, bottomEnd = ZeroCornerSize))
            .background(containerColor),
    ) { _ ->
        Box(with(state.wrapContent) { Modifier.fillMaxWidth().content() }) {
            content()
        }
    }
}

/**
 * [InWindowBottomSheet] for a tray: [content] is the card (`ui/components`'s `Tray` or `TrayStack`),
 * floating on a sheet with no surface of its own, as a route marked
 * [com.getcode.navigation.TraySheet] draws (see [TraySheetLayer]). A tap beside the card closes it
 * as the scrim does. Pass [InWindowSheetState.dismiss] as the card's `onClose`, so the X closes it
 * the one way every other close does.
 *
 * [showScrim] false draws no scrim and leaves the screen around the card live to touches and
 * TalkBack, for a tray that asks something while the screen behind it stays in use; a tap there
 * then reaches the screen rather than closing the tray.
 */
@Composable
fun InWindowTraySheet(
    state: InWindowSheetState,
    onDismissRequest: () -> Unit,
    modifier: Modifier = Modifier,
    dismissOnScrimTap: Boolean = true,
    gesturesEnabled: Boolean = true,
    showScrim: Boolean = true,
    content: @Composable () -> Unit,
) {
    var dismissLocked by remember { mutableStateOf(false) }
    val setDismissLocked = remember { { locked: Boolean -> dismissLocked = locked } }
    val cycle: suspend (() -> Unit) -> Unit = remember(state) { { swap -> state.cycle(swap) } }
    val allowScrimTap = dismissOnScrimTap && !dismissLocked
    val allowGestures = gesturesEnabled && !dismissLocked
    InWindowSheet(
        state = state,
        onDismissRequest = onDismissRequest,
        modifier = modifier,
        dismissOnScrimTap = allowScrimTap,
        gesturesEnabled = allowGestures,
        sheetModifier = Modifier,
        showScrim = showScrim,
    ) { requestClose ->
        TraySheetLayer(
            wrapContent = state.wrapContent,
            onTapOutside = if (allowScrimTap) requestClose else null,
            onDismiss = if (dismissLocked) null else state::dismiss,
        ) {
            CompositionLocalProvider(
                LocalTraySheetDismissLock provides setDismissLocked,
                LocalTraySheetCycle provides cycle,
            ) {
                content()
            }
        }
    }
}

@Composable
private fun InWindowSheet(
    state: InWindowSheetState,
    onDismissRequest: () -> Unit,
    modifier: Modifier,
    dismissOnScrimTap: Boolean,
    gesturesEnabled: Boolean,
    sheetModifier: Modifier,
    showScrim: Boolean = true,
    content: @Composable (requestClose: () -> Unit) -> Unit,
) {
    val sheet = state.sheet
    val currentOnDismiss by rememberUpdatedState(onDismissRequest)

    LaunchedEffect(sheet) { sheet.animateTo(state.wrapContent.detent) }
    state.wrapContent.Track(sheet)

    // [UnstyledBottomSheet] has no dismissal callback: watch for it settling Hidden after it was
    // shown, the way the navigation sheets do, and ignore a close the caller asked for itself.
    // Every other close only slides the sheet down, so this is the one place the request is made.
    // A cycle's stop at hidden, between one queued tray and the next, is no close.
    LaunchedEffect(sheet) {
        snapshotFlow { sheet.targetDetent }.first { it != SheetDetent.Hidden }
        snapshotFlow { sheet.isIdle && sheet.currentDetent == SheetDetent.Hidden && !state.isCycling }
            .first { it }
        if (!state.hidingByCaller) currentOnDismiss()
    }

    // The sheet, or a tray's card, runs under the navigation bar: its icons take the sheet's appearance.
    SystemBarIcons(lightStatusBarIcons = null, lightNavigationBarIcons = CodeTheme.colors.isDark)

    val requestClose: () -> Unit = { state.dismiss() }
    val backProgress = remember { Animatable(0f) }
    val scope = rememberCoroutineScope()
    val springBack = MaterialTheme.motionScheme.defaultSpatialSpec<Float>()
    // A sheet shown again starts whole, after a committed gesture left it drawn in.
    LaunchedEffect(sheet) {
        snapshotFlow { sheet.targetDetent }.collect { if (it != SheetDetent.Hidden) backProgress.snapTo(0f) }
    }
    // Always taken, locked or not: back mid-send must not fall through and pop the route. A tray's
    // own step back registers later, inside the content, so it takes back first while it has a step.
    PredictiveBackHandler(enabled = true) { events ->
        // A locked sheet or one already closing won't close on this, so the gesture shows nothing.
        val follows = !state.isLocked() && !state.isClosing
        try {
            events.collect { event ->
                if (follows) backProgress.snapTo(PredictiveBackEasing.transform(event.progress))
            }
        } catch (e: CancellationException) {
            scope.launch { backProgress.animateTo(0f, springBack) }
            throw e
        }
        // Committed: the sheet slides away from where the gesture left it, still drawn in.
        if (!state.dismiss()) scope.launch { backProgress.animateTo(0f, springBack) }
    }

    val scrimColor = CodeTheme.colors.scrim
    // With a scrim, a dialog: TalkBack leaves out every node this covers, so only the sheet is
    // reachable. Without one the screen behind stays in use, so it stays reachable too.
    Box(
        modifier = modifier
            .fillMaxSize()
            .then(if (showScrim) Modifier.semantics { dialog() } else Modifier),
    ) {
        if (showScrim) Box(
            modifier = Modifier
                .fillMaxSize()
                .drawBehind {
                    val progress = sheet.progress(SheetDetent.Hidden, state.wrapContent.detent).coerceIn(0f, 1f)
                    drawRect(scrimColor.copy(alpha = scrimColor.alpha * progress))
                }
                .modalScrim(onTap = if (dismissOnScrimTap) {
                    { state.dismiss() }
                } else null),
        )
        UnstyledBottomSheet(
            state = sheet,
            modifier = Modifier.fillMaxSize(),
            enabled = gesturesEnabled && !state.isLocked(),
        ) {
            Sheet(
                modifier = Modifier
                    .fillMaxWidth()
                    .hiddenUntilPlaced(sheet)
                    .predictiveBack { backProgress.value }
                    .then(sheetModifier),
            ) {
                content(requestClose)
            }
        }
        // A close in flight is committed. The sheet settles wherever a touch lets go of it, drag
        // or not, so while it slides down nothing reaches it.
        if (state.isClosing) Box(Modifier.fillMaxSize().modalScrim(onTap = null))
    }
}

/**
 * The sheet drawn in as a back gesture runs, M3's predictive back for a bottom sheet: it narrows by
 * up to 48dp and shortens by up to 24dp about its bottom edge, so it reads as leaving downward.
 */
internal fun Modifier.predictiveBack(progress: () -> Float): Modifier = graphicsLayer {
    val p = progress()
    if (p > 0f && size.width > 0f && size.height > 0f) {
        scaleX = 1f - lerp(0f, minOf(48.dp.toPx(), size.width) / size.width, p)
        scaleY = 1f - lerp(0f, minOf(24.dp.toPx(), size.height) / size.height, p)
        transformOrigin = TransformOrigin(0.5f, 1f)
    }
}

/**
 * Draws nothing until [sheet] has a position. Before its first layout reports the container's
 * height, the library pins the sheet to the top of the screen at full height, which would put a
 * bottom-aligned tray card at its resting place for a frame before it slides up from below.
 * Nothing of a sheet shows at offset 0 anyway, closed or opening.
 */
internal fun Modifier.hiddenUntilPlaced(sheet: BottomSheetState): Modifier =
    graphicsLayer { alpha = if (sheet.offset > 0f) 1f else 0f }

/**
 * A scrim that takes every touch, so nothing beneath it is reachable, and calls [onTap] for a tap.
 * It has no semantics, so it is never a TalkBack stop.
 */
internal fun Modifier.modalScrim(onTap: (() -> Unit)?): Modifier =
    // Keyed on presence only: a fresh lambda each pass would restart the gesture.
    pointerInput(onTap != null) { detectTapGestures { onTap?.invoke() } }
