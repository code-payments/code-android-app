package com.flipcash.shared.chat

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.flipcash.app.persistence.FlipcashDatabase
import com.flipcash.app.persistence.entities.ChatMetadataEntity
import com.flipcash.app.persistence.entities.MessageStatus
import com.flipcash.app.persistence.init
import com.flipcash.app.persistence.sources.ChatMemberDataSource
import com.flipcash.app.persistence.sources.ChatMessageDataSource
import com.flipcash.app.persistence.sources.ChatMetadataDataSource
import com.flipcash.app.persistence.sources.mapper.chat.ChatEntityMapper
import com.flipcash.services.controllers.ChatController
import com.flipcash.services.controllers.ChatMessagingController
import com.flipcash.services.controllers.EventStreamingController
import com.flipcash.services.models.SendMessageError
import com.flipcash.services.models.chat.ChatId
import com.flipcash.services.models.chat.ChatMessage
import com.flipcash.services.models.chat.ChatMetadata
import com.flipcash.services.models.chat.ClientMessageId
import com.flipcash.services.models.chat.MessageContent
import com.flipcash.services.repository.DeltaUpdate
import com.flipcash.services.user.UserManager
import com.flipcash.shared.chat.internal.ChatStateHolder
import com.flipcash.shared.chat.internal.delegates.EventStreamDelegate
import com.flipcash.shared.chat.internal.delegates.MessagingDelegate
import com.getcode.opencode.model.financial.CurrencyCode
import com.getcode.opencode.model.financial.Fiat
import com.getcode.solana.keys.Mint
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.job
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Instant

/**
 * A chat request made for one account that the server answers after another account signed in.
 *
 * Two real databases stand for the two accounts, and the data sources and delegates are the real
 * ones; only the network is faked, and each test holds one answer back until it has switched
 * accounts. Both accounts are in the chat, so its id is a valid key in both databases and a write
 * that reaches the wrong one shows up as a row or a moved cursor there. The first account's
 * database is then opened again, as its next sign-in does, and its rows are read too.
 */
@RunWith(RobolectricTestRunner::class)
class ChatAccountSwitchRoomTest {

    private val mapper = ChatEntityMapper()
    private val first = listOf<Byte>(1, 2, 3)
    private val next = listOf<Byte>(4, 5, 6)
    private var signedIn: List<Byte>? = first
    private val userManager = mockk<UserManager>(relaxed = true) {
        every { accountId } answers { signedIn }
    }
    private val messages = ChatMessageDataSource(mapper, userManager, mockk(relaxed = true))
    private val metadata = ChatMetadataDataSource(mapper)
    private val controller = mockk<ChatMessagingController>(relaxed = true)
    private val chats = mockk<ChatController>(relaxed = true)

    private val delegate = delegate(messages)

    private fun delegate(messages: ChatMessageDataSource) = MessagingDelegate(
        chatController = chats,
        messagingController = controller,
        metadataDataSource = metadata,
        messageDataSource = messages,
        memberDataSource = ChatMemberDataSource(mapper),
        notifications = mockk(relaxed = true),
        userManager = userManager,
        stateHolder = mockk(relaxed = true),
        analytics = mockk(relaxed = true),
        senderResolver = mockk(relaxed = true),
    )

    private val events = EventStreamDelegate(
        eventStreamingController = mockk<EventStreamingController>(relaxed = true).also {
            every { it.streamFailures } returns emptyFlow()
        },
        messagingController = controller,
        metadataDataSource = metadata,
        messageDataSource = messages,
        memberDataSource = mockk(relaxed = true),
        tokenCoordinator = mockk(relaxed = true),
        userManager = userManager,
        stateHolder = ChatStateHolder(),
        analytics = mockk(relaxed = true),
        exchange = mockk(relaxed = true),
    )

    private val chatId = ChatId(listOf(0xAB.toByte()))
    private val chatHex = mapper.chatIdHex(chatId)
    private val invite = ClientMessageId(byteArrayOf(0x10, 0x01))
    private val inviteHex = mapper.clientMessageIdHex(invite)
    private val other = ClientMessageId(byteArrayOf(0x10, 0x02))
    private val context get() = ApplicationProvider.getApplicationContext<Context>()
    private val database get() = FlipcashDatabase.requireInstance()
    private val dao get() = database.chatMessageDao()

