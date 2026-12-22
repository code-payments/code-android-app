package com.flipcash.shared.chat

import com.flipcash.app.persistence.sources.PaymentRequestDataSource
import com.flipcash.services.chat.GroupContentCrypto
import com.flipcash.services.controllers.PaymentRequestController
import com.flipcash.services.models.chat.ChatId
import com.flipcash.services.models.paymentrequest.CollectionAmount
import com.flipcash.services.models.paymentrequest.PaymentCollection
import com.flipcash.services.models.paymentrequest.PaymentRequest
import com.flipcash.services.models.paymentrequest.PaymentRequestPage
import com.flipcash.services.models.paymentrequest.PaymentRequestStatus
import com.flipcash.services.models.paymentrequest.PaymentRequestText
import com.flipcash.shared.chat.testing.TestDispatchers
import com.getcode.opencode.model.financial.CurrencyCode
import com.getcode.opencode.model.financial.Fiat
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertSame
import kotlin.time.Instant

/**
 * A group collection's title is sealed like a split's: it opens on ingest and on the offline
 * hydrate, binds to the chat and the creator, and a sealed copy never replaces an opened one.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class PaymentRequestsCollectionTextTest {

    private val chatId = ChatId(ByteArray(32) { 3 })
    private val creator = List<Byte>(16) { 1 }
    private val id = List<Byte>(16) { 9 }
    private val store = mockk<PaymentRequestDataSource>(relaxed = true)
    private val crypto = mockk<GroupContentCrypto>()
    private val controller = mockk<PaymentRequestController>()

    private val sealed = PaymentRequestText.Encrypted(
        PaymentRequestText.SCHEME_CHAT_KEY_XCHACHA20POLY1305, ByteArray(24) { 7 }, ByteArray(40) { 9 },
    )

    private fun amount() = CollectionAmount.Fixed(Fiat(quarks = 10_000_000, currencyCode = CurrencyCode.USD))

    private fun collection(
        text: PaymentRequestText,
        kind: (ChatId, PaymentCollection) -> PaymentRequest.Kind = PaymentRequest.Kind::GroupCollection,
        version: Long = 1,
    ) = PaymentRequest(
        id = id,
        creator = creator,
        createdAt = Instant.fromEpochSeconds(0),
        status = PaymentRequestStatus.Open,
        closedAt = null,
        version = version,
        kind = kind(chatId, PaymentCollection(text, CurrencyCode.USD, endsAt = null, amount = amount())),
    )

    private fun TestScope.requests(): PaymentRequests {
        coEvery { controller.getChatPaymentRequests(any(), any(), any()) } returns
            Result.success(PaymentRequestPage(emptyList(), null, false))
        coEvery { store.inChat(chatId, any()) } returns emptyList()
        return PaymentRequests(controller, crypto, store, TestDispatchers(testScheduler))
    }

    private suspend fun PaymentRequests.held() = request(id).first { it != null }!!

    @Test
    fun `a sealed collection title opens on ingest, as the creator in the chat, and keeps the sealed form`() = runTest {
        coEvery { crypto.openPaymentRequestText(any(), any(), any(), any()) } returns
            Result.success(PaymentRequestText.Plain("Dinner", ""))
        val requests = requests()

        requests.ingest(listOf(collection(sealed)))

        coVerify(exactly = 1) { crypto.openPaymentRequestText(chatId, creator, sealed, false) }
        val held = requests.held()
        assertEquals(PaymentRequestText.Plain("Dinner", ""), held.text)
        assertSame(sealed, held.collection?.sealedText)
    }

    @Test
    fun `a collection title that cannot be decrypted is held as undecryptable`() = runTest {
        coEvery { crypto.openPaymentRequestText(any(), any(), any(), any()) } returns
            Result.success(PaymentRequestText.Undecryptable)
        val requests = requests()

        requests.ingest(listOf(collection(sealed)))

        assertEquals(PaymentRequestText.Undecryptable, requests.held().text)
    }

    @Test
    fun `a collection title whose key cannot be fetched yet stays sealed`() = runTest {
        coEvery { crypto.openPaymentRequestText(any(), any(), any(), any()) } returns
            Result.failure(IllegalStateException("no key yet"))
        val requests = requests()

        requests.ingest(listOf(collection(sealed)))

        assertIs<PaymentRequestText.Encrypted>(requests.held().text)
    }

    @Test
    fun `a collection title held sealed opens when its chat key arrives`() = runTest {
        coEvery { crypto.openPaymentRequestText(any(), any(), any(), any()) } returns
            Result.failure(IllegalStateException("no key yet"))
        val requests = requests()
        requests.ingest(listOf(collection(sealed)))
        assertIs<PaymentRequestText.Encrypted>(requests.held().text)

        coEvery { crypto.openPaymentRequestText(any(), any(), any(), any()) } returns
            Result.success(PaymentRequestText.Plain("Dinner", ""))
        requests.openSealed(chatId)

        assertEquals(PaymentRequestText.Plain("Dinner", ""), requests.held().text)
    }

    @Test
    fun `a stored sealed collection opens on hydrate from the local key only`() = runTest {
        coEvery { store.inChat(chatId, any()) } returns listOf(collection(sealed))
        coEvery { controller.getChatPaymentRequests(any(), any(), any()) } returns
            Result.success(PaymentRequestPage(emptyList(), null, false))
        coEvery { crypto.openPaymentRequestText(any(), any(), any(), any()) } returns
            Result.success(PaymentRequestText.Plain("Dinner", ""))
        val requests = PaymentRequests(controller, crypto, store, TestDispatchers(testScheduler))

        requests.hydrate(chatId)

        coVerify(exactly = 1) { crypto.openPaymentRequestText(chatId, creator, sealed, true) }
        assertEquals(PaymentRequestText.Plain("Dinner", ""), requests.held().text)
    }

    @Test
    fun `a DM collection carries no text and opens nothing`() = runTest {
        val requests = requests()
        val dm = collection(PaymentRequestText.Plain("", ""), kind = PaymentRequest.Kind::DmCollection)

        requests.ingest(listOf(dm))

        coVerify(exactly = 0) { crypto.openPaymentRequestText(any(), any(), any(), any()) }
        assertEquals(null, requests.held().text)
    }

    @Test
    fun `a sealed copy of the same version never replaces the opened collection title`() {
        val opened = collection(PaymentRequestText.Plain("Dinner", "")).withText(PaymentRequestText.Plain("Dinner", ""), sealed)
        val incoming = collection(sealed)

        val merged = PaymentRequests.merge(mapOf(id to opened), incoming)

        assertSame(opened, merged.getValue(id))
    }

    @Test
    fun `withText on a collection sets the text and the sealed form, and leaves a DM collection alone`() {
        val plain = PaymentRequestText.Plain("Dinner", "")

        val group = collection(sealed).withText(plain, sealed)
        assertEquals(plain, group.text)
        assertContentEquals(sealed.ciphertext, group.collection?.sealedText?.ciphertext)

        val dm = collection(PaymentRequestText.Plain("", ""), kind = PaymentRequest.Kind::DmCollection)
        assertSame(dm, dm.withText(plain, sealed))
    }
}
