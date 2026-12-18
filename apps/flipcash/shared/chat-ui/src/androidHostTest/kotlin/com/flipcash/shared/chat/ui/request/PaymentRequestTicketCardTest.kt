package com.flipcash.shared.chat.ui.request

import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import com.flipcash.app.theme.FlipcashTheme
import com.getcode.opencode.compose.ExchangeStub
import com.getcode.opencode.compose.LocalExchange
import com.getcode.theme.CodeTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The ticket card reads as one button to a screen reader, with Pay as a named action and the
 * Pay button findable by its tag, as iOS `PaymentRequestTicketView` does. The render tests write
 * PNGs to `build/screenshots/` for comparison with the iOS card and the design (Android node 16439:19240);
 * they assert nothing.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "en-w402dp-h900dp-xhdpi")
class PaymentRequestTicketCardTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private val payable = PaymentRequestTicket(
        audience = PaymentRequestTicket.Audience.Group,
        headline = PaymentRequestTicket.Headline.Amount("$46.60 each"),
        title = "Lift tickets",
        from = "From Sam · anyone in the group",
        status = PaymentRequestTicket.Status.Group(paidCount = 0, paidPayers = emptyList()),
        action = PaymentRequestTicket.Action.Pay("Pay $46.60"),
    )

    private fun show(dark: Boolean = true, content: @Composable () -> Unit) {
        composeRule.setContent {
            FlipcashTheme(darkTheme = dark) {
                CompositionLocalProvider(LocalExchange provides ExchangeStub()) {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(CodeTheme.colors.backgroundMain)
                            .verticalScroll(rememberScrollState())
                            .padding(20.dp),
                        verticalArrangement = Arrangement.spacedBy(20.dp),
                    ) { content() }
                }
            }
        }
    }

    @Test
    fun `the ticket is one button that speaks its lines and offers Pay`() {
        var paid = 0
        show { PaymentRequestTicketCard(payable, Modifier.width(300.dp), onPay = { paid++ }) }

        val ticket = composeRule.onNodeWithTag(PAYMENT_REQUEST_TICKET_TAG).fetchSemanticsNode().config
        assertEquals(
            listOf("Request, $46.60 each, Lift tickets, From Sam · anyone in the group, Nobody's paid yet, Pay $46.60"),
            ticket.getOrNull(SemanticsProperties.ContentDescription),
        )
        assertEquals(Role.Button, ticket.getOrNull(SemanticsProperties.Role))
        val pay = ticket.getOrNull(SemanticsActions.CustomActions).orEmpty().single()
        assertEquals("Pay $46.60", pay.label)
        assertTrue(pay.action())
        assertEquals(1, paid)

        val payButton = composeRule.onNodeWithTag(PAYMENT_REQUEST_TICKET_PAY_TAG, useUnmergedTree = true)
        assertEquals(Role.Button, payButton.fetchSemanticsNode().config.getOrNull(SemanticsProperties.Role))
        payButton.performClick()
        assertEquals(2, paid)
    }

    @Test
    fun `a ticket with nothing to pay has no Pay action`() {
        val paidTicket = payable.copy(action = PaymentRequestTicket.Action.Paid("$46.60", paidOn = null))
        show { PaymentRequestTicketCard(paidTicket, Modifier.width(300.dp), onPay = {}) }

        val ticket = composeRule.onNodeWithTag(PAYMENT_REQUEST_TICKET_TAG).fetchSemanticsNode().config
        assertNull(ticket.getOrNull(SemanticsActions.CustomActions))
        val spoken = ticket.getOrNull(SemanticsProperties.ContentDescription).orEmpty().single()
        assertTrue(spoken.endsWith("You paid $46.60"), spoken)
    }

    @Test
    fun `a sealed title is drawn redacted and never spoken`() {
        val sealed = payable.copy(title = null)
        show {
            PaymentRequestTicketCard(sealed, Modifier.width(300.dp), sealedTitle = "Sealed placeholder", onPay = {})
        }
        val spoken = composeRule.onNodeWithTag(PAYMENT_REQUEST_TICKET_TAG).fetchSemanticsNode().config
            .getOrNull(SemanticsProperties.ContentDescription).orEmpty().single()
        assertFalse("Sealed placeholder" in spoken, spoken)
    }

    @Test
    fun rendersTickets() = render(dark = true, fileName = "payment_request_ticket.png")

    @Test
    fun rendersTicketsLight() = render(dark = false, fileName = "payment_request_ticket_light.png")

    private fun render(dark: Boolean, fileName: String) {
        composeRule.mainClock.autoAdvance = false
        show(dark) {
            val width = Modifier.width(300.dp)
            PaymentRequestTicketCard(payable, width, onPay = {})
            PaymentRequestTicketCard(
                payable.copy(
                    title = null,
                    status = PaymentRequestTicket.Status.Group(paidCount = 2, paidPayers = listOf(List(16) { 2 }, List(16) { 3 })),
                    action = PaymentRequestTicket.Action.Paid("$46.60", paidOn = null),
                ),
                width,
            )
            PaymentRequestTicketCard(
                payable.copy(
                    from = "From you · anyone in the group",
                    status = PaymentRequestTicket.Status.Group(paidCount = 1, paidPayers = listOf(List(16) { 2 })),
                    action = PaymentRequestTicket.Action.Collected("$46.60"),
                ),
                width,
            )
            PaymentRequestTicketCard(
                payable.copy(
                    audience = PaymentRequestTicket.Audience.Dm,
                    headline = PaymentRequestTicket.Headline.Closed,
                    title = null,
                    from = "From Sam",
                    status = PaymentRequestTicket.Status.Dm(isPaid = false),
                    action = PaymentRequestTicket.Action.None,
                ),
                width,
            )
        }
        repeat(10) { composeRule.mainClock.advanceTimeByFrame() }

        val root: View = composeRule.activity.findViewById(android.R.id.content)
        val bitmap = Bitmap.createBitmap(root.width, root.height, Bitmap.Config.ARGB_8888)
        root.draw(Canvas(bitmap))
        val outDir = File("build/screenshots").apply { mkdirs() }
        val file = File(outDir, fileName)
        file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        println("SCREENSHOT_WRITTEN: ${file.absolutePath} (${bitmap.width}x${bitmap.height})")
    }
}
