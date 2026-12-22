package com.flipcash.app.messenger.internal.request

import androidx.compose.ui.test.junit4.createComposeRule
import com.flipcash.services.models.chat.ChatId
import com.flipcash.shared.chat.ui.request.PaymentRequestCards
import com.getcode.opencode.model.core.ID
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import kotlin.time.Instant

/**
 * A ticket's Pay: a tip DM's ticket and Pay tray ship to every user (R30, R31, D20), so Pay opens the
 * tray whatever the shell says. NavBarShell has only GroupMoney today, so this pins the wiring that
 * no longer reads it rather than flipping it.
 */
@RunWith(RobolectricTestRunner::class)
class TicketPayWiringTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private val chat = ChatId(ByteArray(32) { 3 })
    private val request: ID = List(16) { 4 }

    private val viewModel = mockk<ChatRequestsViewModel>(relaxed = true) {
        every { held } returns MutableStateFlow(emptyMap())
        every { missing } returns MutableStateFlow(emptySet())
        every { now } returns MutableStateFlow(Instant.fromEpochSeconds(500))
        every { ticketViewers } returns MutableStateFlow(emptyMap())
        every { payers } returns MutableStateFlow(emptyMap())
    }

    @Test
    fun `a ticket's Pay opens the Pay tray without reading the shell`() {
        val paid = mutableListOf<Pair<ChatId, ID>>()
        var cards: PaymentRequestCards? = null
        composeTestRule.setContent {
            cards = rememberPaymentRequestCards(
                viewModel = viewModel,
                chatId = chat,
                onOpen = { _, _ -> },
                onPay = { c, id -> paid += c to id },
            )
        }
        composeTestRule.waitForIdle()

        val onPay = checkNotNull(cards?.onPay) { "a DM ticket's Pay must be wired with no Group Money shell" }
        onPay(request)

        assertEquals(listOf(chat to request), paid)
    }
}