    // The database name comes from the first six bytes, so these differ there.
    private fun openFirst() = FlipcashDatabase.init(context, "first-account-entropy")
    private fun openNext() = FlipcashDatabase.init(context, "next-account-entropy")

    @Before
    fun setUp() {
        openFirst()
    }

    @After
    fun tearDown() {
        sessions.forEach { it.cancel() }
        FlipcashDatabase.closeDb()
    }

    /** Signing out leaves the database open; the next sign-in is what replaces it. */
    private fun signOut() {
        signedIn = null
    }

    /** Signing in opens the account's database before it sets the account's id. */
    private fun signInNext() {
        signOut()
        openNext()
        signedIn = next
    }

    private fun signInFirstAgain() {
        signOut()
        openFirst()
        signedIn = first
    }

    /** The chat's row in the open database, holding the event [cursor] it has synced to. */
    private suspend fun storeChat(cursor: Long) = database.chatMetadataDao().upsert(
        ChatMetadataEntity(
            chatIdHex = chatHex,
            chatType = "GROUP",
            lastActivityEpochMs = 0,
            lastMessageId = null,
            latestEventSequence = cursor,
        ),
    )

    private fun text(messageId: Long, id: ClientMessageId?) = ChatMessage(
        messageId = messageId,
        senderId = first,
        content = listOf(MessageContent.Text("hello")),
        timestamp = Instant.fromEpochMilliseconds(messageId * 1_000),
        unreadSeq = messageId,
        eventSequence = messageId,
        clientMessageId = id,
    )

    /** The cash message a payment leaves in the chat, which the load after it brings back. */
    private fun cash(messageId: Long) = text(messageId, id = null).copy(
        content = listOf(MessageContent.Cash(first, Fiat(1.0, CurrencyCode.USD), Mint.usdf)),
    )

    private suspend fun row(id: ClientMessageId) = dao.getByClientId(chatHex, mapper.clientMessageIdHex(id))

    /** What the open database holds of the chat: a write that reached it changes one of these. */
    private data class Stored(
        val messageIds: List<Long>,
        val cursor: Long?,
        val lastMessageId: Long?,
        val lastActivity: Long?,
        val gap: Pair<Long, Long>?,
    )

    private suspend fun stored(): Stored {
        val chat = database.chatMetadataDao().getById(chatHex)
        return Stored(
            messageIds = dao.getNewestMessageIds(chatHex, 100).sorted(),
            cursor = chat?.latestEventSequence,
            lastMessageId = chat?.lastMessageId,
            lastActivity = chat?.lastActivityEpochMs,
            gap = database.chatHistoryGapDao().get(chatHex)?.let { it.afterId to it.beforeId },
        )
    }

    private val untouched = Stored(messageIds = emptyList(), cursor = 0, lastMessageId = null, lastActivity = 0, gap = null)

    /** One row of the chat as the transcript draws it. */
    private data class Row(val messageId: Long, val clientIdHex: String?, val status: MessageStatus)

    /**
     * Every row the open database holds of the chat. [stored] reads the server's ids only, so a
     * send's placeholder, whose id is negative until the server answers, shows up here alone.
     */
    private suspend fun transcript(): List<Row> =
        dao.getSince(chatHex, Long.MIN_VALUE).map { Row(it.messageId, it.pendingClientIdHex, it.status) }

    private val sentOnce get() = listOf(Row(5, inviteHex, MessageStatus.SENT))

    /** One request the test answers when it chooses. */
    private class Held<T> {
        val asked = CompletableDeferred<Unit>()
        val answer = CompletableDeferred<T>()

        suspend fun answered(): T {
            asked.complete(Unit)
            return answer.await()
        }
    }

    // region the load after a payment: newest page

    private fun holdNewestPage(): Held<Result<List<ChatMessage>>> = Held<Result<List<ChatMessage>>>().also { held ->
        coEvery { controller.getMessages(chatId, any(), any()) } coAnswers { held.answered() }
    }

    @Test
    fun `a newest page answered after the next account signed in is stored in neither database`() = runTest {
        storeChat(cursor = 0)
        val page = holdNewestPage()
        val carried = mutableListOf<Long>()

        val load = async { delegate.loadNewestPage(chatId) { carried += it } }
        page.asked.await()
        signInNext()
        storeChat(cursor = 0)
        page.answer.complete(Result.success(listOf(cash(5))))

        val loaded = load.await()

        // Nothing of the first account's page reached the next account, in Room or in memory.
        assertEquals(untouched, stored())
        assertTrue(carried.isEmpty())
        assertFalse(loaded, "the page was not stored, so the load did not succeed")

        signInFirstAgain()
        // The first account's chat is as it was before the load, so its next load starts over.
        assertEquals(untouched, stored())

        coEvery { controller.getMessages(chatId, any(), any()) } returns Result.success(listOf(cash(5)))
        assertTrue(delegate.loadNewestPage(chatId))
        assertEquals(listOf(5L), stored().messageIds)
        assertEquals(5L, stored().cursor)
    }

