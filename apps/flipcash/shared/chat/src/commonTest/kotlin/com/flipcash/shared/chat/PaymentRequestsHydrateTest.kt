package com.flipcash.shared.chat

import com.flipcash.app.persistence.sources.PaymentRequestDataSource
import com.flipcash.libs.coroutines.DispatcherProvider
import com.flipcash.services.chat.GroupContentCrypto
import com.flipcash.services.controllers.PaymentRequestController
import com.flipcash.services.models.chat.ChatId
import com.flipcash.services.models.paymentrequest.CollectionAmount
import com.flipcash.services.models.paymentrequest.PaymentCollection
import com.flipcash.services.models.paymentrequest.PaymentRequestDetails
import com.flipcash.services.models.paymentrequest.PaymentRequest
import com.flipcash.services.models.paymentrequest.PaymentRequestPage
import com.flipcash.services.models.paymentrequest.PaymentRequestStatus
import com.flipcash.services.models.paymentrequest.PaymentRequestText
import com.flipcash.services.models.paymentrequest.Share
import com.flipcash.services.models.paymentrequest.Split
import com.flipcash.shared.chat.testing.TestDispatchers
import com.getcode.opencode.model.financial.CurrencyCode
import com.getcode.opencode.model.financial.Fiat
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestCoroutineScheduler
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Test
import kotlin.coroutines.ContinuationInterceptor
import kotlin.test.assertEquals
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Instant

