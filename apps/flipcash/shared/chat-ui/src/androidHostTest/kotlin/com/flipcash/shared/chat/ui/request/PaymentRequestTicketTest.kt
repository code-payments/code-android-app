package com.flipcash.shared.chat.ui.request

import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.test.performClick
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.junit4.createComposeRule
import com.flipcash.services.models.UserProfile
import com.flipcash.services.models.chat.ChatId
import com.flipcash.services.models.paymentrequest.CollectionAmount
import com.flipcash.services.models.paymentrequest.PaidShare
import com.flipcash.services.models.paymentrequest.Payer
import com.flipcash.services.models.paymentrequest.PayerSummary
import com.flipcash.services.models.paymentrequest.PaymentCollection
import com.flipcash.services.models.paymentrequest.PaymentRequest
import com.flipcash.services.models.paymentrequest.PaymentRequestStatus
import com.flipcash.services.models.paymentrequest.PaymentRequestText
import com.flipcash.services.models.paymentrequest.Share
import com.flipcash.services.models.paymentrequest.Split
import com.flipcash.shared.chat.PaymentRequests
import com.flipcash.shared.chat.RequestCardState
import com.getcode.opencode.compose.ExchangeStub
import com.getcode.opencode.compose.LocalExchange
import com.getcode.opencode.model.core.ID
import com.getcode.opencode.model.financial.CurrencyCode
import com.getcode.opencode.model.financial.Fiat
import com.getcode.util.format
import com.getcode.theme.DesignSystem
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.test.assertNull
import kotlin.time.Instant

/**
 * What the ticket card says for each viewer and state, as iOS `PaymentRequestTicket` does: the
 * headline, the From line, the paid status and the one action at its foot.
 */
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "en")
class PaymentRequestTicketTest {

    @get:Rule
    val composeRule = createComposeRule()

    private val now = Instant.fromEpochSeconds(1_000)
    private val creator: ID = List(16) { 1 }
    private val viewer: ID = List(16) { 2 }
    private val other: ID = List(16) { 3 }
    private val chat = ChatId(ByteArray(32) { 4 })

    private val collection = PaymentCollection(
        text = PaymentRequestText.Plain("", ""),
        currency = CurrencyCode.USD,
        endsAt = null,
        amount = CollectionAmount.Fixed(Fiat(fiat = 46.6, currencyCode = CurrencyCode.USD)),
    )

    private fun request(
        dm: Boolean = false,
        status: PaymentRequestStatus = PaymentRequestStatus.Open,
        summary: PayerSummary? = null,
    ) = PaymentRequest(
        id = List(16) { 9 },
        creator = creator,
        createdAt = Instant.fromEpochSeconds(0),
        status = status,
        closedAt = if (status == PaymentRequestStatus.Open) null else Instant.fromEpochSeconds(500),
        version = 1,
        kind = if (dm) {
            PaymentRequest.Kind.DmCollection(chat, collection)
        } else {
            PaymentRequest.Kind.GroupCollection(chat, collection)
        },
        payerSummary = summary,
    )

    private fun paid(userId: ID) = Payer(
        userId = userId,
        amountDueQuarks = 0,
        amountPaidQuarks = 46_600_000,
        status = Payer.Status.Paid(PaidShare(Instant.fromEpochSeconds(800), PaidShare.How.Payment)),
    )

    private fun unpaid(userId: ID) = Payer(userId, 0, 0, Payer.Status.Unpaid)

    private fun <T> read(block: @Composable () -> T): T {
        var out: Result<T>? = null
        composeRule.setContent {
            DesignSystem {
                CompositionLocalProvider(LocalExchange provides ExchangeStub()) {
                    out = Result.success(block())
                }
            }
        }
        composeRule.waitForIdle()
        return checkNotNull(out).getOrThrow()
    }

    private fun ticket(
        request: PaymentRequest,
        viewer: ID? = this.viewer,
        title: String? = null,
        paidPayers: List<Payer> = emptyList(),
        viewerPayer: Payer? = unpaid(this.viewer),
    ) = read { request.ticket(viewer, "Sam", title, paidPayers, viewerPayer, now) }

