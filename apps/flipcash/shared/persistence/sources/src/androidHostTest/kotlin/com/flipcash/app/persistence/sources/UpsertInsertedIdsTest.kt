package com.flipcash.app.persistence.sources

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.flipcash.app.persistence.FlipcashDatabase
import com.flipcash.app.persistence.init
import com.flipcash.app.persistence.sources.mapper.chat.ChatEntityMapper
import com.flipcash.services.models.chat.ChatId
import com.flipcash.services.models.chat.ChatMessage
import com.flipcash.services.models.chat.MessageContent
import com.flipcash.services.user.UserManager
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import kotlin.test.assertEquals
import kotlin.time.Instant

/**
 * The receive bill asks two things of the store: which rows a write inserted, so a payment another
 * writer stored first is not mistaken for a new one, and which rows are dated at or after a time,
 * so a catch-up can offer the payment it brought back.
 */
@RunWith(RobolectricTestRunner::class)
class UpsertInsertedIdsTest {

    private val mapper = ChatEntityMapper()
    private val selfId = listOf<Byte>(1, 2, 3)
    private val otherId = listOf<Byte>(4, 5, 6)
    private val userManager = mockk<UserManager>(relaxed = true) {
        every { accountId } returns selfId
    }
    private val messages = ChatMessageDataSource(mapper, userManager, mockk(relaxed = true))

    private val chatId = ChatId(listOf(0xAB.toByte()))
    private val otherChatId = ChatId(listOf(0xCD.toByte()))

    @Before
    fun setUp() {
        FlipcashDatabase.init(ApplicationProvider.getApplicationContext<Context>(), "entropy-inserted-ids")
    }

    @After
    fun tearDown() {
        FlipcashDatabase.closeDb()
    }

    private fun text(messageId: Long, atSeconds: Long) = ChatMessage(
        messageId = messageId,
        senderId = otherId,
        content = listOf(MessageContent.Text("m$messageId")),
        timestamp = Instant.fromEpochSeconds(atSeconds),
        unreadSeq = messageId,
        eventSequence = messageId,
    )

    @Test
    fun `a first write reports every id it inserted`() = runTest {
        val inserted = messages.upsert(chatId, listOf(text(1, 100), text(2, 200)))

        assertEquals(setOf(1L, 2L), inserted)
    }

    @Test
    fun `a rewrite reports only the ids that had no row`() = runTest {
        messages.upsert(chatId, listOf(text(1, 100)))

        val inserted = messages.upsert(chatId, listOf(text(1, 100), text(2, 200)))

        assertEquals(setOf(2L), inserted)
    }

    @Test
    fun `an id stored under another chat counts as new here`() = runTest {
        messages.upsert(otherChatId, listOf(text(1, 100)))

        val inserted = messages.upsert(chatId, listOf(text(1, 100)))

        assertEquals(setOf(1L), inserted)
    }

    @Test
    fun `a write of nothing reports nothing`() = runTest {
        assertEquals(emptySet(), messages.upsert(chatId, emptyList()))
    }

    @Test
    fun `a batch larger than one existence query still reports each id once`() = runTest {
        val first = (1L..1_200L).map { text(it, it) }
        messages.upsert(chatId, first)

        val inserted = messages.upsert(chatId, first + text(1_201, 1_201))

        assertEquals(setOf(1_201L), inserted)
    }

    @Test
    fun `getSince returns the rows at or after the time, oldest first, for that chat only`() = runTest {
        messages.upsert(chatId, listOf(text(3, 300), text(1, 100), text(2, 200)))
        messages.upsert(otherChatId, listOf(text(9, 400)))

        val since = messages.getSince(chatId, Instant.fromEpochSeconds(200).toEpochMilliseconds())

        assertEquals(listOf(2L, 3L), since.map { it.messageId })
    }
}