/**
 * Opening a chat starts several readers of its requests at once: the transcript, the deck and the
 * poll. Each must start from the stored requests, so a card held on disk draws filled in the
 * transcript's first frame instead of filling in after it.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class PaymentRequestsHydrateTest {

    private val chatId = ChatId(ByteArray(32) { 3 })
    private val id = List<Byte>(16) { 9 }
    private val store = mockk<PaymentRequestDataSource>(relaxed = true)
    private val crypto = mockk<GroupContentCrypto>()
    private val controller = mockk<PaymentRequestController>()

    private fun request(
        text: PaymentRequestText = PaymentRequestText.Plain("Dinner", "Tacos"),
        version: Long = 1,
        id: List<Byte> = this.id,
    ) =
        PaymentRequest(
            id = id,
            creator = List(16) { 1 },
            createdAt = Instant.fromEpochSeconds(0),
            status = PaymentRequestStatus.Open,
            closedAt = null,
            version = version,
            kind = PaymentRequest.Kind.GroupSplit(
                chatId = chatId,
                split = Split(
                    text = text,
                    currency = CurrencyCode.USD,
                    endsAt = Instant.fromEpochSeconds(4_000_000_000),
                    shares = listOf(Share(List(16) { 2 }, Fiat(quarks = 10_000_000, currencyCode = CurrencyCode.USD), null)),
                ),
            ),
        )

    private val stored = request()

    private val sealed = PaymentRequestText.Encrypted(
        PaymentRequestText.SCHEME_CHAT_KEY_XCHACHA20POLY1305, ByteArray(24) { 7 }, ByteArray(40) { 9 },
    )

    private fun decryptNeverAnswers() {
        coEvery { crypto.openPaymentRequestText(any(), any(), any(), any()) } coAnswers { awaitCancellation() }
    }

    private fun TestScope.requests(
        fetched: List<PaymentRequest> = emptyList(),
        dispatchers: DispatcherProvider = TestDispatchers(testScheduler),
    ): PaymentRequests {
        coEvery { controller.getChatPaymentRequests(any(), any(), any()) } returns
            Result.success(PaymentRequestPage(fetched, null, false))
        return PaymentRequests(controller, crypto, store, dispatchers)
    }

    @Test
    fun `a reader that starts while another reads the store gets the stored requests first`() = runTest {
        val read = CompletableDeferred<List<PaymentRequest>>()
        coEvery { store.inChat(chatId, any()) } coAnswers { read.await() }
        val requests = requests()

        val deck = async { requests.inChat(chatId).first() }
        val transcript = async { requests.inChat(chatId).first() }
        runCurrent()
        read.complete(listOf(stored))

        assertEquals(listOf(stored), deck.await())
        assertEquals(listOf(stored), transcript.await())
        coVerify(exactly = 1) { store.inChat(chatId, any()) }
    }

    @Test
    fun `the transcript starting while the poll reads the store gets the stored requests first`() = runTest {
        val read = CompletableDeferred<List<PaymentRequest>>()
        coEvery { store.inChat(chatId, any()) } coAnswers { read.await() }
        val requests = requests()

        val poll = launch { requests.loadChat(chatId) }
        val transcript = async { requests.inChat(chatId).first() }
        runCurrent()
        read.complete(listOf(stored))

        assertEquals(listOf(stored), transcript.await())
        poll.join()
    }

    @Test
    fun `a reader waiting on the stored read doesn't wait for the first caller's thread to come back`() = runTest {
        val read = CompletableDeferred<List<PaymentRequest>>()
        coEvery { store.inChat(chatId, any()) } coAnswers { read.await() }
        val requests = requests()
        // The first caller's dispatcher never runs again once it suspends, like a main thread busy
        // with the chat's first frames.
        val busy = CoroutineScope(Job() + StandardTestDispatcher(TestCoroutineScheduler()))
        busy.launch(start = CoroutineStart.UNDISPATCHED) { requests.loadChat(chatId) }

        val started = currentTime
        val transcript = async { requests.inChat(chatId).first() }
        runCurrent()
        read.complete(listOf(stored))

        assertEquals(listOf(stored), transcript.await())
        assertEquals(0, currentTime - started)
        busy.cancel()
    }

    @Test
    fun `a store that never answers holds the first emission for 250 ms and no longer`() = runTest {
        coEvery { store.inChat(chatId, any()) } coAnswers { awaitCancellation() }
        val requests = requests()

        val started = currentTime
        assertEquals(emptyList(), requests.inChat(chatId).first())
        assertEquals(250, currentTime - started)
    }

    @Test
    fun `opening stored text that never answers holds the first emission for 250 ms and no longer`() = runTest {
        val unopened = request(text = sealed)
        coEvery { store.inChat(chatId, any()) } returns listOf(unopened)
        decryptNeverAnswers()
        val requests = requests()

        val started = currentTime
        assertEquals(listOf(unopened), requests.inChat(chatId).first())
        assertEquals(250, currentTime - started)
    }

    @Test
    fun `stored text that never opens doesn't hold back a readable request`() = runTest {
        val unopened = request(text = sealed)
        val readable = request(id = List(16) { 4 })
        coEvery { store.inChat(chatId, any()) } returns listOf(unopened, readable)
        decryptNeverAnswers()
        val requests = requests()

        val started = currentTime
        val transcript = async { requests.inChat(chatId).first() }
        runCurrent()

        assertEquals(readable, requests.state.value[readable.id])
        assertEquals(setOf(unopened, readable), transcript.await().toSet())
        assertEquals(250, currentTime - started)
    }

    @Test
    fun `stored text this device holds the key for is open in the first emission`() = runTest {
        val text = PaymentRequestText.Plain("Dinner", "Tacos")
        coEvery { store.inChat(chatId, any()) } returns listOf(request(text = sealed))
        coEvery { crypto.openPaymentRequestText(chatId, any(), sealed, true) } returns Result.success(text)
        val requests = requests()

        val started = currentTime
        assertEquals(text, requests.inChat(chatId).first().single().split?.text)
        assertEquals(0, currentTime - started)
    }

    @Test
    fun `the stored read and the opening of its text run on IO, not on the reader's dispatcher`() = runTest {
        val io = StandardTestDispatcher(testScheduler, name = "io")
        val elsewhere = StandardTestDispatcher(testScheduler, name = "main/default")
        val dispatchers = object : DispatcherProvider {
            override val IO: CoroutineDispatcher = io
            override val Main: CoroutineDispatcher = elsewhere
            override val Default: CoroutineDispatcher = elsewhere
        }
        // The store decodes its rows inside inChat, so where inChat runs is where they decode.
        var readOn: ContinuationInterceptor? = null
        var openedOn: ContinuationInterceptor? = null
        coEvery { store.inChat(chatId, any()) } coAnswers {
            readOn = currentCoroutineContext()[ContinuationInterceptor]
            listOf(request(text = sealed))
        }
        coEvery { crypto.openPaymentRequestText(chatId, any(), sealed, true) } coAnswers {
            openedOn = currentCoroutineContext()[ContinuationInterceptor]
            Result.success(PaymentRequestText.Plain("Dinner", "Tacos"))
        }
        val requests = requests(dispatchers = dispatchers)

        requests.inChat(chatId).first()

        assertSame<ContinuationInterceptor?>(io, readOn)
        assertSame<ContinuationInterceptor?>(io, openedOn)
    }

    @Test
    fun `stored requests that land after the wait still reach the reader`() = runTest {
        val read = CompletableDeferred<List<PaymentRequest>>()
        coEvery { store.inChat(chatId, any()) } coAnswers { read.await() }
        val requests = requests()
        val emissions = mutableListOf<List<PaymentRequest>>()

        val reader = launch { requests.inChat(chatId).collect { emissions += it } }
        advanceTimeBy(PaymentRequests.HYDRATE_WAIT + 1.milliseconds)
        assertEquals(listOf(emptyList()), emissions)
        read.complete(listOf(stored))
        runCurrent()

        assertEquals(listOf(emptyList(), listOf(stored)), emissions)
        reader.cancel()
    }

    @Test
    fun `a reader that leaves mid-read leaves the stored requests for the next one to load`() = runTest {
        var reads = 0
        coEvery { store.inChat(chatId, any()) } coAnswers { if (reads++ == 0) awaitCancellation() else listOf(stored) }
        val requests = requests()

        val left = launch { requests.inChat(chatId).collect {} }
        runCurrent()
        left.cancel()
        runCurrent()

        assertEquals(listOf(stored), requests.inChat(chatId).first())
    }

    @Test
    fun `the poll goes to the network when the store never answers`() = runTest {
        coEvery { store.inChat(chatId, any()) } coAnswers { awaitCancellation() }
        val fetched = request(version = 2)
        val requests = requests(fetched = listOf(fetched))

        assertTrue(requests.loadChat(chatId).isSuccess)
        assertEquals(fetched, requests.state.value[id])
    }

    @Test
    fun `the poll fetches at once and merges the fetch after the store's wait`() = runTest {
        coEvery { store.inChat(chatId, any()) } coAnswers { awaitCancellation() }
        val requests = requests()
        val fetchedAt = mutableListOf<Long>()
        coEvery { controller.getChatPaymentRequests(any(), any(), any()) } coAnswers {
            fetchedAt += currentTime
            Result.success(PaymentRequestPage(emptyList(), null, false))
        }

        assertTrue(requests.loadChat(chatId).isSuccess)
        assertEquals(listOf(0L, 0L), fetchedAt)
        assertEquals(250, currentTime)
    }

    @Test
    fun `a fetch that returns before the stored read still merges after it`() = runTest {
        coEvery { store.inChat(chatId, any()) } coAnswers {
            delay(100)
            listOf(stored)
        }
        // Same version, so whichever copy merges last is the one held.
        val fetched = request(text = PaymentRequestText.Plain("Dinner", "Tacos and drinks"))
        val requests = requests(fetched = listOf(fetched))

        assertTrue(requests.loadChat(chatId).isSuccess)
        assertEquals(fetched, requests.state.value[id])
    }

    @Test
    fun `a chat the list already read opens with its requests at once`() = runTest {
        coEvery { store.inChat(chatId, any()) } returns listOf(stored)
        val requests = requests()
        requests.hydrate(chatId)

        val started = currentTime
        assertEquals(listOf(stored), requests.inChat(chatId).first())
        assertEquals(0, currentTime - started)
        coVerify(exactly = 1) { store.inChat(chatId, any()) }
    }

    @Test
    fun `an open doesn't wait past the cap for a list read that never answers`() = runTest {
        coEvery { store.inChat(chatId, any()) } coAnswers { awaitCancellation() }
        val requests = requests()
        backgroundScope.launch { requests.hydrate(chatId) }
        runCurrent()

        val started = currentTime
        assertEquals(emptyList(), requests.inChat(chatId).first())
        assertEquals(250, currentTime - started)
    }

    private fun dmRequest(
        id: List<Byte>,
        version: Long = 1,
        status: PaymentRequestStatus = PaymentRequestStatus.Open,
        chatId: ChatId = this.chatId,
    ) = request(id = id, version = version).copy(
        status = status,
        kind = PaymentRequest.Kind.DmCollection(
            chatId = chatId,
            collection = PaymentCollection(
                text = PaymentRequestText.Plain("", ""),
                currency = CurrencyCode.USD,
                endsAt = null,
                amount = CollectionAmount.Fixed(Fiat(quarks = 10_000_000L, currencyCode = CurrencyCode.USD)),
            ),
        ),
    )

    // A DM request has no ends_at, so the OPEN listing never returns it: it is refetched by id.
    @Test
    fun `an open DM request held for the chat is refetched by id, and a failed refetch leaves it held`() = runTest {
        coEvery { store.inChat(chatId, any()) } returns emptyList()
        val refreshed = List<Byte>(16) { 5 }
        val failing = List<Byte>(16) { 6 }
        val closed = List<Byte>(16) { 7 }
        val elsewhere = List<Byte>(16) { 8 }
        val requests = requests()
        val failingHeld = dmRequest(failing)
        requests.ingest(
            listOf(
                dmRequest(refreshed),
                failingHeld,
                dmRequest(closed, status = PaymentRequestStatus.Closed),
                dmRequest(elsewhere, chatId = ChatId(ByteArray(32) { 4 })),
                stored,
            ),
        )
        val newer = dmRequest(refreshed, version = 2)
        coEvery { controller.getPaymentRequest(refreshed) } returns Result.success(PaymentRequestDetails(newer, null))
        coEvery { controller.getPaymentRequest(failing) } returns Result.failure(IllegalStateException("offline"))

        requests.refreshDmRequests(chatId)

        assertEquals(newer, requests.state.value[refreshed])
        assertEquals(failingHeld, requests.state.value[failing])
        coVerify(exactly = 0) { controller.getPaymentRequest(closed) }
        coVerify(exactly = 0) { controller.getPaymentRequest(elsewhere) }
        coVerify(exactly = 0) { controller.getPaymentRequest(id) }
    }

    // H1: a transient first-read failure for a DM request must retry on poll so the card doesn't
    // stay stuck loading until the user leaves and re-enters the conversation.
    @Test
    fun `a DM request whose first read failed transiently is retried on poll and cleared on forget`() = runTest {
        coEvery { store.inChat(chatId, any()) } returns emptyList()
        val transientId = List<Byte>(16) { 10 }
        val forgottenId = List<Byte>(16) { 11 }
        val loaded = dmRequest(transientId)
        var attempts = 0
        coEvery { controller.getPaymentRequest(transientId) } coAnswers {
            if (++attempts == 1) Result.failure(IllegalStateException("offline"))
            else Result.success(PaymentRequestDetails(loaded, null))
        }
        coEvery { controller.getPaymentRequest(forgottenId) } returns Result.failure(IllegalStateException("offline"))
        val requests = requests()

        requests.fetchIfAbsent(transientId, chatId)
        assertEquals(null, requests.state.value[transientId])

        requests.refreshDmRequests(chatId)
        assertEquals(loaded, requests.state.value[transientId])

        // Forgetting the chat drops its failed-fetch record so a later poll does not retry it.
        requests.fetchIfAbsent(forgottenId, chatId)
        requests.forget(chatId)
        requests.refreshDmRequests(chatId)
        coVerify(exactly = 1) { controller.getPaymentRequest(forgottenId) }
    }
}