    @Test
    fun `a group payer who hasn't paid sees the amount each, nobody paid, and Pay`() {
        val (ticket, words) = read {
            val t = assertNotNull(request().ticket(viewer, "Sam", "Lift tickets", emptyList(), unpaid(viewer), now))
            t to listOf(t.headline.text(), t.status.text())
        }
        assertEquals(PaymentRequestTicket.Audience.Group, ticket.audience)
        assertEquals("Lift tickets", ticket.title)
        assertEquals("From Sam · anyone in the group", ticket.from)
        assertEquals(listOf("$46.60 each", "Nobody's paid yet"), words)
        assertEquals(PaymentRequestTicket.Action.Pay("Pay $46.60"), ticket.action)
    }

    @Test
    fun `no Pay until the payers read says the viewer hasn't paid`() {
        val ticket = assertNotNull(ticket(request(), viewerPayer = null))
        assertEquals(PaymentRequestTicket.Action.None, ticket.action)
    }

    @Test
    fun `a payer who paid sees what they paid, and the paid faces count`() {
        val summary = PayerSummary(payerCount = 2, paidCount = 2, amountDueQuarks = 0, amountPaidQuarks = 93_200_000)
        val (ticket, status) = read {
            val t = assertNotNull(
                request(summary = summary).ticket(viewer, "Sam", null, listOf(paid(viewer), paid(other)), paid(viewer), now),
            )
            t to t.status.text()
        }
        assertEquals(PaymentRequestTicket.Status.Group(2, listOf(viewer, other)), ticket.status)
        assertEquals("2 paid", status)
        assertEquals(PaymentRequestTicket.Action.Paid("$46.60", paidOn = null), ticket.action)
    }

    @Test
    fun `the requester sees From you and what came in`() {
        val summary = PayerSummary(payerCount = 1, paidCount = 1, amountDueQuarks = 0, amountPaidQuarks = 46_600_000)
        val ticket = assertNotNull(ticket(request(summary = summary), viewer = creator, viewerPayer = null))
        assertEquals("From you · anyone in the group", ticket.from)
        assertEquals(PaymentRequestTicket.Action.Collected("$46.60"), ticket.action)
    }

    @Test
    fun `a closed request reads Closed, and a payer who didn't pay is offered nothing`() {
        val (ticket, headline) = read {
            val t = assertNotNull(
                request(status = PaymentRequestStatus.Closed).ticket(viewer, "Sam", null, emptyList(), unpaid(viewer), now),
            )
            t to t.headline.text()
        }
        assertEquals(PaymentRequestTicket.Headline.Closed, ticket.headline)
        assertEquals("Closed", headline)
        assertEquals(PaymentRequestTicket.Action.None, ticket.action)
    }

    @Test
    fun `a closed request still shows what the viewer paid`() {
        val ticket = assertNotNull(ticket(request(status = PaymentRequestStatus.Closed), viewerPayer = paid(viewer)))
        assertIs<PaymentRequestTicket.Action.Paid>(ticket.action)
    }

    @Test
    fun `a closed group uses the viewer payment date`() {
        val mine = paid(viewer)
        val ticket = assertNotNull(ticket(request(status = PaymentRequestStatus.Closed), viewerPayer = mine))
        assertEquals(Instant.fromEpochSeconds(800).format("MMM d"), assertIs<PaymentRequestTicket.Action.Paid>(ticket.action).paidOn)
    }

    @Test
    fun `a closed DM uses the viewer payment date`() {
        val dm = request(dm = true, status = PaymentRequestStatus.Closed, summary = PayerSummary(1, 1, 0, 46_600_000))
        val action = assertIs<PaymentRequestTicket.Action.Paid>(ticket(dm, viewerPayer = paid(viewer))?.action)
        assertEquals(Instant.fromEpochSeconds(800).format("MMM d"), action.paidOn)
    }

    @Test
    fun `a blank title is no title`() {
        assertNull(assertNotNull(ticket(request(), title = "  ")).title)
    }

