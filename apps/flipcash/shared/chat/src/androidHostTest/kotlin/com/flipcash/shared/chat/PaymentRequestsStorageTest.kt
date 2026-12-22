package com.flipcash.shared.chat

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.flipcash.app.persistence.FlipcashDatabase
import com.flipcash.app.persistence.init
import com.flipcash.app.persistence.sources.PaymentRequestDataSource
import com.flipcash.services.chat.GroupContentCrypto
import com.flipcash.services.controllers.PaymentRequestController
import com.flipcash.services.models.chat.ChatId
import com.flipcash.services.models.paymentrequest.CollectionAmount
import com.flipcash.services.models.paymentrequest.PaymentRequestDetails
import com.flipcash.services.models.paymentrequest.Payer
import com.flipcash.services.models.paymentrequest.PayerSummary
import com.flipcash.services.models.paymentrequest.PaymentCollection
import com.flipcash.services.models.paymentrequest.PaidShare
import com.flipcash.services.models.paymentrequest.PayerPage
import com.flipcash.services.models.paymentrequest.PayerSection
import com.flipcash.services.models.paymentrequest.PaymentRequest
import com.flipcash.services.models.paymentrequest.PaymentRequestPage
import com.flipcash.services.models.paymentrequest.PaymentRequestStatus
import com.flipcash.services.models.paymentrequest.PaymentRequestText
import com.flipcash.services.models.paymentrequest.PaymentRequestUpdate
import com.flipcash.services.models.paymentrequest.Share
import com.flipcash.services.models.paymentrequest.Split
import com.flipcash.shared.chat.testing.InlineDispatchers
import com.getcode.opencode.model.financial.CurrencyCode
import com.getcode.opencode.model.financial.Fiat
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlin.time.Instant

/**
 * Requests are written through to the database and read back before the network answers, so
 * a restarted app (a second [PaymentRequests] over the same database) still has them offline.
 */
@RunWith(RobolectricTestRunner::class)
class PaymentRequestsStorageTest {

    private val chatId = ChatId(ByteArray(32) { 3 })
    private val id = List<Byte>(16) { 9 }
    private val alice = List<Byte>(16) { 2 }
    private val sealed = PaymentRequestText.Encrypted(
        PaymentRequestText.SCHEME_CHAT_KEY_XCHACHA20POLY1305, ByteArray(24) { 7 }, ByteArray(40) { 9 },
    )
    private val store = PaymentRequestDataSource()
    private val crypto = mockk<GroupContentCrypto>()

    @Before
    fun setUp() {
        FlipcashDatabase.init(ApplicationProvider.getApplicationContext<Context>(), "payment-requests-storage-test")
        runBlocking { store.clear() }
        coEvery { crypto.openPaymentRequestText(any(), any(), any(), any()) } returns
            Result.success(PaymentRequestText.Plain("Dinner", "Tacos"))
    }

    @After
    fun tearDown() {
        FlipcashDatabase.closeDb()
    }

    private fun request(version: Long, status: PaymentRequestStatus = PaymentRequestStatus.Open) = PaymentRequest(
        id = id,
        creator = List(16) { 1 },
        createdAt = Instant.fromEpochSeconds(0),
        status = status,
        closedAt = null,
        version = version,
        kind = PaymentRequest.Kind.GroupSplit(
            chatId = chatId,
            split = Split(
                text = sealed,
                currency = CurrencyCode.USD,
                endsAt = Instant.fromEpochSeconds(4_000_000_000),
                shares = listOf(Share(alice, Fiat(quarks = 10_000_000, currencyCode = CurrencyCode.USD), null)),
            ),
        ),
    )

    private fun requests(network: Result<PaymentRequestPage>): PaymentRequests {
        val controller = mockk<PaymentRequestController>()
        coEvery { controller.getChatPaymentRequests(any(), any(), any()) } returns network
        return PaymentRequests(controller, crypto, store, InlineDispatchers)
    }

    private fun page(vararg requests: PaymentRequest) = Result.success(PaymentRequestPage(requests.toList(), null, false))

    @Test
    fun `logout completes when clearing payers fails`() = runBlocking {
        val failingStore = mockk<PaymentRequestDataSource>()
        coEvery { failingStore.clearPayers() } throws IllegalStateException("Store unavailable")

        PaymentRequests(mockk(), crypto, failingStore, InlineDispatchers).logout()

        coVerify(exactly = 1) { failingStore.clearPayers() }
    }

    @Test
    fun `a failed refetch leaves the stored requests showing after a restart`() = runBlocking {
        requests(page(request(version = 3))).loadChat(chatId).getOrThrow()

        val restarted = requests(Result.failure(RuntimeException("offline")))
        assertTrue(restarted.loadChat(chatId).isFailure)

        val shown = restarted.inChat(chatId).first().single()
        assertEquals(3, shown.version)
        assertEquals(PaymentRequestText.Plain("Dinner", "Tacos"), shown.split?.text)
        assertEquals(shown, restarted.request(id).first())
    }

