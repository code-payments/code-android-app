package com.flipcash.analytics

import com.flipcash.analytics.events.GroupSendEvents
import kotlin.test.Test
import kotlin.test.assertEquals

class GroupSendEventsTest {

    private val amount = Amount(fiat = 6.0, currency = "USD", usdc = 6.0, quarks = 600, exchangeRate = 1.0, mint = "mint")

    @Test
    fun sentCarriesCountChatAndOutcome() {
        assertEquals(
            AnalyticsEvent(
                "Group Send: Sent",
                mapOf(
                    "Recipient Count" to PropertyValue.Number(3.0),
                    "Group Send ID" to PropertyValue.Text("beef"),
                    "Chat ID" to PropertyValue.Text("0a0b"),
                    "Chat" to PropertyValue.Text("Private Group"),
                    "State" to PropertyValue.Text("Success"),
                    "Fiat" to PropertyValue.Number(6.0),
                    "Currency" to PropertyValue.Text("USD"),
                    "USDC" to PropertyValue.Number(6.0),
                    "Quarks" to PropertyValue.Number(600.0),
                    "Exchange Rate" to PropertyValue.Number(1.0),
                    "Mint" to PropertyValue.Text("mint"),
                ),
            ),
            GroupSendEvents.sent(3, "beef", "0a0b", ChatKind.PRIVATE_GROUP, State.SUCCESS, amount, null),
        )
    }

    @Test
    fun sentFailureLeavesOutTheMissingSendId() {
        assertEquals(
            AnalyticsEvent(
                "Group Send: Sent",
                mapOf(
                    "Recipient Count" to PropertyValue.Number(2.0),
                    "Chat ID" to PropertyValue.Text("0a0b"),
                    "Chat" to PropertyValue.Text("Community"),
                    "State" to PropertyValue.Text("Failure"),
                    "Error" to PropertyValue.Text("Network"),
                ),
            ),
            GroupSendEvents.sent(2, null, "0a0b", ChatKind.COMMUNITY, State.FAILURE, null, "Network"),
        )
    }

    @Test
    fun recipientPaidCarriesRecipientSendChatAndAmount() {
        assertEquals(
            AnalyticsEvent(
                "Group Send: Recipient Paid",
                mapOf(
                    "Recipient ID" to PropertyValue.Text("01ff"),
                    "Group Send ID" to PropertyValue.Text("beef"),
                    "Chat ID" to PropertyValue.Text("0a0b"),
                    "Fiat" to PropertyValue.Number(6.0),
                    "Currency" to PropertyValue.Text("USD"),
                    "USDC" to PropertyValue.Number(6.0),
                    "Quarks" to PropertyValue.Number(600.0),
                    "Exchange Rate" to PropertyValue.Number(1.0),
                    "Mint" to PropertyValue.Text("mint"),
                ),
            ),
            GroupSendEvents.recipientPaid("01ff", "beef", "0a0b", amount),
        )
    }
}