    @Test
    fun `a DM payer sees the bare amount, From Sam, and Pay once the summary says unpaid`() {
        val summary = PayerSummary(payerCount = 1, paidCount = 0, amountDueQuarks = 0, amountPaidQuarks = 0)
        val (ticket, words) = read {
            val t = assertNotNull(request(dm = true, summary = summary).ticket(viewer, "Sam", "ignored", emptyList(), null, now))
            t to listOf(t.headline.text(), t.status.text())
        }
        assertEquals(PaymentRequestTicket.Audience.Dm, ticket.audience)
        assertNull(ticket.title)
        assertEquals("From Sam", ticket.from)
        assertEquals(listOf("$46.60", "Not paid yet"), words)
        assertEquals(PaymentRequestTicket.Action.Pay("Pay $46.60"), ticket.action)
    }

    @Test
    fun `a DM payer who paid sees Paid`() {
        val summary = PayerSummary(payerCount = 1, paidCount = 1, amountDueQuarks = 0, amountPaidQuarks = 46_600_000)
        val ticket = assertNotNull(ticket(request(dm = true, summary = summary), viewerPayer = null))
        assertEquals(PaymentRequestTicket.Status.Dm(isPaid = true), ticket.status)
        assertEquals(PaymentRequestTicket.Action.Paid("$46.60", paidOn = null), ticket.action)
    }

    @Test
    fun `a DM requester sees From you and no action`() {
        val ticket = assertNotNull(ticket(request(dm = true), viewer = creator, viewerPayer = null))
        assertEquals("From you", ticket.from)
        assertEquals(PaymentRequestTicket.Action.None, ticket.action)
    }

    @Test
    fun `no viewer, no action`() {
        assertEquals(PaymentRequestTicket.Action.None, assertNotNull(ticket(request(), viewer = null)).action)
    }

    @Test
    fun `a split keeps the old card`() {
        val split = request().copy(
            kind = PaymentRequest.Kind.GroupSplit(
                chat,
                Split(
                    PaymentRequestText.Plain("Dinner", ""),
                    CurrencyCode.USD,
                    Instant.fromEpochSeconds(200_000),
                    listOf(Share(viewer, Fiat(fiat = 10.0, currencyCode = CurrencyCode.USD), null)),
                ),
            ),
        )
        assertNull(ticket(split))
    }

    @Test
    fun `the spoken ticket reads top to bottom and never says of`() {
        val spoken = read {
            assertNotNull(request().ticket(viewer, "Sam", "Lift tickets", emptyList(), unpaid(viewer), now)).spokenText()
        }
        assertEquals("Request, $46.60 each, Lift tickets, From Sam · anyone in the group, Nobody's paid yet, Pay $46.60", spoken)
        assertFalse(" of " in spoken)
    }

    @Test
    fun `the viewer's payer row is unknown until read, then paid or unpaid`() {
        assertNull(viewerPayerOf(null, viewer))
        assertEquals(Payer.Status.Unpaid, viewerPayerOf(PaymentRequests.PaidPayers(1, emptyList()), viewer)?.status)
        assertEquals(paid(viewer), viewerPayerOf(PaymentRequests.PaidPayers(1, listOf(paid(other), paid(viewer))), viewer))
        assertNull(viewerPayerOf(PaymentRequests.PaidPayers(1, emptyList()), null))
    }

    private fun spoken() = composeRule.onNodeWithTag(PAYMENT_REQUEST_TICKET_TAG).fetchSemanticsNode()
        .config[SemanticsProperties.ContentDescription].single()

