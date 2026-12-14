package com.flipcash.app.persistence.dao

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.flipcash.app.persistence.FlipcashDatabase
import com.flipcash.app.persistence.converters.MessageContentSerialized
import com.flipcash.app.persistence.entities.ChatMessageEntity
import com.flipcash.app.persistence.entities.MessageStatus
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import kotlin.test.assertEquals
import kotlin.test.assertNull

/**
 * A row in [MessageStatus.SENDING_ONCE] is a send posted once, with no retry. Each write that
 * moves an ordinary pending row is run over one here: none may leave it `FAILED` or `SENDING`,
 * the two states the transcript retries from, and the ones that settle a send still settle it.
 */
@RunWith(RobolectricTestRunner::class)
class ChatMessageOneShotStatusTest {

    private lateinit var db: FlipcashDatabase
    private lateinit var dao: ChatMessageDao

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(context, FlipcashDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        dao = db.chatMessageDao()
    }

    @After
    fun tearDown() {
        db.close()
    }

    private fun pending(body: String, clientIdHex: String, status: MessageStatus, messageId: Long) = ChatMessageEntity(
        chatIdHex = CHAT_HEX,
        messageId = messageId,
        senderIdHex = SELF_HEX,
        contentJson = listOf(MessageContentSerialized.Text(body)),
        timestampEpochMs = -messageId,
        unreadSeq = 0,
        status = status,
        pendingClientIdHex = clientIdHex,
    )

    private fun oneShot(body: String = "invite") = pending(body, ONE_SHOT_HEX, MessageStatus.SENDING_ONCE, messageId = -1)

    private fun ordinary(body: String = "hello") = pending(body, ORDINARY_HEX, MessageStatus.SENDING, messageId = -2)

    private fun serverCopy(messageId: Long, body: String) = ChatMessageEntity(
        chatIdHex = CHAT_HEX,
        messageId = messageId,
        senderIdHex = SELF_HEX,
        contentJson = listOf(MessageContentSerialized.Text(body)),
        timestampEpochMs = messageId * 1_000,
        unreadSeq = messageId,
        eventSequence = messageId,
    )

    private suspend fun statusOf(clientIdHex: String) = dao.getByClientId(CHAT_HEX, clientIdHex)?.status

    @Test
    fun `failing a one-shot row changes nothing`() = runTest {
        dao.insert(oneShot())

        assertEquals(0, dao.updatePendingStatus(CHAT_HEX, ONE_SHOT_HEX, MessageStatus.FAILED))

        assertEquals(MessageStatus.SENDING_ONCE, statusOf(ONE_SHOT_HEX))
    }

    @Test
    fun `a retry's return to sending changes nothing of a one-shot row`() = runTest {
        dao.insert(oneShot())

        assertEquals(0, dao.updatePendingStatus(CHAT_HEX, ONE_SHOT_HEX, MessageStatus.SENDING))

        assertEquals(MessageStatus.SENDING_ONCE, statusOf(ONE_SHOT_HEX))
    }

    @Test
    fun `a refused one-shot row is marked denied`() = runTest {
        dao.insert(oneShot())

        assertEquals(1, dao.updatePendingStatus(CHAT_HEX, ONE_SHOT_HEX, MessageStatus.DENIED))

        assertEquals(MessageStatus.DENIED, statusOf(ONE_SHOT_HEX))
    }

    @Test
    fun `an ordinary row is still failed and still returned to sending`() = runTest {
        dao.insert(ordinary())

        assertEquals(1, dao.updatePendingStatus(CHAT_HEX, ORDINARY_HEX, MessageStatus.FAILED))
        assertEquals(MessageStatus.FAILED, statusOf(ORDINARY_HEX))
        assertEquals(1, dao.updatePendingStatus(CHAT_HEX, ORDINARY_HEX, MessageStatus.SENDING))
        assertEquals(MessageStatus.SENDING, statusOf(ORDINARY_HEX))
    }

    @Test
    fun `failing the interrupted sends fails the ordinary row and leaves the one-shot row`() = runTest {
        dao.insert(listOf(oneShot(), ordinary()))

        dao.failInterruptedSends()

        assertEquals(MessageStatus.SENDING_ONCE, statusOf(ONE_SHOT_HEX))
        assertEquals(MessageStatus.FAILED, statusOf(ORDINARY_HEX))
    }