    @Test
    fun `a newest page answered after the first account came back is not stored for the account between`() = runTest {
        storeChat(cursor = 0)
        val page = holdNewestPage()

        val load = async { delegate.loadNewestPage(chatId) }
        page.asked.await()
        signInNext()
        storeChat(cursor = 0)
        signInFirstAgain()
        page.answer.complete(Result.success(listOf(cash(5))))
        load.await()

        signInNext()
        assertEquals(untouched, stored())
    }

    @Test
    fun `a newest page answered while the same account is signed in is stored`() = runTest {
        storeChat(cursor = 0)
        val page = holdNewestPage()
        val carried = mutableListOf<Long>()

        val load = async { delegate.loadNewestPage(chatId) { carried += it } }
        page.asked.await()
        page.answer.complete(Result.success(listOf(cash(5))))

        assertTrue(load.await())
        assertEquals(listOf(5L), stored().messageIds)
        assertEquals(5L, stored().cursor)
        assertEquals(5L, stored().lastMessageId)
        assertEquals(listOf(5L), carried)
    }

    @Test
    fun `a newest page answered after the account signed out is stored in its own database`() = runTest {
        storeChat(cursor = 0)
        val page = holdNewestPage()

        val load = async { delegate.loadNewestPage(chatId) }
        page.asked.await()
        // Nobody has signed in since, so the database open is still the first account's.
        signOut()
        page.answer.complete(Result.success(listOf(cash(5))))

        assertTrue(load.await())
        assertEquals(listOf(5L), stored().messageIds)

        signInNext()
        storeChat(cursor = 0)
        assertEquals(untouched, stored())
    }

    // endregion

    // region the load after a payment: delta, once the chat has a cursor

    private fun holdDelta(after: Long): Held<DeltaUpdate> = Held<DeltaUpdate>().also { held ->
        every { controller.getDelta(chatId, after, any()) } returns flow { emit(Result.success(held.answered())) }
    }

    /**
     * A chat session's scope. It runs on real threads, as the app's does: a sync gives up after a
     * time limit, and on the test's clock that limit would pass while the test waits on Room,
     * ending the sync before its answer arrives.
     */
    private fun session() = CoroutineScope(Dispatchers.IO + SupervisorJob()).also { sessions += it }

    private val sessions = mutableListOf<CoroutineScope>()

    private val delta = DeltaUpdate(messages = listOf(cash(5)), latestSequence = 5, checkpointSequence = 5)
    private val syncedToThree = untouched.copy(cursor = 3)

    @Test
    fun `a delta answered after the next account signed in is stored in neither database`() = runTest {
        storeChat(cursor = 3)
        val held = holdDelta(after = 3)
        events.initialize(session())

        val sync = async { events.performDeltaSync(chatId) }
        held.asked.await()
        // The first account's session is still winding down when the next account's begins.
        signInNext()
        storeChat(cursor = 0)
        events.initialize(session())
        held.answer.complete(delta)

        val reachedHead = sync.await()

        assertEquals(untouched, stored())
        assertFalse(reachedHead, "the delta was not stored, so the sync did not reach the head")

        signInFirstAgain()
        // The first account still holds the cursor it asked from, so its next sync asks again.
        assertEquals(syncedToThree, stored())
    }

    @Test
    fun `a delta whose session ended before the next account signed in is stored in neither database`() = runTest {
        storeChat(cursor = 3)
        val held = holdDelta(after = 3)
        val firstSession = session()
        events.initialize(firstSession)

        val sync = async { events.performDeltaSync(chatId) }
        held.asked.await()
        // Signing out tears the chat session down: its scope is cancelled and its syncs cleared.
        signOut()
        firstSession.coroutineContext.job.cancelAndJoin()
        events.clearAll()
        signInNext()
        storeChat(cursor = 0)
        events.initialize(session())
        held.answer.complete(delta)

        assertFalse(sync.await())
        assertEquals(untouched, stored())

        signInFirstAgain()
        assertEquals(syncedToThree, stored())
    }

