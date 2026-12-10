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

@Composable
internal actual fun TrayBackHandler(enabled: Boolean, onBack: () -> Unit) = Unit

@Composable
internal actual fun rememberTrayReducesMotion(): Boolean = false

@Composable
internal actual fun rememberTrayScreenReaderOn(): Boolean = false

@Composable
internal actual fun TrayDismissLockEffect(locked: Boolean) = Unit

@Composable
internal actual fun rememberTraySheetCycle(): (suspend (swap: () -> Unit) -> Unit)? = null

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
    onInFlightChanged: (Boolean) -> Unit,
    onActionRunningChanged: (Boolean) -> Unit,
    modifier: Modifier,
) {
    val commit = remember { SwipeCommit() }
    val scope = rememberCoroutineScope()
    val currentAction by rememberUpdatedState(action)
    val currentCompletion by rememberUpdatedState(completion)
    val currentOnInFlightChanged by rememberUpdatedState(onInFlightChanged)
    val currentOnActionRunningChanged by rememberUpdatedState(onActionRunningChanged)

    DisposableEffect(commit) {
        onDispose {
            commit.cancel()
            currentOnInFlightChanged(false)
            currentOnActionRunningChanged(false)
        }
    }

    LaunchedEffect(commit.isInFlight) {
        currentOnInFlightChanged(commit.isInFlight)
    }

    // TrayStack holds a queue advance on this, so it can't lag a frame behind: the start is reported
    // as the commit starts (see onConfirm), and the end as the composition that sees it applies.
    val actionRunning = commit.phase == SwipeCommit.Phase.Loading
    SideEffect { currentOnActionRunningChanged(actionRunning) }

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
            // Report the action as running before it starts: it can run, and a queue advance land,
            // before start() returns. start() only starts from Normal.
            if (commit.phase == SwipeCommit.Phase.Normal) currentOnActionRunningChanged(true)
            commit.start(
                scope = scope,
                retries = retry != null,
                action = { currentAction() },
                completion = currentCompletion?.let { comp -> { comp() } },
            )
        },
    )
}
