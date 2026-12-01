package com.flipcash.app.persistence.sources

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.flipcash.app.persistence.FlipcashDatabase
import com.flipcash.app.persistence.entities.ChatHistoryGapEntity
import com.flipcash.app.persistence.sources.mapper.chat.ChatEntityMapper
import com.flipcash.services.models.chat.ChatId
import com.flipcash.services.models.chat.ChatMessage
import com.flipcash.services.models.chat.MessageContent
import com.flipcash.services.user.UserManager
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.unmockkObject
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.time.Instant

/**
 * How stored history moves an open `chat_history_gap`. Paging back fetches below the gap's upper
 * bound and moves it down, a page reaching the stored rows under the gap closes it, and a fetch the
 * server answers with nothing closes it too and drops the rows under it, since the server no longer
 * vouches for them.
 */
@RunWith(RobolectricTestRunner::class)
class ChatHistoryGapDataTest {

    private lateinit var db: FlipcashDatabase
    private val userManager = mockk<UserManager> { every { accountId } returns null }
    private val dataSource = ChatMessageDataSource(ChatEntityMapper(), userManager, mockk(relaxed = true))
    private val chatId = ChatId(listOf(0xAA.toByte()))

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(context, FlipcashDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        mockkObject(FlipcashDatabase.Companion)
        every { FlipcashDatabase.getInstance() } returns db
    }

    @After
    fun tearDown() {
        unmockkObject(FlipcashDatabase.Companion)
        db.close()
    }

    private fun message(id: Long) = ChatMessage(
        messageId = id,
        senderId = listOf<Byte>(4, 5, 6),
        content = listOf(MessageContent.Text("msg-$id")),
        timestamp = Instant.fromEpochSeconds(id),
        unreadSeq = id,
        eventSequence = id,
    )

    private fun messages(ids: LongProgression) = ids.map(::message)

    private suspend fun store(ids: LongProgression) = dataSource.upsert(chatId, messages(ids))

    private suspend fun gap(after: Long, before: Long) =
        db.chatHistoryGapDao().upsert(ChatHistoryGapEntity(HEX, afterId = after, beforeId = before))

    private suspend fun storedIds(): List<Long> =
        db.chatMessageDao().getNewestMessageIds(HEX, 1_000).sorted()

    @Test
    fun `an older page inside the gap moves its upper bound down`() = runTest {
        store(101L..150L)
        gap(after = 0, before = 101)

        dataSource.storeOlderPage(chatId, requestedBefore = 101, messages(100L downTo 51L))

        assertEquals(ChatHistoryGapEntity(HEX, 0, 51), dataSource.historyGap(chatId))
    }

    @Test
    fun `a page reaching the rows under the gap closes it`() = runTest {
        store(1L..40L)
        store(101L..150L)
        gap(after = 40, before = 101)

        dataSource.storeOlderPage(chatId, requestedBefore = 101, messages(100L downTo 41L))

        assertNull(dataSource.historyGap(chatId))
        assertEquals((1L..150L).toList(), storedIds())
    }

    @Test
    fun `an empty page below the gap closes it and drops the rows under it`() = runTest {
        store(1L..40L)
        store(101L..150L)
        gap(after = 40, before = 101)

        dataSource.storeOlderPage(chatId, requestedBefore = 101, emptyList())

        assertNull(dataSource.historyGap(chatId))
        assertEquals((101L..150L).toList(), storedIds())
    }

    @Test
    fun `a page fetched below a gap that has since moved leaves the gap alone`() = runTest {
        store(201L..250L)
        gap(after = 40, before = 201)

        dataSource.storeOlderPage(chatId, requestedBefore = 101, messages(100L downTo 51L))

        assertEquals(ChatHistoryGapEntity(HEX, 40, 201), dataSource.historyGap(chatId))
    }

    @Test
    fun `opening a gap over an open one keeps its lower bound and drops the rows it strands`() = runTest {
        store(1L..40L)
        store(101L..150L)
        store(201L..250L)
        gap(after = 40, before = 101)

        dataSource.openHistoryGap(chatId, after = 150, before = 201)

        assertEquals(ChatHistoryGapEntity(HEX, 40, 201), dataSource.historyGap(chatId))
        assertEquals((1L..40L).toList() + (201L..250L).toList(), storedIds())
    }

    @Test
    fun `the lower bound rows skip what the held cursor does not vouch for`() = runTest {
        store(1L..40L)
        store(80L..80L)

        val rows = dataSource.storedRowsBelow(chatId, pageOldest = 101, heldCursor = 40)

        assertEquals(setOf(40L to 40L, 80L to 80L), rows.map { it.messageId to it.eventSequence }.toSet())
        assertEquals(1L, dataSource.oldestServerMessageId(chatId))
    }

    @Test
    fun `clearing stored messages clears every gap`() = runTest {
        store(101L..150L)
        gap(after = 0, before = 101)

        dataSource.clear()

        assertNull(db.chatHistoryGapDao().get(HEX))
    }

    private companion object {
        const val HEX = "aa"
    }
}