    @Test
    fun `stored text stays sealed`() = runBlocking {
        requests(page(request(version = 3))).loadChat(chatId).getOrThrow()

        val stored = store.find(id)!!
        assertIs<PaymentRequestText.Encrypted>(stored.split?.text)
        Unit
    }

    @Test
    fun `an applied update is written through at its new version`() = runBlocking {
        val live = requests(page(request(version = 3)))
        live.loadChat(chatId).getOrThrow()
        val paid = PaidShare(Instant.fromEpochSeconds(500), PaidShare.How.Payment)

        live.onUpdates(
            listOf(PaymentRequestUpdate(id, PaymentRequestUpdate.Kind.Updates(4, listOf(PaymentRequestUpdate.Change.SharePaid(alice, paid))))),
        )

        val stored = store.find(id)!!
        assertEquals(4, stored.version)
        assertEquals(paid, stored.split?.shareOf(alice)?.paid)
        assertIs<PaymentRequestText.Encrypted>(stored.split?.text)
        Unit
    }

    @Test
    fun `an ignored stale update writes nothing`() = runBlocking {
        val live = requests(page(request(version = 3)))
        live.loadChat(chatId).getOrThrow()

        live.onUpdates(listOf(PaymentRequestUpdate(id, PaymentRequestUpdate.Kind.Updates(2, emptyList()))))

        assertEquals(3, store.find(id)!!.version)
    }

    @Test
    fun `a stale fetch does not overwrite a newer stored request`() = runBlocking {
        requests(page(request(version = 5))).loadChat(chatId).getOrThrow()

        requests(page(request(version = 4))).loadChat(chatId).getOrThrow()

        assertEquals(5, store.find(id)!!.version)
    }

    private val payer = Payer(alice, 0, 10_000_000, Payer.Status.Paid(PaidShare(Instant.fromEpochSeconds(500), PaidShare.How.Payment)))

    private fun collection(version: Long) = request(version).copy(
        kind = PaymentRequest.Kind.GroupCollection(
            chatId,
            PaymentCollection(sealed, CurrencyCode.USD, null, CollectionAmount.Fixed(Fiat(quarks = 10_000_000, currencyCode = CurrencyCode.USD))),
        ),
        payerSummary = PayerSummary(1, 1, 0, payer.amountPaidQuarks),
    )

    @Test
    fun `a restarted ticket has its paid rows on the first stored emission`() = runBlocking {
        val (live, controller) = payersAt(6)
        coEvery { controller.getPayers(id, PayerSection.PAID, any()) } returns
            Result.success(PayerPage(listOf(payer), null, false, 6))
        live.ingest(listOf(collection(6)))
        live.loadPayers(id).getOrThrow()
        live.clear()

        val restarted = requests(page())
        restarted.hydrate(chatId)
        assertEquals(6, restarted.state.value.getValue(id).version)
        assertEquals(listOf(payer), restarted.payers.value[id]?.payers)
        restarted.clearStored()
        restarted.clear()
        restarted.hydrate(chatId)
        assertTrue(restarted.payers.value.isEmpty())
    }

    @Test
    fun `coordinator teardown strips paid rows but keeps requests even when a read lands late`() = runBlocking {
        val (live, controller) = payersAt(6)
        val rows = PayerPage(listOf(payer), null, false, 6)
        coEvery { controller.getPayers(id, PayerSection.PAID, any()) } returns Result.success(rows)
        live.ingest(listOf(collection(6)))
        live.loadPayers(id).getOrThrow()
        val before = requests(page())
        before.hydrate(chatId)
        assertEquals(listOf(payer), before.payers.value[id]?.payers)
        val release = CompletableDeferred<Unit>()
        coEvery { controller.getPayers(id, PayerSection.PAID, any()) } coAnswers {
            release.await()
            Result.success(rows)
        }
        val pending = async(start = CoroutineStart.UNDISPATCHED) { live.loadPayers(id) }
        ChatCoordinatorTeardownTest().teardownWith(live)
        release.complete(Unit)
        pending.await()
        assertTrue(live.payers.value.isEmpty())
        val next = requests(page())
        next.hydrate(chatId)
        assertEquals(6, next.state.value.getValue(id).version)
        assertTrue(next.payers.value.isEmpty(), "logout retained the payer list")
    }