    @Test
    fun `failing the interrupted sends but those being answered leaves the one-shot row`() = runTest {
        dao.insert(listOf(oneShot(), ordinary()))

        dao.failInterruptedSendsExcept(listOf("0000"))

        assertEquals(MessageStatus.SENDING_ONCE, statusOf(ONE_SHOT_HEX))
        assertEquals(MessageStatus.FAILED, statusOf(ORDINARY_HEX))
    }

    @Test
    fun `deleting the interrupted one-shots removes the one-shot row and leaves the ordinary row`() = runTest {
        dao.insert(listOf(oneShot(), ordinary()))

        dao.deleteInterruptedOneShots()

        assertNull(dao.getByClientId(CHAT_HEX, ONE_SHOT_HEX))
        assertEquals(MessageStatus.SENDING, statusOf(ORDINARY_HEX))
    }

    @Test
    fun `deleting the interrupted one-shots spares the one being answered`() = runTest {
        dao.insert(
            listOf(
                oneShot(),
                pending("another invite", SECOND_ONE_SHOT_HEX, MessageStatus.SENDING_ONCE, messageId = -3),
                ordinary(),
            )
        )

        dao.deleteInterruptedOneShotsExcept(listOf(ONE_SHOT_HEX))

        assertEquals(MessageStatus.SENDING_ONCE, statusOf(ONE_SHOT_HEX))
        assertNull(dao.getByClientId(CHAT_HEX, SECOND_ONE_SHOT_HEX))
        assertEquals(MessageStatus.SENDING, statusOf(ORDINARY_HEX))
    }

    @Test
    fun `a refused or sent one-shot row is not deleted with the interrupted ones`() = runTest {
        dao.insert(oneShot())
        dao.updatePendingStatus(CHAT_HEX, ONE_SHOT_HEX, MessageStatus.DENIED)
        dao.insert(serverCopy(9, "sent invite").copy(pendingClientIdHex = SECOND_ONE_SHOT_HEX))

        dao.deleteInterruptedOneShots()

        assertEquals(MessageStatus.DENIED, statusOf(ONE_SHOT_HEX))
        assertEquals(MessageStatus.SENT, statusOf(SECOND_ONE_SHOT_HEX))
    }

    @Test
    fun `the request's own answer sends a one-shot row`() = runTest {
        dao.insert(oneShot())

        dao.confirmPendingMessage(CHAT_HEX, ONE_SHOT_HEX, serverCopy(5, "invite"))

        val sent = dao.getMessage(CHAT_HEX, 5)
        assertEquals(MessageStatus.SENT, sent?.status)
        assertEquals(ONE_SHOT_HEX, sent?.pendingClientIdHex)
        assertNull(dao.getMessage(CHAT_HEX, -1))
    }

    @Test
    fun `the server's copy echoing a one-shot row's id replaces the row`() = runTest {
        dao.insert(oneShot())

        dao.upsertRescuingPending(
            chatIdHex = CHAT_HEX,
            selfIdHex = SELF_HEX,
            entities = listOf(serverCopy(5, "invite")),
            echoedClientIds = mapOf(5L to ONE_SHOT_HEX),
        )

        val sent = dao.getMessage(CHAT_HEX, 5)
        assertEquals(MessageStatus.SENT, sent?.status)
        assertEquals(ONE_SHOT_HEX, sent?.pendingClientIdHex)
        assertNull(dao.getMessage(CHAT_HEX, -1))
    }

    @Test
    fun `an own copy with the same content and no echoed id leaves a one-shot row`() = runTest {
        dao.insert(oneShot())

        dao.upsertRescuingPending(
            chatIdHex = CHAT_HEX,
            selfIdHex = SELF_HEX,
            entities = listOf(serverCopy(5, "invite")),
        )

        assertEquals(MessageStatus.SENDING_ONCE, dao.getMessage(CHAT_HEX, -1)?.status)
        assertNull(dao.getMessage(CHAT_HEX, 5)?.pendingClientIdHex)
    }

