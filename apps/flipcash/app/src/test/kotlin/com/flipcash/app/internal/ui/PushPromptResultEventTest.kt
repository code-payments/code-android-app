package com.flipcash.app.internal.ui

import com.flipcash.analytics.AnalyticsEvent
import com.flipcash.analytics.PropertyValue
import com.flipcash.analytics.PushPromptTrigger
import com.getcode.util.permissions.PermissionResult
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class PushPromptResultEventTest {

    private fun event(trigger: String, granted: Boolean) = AnalyticsEvent(
        "Push: Prompt Result",
        mapOf("Trigger" to PropertyValue.Text(trigger), "Granted" to PropertyValue.Flag(granted)),
    )

    @Test
    fun `a granted answer to the first message ask is sent as granted`() {
        assertEquals(
            event("first_message", true),
            pushPromptResultEvent(PushPromptTrigger.FIRST_MESSAGE, PermissionResult.Granted),
        )
    }

    @Test
    fun `a denied or permanently denied answer to a transaction ask is sent as not granted`() {
        assertEquals(event("transaction", false), pushPromptResultEvent(PushPromptTrigger.TRANSACTION, PermissionResult.Denied))
        assertEquals(event("transaction", false), pushPromptResultEvent(PushPromptTrigger.TRANSACTION, PermissionResult.PermanentlyDenied))
    }

    @Test
    fun `nothing is sent while the permission has not been answered`() {
        assertNull(pushPromptResultEvent(PushPromptTrigger.TRANSACTION, PermissionResult.NotRequested))
    }
}
