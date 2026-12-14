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
import com.flipcash.services.user.UserManager
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import kotlin.test.assertEquals
import kotlin.time.Clock
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

/**
 * The stream hands [ChatMessageDataSource.upsert] the server's copy of a send with the client id
 * the sender passed. That id, not the text, picks which of this device's sends the copy replaces.
 */
@RunWith(RobolectricTestRunner::class)
class EchoClientIdTest {

    private val mapper = ChatEntityMapper()
    private val selfId = listOf<Byte>(1, 2, 3)
    private val userManager = mockk<UserManager>(relaxed = true) {
        every { accountId } returns selfId
    }
    private val messages = ChatMessageDataSource(mapper, userManager, mockk(relaxed = true))

    private val chatId = ChatId(listOf(0xAB.toByte()))
    private val chatHex = mapper.chatIdHex(chatId)
    private val dao get() = FlipcashDatabase.requireInstance().chatMessageDao()

    @Before
    fun setUp() {
        FlipcashDatabase.init(ApplicationProvider.getApplicationContext<Context>(), "entropy-echo")
    }

    @After
    fun tearDown() {
        FlipcashDatabase.closeDb()
    }

    private suspend fun send(text: String, ordinal: Int): ClientMessageId =
        messages.insertPending(
            chatId = chatId,
            content = listOf(MessageContent.Text(text)),
            senderId = selfId,
            clientMessageId = ClientMessageId(byteArrayOf(0x10, ordinal.toByte())),
            ordinal = ordinal,
        ).clientMessageId

    private fun echo(messageId: Long, text: String, clientMessageId: ClientMessageId?) = ChatMessage(
        messageId = messageId,
        senderId = selfId,
        content = listOf(MessageContent.Text(text)),
        timestamp = Instant.fromEpochMilliseconds(messageId * 1_000),
        unreadSeq = messageId,
        eventSequence = messageId,
        clientMessageId = clientMessageId,
    )

    @Test
    fun `the echo of the second of two identical sends replaces the second`() = runTest {
        val first = send("same", ordinal = 0)
        val second = send("same", ordinal = 1)

        messages.upsert(chatId, listOf(echo(5, "same", second)))

        assertEquals(5L, dao.getByClientId(chatHex, mapper.clientMessageIdHex(second))?.messageId)
        val older = dao.getByClientId(chatHex, mapper.clientMessageIdHex(first))
        assertEquals(MessageStatus.SENDING, older?.status)
    }

    @Test
    fun `an echo without a client id still replaces the oldest send of the same text`() = runTest {
        val first = send("same", ordinal = 0)
        val second = send("same", ordinal = 1)

        messages.upsert(chatId, listOf(echo(5, "same", clientMessageId = null)))

        assertEquals(5L, dao.getByClientId(chatHex, mapper.clientMessageIdHex(first))?.messageId)
        assertEquals(MessageStatus.SENDING, dao.getByClientId(chatHex, mapper.clientMessageIdHex(second))?.status)
    }

    /**
     * Two quick sends where the first's echo lands before the second is written. The server's clock
     * runs ahead of this device's, so its time for the first send is later than the second's tap.
     */
    @Test
    fun `a send written after the echo of an earlier one sorts below it`() = runTest {
        val first = send("one", ordinal = 0)
        val serverTime = Clock.System.now() + 1.seconds
        messages.upsert(chatId, listOf(echo(5, "one", first).copy(timestamp = serverTime)))

        val second = send("two", ordinal = 1)

        val secondRow = dao.getByClientId(chatHex, mapper.clientMessageIdHex(second))!!
        assertEquals(listOf(5L, secondRow.messageId), dao.observeMessages(chatHex).first().map { it.messageId })
        assertEquals(MessageStatus.SENDING, secondRow.status)
    }

    @Test
    fun `another member's message carrying the same client id leaves the send alone`() = runTest {
        val mine = send("same", ordinal = 0)

        messages.upsert(chatId, listOf(echo(5, "same", mine).copy(senderId = listOf<Byte>(9, 9, 9))))

        assertEquals(MessageStatus.SENDING, dao.getByClientId(chatHex, mapper.clientMessageIdHex(mine))?.status)
    }

    /** The request errs or is cancelled after the server stored the send and its echo arrived. */
    @Test
    fun `a send that fails after its echo stays sent`() = runTest {
        val mine = send("one", ordinal = 0)
        messages.upsert(chatId, listOf(echo(5, "one", mine)))

        messages.failPending(chatId, mine)

        val row = dao.getByClientId(chatHex, mapper.clientMessageIdHex(mine))
        assertEquals(5L, row?.messageId)
        assertEquals(MessageStatus.SENT, row?.status)
    }

    @Test
    fun `a send denied after its echo stays sent`() = runTest {
        val mine = send("one", ordinal = 0)
        messages.upsert(chatId, listOf(echo(5, "one", mine)))

        messages.denyPending(chatId, mine)

        assertEquals(MessageStatus.SENT, dao.getByClientId(chatHex, mapper.clientMessageIdHex(mine))?.status)
    }

    @Test
    fun `a send that fails before any echo is failed`() = runTest {
        val mine = send("one", ordinal = 0)

        messages.failPending(chatId, mine)

        assertEquals(MessageStatus.FAILED, dao.getByClientId(chatHex, mapper.clientMessageIdHex(mine))?.status)
    }

    /** A one-shot post: the person's own same words from elsewhere must not stand in for it. */
    @Test
    fun `a send paired by echo only is not confirmed by another message without the id`() = runTest {
        val mine = send("link", ordinal = 0)
        messages.pairByEchoOnly(mine)

        messages.upsert(chatId, listOf(echo(5, "link", clientMessageId = null)))
        assertEquals(MessageStatus.SENDING, dao.getByClientId(chatHex, mapper.clientMessageIdHex(mine))?.status)

        messages.upsert(chatId, listOf(echo(6, "link", mine)))
        val row = dao.getByClientId(chatHex, mapper.clientMessageIdHex(mine))
        assertEquals(6L, row?.messageId)
        assertEquals(MessageStatus.SENT, row?.status)
    }

    @Test
    fun `a send paired by content again takes a copy without the id`() = runTest {
        val mine = send("link", ordinal = 0)
        messages.pairByEchoOnly(mine)
        messages.pairByContentAgain(mine)

        messages.upsert(chatId, listOf(echo(5, "link", clientMessageId = null)))

        assertEquals(5L, dao.getByClientId(chatHex, mapper.clientMessageIdHex(mine))?.messageId)
    }

    @Test
    fun `discarding a post leaves the row its echo confirmed`() = runTest {
        val mine = send("one", ordinal = 0)
        messages.upsert(chatId, listOf(echo(5, "one", mine)))

        messages.discardPending(chatId, mine)

        assertEquals(MessageStatus.SENT, dao.getByClientId(chatHex, mapper.clientMessageIdHex(mine))?.status)
    }

    @Test
    fun `discarding a post leaves the row its answer confirmed`() = runTest {
        val mine = send("one", ordinal = 0)
        messages.confirmPending(chatId, mine, echo(5, "one", mine))

        messages.discardPending(chatId, mine)

        assertEquals(5L, dao.getByClientId(chatHex, mapper.clientMessageIdHex(mine))?.messageId)
    }

    @Test
    fun `discarding a post removes a row that failed`() = runTest {
        val mine = send("one", ordinal = 0)
        messages.failPending(chatId, mine)

        messages.discardPending(chatId, mine)

        assertEquals(null, dao.getByClientId(chatHex, mapper.clientMessageIdHex(mine)))
    }
}
