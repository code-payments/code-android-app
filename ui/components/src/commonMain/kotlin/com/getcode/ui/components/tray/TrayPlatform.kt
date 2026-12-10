package com.getcode.ui.components.tray

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import com.getcode.ui.components.SwipeRetry

/** Runs [onBack] for system back and predictive back while [enabled]; nothing on desktop. */
@Composable
internal expect fun TrayBackHandler(enabled: Boolean, onBack: () -> Unit)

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
    onInFlightChanged: (Boolean) -> Unit,
    onHoldsTrayChanged: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
)
