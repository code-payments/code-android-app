package com.getcode.ui.components.tray

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.ui.Modifier
import com.getcode.ui.components.SwipeRetry
import kotlinx.coroutines.flow.Flow

/**
 * Takes system back while [enabled]; nothing on desktop. [onBack] gets the gesture's progress, 0 to
 * 1: the flow completes when the back commits (a plain back press sends no progress first) and
 * throws `CancellationException` when the gesture is cancelled.
 */
@Composable
internal expect fun TrayBackHandler(enabled: Boolean, onBack: suspend (progress: Flow<Float>) -> Unit)

/** Whether motion is off (Android's animator duration scale at 0): the tray keeps its fades only. */
@Composable
internal expect fun rememberTrayReducesMotion(): Boolean

/** Whether a screen reader is exploring by touch (TalkBack on); never on desktop. */
@Composable
internal expect fun rememberTrayScreenReaderOn(): Boolean

/**
 * Locks the enclosing tray sheet against drag-down, scrim taps and system back while [locked] is
 * true (e.g., while a swipe action's send is in flight).
 */
@Composable
internal expect fun TrayDismissLockEffect(locked: Boolean)

/**
 * The enclosing tray sheet's cycle, or null when the tray is not in a sheet (desktop, a bare
 * [TrayStack]). It slides the sheet off, runs `swap` while it is hidden, then slides it back up to
 * the new content's height: the same dismiss and present a tray gets on its own. [TrayStack] runs
 * it when a queued tray takes over from the one before.
 */
@Composable
internal expect fun rememberTraySheetCycle(): (suspend (swap: () -> Unit) -> Unit)?

/**
 * The keyboard under the tray's sheet, in pixels of lift: how far the sheet raises the card for it.
 * All zero where nothing lifts the card (desktop, a bare [TrayStack]).
 */
@Stable
internal interface TrayKeyboard {

    /** The lift the keyboard's current show or hide started from; [targetLift] while it rests. */
    val sourceLift: Int

    /** The lift the keyboard is heading to, or rests at. Changes once per show or hide. */
    val targetLift: Int

    /** The lift right now, on every frame of a show or hide: never read it in a measure. */
    val lift: Int

    /** The lift a keyboard that is about to show should reach: what the last one did, or a guess short of it. */
    val expectedLift: Int

    /** The lifts a keyboard about to show may reach: one lift once a real keyboard has shown, a span before. */
    val expectedLiftRange: IntRange get() = expectedLift..expectedLift

    /**
     * Where the card says it wants its lift to be, ahead of a keyboard it has asked for. The sheet
     * lifts the card by the taller of this and [lift], reading it on every frame.
     */
    var anticipatedLift: () -> Int

    /** How far the sheet lifts the card right now: [lift], or [anticipatedLift] if that is taller. */
    val raisedBy: Int get() = maxOf(lift, anticipatedLift())

    /** No keyboard lifts the card. */
    object None : TrayKeyboard {
        override val sourceLift: Int get() = 0
        override val targetLift: Int get() = 0
        override val lift: Int get() = 0
        override val expectedLift: Int get() = 0
        override var anticipatedLift: () -> Int
            get() = { 0 }
            set(_) {}
    }
}

/**
 * The enclosing tray sheet's keyboard, or [TrayKeyboard.None] when the tray is not in a sheet. A
 * card that asks for it takes over keeping its top below the status bar while the keyboard is up.
 */
@Composable
internal expect fun rememberTrayKeyboard(): TrayKeyboard

/** Returns a callback that posts an accessibility announcement; no-op on desktop. */
@Composable
internal expect fun rememberTrayAnnouncer(): (String) -> Unit

/**
 * Platform swipe control for a [TrayAction.Role.Swipe] action: on Android renders `SlideToConfirm`
 * driven by `SwipeCommit`; on desktop renders a primary `FlipcashButton` driven by `SwipeCommit`.
 * [onInFlightChanged] reports the whole send, check and completion included; [onHoldsTrayChanged]
 * reports `SwipeCommit.holdsTray`, which holds a hand-off to a queued tray while the send runs and
 * after it fails, until one succeeds.
 */
@Composable
internal expect fun TraySwipeControl(
    title: String,
    retry: SwipeRetry?,
    enabled: Boolean,
    testTag: String?,
    action: suspend () -> Unit,
    completion: (suspend () -> Unit)?,
    accessibilityLabel: String?,
    onInFlightChanged: (Boolean) -> Unit,
    onHoldsTrayChanged: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
)
