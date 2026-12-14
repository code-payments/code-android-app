package com.flipcash.app.persistence.sources

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.flipcash.app.persistence.FlipcashDatabase
import com.flipcash.app.persistence.entities.MessageStatus
import com.flipcash.app.persistence.init
import com.flipcash.app.persistence.sources.mapper.chat.ChatEntityMapper
import com.flipcash.services.models.chat.ChatId
import com.flipcash.services.models.chat.ChatMessage
import com.flipcash.services.models.chat.ClientMessageId
import com.flipcash.services.models.chat.MessageContent
import com.flipcash.services.models.chat.MessagePointer
import com.flipcash.services.models.chat.PointerType
import com.flipcash.services.user.UserManager
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Instant

/**
 * A send's row is written before the request and settled after it, and an account can sign out
 * or be replaced in between. Two real databases stand for the two accounts, so a write that
 * reaches the wrong one shows up as a row there.
 */
@RunWith(RobolectricTestRunner::class)
class AccountStoreTest {

    private val mapper = ChatEntityMapper()
    private val first = listOf<Byte>(1, 2, 3)
    private val next = listOf<Byte>(4, 5, 6)
    private var signedIn: List<Byte>? = first
    private val userManager = mockk<UserManager>(relaxed = true) {
        every { accountId } answers { signedIn }
    }
    private val messages = ChatMessageDataSource(mapper, userManager, mockk(relaxed = true))
    private val members = ChatMemberDataSource(mapper)

    // A group both accounts are in: the same chat id is a valid key in both databases.
    private val chatId = ChatId(listOf(0xAB.toByte()))
    private val chatHex = mapper.chatIdHex(chatId)
    private val sent = ClientMessageId(byteArrayOf(0x10, 0x01))
    private val late = ClientMessageId(byteArrayOf(0x10, 0x02))
    private val context get() = ApplicationProvider.getApplicationContext<Context>()
    private val dao get() = FlipcashDatabase.requireInstance().chatMessageDao()

    // The database name comes from the first six bytes, so these differ there.
    private fun openFirst() = FlipcashDatabase.init(context, "first-account-entropy")
    private fun openNext() = FlipcashDatabase.init(context, "next-account-entropy")

    @Before
    fun setUp() {
        openFirst()
    }

    @After
    fun tearDown() {
        FlipcashDatabase.closeDb()
    }

    /** Signing out leaves the database open; the next sign-in is what replaces it. */
    private fun signOut() {
        signedIn = null
    }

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

    private suspend fun insert(id: ClientMessageId, store: AccountStore?) = messages.insertPending(
        chatId = chatId,
        content = listOf(MessageContent.Text("hello")),
        senderId = first,
        clientMessageId = id,
        ordinal = 0,
        store = store,
    )

    private fun serverCopy(messageId: Long, id: ClientMessageId) = ChatMessage(
        messageId = messageId,
        senderId = first,
        content = listOf(MessageContent.Text("hello")),
        timestamp = Instant.fromEpochMilliseconds(messageId * 1_000),
        unreadSeq = messageId,
        eventSequence = messageId,
        clientMessageId = id,
    )

    private suspend fun row(id: ClientMessageId) = dao.getByClientId(chatHex, mapper.clientMessageIdHex(id))

    private fun readAt(messageId: Long) = MessagePointer(
        type = PointerType.READ,
        userId = first,
        value = messageId,
        timestamp = Instant.fromEpochMilliseconds(0),
    )

    @Test
    fun `a store is handed out only for the account signed in`() = runTest {
        assertNotNull(messages.storeOf(first))
        assertNull(messages.storeOf(next))

        signInNext()

        assertNull(messages.storeOf(first))
        assertNotNull(messages.storeOf(next))
    }

    @Test
    fun `rows written through an account's store after the next account signs in reach neither account`() = runTest {
        val store = assertNotNull(messages.storeOf(first))
        insert(sent, store)

        signInNext()
        insert(late, store)
        messages.confirmPending(chatId, sent, serverCopy(5, sent), store = store)
        messages.failPending(chatId, late, store)
        messages.denyPending(chatId, late, store)
        assertNull(messages.getPending(chatId, sent, store))

        // The next account's database holds nothing of the first account's send.
        assertNull(row(sent))
        assertNull(row(late))

        signInFirstAgain()
        // The first account's row is as its send left it, and the late write never landed.
        assertEquals(MessageStatus.SENDING, row(sent)?.status)
        assertNull(row(late))
    }

    @Test
    fun `a confirmation that came after the next account signed in lands when the sender's sends are recovered`() = runTest {
        val store = assertNotNull(messages.storeOf(first))
        insert(sent, store)

        signInNext()
        messages.confirmPending(chatId, sent, serverCopy(5, sent), store = store)
        // The next account's own recovery takes nothing of it.
        messages.failInterruptedSends()
        assertNull(row(sent))
        assertNull(dao.getMessage(chatHex, 5))

        signInFirstAgain()
        messages.failInterruptedSends()

        val row = assertNotNull(row(sent))
        assertEquals(MessageStatus.SENT, row.status)
        assertEquals(5L, row.messageId)
    }

