package com.flipcash.app.messenger.internal.request

import com.flipcash.app.core.AppRoute
import com.flipcash.app.core.chat.ChatIdentifier
import com.flipcash.services.models.chat.ChatId
import com.flipcash.services.models.chat.IdempotencyKey
import com.flipcash.services.models.paymentrequest.CollectionAmount
import com.flipcash.services.models.paymentrequest.PaymentCollection
import com.flipcash.services.models.paymentrequest.PaymentRequest
import com.flipcash.services.models.paymentrequest.PaymentRequestStatus
import com.flipcash.services.models.paymentrequest.PaymentRequestText
import com.flipcash.shared.chat.ChatDraft
import com.flipcash.shared.chat.ChatDraftReply
import com.flipcash.shared.chat.ChatDraftSnapshot
import com.flipcash.shared.chat.ChatDraftSnippet
import com.flipcash.shared.chat.ChatDraftStore
import com.getcode.opencode.model.core.ID
import com.getcode.opencode.model.financial.CurrencyCode
import com.getcode.opencode.model.financial.Fiat
import kotlinx.coroutines.test.runTest
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.time.Instant

/** Port of iOS `PayAnotherWayTests`, one test for one. */
class PayAnotherWayTest {

    private val requester: ID = List(16) { 1 }
    private val chat = ChatId(ByteArray(32) { 3 })

    private fun collection(
        currency: CurrencyCode = CurrencyCode.CAD,
        amount: Long = 10_000_000L,
        chatId: ChatId = chat,
        creator: ID = requester,
    ) = PaymentRequest(
        id = List(32) { 9 },
        creator = creator,
        createdAt = Instant.fromEpochMilliseconds(0),
        status = PaymentRequestStatus.Open,
        closedAt = null,
        version = 1,
        kind = PaymentRequest.Kind.GroupCollection(
            chatId = chatId,
            collection = PaymentCollection(
                text = PaymentRequestText.Plain("", ""),
                currency = currency,
                endsAt = null,
                amount = CollectionAmount.Fixed(Fiat(quarks = amount, currencyCode = currency)),
            ),
        ),
    )

    private fun dm(draft: String = "Hey, can I send you the $10.00 another way?") =
        AppRoute.Messaging.PendingDm(
            recipient = requester,
            recipientName = "Ted",
            rosterProof = chat,
            draft = draft,
        )

    // Draft

    @Test
    fun `the draft states the request's amount in its own currency, as the app formats it`() {
        val request = collection(currency = CurrencyCode.CAD, amount = 10_000_000L)
        val built = assertNotNull(PayAnotherWay.dm(request, recipientName = "Ted"))

        val amount = Fiat(quarks = 10_000_000L, currencyCode = CurrencyCode.CAD).formatted()
        assertEquals("Hey, can I send you the $amount another way?", built.draft)
        assertEquals(requester, built.recipient)
        assertEquals(chat, built.rosterProof)
        assertEquals("Ted", built.recipientName)
    }

    @Test
    fun `a USD request reads as 10_00 dollars`() {
        val request = collection(currency = CurrencyCode.USD)
        val built = assertNotNull(PayAnotherWay.dm(request, recipientName = "Ted"))

        assertEquals("Hey, can I send you the $10.00 another way?", built.draft)
    }

    @Test
    fun `a request that is no collection offers no DM`() {
        val split = PaymentRequest(
            id = List(32) { 9 },
            creator = requester,
            createdAt = Instant.fromEpochMilliseconds(0),
            status = PaymentRequestStatus.Open,
            closedAt = null,
            version = 1,
            kind = PaymentRequest.Kind.Unsupported,
        )

        assertNull(PayAnotherWay.dm(split, recipientName = "Ted"))
    }

    // Destination

    @Test
    fun `with no DM yet, the pending DM opens and nothing is started`() = runTest {
        val store = FakeDrafts()

        val destination = PayAnotherWay.destination(dm(), existingDm = null, drafts = store)

        assertEquals(dm(), destination)
        assertEquals(emptyMap(), store.saved)
    }

