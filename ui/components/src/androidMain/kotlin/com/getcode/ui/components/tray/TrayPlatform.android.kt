package com.getcode.ui.components.tray

import android.view.accessibility.AccessibilityManager
import androidx.activity.compose.BackHandler
import androidx.activity.compose.PredictiveBackHandler
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import com.getcode.navigation.scenes.LocalTraySheetCycle
import com.getcode.navigation.scenes.LocalTraySheetDismissLock
import com.getcode.navigation.scenes.LocalTraySheetKeyboard
import com.getcode.navigation.scenes.TraySheetKeyboard
import com.getcode.ui.components.SlideToConfirm
import com.getcode.ui.components.SwipeCommit
import com.getcode.ui.components.SwipeRetry
import com.getcode.ui.core.rememberAnimationScale
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

@Composable
internal actual fun TrayBackHandler(enabled: Boolean, onBack: suspend (progress: Flow<Float>) -> Unit) {
    PredictiveBackHandler(enabled = enabled) { events -> onBack(events.map { it.progress }) }
}

@Composable
internal actual fun rememberTrayReducesMotion(): Boolean = rememberAnimationScale().value == 0f

@Composable
internal actual fun rememberTrayScreenReaderOn(): Boolean {
    val context = LocalContext.current
    val manager = remember(context) { context.getSystemService(AccessibilityManager::class.java) }
    var on by remember(manager) { mutableStateOf(manager?.isTouchExplorationEnabled == true) }
    DisposableEffect(manager) {
        val listener = AccessibilityManager.TouchExplorationStateChangeListener { on = it }
        manager?.addTouchExplorationStateChangeListener(listener)
        onDispose { manager?.removeTouchExplorationStateChangeListener(listener) }
    }
    return on
}

@Composable
internal actual fun TrayDismissLockEffect(locked: Boolean) {
    val lock = LocalTraySheetDismissLock.current
    DisposableEffect(lock, locked) {
        lock?.invoke(locked)
        onDispose { lock?.invoke(false) }
    }
    BackHandler(enabled = locked) { /* Block system back while a swipe send is in flight. */ }
}

@Composable
internal actual fun rememberTraySheetCycle(): (suspend (swap: () -> Unit) -> Unit)? =
    LocalTraySheetCycle.current

@Composable
internal actual fun rememberTrayKeyboard(): TrayKeyboard {
    val sheet = LocalTraySheetKeyboard.current ?: return TrayKeyboard.None
    // The card caps its own page by the keyboard and draws no taller than the lifted sheet allows,
    // so the sheet measures it as if the keyboard were away.
    DisposableEffect(sheet) {
        sheet.fitsItself = true
        onDispose { sheet.fitsItself = false }
    }
    return remember(sheet) { SheetTrayKeyboard(sheet) }
}

private class SheetTrayKeyboard(private val sheet: TraySheetKeyboard) : TrayKeyboard {
    override val sourceLift: Int get() = sheet.sourceLift
    override val targetLift: Int get() = sheet.targetLift
    override val lift: Int get() = sheet.lift
    override val expectedLift: Int get() = sheet.expectedLift
    override val expectedLiftRange: IntRange get() = sheet.expectedLiftRange
    override var anticipatedLift: () -> Int
        get() = sheet.anticipatedLift
        set(value) {
            sheet.anticipatedLift = value
        }
}

@Composable
internal actual fun rememberTrayAnnouncer(): (String) -> Unit {
    val view = LocalView.current
    return remember(view) {
        { message ->
            @Suppress("DEPRECATION")
            view.announceForAccessibility(message)
        }
    }
}

@Composable
internal actual fun TraySwipeControl(
    title: String,
    retry: SwipeRetry?,
    enabled: Boolean,
    testTag: String?,
    action: suspend () -> Unit,
    completion: (suspend () -> Unit)?,
    accessibilityLabel: String?,
    onInFlightChanged: (Boolean) -> Unit,
    onHoldsTrayChanged: (Boolean) -> Unit,
    modifier: Modifier,
) {
    val commit = remember { SwipeCommit() }
    val scope = rememberCoroutineScope()
    val announcer = rememberTrayAnnouncer()
    val currentAction by rememberUpdatedState(action)
    val currentCompletion by rememberUpdatedState(completion)
    val currentOnInFlightChanged by rememberUpdatedState(onInFlightChanged)
    val currentOnHoldsTrayChanged by rememberUpdatedState(onHoldsTrayChanged)

    DisposableEffect(commit) {
        onDispose {
            commit.cancel()
            currentOnInFlightChanged(false)
            currentOnHoldsTrayChanged(false)
        }
    }

    LaunchedEffect(commit.isInFlight) {
        currentOnInFlightChanged(commit.isInFlight)
    }

    // TrayStack holds a queue advance on this, so it can't lag a frame behind: the start is reported
    // as the commit starts (see onConfirm), and the end as the composition that sees it applies.
    SideEffect { currentOnHoldsTrayChanged(commit.holdsTray) }

    LaunchedEffect(commit.failures) {
        if (commit.failures > 0 && commit.offersRetry && retry != null) {
            announcer(retry.announcement)
        }
    }

    val label = if (commit.offersRetry && retry != null) retry.title else title
    SlideToConfirm(
        onConfirm = {
            // Report the send as holding the tray before it starts: the action can run, and a
            // queue advance land, before start() returns. start() only starts from Normal.
            if (commit.phase == SwipeCommit.Phase.Normal) currentOnHoldsTrayChanged(true)
            commit.start(
                scope = scope,
                retries = retry != null,
                action = { currentAction() },
                completion = currentCompletion?.let { comp -> { comp() } },
            )
            // Reported now, not from the effect a frame later: a queue that moves on before then
            // would start the hand-off under the send.
            currentOnHoldsTrayChanged(commit.holdsTray)
        },
        modifier = modifier.then(if (testTag != null) Modifier.testTag(testTag) else Modifier),
        enabled = enabled,
        isLoading = commit.phase == SwipeCommit.Phase.Loading,
        isSuccess = commit.phase == SwipeCommit.Phase.Success,
        isFailure = commit.phase == SwipeCommit.Phase.Failure,
        isWashed = commit.isWashed,
        failureTrigger = if (retry != null) commit.failures else 0,
        label = label,
        accessibilityLabel = accessibilityLabel.takeUnless { commit.offersRetry && retry != null },
        seat = TrayMotion.Seat,
    )
}
