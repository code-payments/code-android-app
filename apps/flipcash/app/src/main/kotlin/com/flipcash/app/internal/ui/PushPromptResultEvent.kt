package com.flipcash.app.internal.ui

import com.flipcash.analytics.AnalyticsEvent
import com.flipcash.analytics.PushPromptTrigger
import com.flipcash.analytics.events.PushEvents
import com.getcode.util.permissions.PermissionResult

/**
 * The "Push: Prompt Result" event for an answer to the system notification dialog, or null while the
 * permission has not been answered (a launch that never reached the dialog reports NotRequested).
 */
internal fun pushPromptResultEvent(trigger: PushPromptTrigger, result: PermissionResult): AnalyticsEvent? =
    when (result) {
        PermissionResult.Granted -> PushEvents.promptResult(trigger, granted = true)
        PermissionResult.Denied, PermissionResult.PermanentlyDenied ->
            PushEvents.promptResult(trigger, granted = false)
        PermissionResult.NotRequested -> null
    }
