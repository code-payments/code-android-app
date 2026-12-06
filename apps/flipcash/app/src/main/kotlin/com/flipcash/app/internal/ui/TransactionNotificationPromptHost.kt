package com.flipcash.app.internal.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.res.stringResource
import com.flipcash.app.tokens.TransactionNotificationPrompt
import com.flipcash.core.R
import com.getcode.manager.BottomBarAction
import com.getcode.manager.BottomBarManager
import com.flipcash.analytics.PushPromptTrigger
import com.flipcash.app.analytics.FlipcashAnalytics
import com.getcode.util.permissions.PermissionResult
import com.getcode.util.permissions.rememberNotificationPermission
import kotlinx.coroutines.flow.filterNotNull

/**
 * Asks, once ever, whether the user wants notifications for transactions that complete while they
 * are away. Hosted at the app level because the system permission dialog needs an activity-bound
 * launcher that outlives the flow that requested it.
 */
@Composable
internal fun TransactionNotificationPromptHost(prompt: TransactionNotificationPrompt, analytics: FlipcashAnalytics) {
    val permission = rememberNotificationPermission { result ->
        pushPromptResultEvent(PushPromptTrigger.TRANSACTION, result)?.let(analytics::track)
    }
    val currentPermission by rememberUpdatedState(permission)
    val title = stringResource(R.string.title_getNotified)
    val message = stringResource(R.string.description_getNotified)
    val notNow = stringResource(R.string.action_notNow)
    val turnOn = stringResource(R.string.action_turnOnNotifications)

    LaunchedEffect(prompt) {
        prompt.pending.filterNotNull().collect {
            // Consumed before the gate check so a held-back ask is dropped, not queued (spec B2, B5).
            val origin = prompt.consume() ?: return@collect
            if (!prompt.allowsAsk(origin)) return@collect
            // Auto-granted OS versions report Granted, so this never shows there.
            if (prompt.hasBeenShown() || currentPermission.status != PermissionResult.NotRequested) {
                return@collect
            }
            prompt.markShown()
            BottomBarManager.showMessage(
                title = title,
                message = message,
                actions = listOf(
                    BottomBarAction(text = turnOn) {
                        // The explainer may have waited behind the Access Key prompt: re-check the live
                        // gate so a closed one drops the ask, and the tap only dismisses the explainer
                        // (spec B5).
                        if (prompt.allowsAsk(origin)) currentPermission.launch()
                    },
                    BottomBarAction(
                        text = notNow,
                        style = BottomBarManager.BottomBarButtonStyle.Text,
                    ),
                ),
            )
        }
    }
}