    @Test
    fun `a delta answered while the same account is signed in is stored`() = runTest {
        storeChat(cursor = 3)
        val held = holdDelta(after = 3)
        events.initialize(session())

        val sync = async { events.performDeltaSync(chatId) }
        held.asked.await()
        held.answer.complete(delta)

        assertTrue(sync.await())
        assertEquals(listOf(5L), stored().messageIds)
        assertEquals(5L, stored().cursor)
    }

    // endregion

    // region a one-shot send answered after the next account signed in

    private fun holdSend(): Held<Result<ChatMessage>> = Held<Result<ChatMessage>>().also { held ->
        coEvery { controller.sendMessage(chatId, any(), any(), any()) } coAnswers { held.answered() }
    }

    private val accepted: Result<ChatMessage> get() = Result.success(text(5, invite))
    private val denied: Result<ChatMessage> = Result.failure(SendMessageError.Denied())

    @Test
    fun `an invite the server accepted after the next account signed in is sent once the sender is back`() = runTest {
        storeChat(cursor = 0)
        val send = holdSend()

        val posted = async { delegate.postOnce(chatId, "hello", invite) }
        send.asked.await()
        signInNext()
        storeChat(cursor = 0)
        send.answer.complete(accepted)
        posted.await()

        // The next account's login recovery runs with the answer already in: nothing of it is theirs.
        delegate.recoverInterruptedSends()
        assertNull(row(invite))
        assertEquals(untouched, stored())

        signInFirstAgain()
        delegate.recoverInterruptedSends()

        val row = assertNotNull(row(invite))
        assertEquals(MessageStatus.SENT, row.status)
        assertEquals(5L, row.messageId)
        // Sent, so asking again posts nothing.
        assertTrue(delegate.postOnce(chatId, "hello", invite))
        coVerify(exactly = 1) { controller.sendMessage(chatId, any(), any(), any()) }
    }

    @Test
    fun `an invite the server refused after the next account signed in leaves no row once the sender is back`() = runTest {
        storeChat(cursor = 0)
        val send = holdSend()

        val posted = async { delegate.postOnce(chatId, "hello", invite) }
        send.asked.await()
        signInNext()
        storeChat(cursor = 0)
        send.answer.complete(denied)

        assertFalse(posted.await())
        delegate.recoverInterruptedSends()
        assertNull(row(invite))
        assertEquals(untouched, stored())

        signInFirstAgain()
        delegate.recoverInterruptedSends()

        // Not failed, which would offer a retry, and not left sending: the send is over and was refused.
        assertNull(row(invite))
        assertEquals(emptyList(), stored().messageIds)
        coVerify(exactly = 1) { controller.sendMessage(chatId, any(), any(), any()) }
    }

    @Test
    fun `an invite accepted after the sender came back is never failed and ends sent`() = runTest {
        storeChat(cursor = 0)
        val send = holdSend()

        val posted = async { delegate.postOnce(chatId, "hello", invite) }
        send.asked.await()
        signInNext()
        storeChat(cursor = 0)
        signInFirstAgain()
        delegate.recoverInterruptedSends()

        // The request is still out: its row is not an interrupted send, and offers no retry.
        assertEquals(MessageStatus.SENDING_ONCE, row(invite)?.status)

        send.answer.complete(accepted)
        assertTrue(posted.await())

        val row = assertNotNull(row(invite))
        assertEquals(MessageStatus.SENT, row.status)
        assertEquals(5L, row.messageId)
        coVerify(exactly = 1) { controller.sendMessage(chatId, any(), any(), any()) }

        signInNext()
        assertEquals(untouched, stored())
    }

    @Test
    fun `an invite refused after the sender came back is never failed and leaves no row`() = runTest {
        storeChat(cursor = 0)
        val send = holdSend()

        val posted = async { delegate.postOnce(chatId, "hello", invite) }
        send.asked.await()
        signInNext()
        storeChat(cursor = 0)
        signInFirstAgain()
        delegate.recoverInterruptedSends()

        assertEquals(MessageStatus.SENDING_ONCE, row(invite)?.status)

        send.answer.complete(denied)
        assertFalse(posted.await())

        assertNull(row(invite))
        coVerify(exactly = 1) { controller.sendMessage(chatId, any(), any(), any()) }

        signInNext()
        assertEquals(untouched, stored())
    }