    @Test
    fun `an existing DM opens with the draft in an empty composer`() = runTest {
        val store = FakeDrafts()
        val existing = ChatId(ByteArray(32) { 5 })

        val destination = PayAnotherWay.destination(dm(), existingDm = existing, drafts = store)

        assertEquals(
            AppRoute.Messaging.Chat(identifier = ChatIdentifier.ByChatId(existing), openKeyboard = true),
            destination,
        )
        assertEquals(dm().draft, store.saved[existing]?.text)
    }

    @Test
    fun `an existing DM keeps a draft the payer already typed`() = runTest {
        val store = FakeDrafts()
        val existing = ChatId(ByteArray(32) { 5 })
        store.save(existing, ChatDraftSnapshot(text = "see you at 5", replyTarget = null))

        PayAnotherWay.destination(dm(), existingDm = existing, drafts = store)

        assertEquals("see you at 5", store.saved[existing]?.text)
    }

    @Test
    fun `an existing DM keeps the reply target of a draft that has no text yet`() = runTest {
        val store = FakeDrafts()
        val existing = ChatId(ByteArray(32) { 5 })
        val reply = ChatDraftReply(messageId = 7L, authorName = "Sam", snippet = ChatDraftSnippet.Text("on my way"))
        store.save(existing, ChatDraftSnapshot(text = "", replyTarget = reply))

        PayAnotherWay.destination(dm(), existingDm = existing, drafts = store)

        assertEquals(dm().draft, store.saved[existing]?.text)
        assertEquals(reply, store.saved[existing]?.replyTarget)
    }

    // Start

    @Test
    fun `StartChat gets the requester and the request's chat as proof`() = runTest {
        val starter = FakeStarter()
        val start = PendingDmStart(dm())

        val started = start.start(starter)

        assertEquals(FakeStarter.DM_ID, started)
        assertEquals(listOf(requester), starter.calls.map { it.recipient })
        assertEquals(listOf(chat), starter.calls.map { it.rosterProof })
        assertEquals(PendingDmStart.State.Started, start.state.value)
    }

    @Test
    fun `a started chat holds the composer locked, so a second send starts nothing`() = runTest {
        val starter = FakeStarter()
        val start = PendingDmStart(dm())

        assertNotNull(start.start(starter))

        assertNull(start.start(starter))
        assertEquals(1, starter.calls.size)
        assertEquals(PendingDmStart.State.Started, start.state.value)
    }

    @Test
    fun `a failed start shows failed, and the retry reuses the first try's key`() = runTest {
        val starter = FakeStarter().apply { failures = 1 }
        val start = PendingDmStart(dm())

        assertNull(start.start(starter))
        assertEquals(PendingDmStart.State.Failed, start.state.value)

        assertNotNull(start.start(starter))
        assertEquals(2, starter.calls.size)
        assertEquals(starter.calls[0].key.bytes.toList(), starter.calls[1].key.bytes.toList())
        assertEquals(PendingDmStart.State.Started, start.state.value)
    }

    private class FakeDrafts : ChatDraftStore {
        val saved = mutableMapOf<ChatId, ChatDraft>()

        override suspend fun load(chatId: ChatId): ChatDraft? = saved[chatId]

        override suspend fun save(chatId: ChatId, snapshot: ChatDraftSnapshot) {
            if (snapshot.isEmpty) saved.remove(chatId)
            else saved[chatId] = ChatDraft(snapshot.text, snapshot.replyTarget, savedAt = 0L)
        }

        override fun saveInBackground(chatId: ChatId, snapshot: ChatDraftSnapshot) = Unit
        override suspend fun clear(chatId: ChatId) { saved.remove(chatId) }
        override suspend fun clearAll() = saved.clear()
    }

    private class FakeStarter : DmStarting {
        data class Call(val recipient: ID, val rosterProof: ChatId, val key: IdempotencyKey)

        val calls = mutableListOf<Call>()

        /** How many calls fail before one succeeds. */
        var failures = 0

        override suspend fun startDm(recipient: ID, rosterProof: ChatId, idempotencyKey: IdempotencyKey): Result<ChatId> {
            calls += Call(recipient, rosterProof, idempotencyKey)
            if (failures > 0) {
                failures -= 1
                return Result.failure(IllegalStateException("DENIED"))
            }
            return Result.success(DM_ID)
        }

        companion object {
            val DM_ID = ChatId(ByteArray(32) { 8 })
        }
    }
}
