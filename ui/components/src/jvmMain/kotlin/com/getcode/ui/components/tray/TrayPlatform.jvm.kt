package com.getcode.ui.components.tray

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import com.getcode.ui.components.SwipeCommit
import com.getcode.ui.components.SwipeRetry
import com.getcode.ui.components.button.FlipcashButton
import kotlinx.coroutines.flow.Flow

@Composable
internal actual fun TrayBackHandler(enabled: Boolean, onBack: suspend (progress: Flow<Float>) -> Unit) = Unit

@Composable
internal actual fun rememberTrayReducesMotion(): Boolean = false

@Composable
internal actual fun rememberTrayScreenReaderOn(): Boolean = false

@Composable
internal actual fun TrayDismissLockEffect(locked: Boolean) = Unit

@Composable
internal actual fun rememberTraySheetCycle(): (suspend (swap: () -> Unit) -> Unit)? = null

@Composable
internal actual fun rememberTrayKeyboard(): TrayKeyboard = TrayKeyboard.None

@Composable
internal actual fun rememberTrayAnnouncer(): (String) -> Unit = {}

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
    // as the commit starts (see onClick), and the end as the composition that sees it applies.
    SideEffect { currentOnHoldsTrayChanged(commit.holdsTray) }

    val label = if (commit.offersRetry && retry != null) retry.title else title
    FlipcashButton(
        text = label,
        modifier = modifier
            .fillMaxWidth()
            .then(if (testTag != null) Modifier.testTag(testTag) else Modifier),
        enabled = enabled,
        isLoading = commit.phase == SwipeCommit.Phase.Loading,
        isSuccess = commit.phase == SwipeCommit.Phase.Success,
        onClick = {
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
    )
}
