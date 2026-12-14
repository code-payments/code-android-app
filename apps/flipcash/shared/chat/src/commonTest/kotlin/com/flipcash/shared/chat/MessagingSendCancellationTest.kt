package com.flipcash.shared.chat

import com.flipcash.app.persistence.sources.AccountStore
import com.flipcash.app.persistence.sources.ChatMemberDataSource
import com.flipcash.app.persistence.sources.ChatMessageDataSource
import com.flipcash.app.persistence.sources.ChatMetadataDataSource
import com.flipcash.app.persistence.sources.PendingMessage
import com.flipcash.services.controllers.ChatController
import com.flipcash.services.controllers.ChatMessagingController
import com.flipcash.services.models.SendMessageError
import com.flipcash.services.models.chat.ChatId
import com.flipcash.services.models.chat.ChatMessage
import com.flipcash.services.models.chat.ClientMessageId
import com.flipcash.services.models.chat.DeliveryStatus
import com.flipcash.services.models.chat.PointerType
import com.flipcash.services.user.UserManager
import com.flipcash.shared.chat.internal.delegates.MessagingDelegate
import com.getcode.opencode.model.core.ID
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Instant

/**
 * A text send runs in the chat screen's scope, so leaving the chat while the request is in flight
 * cancels it. The row has to end up retryable rather than left `SENDING` with nothing alive to
 * settle it.
 */
class MessagingSendCancellationTest {

    private val chatId = ChatId(ByteArray(32) { 3 })
    private val selfId: ID = List(16) { 1 }
    private val clientMessageId = ClientMessageId(ByteArray(16) { 9 })

    private val controller = mockk<ChatMessagingController>(relaxed = true)
    private val other: ID = List(16) { 2 }
    // The first account's database, as the rows of its send are pinned to it.
    private val store = mockk<AccountStore>()
    private var signedIn = selfId
    private val messages = mockk<ChatMessageDataSource>(relaxed = true).also {
        every { it.storeOf(any()) } answers { if (signedIn == firstArg<ID>()) store else null }
    }
    private val members = mockk<ChatMemberDataSource>(relaxed = true)
    private val metadata = mockk<ChatMetadataDataSource>(relaxed = true)
    private val userManager = mockk<UserManager>(relaxed = true).also {
        every { it.accountId } answers { signedIn }
    }

    private val chats = mockk<ChatController>(relaxed = true)

    private val delegate = MessagingDelegate(
        chatController = chats,
        messagingController = controller,
        metadataDataSource = metadata,
        messageDataSource = messages,
        memberDataSource = members,
        notifications = mockk(relaxed = true),
        userManager = userManager,
        stateHolder = mockk(relaxed = true),
        analytics = mockk(relaxed = true),
        senderResolver = mockk(relaxed = true),
    )

    private fun message(id: Long, status: DeliveryStatus = DeliveryStatus.SENT) = ChatMessage(
        messageId = id,
        senderId = selfId,
        content = emptyList(),
        timestamp = Instant.fromEpochSeconds(0),
        unreadSeq = 0,
        eventSequence = 0,
        isFromSelf = true,
        deliveryStatus = status,
    )

    private fun stubPendingRow() {
        val pending = PendingMessage(message(-1, DeliveryStatus.SENDING), clientMessageId)
        coEvery { messages.insertPending(chatId, any(), selfId) } returns pending
        coEvery { messages.insertPending(chatId, any(), selfId, clientMessageId, any(), any(), any()) } returns pending
        coEvery { messages.getPending(chatId, clientMessageId, any()) } returns null
    }

    private suspend fun post() = delegate.postOnce(chatId, "hello", clientMessageId)

    @Test
    fun `a one-shot post that fails discards its row`() = runTest {
        stubPendingRow()
        coEvery { controller.sendMessage(chatId, any(), any(), any()) } returns Result.failure(IllegalStateException())

        assertFalse(post())

        coVerify { messages.discardPending(chatId, clientMessageId, any()) }
    }

    @Test
    fun `a one-shot post cancelled in flight discards its row`() = runTest {
        stubPendingRow()
        coEvery { controller.sendMessage(chatId, any(), any(), any()) } coAnswers { awaitCancellation() }

        val send = launch { post() }
        runCurrent()
        send.cancelAndJoin()

        coVerify { messages.discardPending(chatId, clientMessageId, any()) }
    }