    @Test
    fun `a refusal that came after the next account signed in lands when the sender's sends are recovered`() = runTest {
        val store = assertNotNull(messages.storeOf(first))
        insert(sent, store)

        signInNext()
        messages.denyPending(chatId, sent, store)
        messages.failInterruptedSends()
        assertNull(row(sent))

        signInFirstAgain()
        messages.failInterruptedSends()

        assertEquals(MessageStatus.DENIED, row(sent)?.status)
    }

    @Test
    fun `a row discarded after the next account signed in is gone when the sender's sends are recovered`() = runTest {
        val store = assertNotNull(messages.storeOf(first))
        insert(sent, store)

        signInNext()
        messages.denyPending(chatId, sent, store)
        messages.discardPending(chatId, sent, store)

        signInFirstAgain()
        messages.failInterruptedSends()

        assertNull(row(sent))
    }

    @Test
    fun `a send nothing answered is failed when the sender's sends are recovered after another account`() = runTest {
        val store = assertNotNull(messages.storeOf(first))
        insert(sent, store)
        insert(late, store)

        signInNext()
        messages.confirmPending(chatId, sent, serverCopy(5, sent), store = store)

        signInFirstAgain()
        messages.failInterruptedSends()

        // Only the send that was answered is settled; the other is an interrupted send as before.
        assertEquals(MessageStatus.SENT, row(sent)?.status)
        assertEquals(MessageStatus.FAILED, row(late)?.status)
    }

    @Test
    fun `a row removed through an account's store after the next account signs in leaves the next account's row`() = runTest {
        val store = assertNotNull(messages.storeOf(first))

        signInNext()
        // The next account has a send of its own under the same ids.
        insert(sent, store = null)
        messages.discardPending(chatId, sent, store)

        assertEquals(MessageStatus.SENDING, row(sent)?.status)
    }

    @Test
    fun `a row confirmed through its account's store after sign-out is confirmed there`() = runTest {
        val store = assertNotNull(messages.storeOf(first))
        insert(sent, store)

        signOut()
        messages.confirmPending(chatId, sent, serverCopy(5, sent), store = store)

        assertEquals(5L, row(sent)?.messageId)
    }

    @Test
    fun `a read pointer written through an account's store after the next account signs in reaches neither account`() = runTest {
        val store = assertNotNull(messages.storeOf(first))

        signInNext()
        members.updatePointers(chatId, readAt(5), store)

        assertNull(members.getSelfReadPointerOrNull(chatId, first))
        signInFirstAgain()
        assertNull(members.getSelfReadPointerOrNull(chatId, first))
    }

    @Test
    fun `a read pointer written through its account's store after sign-out is written there`() = runTest {
        val store = assertNotNull(messages.storeOf(first))

        signOut()
        members.updatePointers(chatId, readAt(5), store)

        assertEquals(5L, members.getSelfReadPointerOrNull(chatId, first))
    }

    // region a store whose database is closed with the next one not yet open

    /** A read of the first account's database, as a write settling a send starts with one. */
    private suspend fun FlipcashDatabase.read() = chatMessageDao().getByClientId(chatHex, mapper.clientMessageIdHex(sent))

    @Test
    fun `a store whose database is closed is replaced before any other database opens`() = runTest {
        val store = assertNotNull(messages.storeOf(first))

        FlipcashDatabase.closeDb()

        assertTrue(store.replaced)
        assertNull(store.use { error("ran against a closed database") })
    }

    @Test
    fun `a closed database refuses a call with a cancellation its caller did not ask for`() = runTest {
        val db = FlipcashDatabase.requireInstance()
        db.read()

        FlipcashDatabase.closeDb()

        assertIs<CancellationException>(runCatching { db.read() }.exceptionOrNull())
        assertTrue(currentCoroutineContext().job.isActive)
    }

    @Test
    fun `a call the database is closed under is not made and does not fail its caller`() = runTest {
        val store = assertNotNull(messages.storeOf(first))

        val answer = store.use { db ->
            FlipcashDatabase.closeDb()
            db.read()
            "read"
        }

        assertNull(answer)
    }

    @Test
    fun `a caller cancelled while the database is closed under it is still cancelled`() = runTest {
        val store = assertNotNull(messages.storeOf(first))
        var outcome: Result<String?>? = null

        val caller = launch(start = CoroutineStart.UNDISPATCHED) {
            outcome = runCatching {
                store.use { db ->
                    FlipcashDatabase.closeDb()
                    currentCoroutineContext().job.cancel()
                    db.read()
                    "read"
                }
            }
        }
        caller.join()

        assertTrue(caller.isCancelled)
        assertIs<CancellationException>(outcome?.exceptionOrNull())
    }

    @Test
    fun `a caller cancelled with its database still open is still cancelled`() = runTest {
        val store = assertNotNull(messages.storeOf(first))
        var outcome: Result<String?>? = null

        val caller = launch(start = CoroutineStart.UNDISPATCHED) {
            outcome = runCatching {
                store.use { db ->
                    currentCoroutineContext().job.cancel()
                    db.read()
                    "read"
                }
            }
        }
        caller.join()

        assertTrue(caller.isCancelled)
        assertIs<CancellationException>(outcome?.exceptionOrNull())
    }

    @Test
    fun `a failure with the database still open reaches the caller`() = runTest {
        val store = assertNotNull(messages.storeOf(first))

        assertFailsWith<IllegalStateException> { store.use { error("not the database closing") } }
    }

    // endregion
}