    @Test
    fun `an invite answered after the next account signed in does not spare the sender's interrupted sends`() = runTest {
        storeChat(cursor = 0)
        // A send the previous process left in flight: nothing will ever answer it.
        messages.insertPending(chatId, listOf(MessageContent.Text("earlier")), first, other, ordinal = 0)
        val send = holdSend()

        val posted = async { delegate.postOnce(chatId, "hello", invite) }
        send.asked.await()
        signInNext()
        send.answer.complete(accepted)
        posted.await()
        signInFirstAgain()
        delegate.recoverInterruptedSends()

        assertEquals(MessageStatus.FAILED, row(other)?.status)
        assertEquals(MessageStatus.SENT, row(invite)?.status)
    }

    // endregion

    // region a one-shot send answered while the sender's database is closed, or lost with the process

    /** The next account's sign-in, stopped between closing the sender's database and opening its own. */
    private inner class Replacing(private val open: CountDownLatch, private val swap: Deferred<Boolean>) {
        /** Opens the next database and signs the account in; false if the stop timed out first. */
        suspend fun finish(): Boolean {
            open.countDown()
            return swap.await()
        }
    }

    /**
     * Signs the sender out and starts the next account's sign-in, returning once
     * [FlipcashDatabase.init] has closed the sender's database and is about to build the next one.
     * Until [Replacing.finish], the closed database is still the one [FlipcashDatabase.getInstance]
     * returns and nobody is signed in.
     */
    private suspend fun CoroutineScope.closeFirstAndHoldNext(): Replacing {
        signOut()
        val closed = CompletableDeferred<Unit>()
        val open = CountDownLatch(1)
        val swap = async(Dispatchers.IO) {
            var released = false
            FlipcashDatabase.init("next-account-entropy") { name ->
                closed.complete(Unit)
                released = open.await(30, TimeUnit.SECONDS)
                Room.databaseBuilder(context, FlipcashDatabase::class.java, name)
            }
            signedIn = next
            released
        }
        closed.await()
        return Replacing(open, swap)
    }

    /** What the next process starts with: the databases on disk and nothing the last one held in memory. */
    private inner class Restarted {
        val messages = ChatMessageDataSource(mapper, userManager, mockk(relaxed = true))
        val delegate = delegate(messages)
    }

    private fun endProcess(): Restarted {
        signOut()
        FlipcashDatabase.closeDb()
        return Restarted()
    }

    @Test
    fun `an invite accepted while the sender's database is closed and the next not open is sent once the sender is back`() = runTest {
        storeChat(cursor = 0)
        val send = holdSend()

        val posted = async { runCatching { delegate.postOnce(chatId, "hello", invite) } }
        send.asked.await()
        val replacing = closeFirstAndHoldNext()
        send.answer.complete(accepted)
        val result = posted.await()
        assertTrue(replacing.finish())
        storeChat(cursor = 0)

        delegate.recoverInterruptedSends()
        assertNull(row(invite))
        assertEquals(untouched, stored())

        signInFirstAgain()
        delegate.recoverInterruptedSends()

        val row = assertNotNull(row(invite))
        assertEquals(MessageStatus.SENT, row.status)
        assertEquals(5L, row.messageId)
        // The server took it, and the caller is told so rather than handed Room's refusal.
        assertEquals(Result.success(true), result)
        assertTrue(delegate.postOnce(chatId, "hello", invite))
        coVerify(exactly = 1) { controller.sendMessage(chatId, any(), any(), any()) }
    }

    @Test
    fun `an invite refused while the sender's database is closed and the next not open leaves no row once the sender is back`() = runTest {
        storeChat(cursor = 0)
        val send = holdSend()

        val posted = async { runCatching { delegate.postOnce(chatId, "hello", invite) } }
        send.asked.await()
        val replacing = closeFirstAndHoldNext()
        send.answer.complete(denied)
        val result = posted.await()
        assertTrue(replacing.finish())
        storeChat(cursor = 0)

        delegate.recoverInterruptedSends()
        assertNull(row(invite))
        assertEquals(untouched, stored())

        signInFirstAgain()
        delegate.recoverInterruptedSends()

        // Not failed, which would offer a retry of a send the server refused.
        assertNull(row(invite))
        assertEquals(emptyList(), stored().messageIds)
        assertEquals(Result.success(false), result)
        coVerify(exactly = 1) { controller.sendMessage(chatId, any(), any(), any()) }
    }