    @Test
    fun `a one-shot post the server takes keeps its row`() = runTest {
        stubPendingRow()
        coEvery { controller.sendMessage(chatId, any(), any(), any()) } returns Result.success(message(5))

        assertTrue(post())

        coVerify(exactly = 0) { messages.discardPending(any(), any(), any()) }
    }

    @Test
    fun `a one-shot post already confirmed is not sent again`() = runTest {
        stubPendingRow()
        coEvery { messages.getPending(chatId, clientMessageId, any()) } returns message(5)

        assertTrue(post())

        coVerify(exactly = 0) { controller.sendMessage(any(), any(), any(), any()) }
    }

    @Test
    fun `a one-shot post retried goes out under the same id`() = runTest {
        stubPendingRow()
        coEvery { controller.sendMessage(chatId, any(), any(), any()) } returnsMany
            listOf(Result.failure(IllegalStateException()), Result.success(message(5)))

        assertFalse(post())
        assertTrue(post())

        coVerify(exactly = 2) { controller.sendMessage(chatId, any(), clientMessageId, any()) }
    }

    @Test
    fun `a one-shot post whose echo beat a failed answer counts as sent`() = runTest {
        stubPendingRow()
        coEvery { messages.getPending(chatId, clientMessageId, any()) } returnsMany listOf(null, message(5))
        coEvery { controller.sendMessage(chatId, any(), any(), any()) } returns Result.failure(IllegalStateException())

        assertTrue(post())
    }

    @Test
    fun `a one-shot post that throws after the server took it counts as sent`() = runTest {
        stubPendingRow()
        coEvery { messages.getPending(chatId, clientMessageId, any()) } returnsMany listOf(null, message(5))
        coEvery { controller.sendMessage(chatId, any(), any(), any()) } returns Result.success(message(5))
        coEvery { messages.confirmPending(any(), any(), any(), any(), any(), any()) } throws IllegalStateException("disk")

        assertTrue(post())
    }

    @Test
    fun `a one-shot post cancelled as its row lands discards it`() = runTest {
        // The write committed; the caller goes before the call hands the row back.
        coEvery { messages.insertPending(chatId, any(), selfId, clientMessageId, any(), any(), any()) } coAnswers {
            awaitCancellation()
        }

        val send = launch { post() }
        runCurrent()
        send.cancelAndJoin()

        coVerify { messages.discardPending(chatId, clientMessageId, any()) }
        coVerify(exactly = 0) { controller.sendMessage(any(), any(), any(), any()) }
    }

    @Test
    fun `a one-shot post whose account changed is not sent`() = runTest {
        stubPendingRow()
        coEvery { messages.insertPending(chatId, any(), selfId, clientMessageId, any(), any(), any()) } coAnswers {
            signedIn = other
            PendingMessage(message(-1, DeliveryStatus.SENDING), clientMessageId)
        }

        assertFalse(post())

        coVerify(exactly = 0) { controller.sendMessage(any(), any(), any(), any()) }
    }

    // region a one-shot post's rows and requests stay with the account that started it

    private fun nothingForTheNextAccount() {
        // A call without the store reads whichever database is open: the next account's.
        coVerify(exactly = 0) { messages.insertPending(any(), any(), any(), any(), any(), isNull(), any()) }
        coVerify(exactly = 0) { messages.confirmPending(any(), any(), any(), any(), any(), isNull()) }
        coVerify(exactly = 0) { messages.failPending(any(), any(), isNull()) }
        coVerify(exactly = 0) { messages.denyPending(any(), any(), isNull()) }
        coVerify(exactly = 0) { messages.discardPending(any(), any(), isNull()) }
        coVerify(exactly = 0) { members.updatePointers(any(), any(), isNull()) }
        coVerify(exactly = 0) { metadata.updateLastMessageId(any(), any(), isNull()) }
        coVerify(exactly = 0) { metadata.updateLastActivity(any(), any(), isNull()) }
        // A request without the account is signed by whoever is signed in.
        coVerify(exactly = 0) { controller.sendMessage(any(), any(), any(), isNull()) }
        coVerify(exactly = 0) { controller.advancePointer(any(), any(), any(), isNull()) }
    }

