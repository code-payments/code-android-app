package com.flipcash.analytics

import com.flipcash.analytics.events.AccessKeyEvents
import com.flipcash.analytics.events.PushEvents
import kotlin.test.Test
import kotlin.test.assertEquals

class AccessKeyPushEventsTest {

    @Test
    fun promptShownCarriesNoProperties() {
        assertEquals(AnalyticsEvent("Access Key: Prompt Shown", emptyMap()), AccessKeyEvents.promptShown())
    }

    @Test
    fun backedUpCarriesEveryMethodByItsWireString() {
        assertEquals(
            listOf("photos", "screenshot", "screenshot_confirmed", "settings", "login"),
            AccessKeyBackupHow.entries.map {
                val event = AccessKeyEvents.backedUp(it)
                assertEquals("Access Key: Backed Up", event.name)
                (event.properties.getValue("Method") as PropertyValue.Text).value
            },
        )
    }

    @Test
    fun promptResultCarriesTheTriggerAndTheAnswer() {
        assertEquals(
            AnalyticsEvent(
                "Push: Prompt Result",
                mapOf("Trigger" to PropertyValue.Text("first_message"), "Granted" to PropertyValue.Flag(true)),
            ),
            PushEvents.promptResult(PushPromptTrigger.FIRST_MESSAGE, true),
        )
        assertEquals(
            listOf("first_message", "transaction"),
            PushPromptTrigger.entries.map {
                (PushEvents.promptResult(it, false).properties.getValue("Trigger") as PropertyValue.Text).value
            },
        )
    }

    @Test
    fun barEventsCarryNoProperties() {
        assertEquals(AnalyticsEvent("Push: Bar Tapped", emptyMap()), PushEvents.barTapped())
        assertEquals(AnalyticsEvent("Push: Bar Dismissed", emptyMap()), PushEvents.barDismissed())
    }
}