    @Test
    fun `a loading group byline reserves its height until the requester is known`() {
        val group = request()
        val profile = mutableStateOf<UserProfile?>(null)
        read {
            val current = profile.value
            val cards = PaymentRequestCards(
                chat, viewer, mapOf(group.id to group), emptySet(), now, {}, {}, collections = true,
                requesterName = { current?.displayName?.takeIf(String::isNotBlank) },
                profileOf = { current },
            )
            PaymentRequestTicketBubble(
                group.id, RequestCardState.Ready(group, "Lift tickets"), cards, true, Modifier.width(240.dp),
            )
        }
        fun height() = composeRule.onNodeWithTag(PAYMENT_REQUEST_TICKET_TAG).fetchSemanticsNode().size.height
        val loading = height()
        assertFalse("Flipcash User" in spoken())
        composeRule.runOnIdle { profile.value = UserProfile.Empty.copy(displayName = "Sam") }
        assertTrue("From Sam · anyone in the group" in spoken())
        assertEquals(loading, height())
        composeRule.runOnIdle { profile.value = UserProfile.Empty.copy(displayName = "Alexandra-Montgomery") }
        assertTrue("From Alexandra-Montgomery" in spoken())
        assertEquals(loading, height())
        composeRule.runOnIdle { profile.value = UserProfile.Empty }
        assertTrue("From Flipcash User · anyone in the group" in spoken())
        assertEquals(loading, height())
    }

    @Test
    fun `a ticket keeps You paid across versions until a fresh unpaid answer offers Pay`() {
        val group = request(summary = PayerSummary(1, 1, 0, 46_600_000))
        val updated = group.copy(version = 2, payerSummary = PayerSummary(2, 2, 0, 93_200_000))
        val current = mutableStateOf(group)
        val caller = mutableStateOf(PaymentRequests.TicketViewer(1, paid(viewer)))
        val faces = mutableListOf<Pair<Long, ID>>()
        var clicks = 0
        read {
            val version = current.value.version
            val cards = PaymentRequestCards(
                chat, viewer, mapOf(group.id to current.value), emptySet(), now, {}, {}, collections = true,
                payers = mapOf(group.id to PaymentRequests.PaidPayers(1, listOf(paid(viewer)))),
                viewers = mapOf(group.id to caller.value), onPay = { clicks++ }, profileOf = { faces.add(version to it); null },
            )
            PaymentRequestTicketBubble(group.id, RequestCardState.Ready(current.value, "Lift tickets"), cards, true)
        }
        assertTrue("You paid" in spoken())
        composeRule.runOnIdle { faces.clear(); current.value = updated }
        assertTrue("2 paid" in spoken() && "You paid" in spoken() && "Pay $" !in spoken())
        assertTrue(2L to viewer in faces)
        composeRule.runOnIdle { caller.value = PaymentRequests.TicketViewer(2, null) }
        assertTrue("Pay $" in spoken())
        composeRule.onNodeWithTag(PAYMENT_REQUEST_TICKET_PAY_TAG, useUnmergedTree = true).performClick()
        composeRule.runOnIdle { assertEquals(1, clicks) }
    }

    @Test
    fun `a failed first read and a partial retry both keep Pay tappable for an unpaid caller`() {
        val group = request(summary = PayerSummary(501, 501, 0, 501))
        val rows = mutableStateOf<Map<ID, PaymentRequests.PaidPayers>>(emptyMap())
        var clicks = 0
        read {
            val cards = PaymentRequestCards(
                chat, viewer, mapOf(group.id to group), emptySet(), now, {}, {}, collections = true,
                payers = rows.value, viewers = mapOf(group.id to PaymentRequests.TicketViewer(1, null, readEnded = true)),
                onPay = { clicks++ },
            )
            PaymentRequestTicketBubble(group.id, RequestCardState.Ready(group, "Lift tickets"), cards, true)
        }
        repeat(2) {
            assertTrue("501 paid" in spoken() && "Pay $" in spoken())
            composeRule.onNodeWithTag(PAYMENT_REQUEST_TICKET_PAY_TAG, useUnmergedTree = true).performClick()
            composeRule.runOnIdle { rows.value = mapOf(group.id to PaymentRequests.PaidPayers(1, listOf(paid(other)))) }
        }
        assertEquals(2, clicks)
    }