    @Test
    fun `a one-shot post answered after an account change is confirmed in its own account's rows`() = runTest {
        stubPendingRow()
        coEvery { controller.sendMessage(chatId, any(), any(), any()) } coAnswers {
            signedIn = other
            Result.success(message(5))
        }

        assertTrue(post())

        coVerify(exactly = 1) { messages.confirmPending(chatId, clientMessageId, any(), any(), any(), store) }
        coVerify(exactly = 0) { messages.discardPending(any(), any(), any()) }
        // The read pointer and the chat's summary are left for that account's next sync.
        coVerify(exactly = 0) { controller.advancePointer(any(), any(), any(), any()) }
        coVerify(exactly = 0) { members.updatePointers(any(), any(), any()) }
        coVerify(exactly = 0) { metadata.updateLastMessageId(any(), any(), any()) }
        nothingForTheNextAccount()
    }

    @Test
    fun `a one-shot post whose account changes while its row is looked up writes and sends nothing`() = runTest {
        stubPendingRow()
        val lookup = CompletableDeferred<Unit>()
        coEvery { messages.getPending(chatId, clientMessageId, any()) } coAnswers {
            lookup.await()
            null
        }

        val posted = async { post() }
        runCurrent()
        signedIn = other
        lookup.complete(Unit)

        assertFalse(posted.await())
        coVerify(exactly = 0) { messages.insertPending(any(), any(), any(), any(), any(), any(), any()) }
        coVerify(exactly = 0) { controller.sendMessage(any(), any(), any(), any()) }
        nothingForTheNextAccount()
    }

    @Test
    fun `a one-shot post whose account changes as its row is confirmed moves no read pointer`() = runTest {
        stubPendingRow()
        coEvery { controller.sendMessage(chatId, any(), any(), any()) } returns Result.success(message(5))
        val confirming = CompletableDeferred<Unit>()
        coEvery { messages.confirmPending(chatId, clientMessageId, any(), any(), any(), any()) } coAnswers {
            confirming.await()
        }

        val posted = async { post() }
        runCurrent()
        signedIn = other
        confirming.complete(Unit)

        assertTrue(posted.await())
        coVerify(exactly = 0) { controller.advancePointer(any(), any(), any(), any()) }
        coVerify(exactly = 0) { members.updatePointers(any(), any(), any()) }
        coVerify(exactly = 0) { metadata.updateLastMessageId(any(), any(), any()) }
        coVerify(exactly = 0) { metadata.updateLastActivity(any(), any(), any()) }
        nothingForTheNextAccount()
    }

    @Test
    fun `a one-shot post whose account changes as its read is recorded asks for the pointer only as itself`() = runTest {
        stubPendingRow()
        coEvery { controller.sendMessage(chatId, any(), any(), any()) } returns Result.success(message(5))
        val recording = CompletableDeferred<Unit>()
        coEvery { members.updatePointers(chatId, any(), any()) } coAnswers { recording.await() }

        val posted = async { post() }
        runCurrent()
        signedIn = other
        recording.complete(Unit)

        assertTrue(posted.await())
        // The controller refuses a request held to an account that is not signed in.
        coVerify(exactly = 1) { controller.advancePointer(chatId, PointerType.READ, 5, selfId) }
        coVerify(exactly = 1) { members.updatePointers(chatId, any(), store) }
        coVerify(exactly = 1) { metadata.updateLastMessageId(chatId, 5, store) }
        nothingForTheNextAccount()
    }

    @Test
    fun `a one-shot post refused after an account change clears its row from its own account's rows`() = runTest {
        stubPendingRow()
        coEvery { controller.sendMessage(chatId, any(), any(), any()) } coAnswers {
            signedIn = other
            Result.failure(IllegalStateException())
        }

        assertFalse(post())

        coVerify(exactly = 1) { messages.discardPending(chatId, clientMessageId, store) }
        nothingForTheNextAccount()
    }