    @Test
    fun `an invite accepted while the sender's database is closed, then a restart, leaves no row to retry and syncs as sent`() = runTest {
        storeChat(cursor = 0)
        val send = holdSend()

        val posted = async { runCatching { delegate.postOnce(chatId, "hello", invite) } }
        send.asked.await()
        val replacing = closeFirstAndHoldNext()
        send.answer.complete(accepted)
        posted.await()
        assertTrue(replacing.finish())
        storeChat(cursor = 0)
        assertNull(row(invite))
        assertEquals(untouched, stored())

        val restarted = endProcess()
        signInFirstAgain()
        restarted.delegate.recoverInterruptedSends()

        // The answer went with the process. Nothing is left offering to send the invite again.
        assertNull(row(invite))

        // The sender's next sync brings the message the server took: stored once, as sent. The
        // offer that posted it went with the process and its id with it, so nothing posts again.
        restarted.messages.upsert(chatId, listOf(text(5, invite)))
        assertEquals(listOf(5L), stored().messageIds)
        assertEquals(MessageStatus.SENT, dao.getMessage(chatHex, 5)?.status)
        coVerify(exactly = 1) { controller.sendMessage(chatId, any(), any(), any()) }
    }

    @Test
    fun `an invite refused while the sender's database is closed, then a restart, leaves no row`() = runTest {
        storeChat(cursor = 0)
        val send = holdSend()

        val posted = async { runCatching { delegate.postOnce(chatId, "hello", invite) } }
        send.asked.await()
        val replacing = closeFirstAndHoldNext()
        send.answer.complete(denied)
        posted.await()
        assertTrue(replacing.finish())
        storeChat(cursor = 0)
        assertNull(row(invite))
        assertEquals(untouched, stored())

        val restarted = endProcess()
        signInFirstAgain()
        restarted.delegate.recoverInterruptedSends()

        assertNull(row(invite))
        assertEquals(emptyList(), stored().messageIds)
    }

    @Test
    fun `an invite accepted after the next account signed in, then a restart, leaves no row to retry and syncs as sent`() = runTest {
        storeChat(cursor = 0)
        val send = holdSend()

        val posted = async { delegate.postOnce(chatId, "hello", invite) }
        send.asked.await()
        signInNext()
        storeChat(cursor = 0)
        send.answer.complete(accepted)
        assertTrue(posted.await())
        assertNull(row(invite))
        assertEquals(untouched, stored())

        // The process ends holding the answer, before the sender signs in again.
        val restarted = endProcess()
        signInFirstAgain()
        restarted.delegate.recoverInterruptedSends()

        assertNull(row(invite))

        restarted.messages.upsert(chatId, listOf(text(5, invite)))
        assertEquals(listOf(5L), stored().messageIds)
        assertEquals(MessageStatus.SENT, dao.getMessage(chatHex, 5)?.status)
        coVerify(exactly = 1) { controller.sendMessage(chatId, any(), any(), any()) }
    }

    @Test
    fun `an invite refused after the next account signed in, then a restart, leaves no row`() = runTest {
        storeChat(cursor = 0)
        val send = holdSend()

        val posted = async { delegate.postOnce(chatId, "hello", invite) }
        send.asked.await()
        signInNext()
        storeChat(cursor = 0)
        send.answer.complete(denied)
        assertFalse(posted.await())
        assertNull(row(invite))
        assertEquals(untouched, stored())

        val restarted = endProcess()
        signInFirstAgain()
        restarted.delegate.recoverInterruptedSends()

        assertNull(row(invite))
        assertEquals(emptyList(), stored().messageIds)
    }

    /** The chat re-read that follows a refused send, which the test answers when it chooses. */
    private fun holdReread(): Held<Result<ChatMetadata>> = Held<Result<ChatMetadata>>().also { held ->
        coEvery { chats.getChat(chatId, any()) } coAnswers { held.answered() }
    }

    private val unreachable: Result<ChatMetadata> = Result.failure(IllegalStateException("offline"))

