package com.flipcash.app.messenger.internal.request

import com.flipcash.app.messenger.internal.ChatViewModel
import com.flipcash.services.models.chat.ChatId
import com.flipcash.services.models.paymentrequest.CollectionAmount
import com.flipcash.services.models.paymentrequest.PayerSummary
import com.flipcash.services.models.paymentrequest.PaymentCollection
import com.flipcash.services.models.paymentrequest.PaymentRequest
import com.flipcash.services.models.paymentrequest.PaymentRequestStatus
import com.flipcash.services.models.paymentrequest.PaymentRequestText
import com.flipcash.services.models.paymentrequest.amountEach
import com.flipcash.services.models.paymentrequest.dmPaid
import com.flipcash.services.models.chat.ChatType
import com.getcode.opencode.model.financial.CurrencyCode
import com.getcode.opencode.model.financial.Fiat
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Instant

/** Rules for a tip DM's Request/Send: who is offered it, and how a DM request is read. */
class DmRequestTest {

    private val chat = ChatId(ByteArray(32) { 3 })
    private val creator = List<Byte>(16) { 1 }

    private fun request(dm: Boolean, paidCount: Int? = null) = PaymentRequest(
        id = List(16) { 9 },
        creator = creator,
        createdAt = Instant.fromEpochMilliseconds(0),
        status = PaymentRequestStatus.Open,
        closedAt = null,
        version = 1,
        kind = PaymentCollection(
            text = PaymentRequestText.Plain("", ""),
            currency = CurrencyCode.USD,
            endsAt = null,
            amount = CollectionAmount.Fixed(Fiat(quarks = 10_000_000L, currencyCode = CurrencyCode.USD)),
        ).let {
            if (dm) PaymentRequest.Kind.DmCollection(chat, it) else PaymentRequest.Kind.GroupCollection(chat, it)
        },
        payerSummary = paidCount?.let { PayerSummary(payerCount = 1, paidCount = it, amountDueQuarks = 0, amountPaidQuarks = 0) },
    )

    // T12: the sheet is for an existing, encrypted tip DM and nothing else. Contact DMs are end of
    // life and keep "$" going straight to send.
    @Test
    fun `an encrypted tip DM that exists offers Request and Send`() {
        val state = ChatViewModel.State(chatType = ChatType.TIP_DM, chatId = chat, isEncrypted = true)
        assertTrue(state.offersDmRequest)
    }

    @Test
    fun `a DM that is not encrypted, has no chat yet, or is a contact DM or a group offers nothing`() {
        assertFalse(ChatViewModel.State(chatType = ChatType.TIP_DM, chatId = chat, isEncrypted = false).offersDmRequest)
        assertFalse(ChatViewModel.State(chatType = ChatType.TIP_DM, chatId = null, isEncrypted = true).offersDmRequest)
        assertFalse(ChatViewModel.State(chatType = ChatType.CONTACT_DM, chatId = chat, isEncrypted = true).offersDmRequest)
        assertFalse(ChatViewModel.State(chatType = ChatType.GROUP, chatId = chat, isEncrypted = true).offersDmRequest)
        assertFalse(ChatViewModel.State(chatType = ChatType.UNKNOWN, chatId = chat, isEncrypted = true).offersDmRequest)
    }

    @Test
    fun `a tip DM draws request cards, a contact DM does not`() {
        assertEquals(chat, requestCardsChatId(ChatViewModel.State(chatType = ChatType.TIP_DM, chatId = chat)))
        assertNull(requestCardsChatId(ChatViewModel.State(chatType = ChatType.CONTACT_DM, chatId = chat)))
    }

    // T9: paid is the payer summary's paid count, never COMPLETED (a DM request stays OPEN).
    @Test
    fun `a DM request is paid once its payer summary counts a payment, and stays open`() {
        assertFalse(request(dm = true, paidCount = 0).dmPaid)
        assertFalse(request(dm = true, paidCount = null).dmPaid)
        val paid = request(dm = true, paidCount = 1)
        assertTrue(paid.dmPaid)
        assertEquals(PaymentRequestStatus.Open, paid.status)
        assertFalse(request(dm = false, paidCount = 1).dmPaid)
    }

    // U7: a DM request takes the collection rules whatever Group Money says.
    @Test
    fun `details treat a DM request as a collection with the flag off, and a group collection as a collection only with it on`() {
        assertNotNull(collectionDetailsOf(request(dm = true), collections = false))
        assertNull(collectionDetailsOf(request(dm = false), collections = false))
        assertNotNull(collectionDetailsOf(request(dm = false), collections = true))
    }

    // Q11-A: Pay Another Way on a DM request has a draft to put in this DM's composer.
    @Test
    fun `a DM request can be paid another way, with the existing draft`() {
        val dm = request(dm = true)
        assertTrue(PayAnotherWay.canMessage(dm))
        assertEquals("Hey, can I send you the \$10.00 another way?", PayAnotherWay.draft(dm.collection!!.amountEach!!))
    }

    @Test
    fun `the counterpart's first name is the first word of their name, else of the fallback`() {
        assertEquals("Sam", counterpartFirstName("Sam Rivera", fallbackName = "Flipcash User"))
        assertEquals("Sam", counterpartFirstName("  Sam ", fallbackName = "Flipcash User"))
        assertEquals("Flipcash", counterpartFirstName("", fallbackName = "Flipcash User"))
        assertEquals("Flipcash", counterpartFirstName(null, fallbackName = "Flipcash User"))
    }

    @Test
    fun `paid payers stay held while the pay sheet is open and catch up once it closes`() = runTest {
        val live = MutableStateFlow<List<String>>(emptyList())
        val sheetOpen = MutableStateFlow(false)
        val emissions = mutableListOf<List<String>>()

        val job = launch(UnconfinedTestDispatcher(testScheduler)) {
            heldWhilePaySheetOpen(live, sheetOpen, emptyList()).collect { emissions += it }
        }

        // Open the pay sheet, then simulate a live stream update arriving while the swipe spins.
        sheetOpen.value = true
        live.value = listOf("You")
        assertEquals(listOf(emptyList()), emissions)

        // Closing the sheet after the success hold releases the live paid list.
        sheetOpen.value = false
        assertEquals(listOf(emptyList(), listOf("You")), emissions)

        job.cancel()
    }

    @Test
    fun `Pay stays hidden until caller standing loads, when DM summary is already paid, or when payUnavailable`() {
        val viewer = List<Byte>(16) { 2 }
        val now = Instant.fromEpochMilliseconds(0)
        val unpaidDm = request(dm = true, paidCount = 0)
        val paidDm = request(dm = true, paidCount = 1)

        assertNull(payableCollectionAmount(unpaidDm, viewer, now, callerPaid = null, paid = emptyList()))
        assertNotNull(payableCollectionAmount(unpaidDm, viewer, now, callerPaid = false, paid = emptyList()))
        assertNull(payableCollectionAmount(paidDm, viewer, now, callerPaid = false, paid = emptyList()))
        assertNotNull(payableCollectionAmount(paidDm, viewer, now, callerPaid = false, paid = emptyList(), paySheetOpen = true))
        assertNull(payableCollectionAmount(unpaidDm, viewer, now, callerPaid = false, paid = emptyList(), payUnavailable = true))
    }
}