    @Test
    fun `the request's own answer after an own copy with no echoed id leaves the one sent message`() = runTest {
        dao.insert(oneShot())
        dao.upsertRescuingPending(
            chatIdHex = CHAT_HEX,
            selfIdHex = SELF_HEX,
            entities = listOf(serverCopy(5, "invite")),
        )

        dao.confirmPendingMessage(CHAT_HEX, ONE_SHOT_HEX, serverCopy(5, "invite"))

        assertEquals(MessageStatus.SENT, dao.getMessage(CHAT_HEX, 5)?.status)
        assertNull(dao.getMessage(CHAT_HEX, -1))
        assertEquals(1, dao.countAfter(CHAT_HEX, Long.MIN_VALUE))
    }

    @Test
    fun `an own copy with the same content and no echoed id still replaces an ordinary row`() = runTest {
        dao.insert(ordinary())

        dao.upsertRescuingPending(
            chatIdHex = CHAT_HEX,
            selfIdHex = SELF_HEX,
            entities = listOf(serverCopy(5, "hello")),
        )

        assertNull(dao.getMessage(CHAT_HEX, -2))
        assertEquals(ORDINARY_HEX, dao.getMessage(CHAT_HEX, 5)?.pendingClientIdHex)
    }

    // region a one-shot written again under its client id, at a later time than its earlier row

    /** The same send posted again later: a new placeholder id and time, under the same client id. */
    private fun oneShotAgain() = pending("invite", ONE_SHOT_HEX, MessageStatus.SENDING_ONCE, messageId = -9)

    @Test
    fun `a one-shot written again later takes over the row an interrupted try left`() = runTest {
        dao.insert(oneShot())

        dao.insertPending(oneShotAgain())

        assertEquals(1, dao.countAfter(CHAT_HEX, Long.MIN_VALUE))
        val row = dao.getByClientId(CHAT_HEX, ONE_SHOT_HEX)
        assertEquals(-9L, row?.messageId)
        assertEquals(MessageStatus.SENDING_ONCE, row?.status)
    }

    @Test
    fun `a one-shot written again later takes over the row a refused try left`() = runTest {
        dao.insert(oneShot().copy(status = MessageStatus.DENIED))

        dao.insertPending(oneShotAgain())

        assertEquals(1, dao.countAfter(CHAT_HEX, Long.MIN_VALUE))
        val row = dao.getByClientId(CHAT_HEX, ONE_SHOT_HEX)
        assertEquals(-9L, row?.messageId)
        assertEquals(MessageStatus.SENDING_ONCE, row?.status)
    }

    @Test
    fun `a one-shot written again after the server confirmed it adds no row`() = runTest {
        dao.insert(serverCopy(5, "invite").copy(pendingClientIdHex = ONE_SHOT_HEX))

        val written = dao.insertPending(oneShotAgain())

        assertEquals(1, dao.countAfter(CHAT_HEX, Long.MIN_VALUE))
        assertEquals(5L, written.messageId)
        assertEquals(MessageStatus.SENT, statusOf(ONE_SHOT_HEX))
    }

    @Test
    fun `a one-shot written again later leaves the rows of other sends alone`() = runTest {
        dao.insert(oneShot())
        dao.insert(ordinary())
        dao.insert(pending("second invite", SECOND_ONE_SHOT_HEX, MessageStatus.SENDING_ONCE, messageId = -3))

        dao.insertPending(oneShotAgain())

        assertEquals(3, dao.countAfter(CHAT_HEX, Long.MIN_VALUE))
        assertEquals(MessageStatus.SENDING, statusOf(ORDINARY_HEX))
        assertEquals(-3L, dao.getByClientId(CHAT_HEX, SECOND_ONE_SHOT_HEX)?.messageId)
        assertEquals(-9L, dao.getByClientId(CHAT_HEX, ONE_SHOT_HEX)?.messageId)
    }

    // endregion

    private companion object {
        const val CHAT_HEX = "aabb"
        const val SELF_HEX = "3344"
        const val ONE_SHOT_HEX = "eeff"
        const val SECOND_ONE_SHOT_HEX = "ef02"
        const val ORDINARY_HEX = "ef01"
    }
}
