package com.flipcash.app.persistence.dao

import android.content.Context
import androidx.paging.PagingSource
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.flipcash.app.persistence.FlipcashDatabase
import com.flipcash.app.persistence.converters.MessageContentSerialized
import com.flipcash.app.persistence.entities.ChatHistoryGapEntity
import com.flipcash.app.persistence.entities.ChatMessageEntity
import com.flipcash.app.persistence.entities.MessageStatus
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import kotlin.test.assertEquals

/**
 * Covers the read floor an open history gap puts under a chat's transcript. Rows below the gap's
 * `before_id` are stored history the server's ids say is not contiguous with the page above, so the
 * transcript hides them until paging back closes the gap; a pending send has no server id yet and
 * always shows.
 */
@RunWith(RobolectricTestRunner::class)
class ChatHistoryGapDaoTest {

    private lateinit var db: FlipcashDatabase
    private lateinit var dao: ChatMessageDao
    private lateinit var gapDao: ChatHistoryGapDao

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(context, FlipcashDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        dao = db.chatMessageDao()
        gapDao = db.chatHistoryGapDao()
    }

    @After
    fun tearDown() {
        db.close()
    }

    private fun message(messageId: Long, chatIdHex: String = CHAT_HEX) = ChatMessageEntity(
        chatIdHex = chatIdHex,
        messageId = messageId,
        senderIdHex = SENDER_HEX,
        contentJson = listOf(MessageContentSerialized.Text("msg-$messageId")),
        timestampEpochMs = messageId * 1_000,
        unreadSeq = messageId,
    )

    /** A send the server has not acked: a negative id and the device clock as its timestamp. */
    private fun pending() = message(-1_000_000).copy(
        timestampEpochMs = 1_000_000_000,
        status = MessageStatus.SENDING,
        pendingClientIdHex = "abcd",
    )

    private suspend fun pagedIds(chatIdHex: String = CHAT_HEX): List<Long> {
        val page = dao.observeMessagesPaged(chatIdHex)
            .load(PagingSource.LoadParams.Refresh(null, 50, false)) as PagingSource.LoadResult.Page
        return page.data.map { it.messageId }
    }

    @Test
    fun `an open gap hides stored rows below it and never a pending send`() = runTest {
        dao.upsert(listOf(message(30), message(80), message(101), message(102)))
        dao.upsert(pending())
        gapDao.upsert(ChatHistoryGapEntity(chatIdHex = CHAT_HEX, afterId = 0, beforeId = 101))

        assertEquals(listOf(-1_000_000L, 102L, 101L), pagedIds())
    }

    @Test
    fun `closing the gap serves the rows below it again`() = runTest {
        dao.upsert(listOf(message(30), message(80), message(101)))
        gapDao.upsert(ChatHistoryGapEntity(chatIdHex = CHAT_HEX, afterId = 0, beforeId = 101))
        gapDao.delete(CHAT_HEX)

        assertEquals(listOf(101L, 80L, 30L), pagedIds())
    }

    @Test
    fun `a gap in one chat leaves another chat's transcript alone`() = runTest {
        dao.upsert(listOf(message(30, OTHER_HEX), message(101, OTHER_HEX)))
        gapDao.upsert(ChatHistoryGapEntity(chatIdHex = CHAT_HEX, afterId = 0, beforeId = 101))

        assertEquals(listOf(101L, 30L), pagedIds(OTHER_HEX))
    }

    @Test
    fun `the lower bound reads skip pending sends and unvouched rows`() = runTest {
        dao.upsert(
            listOf(
                message(39).copy(eventSequence = 39),
                message(40).copy(eventSequence = 40),
                message(45).copy(eventSequence = 0),
                message(80).copy(eventSequence = 80),
                message(120).copy(eventSequence = 120),
            )
        )
        dao.upsert(pending())

        assertEquals(StoredMessageRow(40, 40), dao.getNewestVouchedBelow(CHAT_HEX, pageOldest = 101, heldCursor = 40))
        assertEquals(StoredMessageRow(80, 80), dao.getNewestBelow(CHAT_HEX, pageOldest = 101))
        assertEquals(null, dao.getNewestVouchedBelow(CHAT_HEX, pageOldest = 39, heldCursor = 40))
        assertEquals(39L, dao.getOldestServerMessageId(CHAT_HEX))
    }

    @Test
    fun `deleting an id range keeps pending sends and rows outside it`() = runTest {
        dao.upsert(listOf(message(1), message(40), message(80), message(101)))
        dao.upsert(message(5, OTHER_HEX))
        dao.upsert(pending())

        dao.deleteIdRange(CHAT_HEX, fromId = 0, untilId = 101)

        assertEquals(listOf(-1_000_000L, 101L), pagedIds())
        assertEquals(listOf(5L), pagedIds(OTHER_HEX))
    }

    private companion object {
        const val CHAT_HEX = "aabb"
        const val OTHER_HEX = "ccdd"
        const val SENDER_HEX = "1122"
    }
}
