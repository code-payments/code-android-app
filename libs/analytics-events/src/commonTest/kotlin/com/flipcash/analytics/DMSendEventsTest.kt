package com.flipcash.analytics

import com.flipcash.analytics.events.DMSendEvents
import kotlin.test.Test
import kotlin.test.assertEquals

class DMSendEventsTest {

    private val amount = Amount(fiat = 2.0, currency = "USD", usdc = 2.0, quarks = 200, exchangeRate = 1.0, mint = "mint")

    @Test
    fun sentCarriesRecipientChatSendBackAndOutcome() {
        assertEquals(
            AnalyticsEvent(
                "DM Send: Sent",
                mapOf(
                    "Recipient ID" to PropertyValue.Text("01ff"),
                    "Chat ID" to PropertyValue.Text("0c0d"),
                    "Send Back" to PropertyValue.Flag(false),
                    "State" to PropertyValue.Text("Success"),
                    "Fiat" to PropertyValue.Number(2.0),
                    "Currency" to PropertyValue.Text("USD"),
                    "USDC" to PropertyValue.Number(2.0),
                    "Quarks" to PropertyValue.Number(200.0),
                    "Exchange Rate" to PropertyValue.Number(1.0),
                    "Mint" to PropertyValue.Text("mint"),
                ),
            ),
            DMSendEvents.sent("01ff", "0c0d", false, State.SUCCESS, amount, null),
        )
    }

    @Test
    fun sentBackFailureCarriesTheError() {
        assertEquals(
            AnalyticsEvent(
                "DM Send: Sent",
                mapOf(
                    "Recipient ID" to PropertyValue.Text("01ff"),
                    "Chat ID" to PropertyValue.Text("0c0d"),
                    "Send Back" to PropertyValue.Flag(true),
                    "State" to PropertyValue.Text("Failure"),
                    "Error" to PropertyValue.Text("Denied"),
                ),
            ),
            DMSendEvents.sent("01ff", "0c0d", true, State.FAILURE, null, "Denied"),
        )
    }
}