    @Test
    fun `an invite refused before the next account signed in, its chat re-read answered after, then a restart, leaves no row`() = runTest {
        storeChat(cursor = 0)
        coEvery { controller.sendMessage(chatId, any(), any(), any()) } returns denied
        val reread = holdReread()

        // Refused while the sender is still signed in; the re-read of the chat is out.
        val posted = async { delegate.postOnce(chatId, "hello", invite) }
        reread.asked.await()
        signInNext()
        storeChat(cursor = 0)
        reread.answer.complete(unreachable)
        assertFalse(posted.await())
        assertEquals(emptyList(), transcript())
        assertEquals(untouched, stored())

        // The process ends with the sender's database closed, and whatever it held in memory.
        val restarted = endProcess()
        signInFirstAgain()

        // Nothing of the refused invite is in the sender's transcript, before recovery or after.
        assertEquals(emptyList(), transcript())
        restarted.delegate.recoverInterruptedSends()
        assertEquals(emptyList(), transcript())
        coVerify(exactly = 1) { controller.sendMessage(chatId, any(), any(), any()) }
    }

    @Test
    fun `an invite refused before the next account signed in, whose process ended with its chat re-read out, leaves no row`() = runTest {
        storeChat(cursor = 0)
        coEvery { controller.sendMessage(chatId, any(), any(), any()) } returns denied
        val reread = holdReread()

        // Never answered: the process ends first, after the next account signed in.
        session().async { delegate.postOnce(chatId, "hello", invite) }
        reread.asked.await()
        signInNext()
        storeChat(cursor = 0)
        assertEquals(emptyList(), transcript())
        val restarted = endProcess()
        signInFirstAgain()

        assertEquals(emptyList(), transcript())
        restarted.delegate.recoverInterruptedSends()
        assertEquals(emptyList(), transcript())
        coVerify(exactly = 1) { controller.sendMessage(chatId, any(), any(), any()) }
    }

    @Test
    fun `an invite refused, whose process ended with its chat re-read out and no account switch, leaves no row`() = runTest {
        storeChat(cursor = 0)
        coEvery { controller.sendMessage(chatId, any(), any(), any()) } returns denied
        val reread = holdReread()

        session().async { delegate.postOnce(chatId, "hello", invite) }
        reread.asked.await()
        val restarted = endProcess()
        signInFirstAgain()

        assertEquals(emptyList(), transcript())
        restarted.delegate.recoverInterruptedSends()
        assertEquals(emptyList(), transcript())
    }

    @Test
    fun `an invite refused shows no row while its chat re-read is out, and none after`() = runTest {
        storeChat(cursor = 0)
        coEvery { controller.sendMessage(chatId, any(), any(), any()) } returns denied
        val reread = holdReread()

        val posted = async { delegate.postOnce(chatId, "hello", invite) }
        reread.asked.await()
        // The send is over and was refused: its row is gone before the chat is read again.
        assertEquals(emptyList(), transcript())

        reread.answer.complete(unreachable)
        assertFalse(posted.await())
        assertEquals(emptyList(), transcript())
        delegate.recoverInterruptedSends()
        // Nothing failed is left offering a retry, and nothing posts again.
        assertEquals(emptyList(), transcript())
        coVerify(exactly = 1) { controller.sendMessage(chatId, any(), any(), any()) }
    }

    @Test
    fun `an invite refused before the next account signed in, its chat re-read answered after, leaves no row in either database`() = runTest {
        storeChat(cursor = 0)
        coEvery { controller.sendMessage(chatId, any(), any(), any()) } returns denied
        val reread = holdReread()

        val posted = async { delegate.postOnce(chatId, "hello", invite) }
        reread.asked.await()
        signInNext()
        storeChat(cursor = 0)
        reread.answer.complete(unreachable)
        assertFalse(posted.await())
        delegate.recoverInterruptedSends()
        assertEquals(emptyList(), transcript())
        assertEquals(untouched, stored())

        // The same process, so what it held for the sender is still there to apply.
        signInFirstAgain()
        assertEquals(emptyList(), transcript())
        delegate.recoverInterruptedSends()
        assertEquals(emptyList(), transcript())
    }

    @Test
    fun `an invite whose process ended with the request out leaves no row to retry`() = runTest {
        storeChat(cursor = 0)
        val send = holdSend()

        // Never answered: the process ends first.
        session().async { delegate.postOnce(chatId, "hello", invite) }
        send.asked.await()
        val restarted = endProcess()
        signInFirstAgain()
        restarted.delegate.recoverInterruptedSends()

        assertNull(row(invite))
        assertEquals(emptyList(), stored().messageIds)
    }

