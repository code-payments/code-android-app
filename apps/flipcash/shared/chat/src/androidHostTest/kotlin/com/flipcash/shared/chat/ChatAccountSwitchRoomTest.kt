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
import com.getcode.opencode.model.accounts.AccountCluster
import com.getcode.opencode.model.core.ID
import com.getcode.opencode.model.financial.CurrencyCode
import com.getcode.opencode.model.financial.Fiat
import com.getcode.solana.keys.Mint
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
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
import kotlinx.coroutines.test.TestScope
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
 * Two real databases stand for the two accounts, with the real data sources and delegates; only
 * the network is faked, and each test holds one answer back until it has switched accounts. Both
 * accounts are in the chat, so a write that reaches the wrong database shows up there as a row or
 * a moved cursor. The first account's database is then opened again and its rows are read too.
 */
@RunWith(RobolectricTestRunner::class)
class ChatAccountSwitchRoomTest {

    private val mapper = ChatEntityMapper()
    private val first = listOf<Byte>(1, 2, 3)
    private val next = listOf<Byte>(4, 5, 6)
    private var signedIn: List<Byte>? = first

    // What the signer is set up with, which sign-in does before it opens the database.
    private var entropy: String? = FIRST_ENTROPY
    private var cluster: AccountCluster? = mockk()
    private val userManager = mockk<UserManager>(relaxed = true) {
        every { accountId } answers { signedIn }
        every { entropy } answers { this@ChatAccountSwitchRoomTest.entropy }
        every { accountCluster } answers { cluster }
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

    private fun openFirst() = FlipcashDatabase.init(context, FIRST_ENTROPY)
    private fun openNext() = FlipcashDatabase.init(context, NEXT_ENTROPY)

    /** Sets up the signer for [entropy], as `UserManager.establish` does: a new key every time. */
    private fun establish(entropy: String) {
        this.entropy = entropy
        cluster = mockk()
    }

    @Before
    fun setUp() = openFirst()

    @After
    fun tearDown() {
        sessions.forEach { it.cancel() }
        FlipcashDatabase.closeDb()
    }

    /** Signing out leaves the database open; the next sign-in is what replaces it. */
    private fun signOut() {
        signedIn = null
        entropy = null
        cluster = null
    }

    /** Signing in sets up the signer, then opens the account's database, then sets the account's id. */
    private suspend fun signInNext() {
        signOut()
        establish(NEXT_ENTROPY)
        openNext()
        signedIn = next
        storeChat(cursor = 0)
    }

    private fun signInFirstAgain() {
        signOut()
        establish(FIRST_ENTROPY)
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

    /** A test of the first account's chat, stored with the event [cursor] it has synced to. */
    private fun chatTest(cursor: Long = 0, body: suspend TestScope.() -> Unit) = runTest {
        storeChat(cursor)
        body()
    }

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

    /** [request] made with its answer [held] back, returned once the server has been asked. */
    private suspend fun <A, R> CoroutineScope.asked(held: Held<A>, request: suspend () -> R): Pair<Held<A>, Deferred<R>> {
        val running = async { request() }
        held.asked.await()
        return held to running
    }

    // region the load after a payment: newest page

    private fun holdNewestPage(): Held<Result<List<ChatMessage>>> = Held<Result<List<ChatMessage>>>().also { held ->
        coEvery { controller.getMessages(chatId, any(), any()) } coAnswers { held.answered() }
    }

    @Test
    fun `a newest page answered after the next account signed in is stored in neither database`() = chatTest {
        val carried = mutableListOf<Long>()
        val (page, load) = asked(holdNewestPage()) { delegate.loadNewestPage(chatId) { carried += it } }
        signInNext()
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
    fun `a newest page answered after the first account came back is not stored for the account between`() = chatTest {
        val (page, load) = asked(holdNewestPage()) { delegate.loadNewestPage(chatId) }
        signInNext()
        signInFirstAgain()
        page.answer.complete(Result.success(listOf(cash(5))))
        load.await()

        signInNext()
        assertEquals(untouched, stored())
    }

    @Test
    fun `a newest page answered while the same account is signed in is stored`() = chatTest {
        val carried = mutableListOf<Long>()
        val (page, load) = asked(holdNewestPage()) { delegate.loadNewestPage(chatId) { carried += it } }
        page.answer.complete(Result.success(listOf(cash(5))))

        assertTrue(load.await())
        assertEquals(listOf(5L), stored().messageIds)
        assertEquals(5L, stored().cursor)
        assertEquals(5L, stored().lastMessageId)
        assertEquals(listOf(5L), carried)
    }

    @Test
    fun `a newest page answered after the account signed out is stored in its own database`() = chatTest {
        val (page, load) = asked(holdNewestPage()) { delegate.loadNewestPage(chatId) }
        // Nobody has signed in since, so the database open is still the first account's.
        signOut()
        page.answer.complete(Result.success(listOf(cash(5))))

        assertTrue(load.await())
        assertEquals(listOf(5L), stored().messageIds)

        signInNext()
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

    /** A delta the first account's session asked for, answered once [switch] has signed the next account in. */
    private fun deltaAnsweredAfter(switch: suspend (firstSession: CoroutineScope) -> Unit) = chatTest(cursor = 3) {
        val firstSession = session()
        events.initialize(firstSession)
        val (held, sync) = asked(holdDelta(after = 3)) { events.performDeltaSync(chatId) }
        switch(firstSession)
        events.initialize(session())
        held.answer.complete(delta)

        assertFalse(sync.await(), "the delta was not stored, so the sync did not reach the head")
        assertEquals(untouched, stored())

        signInFirstAgain()
        // The first account still holds the cursor it asked from, so its next sync asks again.
        assertEquals(syncedToThree, stored())
    }

    // The first account's session is still winding down when the next account's begins.
    @Test
    fun `a delta answered after the next account signed in is stored in neither database`() = deltaAnsweredAfter { signInNext() }

    @Test
    fun `a delta whose session ended before the next account signed in is stored in neither database`() = deltaAnsweredAfter {
        // Signing out tears the chat session down: its scope is cancelled and its syncs cleared.
        signOut()
        it.coroutineContext.job.cancelAndJoin()
        events.clearAll()
        signInNext()
    }

    @Test
    fun `a delta answered while the same account is signed in is stored`() = chatTest(cursor = 3) {
        events.initialize(session())
        val (held, sync) = asked(holdDelta(after = 3)) { events.performDeltaSync(chatId) }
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

    /** The invite posted with the server's answer held back; an exception is its result, not the test's. */
    private suspend fun CoroutineScope.inviteOut() =
        asked(holdSend()) { runCatching { delegate.postOnce(chatId, "hello", invite) } }

    private val accepted: Result<ChatMessage> get() = Result.success(text(5, invite))
    private val denied: Result<ChatMessage> = Result.failure(SendMessageError.Denied())

    private fun answerOf(accepts: Boolean) = if (accepts) accepted else denied

    /** The invite's row once its send is settled: sent under the server's id if accepted, none if refused. */
    private suspend fun assertSettled(accepts: Boolean) {
        if (accepts) {
            val row = assertNotNull(row(invite))
            assertEquals(MessageStatus.SENT, row.status)
            assertEquals(5L, row.messageId)
        } else {
            // Not failed, which would offer a retry of a send the server refused.
            assertNull(row(invite))
            assertEquals(emptyList(), stored().messageIds)
        }
    }

    /**
     * The invite answered in the next account's sign-in: after the whole sign-in, or, with
     * [senderDatabaseClosed], between the sender's database closing and the next one opening.
     */
    private suspend fun CoroutineScope.answerInTheSwitch(accepts: Boolean, senderDatabaseClosed: Boolean) {
        val (send, posted) = inviteOut()
        val openNext = if (senderDatabaseClosed) closeFirstAndHoldNext() else null
        if (openNext == null) signInNext()
        send.answer.complete(answerOf(accepts))
        // The server's answer reaches the caller rather than Room's refusal.
        assertEquals(Result.success(accepts), posted.await())
        if (openNext != null) assertTrue(openNext(), "the stopped sign-in was let go by its timeout")
    }

    private fun answeredInTheSwitch(accepts: Boolean, senderDatabaseClosed: Boolean = false) = chatTest {
        answerInTheSwitch(accepts, senderDatabaseClosed)
        // The next account's login recovery runs with the answer already in: nothing of it is theirs.
        delegate.recoverInterruptedSends()
        assertNull(row(invite))
        assertEquals(untouched, stored())

        signInFirstAgain()
        delegate.recoverInterruptedSends()

        assertSettled(accepts)
        // Sent, so asking again posts nothing.
        if (accepts) assertTrue(delegate.postOnce(chatId, "hello", invite))
        coVerify(exactly = 1) { controller.sendMessage(chatId, any(), any(), any()) }
    }

    @Test
    fun `an invite the server accepted after the next account signed in is sent once the sender is back`() =
        answeredInTheSwitch(accepts = true)

    @Test
    fun `an invite the server refused after the next account signed in leaves no row once the sender is back`() =
        answeredInTheSwitch(accepts = false)

    private fun answeredAfterTheSenderCameBack(accepts: Boolean) = chatTest {
        val (send, posted) = inviteOut()
        signInNext()
        signInFirstAgain()
        delegate.recoverInterruptedSends()

        // The request is still out: its row is not an interrupted send, and offers no retry.
        assertEquals(MessageStatus.SENDING_ONCE, row(invite)?.status)

        send.answer.complete(answerOf(accepts))
        assertEquals(Result.success(accepts), posted.await())

        assertSettled(accepts)
        coVerify(exactly = 1) { controller.sendMessage(chatId, any(), any(), any()) }

        signInNext()
        assertEquals(untouched, stored())
    }

    @Test
    fun `an invite accepted after the sender came back is never failed and ends sent`() =
        answeredAfterTheSenderCameBack(accepts = true)

    @Test
    fun `an invite refused after the sender came back is never failed and leaves no row`() =
        answeredAfterTheSenderCameBack(accepts = false)

    @Test
    fun `an invite answered after the next account signed in does not spare the sender's interrupted sends`() = chatTest {
        // A send the previous process left in flight: nothing will ever answer it.
        messages.insertPending(chatId, listOf(MessageContent.Text("earlier")), first, other, ordinal = 0)
        val (send, posted) = inviteOut()
        signInNext()
        send.answer.complete(accepted)
        assertEquals(Result.success(true), posted.await())
        signInFirstAgain()
        delegate.recoverInterruptedSends()

        assertEquals(MessageStatus.FAILED, row(other)?.status)
        assertEquals(MessageStatus.SENT, row(invite)?.status)
    }

    // endregion

    // region a one-shot send answered while the sender's database is closed, or lost with the process

    /**
     * Signs the sender out and starts the next account's sign-in, returning once
     * [FlipcashDatabase.init] has closed the sender's database and is about to build the next one.
     * Until the returned call nobody is signed in, and [FlipcashDatabase.getInstance] still returns
     * the closed one. The call opens the next and signs the account in; false if the stop timed out.
     */
    private suspend fun CoroutineScope.closeFirstAndHoldNext(): suspend () -> Boolean {
        signOut()
        establish(NEXT_ENTROPY)
        val closed = CompletableDeferred<Unit>()
        val open = CountDownLatch(1)
        val swap = async(Dispatchers.IO) {
            var released = false
            FlipcashDatabase.init(NEXT_ENTROPY) { name ->
                closed.complete(Unit)
                released = open.await(30, TimeUnit.SECONDS)
                Room.databaseBuilder(context, FlipcashDatabase::class.java, name)
            }
            signedIn = next
            released
        }
        closed.await()
        return {
            open.countDown()
            swap.await().also { storeChat(cursor = 0) }
        }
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
    fun `an invite accepted while the sender's database is closed and the next not open is sent once the sender is back`() =
        answeredInTheSwitch(accepts = true, senderDatabaseClosed = true)

    @Test
    fun `an invite refused while the sender's database is closed and the next not open leaves no row once the sender is back`() =
        answeredInTheSwitch(accepts = false, senderDatabaseClosed = true)

    /**
     * The process ends holding the answer, before the sender signs in again: nothing is left to
     * retry, and the sender's next sync brings the message the server took, stored once as sent.
     */
    private suspend fun Restarted.recoverAndSync(accepts: Boolean) {
        signInFirstAgain()
        delegate.recoverInterruptedSends()
        assertNull(row(invite))
        if (accepts) {
            messages.upsert(chatId, listOf(text(5, invite)))
            assertEquals(listOf(5L), stored().messageIds)
            assertEquals(MessageStatus.SENT, dao.getMessage(chatHex, 5)?.status)
            coVerify(exactly = 1) { controller.sendMessage(chatId, any(), any(), any()) }
        } else {
            assertEquals(emptyList(), stored().messageIds)
        }
    }

    private fun answeredThenRestarted(accepts: Boolean, senderDatabaseClosed: Boolean) = chatTest {
        answerInTheSwitch(accepts, senderDatabaseClosed)
        assertNull(row(invite))
        assertEquals(untouched, stored())

        endProcess().recoverAndSync(accepts)
    }

    @Test
    fun `an invite accepted while the sender's database is closed, then a restart, leaves no row to retry and syncs as sent`() =
        answeredThenRestarted(accepts = true, senderDatabaseClosed = true)

    @Test
    fun `an invite refused while the sender's database is closed, then a restart, leaves no row`() =
        answeredThenRestarted(accepts = false, senderDatabaseClosed = true)

    @Test
    fun `an invite accepted after the next account signed in, then a restart, leaves no row to retry and syncs as sent`() =
        answeredThenRestarted(accepts = true, senderDatabaseClosed = false)

    @Test
    fun `an invite refused after the next account signed in, then a restart, leaves no row`() =
        answeredThenRestarted(accepts = false, senderDatabaseClosed = false)

    private val unreachable: Result<ChatMetadata> = Result.failure(IllegalStateException("offline"))

    /** The refusal of an invite, whose chat re-read the test then answers when it chooses. */
    private fun refusedWithRereadOut(): Held<Result<ChatMetadata>> = Held<Result<ChatMetadata>>().also { held ->
        coEvery { controller.sendMessage(chatId, any(), any(), any()) } returns denied
        coEvery { chats.getChat(chatId, any()) } coAnswers { held.answered() }
    }

    /**
     * An invite the server refused, with its chat re-read out when the next account signs in
     * ([switches]) and either answered afterwards or never ([answered]); the sender is then
     * signed in again, in the same process or after it [restarts]. The invite is in no transcript
     * at any point, so there is no retry to offer and no second send.
     */
    private fun refusedWithRereadOutWhen(switches: Boolean, answered: Boolean, restarts: Boolean) = chatTest {
        val reread = refusedWithRereadOut()
        // Never answered: the process ends first, so the post runs on a scope the test does not wait for.
        val posted = (if (answered) this else session()).async { delegate.postOnce(chatId, "hello", invite) }
        reread.asked.await()
        if (switches) signInNext()
        if (answered) {
            reread.answer.complete(unreachable)
            assertFalse(posted.await())
        }
        if (switches) {
            delegate.recoverInterruptedSends()
            assertEquals(untouched, stored())
        }
        assertEquals(emptyList(), transcript())

        val recovering = if (restarts) endProcess().delegate else delegate
        signInFirstAgain()
        assertEquals(emptyList(), transcript())
        recovering.recoverInterruptedSends()
        assertEquals(emptyList(), transcript())
        coVerify(exactly = 1) { controller.sendMessage(chatId, any(), any(), any()) }
    }

    @Test
    fun `an invite refused before the next account signed in, its chat re-read answered after, then a restart, leaves no row`() =
        refusedWithRereadOutWhen(switches = true, answered = true, restarts = true)

    @Test
    fun `an invite refused before the next account signed in, whose process ended with its chat re-read out, leaves no row`() =
        refusedWithRereadOutWhen(switches = true, answered = false, restarts = true)

    @Test
    fun `an invite refused, whose process ended with its chat re-read out and no account switch, leaves no row`() =
        refusedWithRereadOutWhen(switches = false, answered = false, restarts = true)

    @Test
    fun `an invite refused before the next account signed in, its chat re-read answered after, leaves no row in either database`() =
        refusedWithRereadOutWhen(switches = true, answered = true, restarts = false)

    @Test
    fun `an invite refused shows no row while its chat re-read is out, and none after`() = chatTest {
        val (reread, posted) = asked(refusedWithRereadOut()) { delegate.postOnce(chatId, "hello", invite) }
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

    /** The sender signed in again after a process that ended before the server answered its invite. */
    private suspend fun CoroutineScope.restartedWithTheRequestOut(): Restarted {
        session().inviteOut()
        return endProcess().also { signInFirstAgain() }
    }

    @Test
    fun `an invite whose process ended with the request out leaves no row to retry`() = chatTest {
        val restarted = restartedWithTheRequestOut()
        restarted.delegate.recoverInterruptedSends()

        assertNull(row(invite))
        assertEquals(emptyList(), stored().messageIds)
    }

    @Test
    fun `an invite posted again after a restart, over the row the last process left, is stored once`() = chatTest {
        val restarted = restartedWithTheRequestOut()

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
    fun `an invite posted again at a later time than the row an earlier process left has one row before any sweep`() = chatTest {
        leftByAnEarlierProcess(atMs = 1_000)
        val (send, posted) = inviteOut()

        // While the request is out: the one row, holding the invite's id.
        val sending = transcript()
        assertEquals(listOf(inviteHex to MessageStatus.SENDING_ONCE), sending.map { it.clientIdHex to it.status })
        assertTrue(sending.all { it.messageId < -1_000 }, "the row is this post's, not the one left behind")

        send.answer.complete(accepted)
        assertEquals(Result.success(true), posted.await())
        assertEquals(sentOnce, transcript())

        delegate.recoverInterruptedSends()
        assertEquals(sentOnce, transcript())
        // Sent, so asking again posts nothing and writes nothing.
        assertTrue(delegate.postOnce(chatId, "hello", invite))
        assertEquals(sentOnce, transcript())
        coVerify(exactly = 1) { controller.sendMessage(chatId, any(), any(), any()) }
    }

    @Test
    fun `an invite refused when posted again at a later time than the row an earlier process left has no row before any sweep`() = chatTest {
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

    private fun withNoAccountSwitch(accepts: Boolean) = chatTest {
        coEvery { controller.sendMessage(chatId, any(), any(), any()) } returns answerOf(accepts)

        assertEquals(accepts, delegate.postOnce(chatId, "hello", invite))

        assertSettled(accepts)
        delegate.recoverInterruptedSends()
        assertSettled(accepts)
    }

    @Test
    fun `an invite the server accepted with no account switch is sent`() = withNoAccountSwitch(accepts = true)

    @Test
    fun `an invite the server refused with no account switch leaves no row`() = withNoAccountSwitch(accepts = false)

    @Test
    fun `a send no request is out for is failed at the next login`() = chatTest {
        // What a process that died mid-send leaves: the row, and nothing in memory.
        messages.insertPending(chatId, listOf(MessageContent.Text("hello")), first, invite, ordinal = 0)

        delegate.recoverInterruptedSends()

        assertEquals(MessageStatus.FAILED, row(invite)?.status)
    }

    // endregion

    // region the signer set up before its database is open

    @Test
    fun `nothing is asked for while the open database is another account's`() = chatTest(cursor = 3) {
        coEvery { controller.getMessages(chatId, any(), any()) } returns Result.success(listOf(cash(5)))
        every { controller.getDelta(chatId, any(), any()) } returns flow { emit(Result.success(delta)) }
        events.initialize(session())

        // Sign-in has set the next account's signer up, and has not opened its database.
        establish(NEXT_ENTROPY)

        assertFalse(delegate.loadNewestPage(chatId))
        assertFalse(events.performDeltaSync(chatId))
        coVerify(exactly = 0) { controller.getMessages(any(), any(), any()) }
        verify(exactly = 0) { controller.getDelta(any(), any(), any()) }
        assertEquals(syncedToThree, stored())

        openNext()
        signedIn = next
        storeChat(cursor = 3)
        assertTrue(events.performDeltaSync(chatId))
        assertEquals(listOf(5L), stored().messageIds)
        signInFirstAgain()
        assertEquals(syncedToThree, stored())
    }

    @Test
    fun `an answer after the same account's signer was set up afresh is not stored`() = chatTest(cursor = 3) {
        val (page, load) = asked(holdNewestPage()) { delegate.loadNewestPage(chatId) }
        // A sign-in that failed and was undone sets the same account up again, and keeps its database.
        establish(FIRST_ENTROPY)
        page.answer.complete(Result.success(listOf(cash(5))))
        assertFalse(load.await())

        events.initialize(session())
        val (held, sync) = asked(holdDelta(after = 3)) { events.performDeltaSync(chatId) }
        establish(FIRST_ENTROPY)
        held.answer.complete(delta)
        assertFalse(sync.await())

        assertEquals(syncedToThree, stored())
    }

    @Test
    fun `nothing is asked for while no database is open`() = chatTest {
        coEvery { controller.getMessages(chatId, any(), any()) } returns Result.success(listOf(cash(5)))
        every { controller.getDelta(chatId, any(), any()) } returns flow { emit(Result.success(delta)) }
        events.initialize(session())
        FlipcashDatabase.closeDb()

        assertFalse(delegate.loadNewestPage(chatId))
        assertFalse(events.performDeltaSync(chatId))
        coVerify(exactly = 0) { controller.getMessages(any(), any(), any()) }
        verify(exactly = 0) { controller.getDelta(any(), any(), any()) }

        // The signer's own database opening is what lets the next sync ask.
        openFirst()
        assertTrue(delegate.loadNewestPage(chatId))
        assertEquals(listOf(5L), stored().messageIds)
    }

    @Test
    fun `nothing is asked for when the signer is replaced while it is being pinned`() = chatTest {
        coEvery { controller.getMessages(chatId, any(), any()) } returns Result.success(listOf(cash(5)))
        // The account is set up again, with the same entropy and its database kept, after its signer was read.
        var reads = 0
        every { userManager.entropy } answers {
            this@ChatAccountSwitchRoomTest.entropy.also { if (++reads == 2) cluster = mockk() }
        }

        assertFalse(delegate.loadNewestPage(chatId))
        coVerify(exactly = 0) { controller.getMessages(any(), any(), any()) }
        assertEquals(untouched, stored())
    }

    // endregion

    // region two accounts' sends under one client id

    private suspend fun oneShotOf(owner: ID) = messages.insertPending(
        chatId, listOf(MessageContent.Text("hello")), owner, invite, ordinal = 0,
        store = messages.storeOf(owner), oneShot = true,
    )

    @Test
    fun `a send in flight for another account does not spare the signed-in account's row of the same id`() = chatTest {
        signInNext()

        oneShotOf(next)
        messages.pairByEchoOnly(first, invite)
        messages.failInterruptedSends()
        assertNull(row(invite), "the row was left by a process that is gone")

        oneShotOf(next)
        messages.pairByEchoOnly(next, invite)
        messages.failInterruptedSends()
        assertNotNull(row(invite), "its own send is still out")
    }

    @Test
    fun `an answer held for another account does not spare the signed-in account's row of the same id`() = chatTest {
        val (send, posted) = inviteOut()
        signInNext()
        send.answer.complete(accepted)
        assertEquals(Result.success(true), posted.await())

        oneShotOf(next)
        delegate.recoverInterruptedSends()

        assertNull(row(invite))
    }

    // endregion

    private companion object {
        // The database name comes from the first six bytes, so these differ there.
        const val FIRST_ENTROPY = "first-account-entropy"
        const val NEXT_ENTROPY = "next-account-entropy"
    }
}
