package com.flipcash.shared.chat

import com.flipcash.app.persistence.sources.PaymentRequestDataSource
import com.flipcash.services.chat.GroupContentCrypto
import com.flipcash.services.controllers.PaymentRequestController
import com.flipcash.services.models.chat.ChatId
import com.flipcash.services.models.paymentrequest.PaymentRequest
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
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.time.Instant

/**
 * Leaving a chat ([PaymentRequests.forget]) and logging out ([PaymentRequests.clear]) drop what the
 * session holds. A stored read or a text-open that was already running when they did must not put
 * it back when it lands.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class PaymentRequestsForgetTest {

    private val chatId = ChatId(ByteArray(32) { 3 })
    private val store = mockk<PaymentRequestDataSource>(relaxed = true)
    private val crypto = mockk<GroupContentCrypto>()
    private val controller = mockk<PaymentRequestController>()

    private val sealed = PaymentRequestText.Encrypted(
        PaymentRequestText.SCHEME_CHAT_KEY_XCHACHA20POLY1305, ByteArray(24) { 7 }, ByteArray(40) { 9 },
    )

    private fun request(text: PaymentRequestText = PaymentRequestText.Plain("Dinner", "Tacos")) =
        PaymentRequest(
            id = List(16) { 9 },
            creator = List(16) { 1 },
            createdAt = Instant.fromEpochSeconds(0),
            status = PaymentRequestStatus.Open,
            closedAt = null,
            version = 1,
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

    private fun TestScope.requests() = PaymentRequests(controller, crypto, store, TestDispatchers(testScheduler))

    private fun TestScope.reading(requests: PaymentRequests) =
        backgroundScope.launch { requests.inChat(chatId).collect {} }

    @Test
    fun `a stored read that lands after the chat is left doesn't bring its requests back`() = runTest {
        val read = CompletableDeferred<List<PaymentRequest>>()
        coEvery { store.inChat(chatId, any()) } coAnswers { read.await() }
        val requests = requests()
        reading(requests)
        runCurrent()

        requests.forget(chatId)
        read.complete(listOf(request()))
        runCurrent()

        assertEquals(emptyMap(), requests.state.value)
    }

    @Test
    fun `a single request's stored read that lands after the chat is left doesn't bring it back`() = runTest {
        val read = CompletableDeferred<PaymentRequest?>()
        coEvery { store.find(request().id, any()) } coAnswers { read.await() }
        val requests = requests()
        backgroundScope.launch { requests.request(request().id).collect {} }
        runCurrent()

        requests.forget(chatId)
        read.complete(request())
        runCurrent()

        assertEquals(emptyMap(), requests.state.value)
    }

    @Test
    fun `a single request's stored read from before a leave doesn't take back what arrived after it`() = runTest {
        val read = CompletableDeferred<PaymentRequest?>()
        coEvery { store.find(request().id, any()) } coAnswers { read.await() }
        val requests = requests()
        backgroundScope.launch { requests.request(request().id).collect {} }
        runCurrent()

        requests.forget(chatId)
        // Rejoined: the stream delivers the request again before the old read lands.
        requests.ingest(listOf(request()))
        read.complete(request())
        runCurrent()

        assertEquals(listOf(request()), requests.state.value.values.toList())
    }

    @Test
    fun `a stored read from before logout doesn't take back what the next session holds`() = runTest {
        val read = CompletableDeferred<List<PaymentRequest>>()
        coEvery { store.inChat(chatId, any()) } coAnswers { read.await() }
        val requests = requests()
        reading(requests)
        runCurrent()

        requests.clear()
        requests.ingest(listOf(request()))
        read.complete(listOf(request()))
        runCurrent()

        assertEquals(listOf(request()), requests.state.value.values.toList())
    }

    @Test
    fun `a stored read from before logout doesn't un-mark the next session's load`() = runTest {
        val first = CompletableDeferred<List<PaymentRequest>>()
        var reads = 0
        coEvery { store.inChat(chatId, any()) } coAnswers { if (reads++ == 0) first.await() else listOf(request()) }
        val requests = requests()
        reading(requests)
        runCurrent()

        requests.clear()
        requests.hydrate(chatId)
        first.complete(listOf(request()))
        runCurrent()

        // Loaded once in this session, so the next reader reads nothing again.
        requests.hydrate(chatId)
        coVerify(exactly = 2) { store.inChat(chatId, any()) }
    }

    @Test
    fun `a stored read that lands after logout doesn't bring its requests back`() = runTest {
        val read = CompletableDeferred<List<PaymentRequest>>()
        coEvery { store.inChat(chatId, any()) } coAnswers { read.await() }
        val requests = requests()
        reading(requests)
        runCurrent()

        requests.clear()
        read.complete(listOf(request()))
        runCurrent()

        assertEquals(emptyMap(), requests.state.value)
    }

    @Test
    fun `a read cut short by leaving the chat doesn't mark it loaded`() = runTest {
        val read = CompletableDeferred<List<PaymentRequest>>()
        coEvery { store.inChat(chatId, any()) } coAnswers { read.await() }
        val requests = requests()
        reading(requests)
        runCurrent()
        requests.forget(chatId)
        read.complete(listOf(request()))
        runCurrent()

        // Rejoining reads the store again instead of trusting the read the leave cut short.
        assertEquals(listOf(request()), requests.inChat(chatId).first())
        coVerify(exactly = 2) { store.inChat(chatId, any()) }
    }

    @Test
    fun `text opened after the chat is left doesn't bring its request back`() = runTest {
        val opened = CompletableDeferred<Result<PaymentRequestText>>()
        coEvery { store.inChat(chatId, any()) } returns listOf(request(text = sealed))
        coEvery { crypto.openPaymentRequestText(chatId, any(), sealed, any()) } coAnswers { opened.await() }
        val requests = requests()
        reading(requests)
        runCurrent()
        assertEquals(1, requests.state.value.size)

        requests.forget(chatId)
        opened.complete(Result.success(PaymentRequestText.Plain("Dinner", "Tacos")))
        runCurrent()

        assertEquals(emptyMap(), requests.state.value)
    }

    @Test
    fun `the next account's reader doesn't wait on a read the logout left hanging`() = runTest {
        var reads = 0
        coEvery { store.inChat(chatId, any()) } coAnswers {
            if (reads++ == 0) awaitCancellation() else listOf(request())
        }
        val requests = requests()
        reading(requests)
        runCurrent()

        requests.clear()
        val started = currentTime

        assertEquals(listOf(request()), requests.inChat(chatId).first())
        assertEquals(0, currentTime - started)
    }
}
