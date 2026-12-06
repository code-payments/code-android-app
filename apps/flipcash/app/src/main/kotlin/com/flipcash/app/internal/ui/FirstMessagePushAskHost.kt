package com.flipcash.app.internal.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import com.flipcash.app.core.backup.FirstMessagePushAsk
import com.flipcash.analytics.PushPromptTrigger
import com.flipcash.app.analytics.FlipcashAnalytics
import com.getcode.util.permissions.PermissionResult
import com.getcode.util.permissions.rememberNotificationPermission
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.launch

/**
 * Shows the system notification prompt once the first message the server accepts has raised the ask
 * (spec B3). On Android 13+ it requests whenever the permission isn't granted, whether it was never
 * asked, denied before or denied for good. Below 13, or once granted, there is nothing to request and
 * the decision finishes at once. The ask is marked done only after the permission decision returns,
 * and the live backup gate is re-checked right before the OS request: if the Access Key prompt now
 * wins, the ask is dropped with the flag unset. A denied or dismissed prompt is fine: the
 * notifications card picks up from there.
 */
@Composable
internal fun FirstMessagePushAskHost(ask: FirstMessagePushAsk, analytics: FlipcashAnalytics) {
    val scope = rememberCoroutineScope()
    val currentAsk by rememberUpdatedState(ask)
    val permission = rememberNotificationPermission { result ->
        pushPromptResultEvent(PushPromptTrigger.FIRST_MESSAGE, result)?.let(analytics::track)
        scope.launch { currentAsk.decisionReturned() }
    }
    val currentPermission by rememberUpdatedState(permission)

    LaunchedEffect(ask) {
        ask.pending.filter { it }.collect {
            if (!ask.begin()) return@collect
            if (currentPermission.status == PermissionResult.Granted) {
                // Already granted, or below the runtime permission: no request to make.
                ask.decisionReturned()
            } else {
                currentPermission.launch()
            }
        }
    }
}