    @Test
    fun `hydrating by id restores stream arrivals without replacing fresh rows`() = runBlocking {
        val (live, controller) = payersAt(6)
        live.ingest(listOf(collection(6).copy(payerSummary = PayerSummary(0, 0, 0, 0))))
        live.loadPayers(id).getOrThrow()
        live.onUpdates(listOf(PaymentRequestUpdate(id, PaymentRequestUpdate.Kind.Updates(7, listOf(
            PaymentRequestUpdate.Change.PayerChanged(payer),
            PaymentRequestUpdate.Change.PayerSummaryChanged(collection(7).payerSummary!!),
        )))))
        val restarted = requests(page())
        assertEquals(7, restarted.request(id).first()?.version)
        assertEquals(listOf(payer), restarted.payers.value[id]?.payers)
        val fresh = PaymentRequests(controller, crypto, store, InlineDispatchers)
        val newer = payer.copy(userId = List(16) { 8 })
        coEvery { controller.getPayers(id, PayerSection.PAID, any()) } returns
            Result.success(PayerPage(listOf(newer), null, false, 8))
        fresh.loadPayers(id).getOrThrow()
        fresh.hydrate(chatId)
        assertEquals(listOf(newer), fresh.payers.value[id]?.payers)
    }

    @Test
    fun `a late payer write cannot downgrade a newer summary or recreate a cleared row`() = runBlocking {
        store.merge(listOf(collection(7)))
        store.cachePayers(collection(6), listOf(payer))
        val restarted = requests(page())
        restarted.hydrate(chatId)
        assertEquals(7, restarted.state.value.getValue(id).version)
        assertTrue(restarted.payers.value.isEmpty())
        store.clear()
        store.cachePayers(collection(7), listOf(payer))
        assertEquals(null, store.find(id))
    }

    @Test
    fun `first list failure ends loading and a retry restores faces while the viewer owes`() = runBlocking {
        val (live, controller) = payersAt(6)
        val request = collection(6)
        live.ingest(listOf(request))
        coEvery { controller.getPayers(id, PayerSection.PAID, any()) } returnsMany listOf(
            Result.failure(IllegalStateException("offline")),
            Result.success(PayerPage(listOf(payer), null, false, 6)),
        )
        coEvery { controller.getPaymentRequest(id) } returns Result.success(PaymentRequestDetails(request, null))
        assertTrue(!live.loadTicketPayers(id))
        assertEquals(PaymentRequests.TicketViewer(6, null, readEnded = true), live.ticketViewers.value[id])
        assertTrue(live.payers.value.isEmpty())
        assertTrue(live.loadTicketPayers(id))
        assertEquals(listOf(payer), live.payers.value[id]?.payers)
        coVerify(exactly = 1) { controller.getPaymentRequest(id) }
    }

    @Test
    fun `a capped list resolves the unpaid caller with one bounded lookup`() = runBlocking {
        val (live, controller) = payersAt(6)
        val request = collection(6).copy(payerSummary = PayerSummary(501, 501, 0, 501))
        live.ingest(listOf(request))
        var i = 0
        coEvery { controller.getPayers(id, PayerSection.PAID, any()) } coAnswers {
            val page = List(100) { payer.copy(userId = listOf((i / 256).toByte(), (i++).toByte())) }
            Result.success(PayerPage(page, listOf(1), true, 6))
        }
        coEvery { controller.getPaymentRequest(id) } returns Result.success(PaymentRequestDetails(request, null))
        assertTrue(live.loadTicketPayers(id))
        assertEquals(500, live.payers.value[id]?.payers?.size)
        assertEquals(PaymentRequests.TicketViewer(6, null, readEnded = true), live.ticketViewers.value[id])
        coVerify(exactly = 5) { controller.getPayers(id, PayerSection.PAID, any()) }
        coVerify(exactly = 1) { controller.getPaymentRequest(id) }
    }

    private fun payersAt(vararg versions: Long): Pair<PaymentRequests, PaymentRequestController> {
        val controller = mockk<PaymentRequestController>()
        coEvery { controller.getChatPaymentRequests(any(), any(), any()) } returns page(request(version = 6))
        coEvery { controller.getPayers(id, PayerSection.PAID, any()) } returnsMany
            versions.map { Result.success(PayerPage(emptyList(), null, false, it)) }
        return PaymentRequests(controller, crypto, store, InlineDispatchers) to controller
    }

    @Test
    fun `payers read behind the request load once more, since updates in between were not merged`() = runBlocking {
        val (live, controller) = payersAt(5, 6)
        live.loadChat(chatId).getOrThrow()

        assertEquals(6, live.loadPayers(id).getOrThrow().version)

        assertEquals(6, live.payers.first()[id]?.version)
        coVerify(exactly = 2) { controller.getPayers(id, PayerSection.PAID, any()) }
    }

    @Test
    fun `payers read at the request's version load once`() = runBlocking {
        val (live, controller) = payersAt(6)
        live.loadChat(chatId).getOrThrow()

        live.loadPayers(id).getOrThrow()

        coVerify(exactly = 1) { controller.getPayers(id, PayerSection.PAID, any()) }
    }

    @Test
    fun `clearing the store removes the requests`() = runBlocking {
        val live = requests(page(request(version = 3)))
        live.loadChat(chatId).getOrThrow()

        live.clearStored()

        assertEquals(null, store.find(id))
    }
}