    @Test
    fun `a one-shot post denied after an account change re-reads no chat as the next account`() = runTest {
        stubPendingRow()
        coEvery { controller.sendMessage(chatId, any(), any(), any()) } coAnswers {
            signedIn = other
            Result.failure(SendMessageError.Denied())
        }

        assertFalse(post())

        // Removed, not marked denied: nothing at the next login removes a denied one-shot row.
        coVerify(exactly = 0) { messages.denyPending(any(), any(), any()) }
        // Once when the refusal arrived, and once more as the post ended.
        coVerify(exactly = 2) { messages.discardPending(chatId, clientMessageId, store) }
        coVerify(exactly = 0) { chats.getChat(any(), any()) }
        nothingForTheNextAccount()
    }

    @Test
    fun `a one-shot post denied as its account changes writes no chat for the next account`() = runTest {
        stubPendingRow()
        coEvery { controller.sendMessage(chatId, any(), any(), any()) } returns Result.failure(SendMessageError.Denied())
        val rereading = CompletableDeferred<Unit>()
        coEvery { chats.getChat(chatId) } coAnswers {
            rereading.await()
            Result.success(mockk(relaxed = true))
        }

        val posted = async { post() }
        runCurrent()
        // The refused row is removed before the chat is read again, which the account can leave during.
        coVerify(exactly = 1) { messages.discardPending(chatId, clientMessageId, store) }
        coVerify(exactly = 0) { messages.denyPending(any(), any(), any()) }
        signedIn = other
        rereading.complete(Unit)

        assertFalse(posted.await())
        coVerify(exactly = 0) { metadata.upsertKeepingMembership(any()) }
        coVerify(exactly = 0) { members.upsert(any(), any()) }
        nothingForTheNextAccount()
    }

    @Test
    fun `a one-shot post denied for the account still signed in re-reads its chat`() = runTest {
        stubPendingRow()
        coEvery { controller.sendMessage(chatId, any(), any(), any()) } returns Result.failure(SendMessageError.Denied())
        coEvery { chats.getChat(chatId) } returns Result.success(mockk(relaxed = true))

        assertFalse(post())

        coVerify(exactly = 1) { metadata.upsertKeepingMembership(any()) }
        coVerify(exactly = 1) { members.upsert(chatId, any()) }
    }

    @Test
    fun `a one-shot post held at its confirmation for the account still signed in settles once`() = runTest {
        stubPendingRow()
        coEvery { controller.sendMessage(chatId, any(), any(), any()) } returns Result.success(message(5))
        val confirming = CompletableDeferred<Unit>()
        coEvery { messages.confirmPending(chatId, clientMessageId, any(), any(), any(), any()) } coAnswers {
            confirming.await()
        }

        val posted = async { post() }
        runCurrent()
        confirming.complete(Unit)

        assertTrue(posted.await())
        coVerify(exactly = 1) { messages.insertPending(chatId, any(), selfId, clientMessageId, any(), store, oneShot = true) }
        coVerify(exactly = 1) { controller.sendMessage(chatId, any(), clientMessageId, selfId) }
        coVerify(exactly = 1) { messages.confirmPending(chatId, clientMessageId, any(), any(), any(), store) }
        coVerify(exactly = 1) { members.updatePointers(chatId, any(), store) }
        coVerify(exactly = 1) { controller.advancePointer(chatId, PointerType.READ, 5, selfId) }
        coVerify(exactly = 1) { metadata.updateLastMessageId(chatId, 5, store) }
        coVerify(exactly = 1) { metadata.updateLastActivity(chatId, any(), store) }
        nothingForTheNextAccount()
    }

    @Test
    fun `a one-shot post for an account with no store of its own sends nothing`() = runTest {
        stubPendingRow()
        // The account left between the id being read and its database being taken.
        every { messages.storeOf(selfId) } returns null

        assertFalse(post())

        coVerify(exactly = 0) { messages.insertPending(any(), any(), any(), any(), any(), any(), any()) }
        coVerify(exactly = 0) { controller.sendMessage(any(), any(), any(), any()) }
    }

    // endregion

    @Test
    fun `a send cancelled in flight fails its row`() = runTest {
        stubPendingRow()
        // The request never answers; the screen goes away first.
        coEvery { controller.sendMessage(chatId, any(), any()) } coAnswers { awaitCancellation() }

        val send = launch { delegate.sendMessage(chatId, "hello", replyToMessageId = null) }
        runCurrent()
        send.cancel(CancellationException("chat closed"))
        send.join()

        coVerify { messages.failPending(chatId, clientMessageId) }
    }
}