    @Test
    fun `a closed DM still says You paid when the date read fails`() {
        val dm = request(dm = true, status = PaymentRequestStatus.Closed, summary = PayerSummary(1, 1, 0, 46_600_000))
        read {
            val cards = PaymentRequestCards(
                chat, viewer, mapOf(dm.id to dm), emptySet(), now, {}, {}, collections = true,
                viewers = mapOf(dm.id to PaymentRequests.TicketViewer(1, null, known = false, readEnded = true)),
            )
            PaymentRequestTicketBubble(dm.id, RequestCardState.Ready(dm, ""), cards, true)
        }
        assertTrue("You paid" in spoken())
    }

    private fun payersAsked(request: PaymentRequest, payers: Map<ID, PaymentRequests.PaidPayers>): List<ID> {
        val asked = mutableListOf<ID>()
        val cards = PaymentRequestCards(
            chatId = chat,
            viewerId = viewer,
            requests = mapOf(request.id to request),
            missing = emptySet(),
            now = now,
            onNeeded = {},
            onOpen = {},
            collections = true,
            payers = payers,
            onPayersNeeded = { asked += it },
        )
        read { PaymentRequestTicketBubble(request.id, RequestCardState.Ready(request, "Lift tickets"), cards, interactive = true) }
        composeRule.waitForIdle()
        return asked
    }

    @Test
    fun `cached rows can prove the viewer paid but cannot offer Pay`() {
        val stored = PaymentRequests.PaidPayers(1, listOf(paid(other)), fromCache = true)
        assertNull(viewerPayerOf(stored, viewer))
        assertEquals(paid(other), viewerPayerOf(stored, other))
        val group = request()
        assertEquals(listOf(group.id), payersAsked(group, mapOf(group.id to stored)))
    }

    @Test
    fun `a group ticket asks for its payers until they are read`() {
        val group = request()
        assertEquals(listOf(group.id), payersAsked(group, emptyMap()))
    }

    @Test
    fun `a group ticket with its payers read asks for nothing`() {
        val group = request()
        assertEquals(emptyList(), payersAsked(group, mapOf(group.id to PaymentRequests.PaidPayers(1, emptyList()))))
    }

    @Test
    fun `a closed paid DM reads the date from payers`() {
        val dm = request(dm = true, status = PaymentRequestStatus.Closed, summary = PayerSummary(1, 1, 0, 46_600_000))
        assertEquals(listOf(dm.id), payersAsked(dm, emptyMap()))
    }

    @Test
    fun `a newer summary never offers Pay from an older empty list`() {
        val group = request(summary = PayerSummary(1, 1, 0, 46_600_000))
        val stale = PaymentRequests.PaidPayers(0, emptyList())
        val asked = payersAsked(group, mapOf(group.id to stale))
        val spoken = composeRule.onNodeWithTag(PAYMENT_REQUEST_TICKET_TAG).fetchSemanticsNode()
            .config[SemanticsProperties.ContentDescription].single()
        assertFalse("Pay $" in spoken || "You paid" in spoken, spoken)
        assertTrue("1 paid" in spoken, spoken)
        assertEquals(listOf(group.id), asked)
    }

    @Test
    fun `a list shorter than the summary asks for a fresh viewer answer`() {
        val group = request(summary = PayerSummary(501, 501, 0, 501))
        val partial = PaymentRequests.PaidPayers(1, listOf(paid(other)))
        assertEquals(listOf(group.id), payersAsked(group, mapOf(group.id to partial)))
    }

    @Test
    fun `a closed DM waits for the date before showing the paid line`() {
        val dm = request(dm = true, status = PaymentRequestStatus.Closed, summary = PayerSummary(1, 1, 0, 46_600_000))
        payersAsked(dm, emptyMap())
        val spoken = composeRule.onNodeWithTag(PAYMENT_REQUEST_TICKET_TAG).fetchSemanticsNode()
            .config[SemanticsProperties.ContentDescription].single()
        assertTrue("Paid" in spoken && "You paid" !in spoken, spoken)
    }

    @Test
    fun `an open DM ticket never asks for payers`() {
        assertEquals(emptyList(), payersAsked(request(dm = true), emptyMap()))
    }
}
