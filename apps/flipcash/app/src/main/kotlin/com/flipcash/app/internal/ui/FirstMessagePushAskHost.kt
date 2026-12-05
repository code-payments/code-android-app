package com.flipcash.app.internal.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import com.flipcash.app.core.backup.FirstMessagePushAsk
import com.flipcash.analytics.PushPromptTrigger
import com.flipcash.app.analytics.FlipcashAnalytics
import com.getcode.util.permissions.PermissionResult
import com.getcode.util.permissions.rememberNotificationPermission
import kotlinx.coroutines.flow.filter

/**
 * Shows the system notification prompt once the first message the server accepts has raised the ask
 * (spec B3). The ask is already marked done by then; this only decides whether the OS has anything
 * to ask. Below Android 13 the permission reports granted, so no prompt shows, and a denied or
 * dismissed prompt is fine: the notifications card picks up from there.
 */
@Composable
internal fun FirstMessagePushAskHost(ask: FirstMessagePushAsk, analytics: FlipcashAnalytics) {
    val permission = rememberNotificationPermission { result ->
        pushPromptResultEvent(PushPromptTrigger.FIRST_MESSAGE, result)?.let(analytics::track)
    }
    val currentPermission by rememberUpdatedState(permission)

    LaunchedEffect(ask) {
        ask.pending.filter { it }.collect {
            if (!ask.consume()) return@collect
            if (currentPermission.status == PermissionResult.NotRequested) {
                currentPermission.launch()
            }
        }
    }
}