    @Test
    fun `an invite posted again after a restart, over the row the last process left, is stored once`() = runTest {
        storeChat(cursor = 0)
        val send = holdSend()

        session().async { delegate.postOnce(chatId, "hello", invite) }
        send.asked.await()
        val restarted = endProcess()
        signInFirstAgain()

        // The flow's Try Again, before any recovery has run: the same text under the same id.
        coEvery { controller.sendMessage(chatId, any(), any(), any()) } returns accepted
        assertTrue(restarted.delegate.postOnce(chatId, "hello", invite))

        assertEquals(MessageStatus.SENT, row(invite)?.status)
        assertEquals(listOf(5L), stored().messageIds)
        // Every row, before the recovery sweep could remove a second one.
        assertEquals(sentOnce, transcript())
        restarted.delegate.recoverInterruptedSends()
        assertEquals(MessageStatus.SENT, row(invite)?.status)
        assertEquals(listOf(5L), stored().messageIds)
        assertEquals(sentOnce, transcript())
    }

    /**
     * The row a process that ended mid-invite leaves, placed at [atMs]. Written directly so its
     * time is fixed: the post after it runs on the device's clock, which is far later, where two
     * real posts can share a millisecond and so a placeholder id.
     */
    private suspend fun leftByAnEarlierProcess(atMs: Long) = dao.insert(
        mapper.toPendingEntity(chatHex, listOf(MessageContent.Text("hello")), first, invite)
            .copy(messageId = -atMs, timestampEpochMs = atMs, status = MessageStatus.SENDING_ONCE),
    )

    @Test
    fun `an invite posted again at a later time than the row an earlier process left has one row before any sweep`() = runTest {
        storeChat(cursor = 0)
        leftByAnEarlierProcess(atMs = 1_000)
        val send = holdSend()

        val posted = async { delegate.postOnce(chatId, "hello", invite) }
        send.asked.await()

        // While the request is out: the one row, holding the invite's id.
        val sending = transcript()
        assertEquals(listOf(inviteHex to MessageStatus.SENDING_ONCE), sending.map { it.clientIdHex to it.status })
        assertTrue(sending.all { it.messageId < -1_000 }, "the row is this post's, not the one left behind")

        send.answer.complete(accepted)
        assertTrue(posted.await())
        assertEquals(sentOnce, transcript())

        delegate.recoverInterruptedSends()
        assertEquals(sentOnce, transcript())
        // Sent, so asking again posts nothing and writes nothing.
        assertTrue(delegate.postOnce(chatId, "hello", invite))
        assertEquals(sentOnce, transcript())
        coVerify(exactly = 1) { controller.sendMessage(chatId, any(), any(), any()) }
    }

    @Test
    fun `an invite refused when posted again at a later time than the row an earlier process left has no row before any sweep`() = runTest {
        storeChat(cursor = 0)
        leftByAnEarlierProcess(atMs = 1_000)
        coEvery { controller.sendMessage(chatId, any(), any(), any()) } returns denied

        assertFalse(delegate.postOnce(chatId, "hello", invite))

        assertEquals(emptyList(), transcript())
        delegate.recoverInterruptedSends()
        assertEquals(emptyList(), transcript())
        coVerify(exactly = 1) { controller.sendMessage(chatId, any(), any(), any()) }
    }

    // endregion

    // region controls: no account switch

    @Test
    fun `an invite the server accepted with no account switch is sent`() = runTest {
        storeChat(cursor = 0)
        coEvery { controller.sendMessage(chatId, any(), any(), any()) } returns accepted

        assertTrue(delegate.postOnce(chatId, "hello", invite))

        val row = assertNotNull(row(invite))
        assertEquals(MessageStatus.SENT, row.status)
        assertEquals(5L, row.messageId)
        delegate.recoverInterruptedSends()
        assertEquals(MessageStatus.SENT, row(invite)?.status)
    }

    @Test
    fun `an invite the server refused with no account switch leaves no row`() = runTest {
        storeChat(cursor = 0)
        coEvery { controller.sendMessage(chatId, any(), any(), any()) } returns denied

        assertFalse(delegate.postOnce(chatId, "hello", invite))

        assertNull(row(invite))
        delegate.recoverInterruptedSends()
        assertNull(row(invite))
    }

    @Test
    fun `a send no request is out for is failed at the next login`() = runTest {
        storeChat(cursor = 0)
        // What a process that died mid-send leaves: the row, and nothing in memory.
        messages.insertPending(chatId, listOf(MessageContent.Text("hello")), first, invite, ordinal = 0)

        delegate.recoverInterruptedSends()

        assertEquals(MessageStatus.FAILED, row(invite)?.status)
    }

    // endregion
}
