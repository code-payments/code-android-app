package com.flipcash.app.persistence.dao

import android.content.Context
import androidx.paging.PagingSource
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.flipcash.app.persistence.FlipcashDatabase
import com.flipcash.app.persistence.converters.EmojiReactionSerialized
import com.flipcash.app.persistence.converters.MessageContentSerialized
import com.flipcash.app.persistence.converters.ReactionSummarySerialized
import com.flipcash.app.persistence.entities.ChatMessageEntity
import com.flipcash.app.persistence.entities.ChatMetadataEntity
import com.flipcash.app.persistence.entities.EncryptionState
import com.flipcash.app.persistence.entities.MessageStatus
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Covers the split between the newest stored row and the newest row that still has content. The
 * conversation list previews the latter so a delete falls back to the message before it; mark-read
 * and the receive buzz anchor on the former so a delete can't rewind the read pointer.
 */
@RunWith(RobolectricTestRunner::class)
class ChatMessageDaoTest {

    private val reactionJsonCodec = Json { ignoreUnknownKeys = true }

    private lateinit var db: FlipcashDatabase
    private lateinit var dao: ChatMessageDao

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(context, FlipcashDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        dao = db.chatMessageDao()
        // The chat-list preview reads only chats with a metadata row.
        runBlocking { listOf(CHAT_HEX, OTHER_HEX).forEach { db.chatMetadataDao().insertIfAbsent(metadata(it)) } }
    }

    private fun metadata(chatIdHex: String) = ChatMetadataEntity(
        chatIdHex = chatIdHex,
        chatType = "CONTACT_DM",
        lastActivityEpochMs = 0,
        lastMessageId = null,
    )

    @After
    fun tearDown() {
        db.close()
    }

    private fun text(messageId: Long, body: String) = ChatMessageEntity(
        chatIdHex = CHAT_HEX,
        messageId = messageId,
        senderIdHex = SENDER_HEX,
        contentJson = listOf(MessageContentSerialized.Text(body)),
        timestampEpochMs = messageId * 1_000,
        unreadSeq = messageId,
    )

    private fun pending(body: String) = ChatMessageEntity(
        chatIdHex = CHAT_HEX,
        messageId = -1,
        senderIdHex = SENDER_HEX,
        contentJson = listOf(MessageContentSerialized.Text(body)),
        timestampEpochMs = 1,
        unreadSeq = 0,
        status = MessageStatus.SENDING,
        pendingClientIdHex = CLIENT_HEX,
    )

    private fun tombstone(messageId: Long) = text(messageId, "gone").copy(
        contentJson = listOf(MessageContentSerialized.Deleted(deletedAt = 1, deletedBy = SENDER_HEX)),
        isDeleted = true,
    )

    @Test
    fun `getLatestVisible skips the tombstone the newest row became`() = runTest {
        dao.upsert(listOf(text(1, "one"), text(2, "two")))
        dao.upsert(tombstone(2))

        assertEquals(2L, dao.getLatest(CHAT_HEX)?.messageId)
        assertEquals(1L, dao.getLatestVisible(CHAT_HEX)?.messageId)
    }

    @Test
    fun `getLatestVisible returns the newest row when nothing is deleted`() = runTest {
        dao.upsert(listOf(text(1, "one"), text(2, "two")))

        assertEquals(2L, dao.getLatestVisible(CHAT_HEX)?.messageId)
    }

    @Test
    fun `getNewestMessageIds gives the chat's server ids newest first, without a pending send`() = runTest {
        dao.upsert(listOf(text(1, "one"), text(2, "two"), text(3, "three")))
        dao.upsert(pending("sending"))
        dao.upsert(text(9, "elsewhere").copy(chatIdHex = OTHER_HEX))

        assertEquals(listOf(3L, 2L, 1L), dao.getNewestMessageIds(CHAT_HEX, limit = 5))
        assertEquals(listOf(3L, 2L), dao.getNewestMessageIds(CHAT_HEX, limit = 2))
    }

    @Test
    fun `getLatestVisible is null once every message is deleted`() = runTest {
        dao.upsert(listOf(text(1, "one"), text(2, "two")))
        dao.upsert(listOf(tombstone(1), tombstone(2)))

        assertEquals(2L, dao.getLatest(CHAT_HEX)?.messageId)
        assertNull(dao.getLatestVisible(CHAT_HEX))
    }

    /**
     * The 31 -> 32 backfill has only the serialized blob to go on, so it matches the discriminator
     * kotlinx.serialization writes for a tombstone. This pins that string to what the converters
     * actually produce — and to what they don't produce for a message that still has content.
     */
    @Test
    fun `the migration backfill flags stored tombstones and leaves text alone`() = runTest {
        // The pre-32 shape: the flag defaulted to 0 for every cached row.
        dao.upsert(listOf(text(1, "one"), tombstone(2).copy(isDeleted = false)))
        assertEquals(2L, dao.getLatestVisible(CHAT_HEX)?.messageId)

        db.openHelper.writableDatabase.execSQL(FlipcashDatabase.Migration31To32.BACKFILL_TOMBSTONES)

        assertEquals(1L, dao.getLatestVisible(CHAT_HEX)?.messageId)
    }

    @Test
    fun `getLatestVisible ignores other chats`() = runTest {
        dao.upsert(listOf(text(1, "one"), text(2, "two")))
        dao.upsert(text(3, "elsewhere").copy(chatIdHex = OTHER_HEX))

        assertEquals(2L, dao.getLatestVisible(CHAT_HEX)?.messageId)
    }

    @Test
    fun `getLatestVisibleForAllChats gives each chat its own latest visible message`() = runTest {
        dao.upsert(listOf(text(1, "one"), text(2, "two")))
        dao.upsert(tombstone(2))
        dao.upsert(listOf(text(3, "three"), text(4, "four")).map { it.copy(chatIdHex = OTHER_HEX) })

        val latest = dao.getLatestVisibleForAllChats().associate { it.chatIdHex to it.messageId }

        assertEquals(mapOf(CHAT_HEX to 1L, OTHER_HEX to 4L), latest)
    }

    @Test
    fun `getLatestVisibleForAllChats leaves out a chat whose messages are all deleted`() = runTest {
        dao.upsert(tombstone(1))
        dao.upsert(text(2, "two").copy(chatIdHex = OTHER_HEX))

        assertEquals(listOf(OTHER_HEX), dao.getLatestVisibleForAllChats().map { it.chatIdHex })
    }

    @Test
    fun `getLatestVisibleForAllChats leaves out a chat with no metadata row`() = runTest {
        dao.upsert(text(1, "one"))
        dao.upsert(text(2, "two").copy(chatIdHex = NO_METADATA_HEX))

        assertEquals(listOf(CHAT_HEX), dao.getLatestVisibleForAllChats().map { it.chatIdHex })
        assertEquals(listOf(CHAT_HEX), dao.observeLatestVisibleForAllChats().first().map { it.chatIdHex })
    }

    @Test
    fun `getUnreadSeqs returns the stamp of each stored key and leaves out the rest`() = runTest {
        dao.upsert(listOf(text(1, "one"), text(2, "two").copy(unreadSeq = 20)))
        dao.upsert(text(5, "five").copy(chatIdHex = OTHER_HEX, unreadSeq = 50))

        val stamps = dao.getUnreadSeqs(
            listOf(CHAT_HEX to 1L, CHAT_HEX to 2L, OTHER_HEX to 5L, CHAT_HEX to 5L, OTHER_HEX to 9L, CHAT_HEX to 2L),
        )

        assertEquals(mapOf((CHAT_HEX to 1L) to 1L, (CHAT_HEX to 2L) to 20L, (OTHER_HEX to 5L) to 50L), stamps)
        assertEquals(emptyMap(), dao.getUnreadSeqs(emptyList()))
    }

    @Test
    fun `getUnreadSeqs agrees with getUnreadSeq across more keys than one statement takes`() = runTest {
        val ids = 1L..(UNREAD_SEQ_CHUNK * 2 + 7L)
        dao.upsert(ids.filter { it % 3 != 0L }.map { text(it, "m$it").copy(unreadSeq = it * 10) })

        val stamps = dao.getUnreadSeqs(ids.map { CHAT_HEX to it })

        val expected = ids.mapNotNull { id -> dao.getUnreadSeq(CHAT_HEX, id)?.let { (CHAT_HEX to id) to it } }.toMap()
        assertEquals(expected, stamps)
        assertEquals(ids.count { it % 3 != 0L }, stamps.size)
    }

    @Test
    fun `getUnreadSeqs looks each key up by primary key`() {
        val plan = db.openHelper.writableDatabase.query(
            "EXPLAIN QUERY PLAN SELECT m.chat_id_hex, m.message_id, m.unread_seq FROM (VALUES (?,?),(?,?)) k " +
                "JOIN chat_messages m ON m.chat_id_hex = k.column1 AND m.message_id = k.column2",
            arrayOf<Any>(CHAT_HEX, 1L, OTHER_HEX, 2L),
        ).use { c -> buildList { while (c.moveToNext()) add(c.getString(c.getColumnIndexOrThrow("detail"))) } }

        assertTrue(plan.any { "SEARCH m USING" in it && "PRIMARY KEY" in it || "sqlite_autoindex_chat_messages_1" in it }, plan.toString())
        assertTrue(plan.none { it.startsWith("SCAN m") }, plan.toString())
    }

    @Test
    fun `on a shared timestamp both latest-visible reads pick the highest message id`() = runTest {
        val sameMs = 5_000L
        dao.upsert(listOf(3L, 1L, 2L).map { text(it, "m$it").copy(timestampEpochMs = sameMs) })

        assertEquals(3L, dao.getLatestVisible(CHAT_HEX)?.messageId)
        assertEquals(listOf(3L), dao.getLatestVisibleForAllChats().map { it.messageId })
    }

    /**
     * The optimistic row is written with no event sequence, because the client has none to write:
     * the server stamps it. Confirming has to carry the echo's stamp onto the row, or the message
     * stays at sequence 0 until something else refetches the chat — and everything keyed on the
     * stamp (edit, delete, last-writer-wins) treats it as unacknowledged in the meantime.
     */
    @Test
    fun `confirming a pending message carries the server's event sequence`() = runTest {
        dao.upsert(pending("hello"))

        dao.confirmPendingMessage(
            CHAT_HEX,
            CLIENT_HEX,
            text(7, "hello").copy(eventSequence = 42, unreadSeq = 3),
        )

        val stored = dao.getMessage(CHAT_HEX, 7)!!
        assertEquals(42L, stored.eventSequence)
        assertEquals(MessageStatus.SENT, stored.status)
        assertEquals(3L, stored.unreadSeq)
    }

    /**
     * Two messages can share a millisecond — a burst send, or a server batch stamped from one clock
     * read. `timestamp_epoch_ms DESC` alone leaves their order to SQLite, so a paged read that
     * re-queries per page can hand back the same row twice or skip one. The tie-breaker makes the
     * order total.
     */
    @Test
    fun `messages sharing a timestamp order by message id, newest first`() = runTest {
        val sameMs = 5_000L
        dao.upsert(
            listOf(
                text(1, "first").copy(timestampEpochMs = sameMs),
                text(2, "second").copy(timestampEpochMs = sameMs),
                text(3, "third").copy(timestampEpochMs = sameMs),
            )
        )

        val page = dao.observeMessagesPaged(CHAT_HEX).load(
            PagingSource.LoadParams.Refresh(null, 10, false)
        ) as PagingSource.LoadResult.Page

        assertEquals(listOf(3L, 2L, 1L), page.data.map { it.messageId })
    }

    /**
     * How far back a message sits from the newest, which is what bounds the jump walk. Counts
     * strictly newer rows, so the newest message is at distance 0.
     */
    @Test
    fun `countNewerThan measures the distance back to a message`() = runTest {
        dao.upsert((1L..5L).map { text(it, "m$it") })

        assertEquals(0, dao.countNewerThan(CHAT_HEX, 5 * 1_000))
        assertEquals(2, dao.countNewerThan(CHAT_HEX, 3 * 1_000))
        assertEquals(4, dao.countNewerThan(CHAT_HEX, 1 * 1_000))
    }

    @Test
    fun `countNewerThan ignores other chats`() = runTest {
        dao.upsert((1L..5L).map { text(it, "m$it") })
        dao.upsert(text(9, "elsewhere").copy(chatIdHex = OTHER_HEX))

        assertEquals(2, dao.countNewerThan(CHAT_HEX, 3 * 1_000))
    }

    /**
     * The unread divider's count, against the cases iOS encodes too: someone else's messages past
     * the viewer's READ pointer, without tombstones. The read-through message itself need not be
     * stored for the range to count.
     */
    private fun from(sender: String, messageId: Long) = text(messageId, "m$messageId").copy(senderIdHex = sender)

    private suspend fun unread(pointer: Long) = dao.countInboundAfter(CHAT_HEX, SELF_HEX, SELF_RECEIVER, pointer)

    @Test
    fun `newestInboundId is the highest id among others' messages`() = runTest {
        dao.upsert(listOf(from(SENDER_HEX, 3), from(SENDER_HEX, 15), from(SENDER_HEX, 7)))

        assertEquals(15L, dao.newestInboundId(CHAT_HEX, SELF_HEX, SELF_RECEIVER))
    }

    @Test
    fun `newestInboundId ignores the viewer's own and deleted rows`() = runTest {
        dao.upsert(listOf(from(SENDER_HEX, 3), from(SELF_HEX, 20), tombstone(30).copy(senderIdHex = SENDER_HEX)))

        assertEquals(3L, dao.newestInboundId(CHAT_HEX, SELF_HEX, SELF_RECEIVER))
    }

    @Test
    fun `newestInboundId is null for an empty chat`() = runTest {
        dao.upsert(listOf(from(SELF_HEX, 1)))

        assertNull(dao.newestInboundId(CHAT_HEX, SELF_HEX, SELF_RECEIVER))
        assertNull(dao.newestInboundId(OTHER_HEX, SELF_HEX, SELF_RECEIVER))
    }

    @Test
    fun `countInboundAfter counts only others' messages past the pointer`() = runTest {
        dao.upsert(listOf(from(SENDER_HEX, 1), from(SELF_HEX, 2), from(SENDER_HEX, 3), from(SENDER_HEX, 4)))

        assertEquals(2, unread(pointer = 2))
    }

    @Test
    fun `countInboundAfter is zero when nothing is past the pointer`() = runTest {
        dao.upsert(listOf(from(SENDER_HEX, 1), from(SENDER_HEX, 2)))

        assertEquals(0, unread(pointer = 2))
    }

    @Test
    fun `countInboundAfter ignores the viewer's own messages`() = runTest {
        dao.upsert(listOf(from(SENDER_HEX, 1), from(SELF_HEX, 2), from(SELF_HEX, 3)))

        assertEquals(0, unread(pointer = 1))
    }

    @Test
    fun `countInboundAfter counts past a read-through message that is gone`() = runTest {
        dao.upsert(listOf(from(SENDER_HEX, 1), from(SENDER_HEX, 3)))

        assertEquals(1, unread(pointer = 2))
    }

    @Test
    fun `countInboundAfter skips an unread tombstone`() = runTest {
        dao.upsert(listOf(from(SENDER_HEX, 1), from(SENDER_HEX, 2), from(SENDER_HEX, 3)))
        dao.upsert(tombstone(2))

        assertEquals(1, unread(pointer = 1))
    }

    @Test
    fun `countInboundAfter counts past the viewer's own first message`() = runTest {
        dao.upsert(listOf(from(SENDER_HEX, 1), from(SELF_HEX, 2), from(SENDER_HEX, 3)))

        assertEquals(1, unread(pointer = 1))
    }

    @Test
    fun `countInboundAfter ignores senderless rows and other chats`() = runTest {
        dao.upsert(listOf(from(SENDER_HEX, 1), text(2, "system").copy(senderIdHex = null)))
        dao.upsert(from(SENDER_HEX, 3).copy(chatIdHex = OTHER_HEX))

        assertEquals(0, unread(pointer = 1))
    }

    @Test
    fun `a system notice leaves the badge count, arrival cutoff, divider and own-send range unchanged`() = runTest {
        dao.upsert(listOf(from(SENDER_HEX, 1), from(SENDER_HEX, 2)))
        val before = listOf(
            unread(pointer = 1),
            dao.observeInboundCountAfter(CHAT_HEX, SELF_HEX, SELF_RECEIVER, 1).first(),
            dao.newestInboundId(CHAT_HEX, SELF_HEX, SELF_RECEIVER),
            dao.firstNotSentByAfter(CHAT_HEX, SELF_HEX, SELF_RECEIVER, 1),
            dao.getInboundMessagesInRange(CHAT_HEX, SELF_HEX, 0, 10).map { it.messageId },
        )

        dao.upsert(
            text(5, "").copy(
                senderIdHex = null,
                contentJson = listOf(MessageContentSerialized.System("Alex joined the group")),
            ),
        )

        val after = listOf(
            unread(pointer = 1),
            dao.observeInboundCountAfter(CHAT_HEX, SELF_HEX, SELF_RECEIVER, 1).first(),
            dao.newestInboundId(CHAT_HEX, SELF_HEX, SELF_RECEIVER),
            dao.firstNotSentByAfter(CHAT_HEX, SELF_HEX, SELF_RECEIVER, 1),
            dao.getInboundMessagesInRange(CHAT_HEX, SELF_HEX, 0, 10).map { it.messageId },
        )
        assertEquals(before, after)
        assertEquals(listOf<Any?>(1, 1, 2L, 2L, listOf(1L, 2L)), after)
    }

    private suspend fun firstNotOwn(pointer: Long) = dao.firstNotSentByAfter(CHAT_HEX, SELF_HEX, SELF_RECEIVER, pointer)

    @Test
    fun `firstNotSentByAfter is the first message past the pointer`() = runTest {
        dao.upsert(listOf(from(SENDER_HEX, 1), from(SELF_HEX, 2), from(SENDER_HEX, 3), from(SENDER_HEX, 4)))

        assertEquals(3L, firstNotOwn(pointer = 2))
    }

    @Test
    fun `firstNotSentByAfter steps over the viewer's own messages after the pointer`() = runTest {
        dao.upsert(listOf(from(SENDER_HEX, 1), from(SELF_HEX, 2), from(SELF_HEX, 3), from(SENDER_HEX, 4)))

        assertEquals(4L, firstNotOwn(pointer = 1))
    }

    @Test
    fun `firstNotSentByAfter lands on an unread tombstone`() = runTest {
        dao.upsert(listOf(from(SENDER_HEX, 1), from(SENDER_HEX, 2), from(SENDER_HEX, 3)))
        dao.upsert(tombstone(2))

        assertEquals(2L, firstNotOwn(pointer = 1))
    }

    @Test
    fun `firstNotSentByAfter is null when only the viewer's messages follow`() = runTest {
        dao.upsert(listOf(from(SENDER_HEX, 1), from(SELF_HEX, 2), from(SELF_HEX, 3)))
        dao.upsert(from(SENDER_HEX, 9).copy(chatIdHex = OTHER_HEX))

        assertEquals(null, firstNotOwn(pointer = 1))
    }

    @Test
    fun `hasAtOrBelow sees a stored row at or below the id, tombstones included`() = runTest {
        dao.upsert(listOf(from(SENDER_HEX, 3), from(SENDER_HEX, 4)))
        dao.upsert(from(SENDER_HEX, 1).copy(chatIdHex = OTHER_HEX))

        assertEquals(false, dao.hasAtOrBelow(CHAT_HEX, 2))
        assertEquals(true, dao.hasAtOrBelow(CHAT_HEX, 3))

        dao.upsert(tombstone(3))
        assertEquals(true, dao.hasAtOrBelow(CHAT_HEX, 3))
    }

    @Test
    fun `countAfter counts every stored row past the id`() = runTest {
        dao.upsert(listOf(from(SENDER_HEX, 1), from(SELF_HEX, 2), from(SENDER_HEX, 3), from(SENDER_HEX, 4)))
        dao.upsert(tombstone(3))
        dao.upsert(from(SENDER_HEX, 9).copy(chatIdHex = OTHER_HEX))

        assertEquals(3, dao.countAfter(CHAT_HEX, 1))
    }

    /**
     * Killing the app mid-send leaves the row `SENDING` with nothing alive to move it: failure is
     * only ever written from the `onFailure` of the coroutine that issued the send. The sweep is
     * what a fresh process has instead of that coroutine.
     */
    @Test
    fun `the sweep fails a send a dead process left in flight`() = runTest {
        dao.upsert(pending("half-sent"))

        dao.failInterruptedSends()

        val stored = dao.getByClientId(CHAT_HEX, CLIENT_HEX)!!
        assertEquals(MessageStatus.FAILED, stored.status)
        // The retry re-sends under this id, so losing it would lose the affordance with it.
        assertEquals(CLIENT_HEX, stored.pendingClientIdHex)
    }

    /**
     * The point of failing the row rather than leaving it pending. The rescue that every refresh
     * carrying a self-authored message runs only replaces `SENDING` rows, and its oldest-first pass
     * would pair this one with an unrelated copy. A swept row is durable where a pending one is
     * deleted along with the text the user typed.
     */
    @Test
    fun `a swept row survives the refresh that would have deleted it`() = runTest {
        dao.upsert(pending("half-sent"))
        dao.failInterruptedSends()

        dao.upsertRescuingPending(CHAT_HEX, SENDER_HEX, listOf(text(1, "from the server")))

        assertEquals(MessageStatus.FAILED, dao.getByClientId(CHAT_HEX, CLIENT_HEX)?.status)
    }

    @Test
    fun `the sweep leaves a denied send alone`() = runTest {
        dao.upsert(pending("refused"))
        dao.updatePendingStatus(CHAT_HEX, CLIENT_HEX, MessageStatus.DENIED)

        dao.failInterruptedSends()

        assertEquals(MessageStatus.DENIED, dao.getByClientId(CHAT_HEX, CLIENT_HEX)?.status)
    }

    /** A confirm that lands after the denial means the server took it after all. */
    @Test
    fun `a late confirm settles a denied send as sent`() = runTest {
        dao.upsert(pending("refused"))
        dao.updatePendingStatus(CHAT_HEX, CLIENT_HEX, MessageStatus.DENIED)

        dao.confirmPendingMessage(CHAT_HEX, CLIENT_HEX, text(6, "refused"))

        assertEquals(MessageStatus.SENT, dao.getByClientId(CHAT_HEX, CLIENT_HEX)?.status)
    }

    @Test
    fun `a refresh drops a denied send like a failed one`() = runTest {
        dao.upsert(pending("refused"))
        dao.updatePendingStatus(CHAT_HEX, CLIENT_HEX, MessageStatus.DENIED)

        dao.deletePendingExcept(CHAT_HEX, CLIENT_HEX, keepMessageId = 99)

        assertNull(dao.getByClientId(CHAT_HEX, CLIENT_HEX))
    }

    @Test
    fun `the sweep leaves a sent message alone`() = runTest {
        dao.upsert(text(1, "already sent"))

        dao.failInterruptedSends()

        assertEquals(MessageStatus.SENT, dao.getMessage(CHAT_HEX, 1)?.status)
    }

    // region One row per client id

    /**
     * The client id is the transcript's item key. A second row under it puts two items under one
     * key in the LazyColumn, which throws on every open of the chat (Bugsnag 6ac2ccde).
     */
    @Test
    fun `a write cannot give a client id to a second row`() = runTest {
        dao.upsert(text(1, "confirmed send").copy(pendingClientIdHex = CLIENT_HEX))

        dao.upsert(text(2, "someone else's claim").copy(pendingClientIdHex = CLIENT_HEX))

        assertEquals(CLIENT_HEX, dao.getMessage(CHAT_HEX, 1)?.pendingClientIdHex)
        assertNull(dao.getMessage(CHAT_HEX, 2)?.pendingClientIdHex)
    }

    @Test
    fun `a refused claim leaves the row's own client id in place`() = runTest {
        dao.upsert(text(1, "confirmed send").copy(pendingClientIdHex = CLIENT_HEX))
        dao.upsert(text(2, "other send").copy(pendingClientIdHex = "aaaa"))

        dao.upsert(text(2, "edited").copy(pendingClientIdHex = CLIENT_HEX))

        assertEquals("aaaa", dao.getMessage(CHAT_HEX, 2)?.pendingClientIdHex)
        assertEquals(CLIENT_HEX, dao.getMessage(CHAT_HEX, 1)?.pendingClientIdHex)
    }

    @Test
    fun `a row keeps its own client id when it is rewritten`() = runTest {
        dao.upsert(text(1, "sent").copy(pendingClientIdHex = CLIENT_HEX))

        dao.upsert(text(1, "edited"))

        assertEquals(CLIENT_HEX, dao.getMessage(CHAT_HEX, 1)?.pendingClientIdHex)
    }

    @Test
    fun `the same client id in another chat is not a conflict`() = runTest {
        dao.upsert(text(1, "here").copy(pendingClientIdHex = CLIENT_HEX))

        dao.upsert(text(1, "there").copy(chatIdHex = OTHER_HEX, pendingClientIdHex = CLIENT_HEX))

        assertEquals(CLIENT_HEX, dao.getMessage(OTHER_HEX, 1)?.pendingClientIdHex)
    }

    /**
     * A page carries old self-sent messages as well as the new send. Only one this device has not
     * stored can be the pending row's server copy; a stored one was confirmed already.
     */
    @Test
    fun `the rescue gives the pending id to the new copy, not a stored message`() = runTest {
        dao.upsert(text(1, "old"))
        dao.upsert(pending("new"))

        dao.upsertRescuingPending(CHAT_HEX, SENDER_HEX, listOf(text(1, "old"), text(2, "new")))

        assertNull(dao.getMessage(CHAT_HEX, 1)?.pendingClientIdHex)
        assertEquals(CLIENT_HEX, dao.getMessage(CHAT_HEX, 2)?.pendingClientIdHex)
        assertNull(dao.getMessage(CHAT_HEX, -1), "the pending row is replaced by its server copy")
    }

    @Test
    fun `the rescue pairs each send with the copy of the same content`() = runTest {
        dao.upsert(pending("first"))
        dao.upsert(pending("second").copy(messageId = -2, timestampEpochMs = 2, pendingClientIdHex = SECOND_CLIENT_HEX))

        dao.upsertRescuingPending(CHAT_HEX, SENDER_HEX, listOf(text(5, "second"), text(6, "first")))

        assertEquals(SECOND_CLIENT_HEX, dao.getMessage(CHAT_HEX, 5)?.pendingClientIdHex)
        assertEquals(CLIENT_HEX, dao.getMessage(CHAT_HEX, 6)?.pendingClientIdHex)
    }

    @Test
    fun `the rescue leaves another sender's message alone`() = runTest {
        dao.upsert(pending("mine"))

        dao.upsertRescuingPending(CHAT_HEX, SENDER_HEX, listOf(text(3, "theirs").copy(senderIdHex = "9999")))

        assertNull(dao.getMessage(CHAT_HEX, 3)?.pendingClientIdHex)
    }

    @Test
    fun `an unconfirmed newer send does not take the id of an older send's copy`() = runTest {
        dao.upsert(pending("a"))
        dao.upsert(pending("b").copy(messageId = -2, timestampEpochMs = 2, pendingClientIdHex = SECOND_CLIENT_HEX))

        dao.upsertRescuingPending(CHAT_HEX, SENDER_HEX, listOf(text(5, "a")))

        assertEquals(CLIENT_HEX, dao.getMessage(CHAT_HEX, 5)?.pendingClientIdHex)
        assertNotEquals(SECOND_CLIENT_HEX, dao.getMessage(CHAT_HEX, 5)?.pendingClientIdHex)
    }

    /**
     * Two quick sends, and the stream delivers the first one's copy while the second is still in
     * flight. Deleting the second row would drop the text from the transcript, and its own confirm
     * or fail would then match no row, so a failed send would leave no retry.
     */
    @Test
    fun `an echo leaves another send that is still in flight`() = runTest {
        dao.upsert(pending("a"))
        dao.upsert(pending("b").copy(messageId = -2, timestampEpochMs = 2, pendingClientIdHex = SECOND_CLIENT_HEX))

        dao.upsertRescuingPending(CHAT_HEX, SENDER_HEX, listOf(text(5, "a")))

        assertNull(dao.getMessage(CHAT_HEX, -1), "the echoed row is replaced by its server copy")
        val inFlight = dao.getByClientId(CHAT_HEX, SECOND_CLIENT_HEX)
        assertEquals(-2, inFlight?.messageId)
        assertEquals(MessageStatus.SENDING, inFlight?.status)
    }

    @Test
    fun `content beats order when another device's message is on the page`() = runTest {
        dao.upsert(pending("mine"))

        dao.upsertRescuingPending(
            CHAT_HEX,
            SENDER_HEX,
            listOf(text(4, "other device"), text(5, "mine"), text(6, "later other device")),
        )

        assertEquals(CLIENT_HEX, dao.getMessage(CHAT_HEX, 5)?.pendingClientIdHex)
        assertNull(dao.getMessage(CHAT_HEX, 4)?.pendingClientIdHex)
        assertNull(dao.getMessage(CHAT_HEX, 6)?.pendingClientIdHex)
    }

    @Test
    fun `sends whose content differs pair oldest first`() = runTest {
        dao.upsert(pending("local-a"))
        dao.upsert(pending("local-b").copy(messageId = -2, timestampEpochMs = 2, pendingClientIdHex = SECOND_CLIENT_HEX))

        dao.upsertRescuingPending(CHAT_HEX, SENDER_HEX, listOf(text(5, "server-a"), text(6, "server-b")))

        assertEquals(CLIENT_HEX, dao.getMessage(CHAT_HEX, 5)?.pendingClientIdHex)
        assertEquals(SECOND_CLIENT_HEX, dao.getMessage(CHAT_HEX, 6)?.pendingClientIdHex)
    }

    private suspend fun twoSendsOf(body: String) {
        dao.upsert(pending(body))
        dao.upsert(pending(body).copy(messageId = -2, timestampEpochMs = 2, pendingClientIdHex = SECOND_CLIENT_HEX))
    }

    /** By content, the older send would take this copy and the newer one would spin on. */
    @Test
    fun `an echo with a client id replaces its own send, not an older send of the same text`() = runTest {
        twoSendsOf("same")

        dao.upsertRescuingPending(CHAT_HEX, SENDER_HEX, listOf(text(5, "same")), mapOf(5L to SECOND_CLIENT_HEX))

        assertEquals(SECOND_CLIENT_HEX, dao.getMessage(CHAT_HEX, 5)?.pendingClientIdHex)
        assertNull(dao.getMessage(CHAT_HEX, -2), "the echoed send is replaced by its server copy")
        val older = dao.getByClientId(CHAT_HEX, CLIENT_HEX)
        assertEquals(-1, older?.messageId)
        assertEquals(MessageStatus.SENDING, older?.status)
    }

    @Test
    fun `an echo with an unknown client id is stored without touching a send of the same text`() = runTest {
        dao.upsert(pending("same"))

        dao.upsertRescuingPending(CHAT_HEX, SENDER_HEX, listOf(text(5, "same")), mapOf(5L to "0bad"))

        val stored = dao.getMessage(CHAT_HEX, 5)
        assertEquals(MessageStatus.SENT, stored?.status)
        assertNull(stored?.pendingClientIdHex)
        assertEquals(MessageStatus.SENDING, dao.getByClientId(CHAT_HEX, CLIENT_HEX)?.status)
    }

    /** The send the id settled must not be paired a second time by the content pass. */
    @Test
    fun `a copy without a client id pairs by content beside one that carries an id`() = runTest {
        twoSendsOf("same")

        dao.upsertRescuingPending(
            CHAT_HEX,
            SENDER_HEX,
            listOf(text(5, "same"), text(6, "same")),
            mapOf(5L to SECOND_CLIENT_HEX),
        )

        assertEquals(SECOND_CLIENT_HEX, dao.getMessage(CHAT_HEX, 5)?.pendingClientIdHex)
        assertEquals(CLIENT_HEX, dao.getMessage(CHAT_HEX, 6)?.pendingClientIdHex)
        assertNull(dao.getMessage(CHAT_HEX, -1))
        assertNull(dao.getMessage(CHAT_HEX, -2))
    }

    /** A send swept to FAILED at launch, or timed out, can still have reached the server. */
    @Test
    fun `an echo with a client id replaces a send that failed`() = runTest {
        dao.upsert(pending("landed late").copy(status = MessageStatus.FAILED))

        dao.upsertRescuingPending(CHAT_HEX, SENDER_HEX, listOf(text(5, "landed late")), mapOf(5L to CLIENT_HEX))

        assertNull(dao.getMessage(CHAT_HEX, -1))
        assertEquals(5L, dao.getByClientId(CHAT_HEX, CLIENT_HEX)?.messageId)
        assertEquals(MessageStatus.SENT, dao.getMessage(CHAT_HEX, 5)?.status)
    }

    /** The server refused a denied send, so no server copy is that send. */
    @Test
    fun `an echo with a client id leaves a denied send alone`() = runTest {
        dao.upsert(pending("refused").copy(status = MessageStatus.DENIED))

        dao.upsertRescuingPending(CHAT_HEX, SENDER_HEX, listOf(text(5, "refused")), mapOf(5L to CLIENT_HEX))

        assertEquals(MessageStatus.DENIED, dao.getMessage(CHAT_HEX, -1)?.status)
        assertEquals(-1L, dao.getByClientId(CHAT_HEX, CLIENT_HEX)?.messageId)
        assertNull(dao.getMessage(CHAT_HEX, 5)?.pendingClientIdHex)
        assertEquals(MessageStatus.SENT, dao.getMessage(CHAT_HEX, 5)?.status)
    }

    @Test
    fun `a re-delivered echo already stored still clears the send that holds its id`() = runTest {
        dao.upsert(text(5, "landed late"))
        dao.upsert(pending("landed late").copy(status = MessageStatus.FAILED))

        dao.upsertRescuingPending(CHAT_HEX, SENDER_HEX, listOf(text(5, "landed late")), mapOf(5L to CLIENT_HEX))

        assertNull(dao.getMessage(CHAT_HEX, -1))
        assertEquals(CLIENT_HEX, dao.getMessage(CHAT_HEX, 5)?.pendingClientIdHex)
    }

    @Test
    fun `an echo from another sender does not take this device's send`() = runTest {
        dao.upsert(pending("same"))

        dao.upsertRescuingPending(
            CHAT_HEX,
            SENDER_HEX,
            listOf(text(5, "same").copy(senderIdHex = "9999")),
            mapOf(5L to CLIENT_HEX),
        )

        assertNull(dao.getMessage(CHAT_HEX, 5)?.pendingClientIdHex)
        assertEquals(MessageStatus.SENDING, dao.getByClientId(CHAT_HEX, CLIENT_HEX)?.status)
    }

    @Test
    fun `an echo does not settle a send in another chat under the same client id`() = runTest {
        dao.upsert(pending("same").copy(chatIdHex = OTHER_HEX))

        dao.upsertRescuingPending(CHAT_HEX, SENDER_HEX, listOf(text(5, "same")), mapOf(5L to CLIENT_HEX))

        assertEquals(MessageStatus.SENDING, dao.getByClientId(OTHER_HEX, CLIENT_HEX)?.status)
        assertNull(dao.getMessage(CHAT_HEX, 5)?.pendingClientIdHex)
    }

    @Test
    fun `a failed send shows as sent once its echo sends the row`() = runTest {
        dao.upsert(send(CLIENT_HEX, tapMs = 10, status = MessageStatus.FAILED))
        dao.upsert(from(SELF_HEX, 6).copy(pendingClientIdHex = SECOND_CLIENT_HEX))
        dao.upsert(text(7, "elsewhere").copy(chatIdHex = OTHER_HEX, pendingClientIdHex = SECOND_CLIENT_HEX))
        val ids = listOf(CLIENT_HEX, SECOND_CLIENT_HEX)
        assertEquals(emptyList(), dao.observeSentClientIds(listOf(CHAT_HEX), SENDER_HEX, ids).first())

        dao.upsertRescuingPending(CHAT_HEX, SENDER_HEX, listOf(text(5, "late")), mapOf(5L to CLIENT_HEX))

        // Only the sender's own sent row in a chat asked about counts: not another member's row,
        // and not the sender's row in a chat no failed send is in.
        assertEquals(listOf(CLIENT_HEX), dao.observeSentClientIds(listOf(CHAT_HEX), SENDER_HEX, ids).first())
    }

    // region Send order

    /** A send tapped at [tapMs], as the composer writes it: keyed and timed by the tap. */
    private fun send(clientIdHex: String, tapMs: Long, status: MessageStatus = MessageStatus.SENDING) =
        pending("tap $tapMs").copy(messageId = -tapMs, timestampEpochMs = tapMs, pendingClientIdHex = clientIdHex, status = status)

    /** The transcript as the chat reads it, each row named by its client id or message id. */
    private suspend fun transcript(chatIdHex: String = CHAT_HEX) =
        dao.observeMessages(chatIdHex).first().map { it.pendingClientIdHex ?: "#${it.messageId}" }

    /**
     * A settled send takes the server's time, which is later than the tap time a send still in
     * flight holds. Left there, the second send would sit above the first until its own echo.
     */
    @Test
    fun `an echo keeps a later send below the send it settles`() = runTest {
        dao.upsert(send(CLIENT_HEX, tapMs = 10))
        dao.upsert(send(SECOND_CLIENT_HEX, tapMs = 11))

        dao.upsertRescuingPending(CHAT_HEX, SENDER_HEX, listOf(text(5, "tap 10")), mapOf(5L to CLIENT_HEX))

        assertEquals(listOf(CLIENT_HEX, SECOND_CLIENT_HEX), transcript())
        val later = dao.getByClientId(CHAT_HEX, SECOND_CLIENT_HEX)!!
        assertEquals(MessageStatus.SENDING, later.status)
        assertEquals(5_001L, later.timestampEpochMs)
    }

    @Test
    fun `a confirm that lands before the echo keeps a later send below it`() = runTest {
        dao.upsert(send(CLIENT_HEX, tapMs = 10))
        dao.upsert(send(SECOND_CLIENT_HEX, tapMs = 11))

        dao.confirmPendingMessage(CHAT_HEX, CLIENT_HEX, text(5, "tap 10"))

        assertEquals(listOf(CLIENT_HEX, SECOND_CLIENT_HEX), transcript())
        assertEquals(MessageStatus.SENDING, dao.getByClientId(CHAT_HEX, SECOND_CLIENT_HEX)?.status)
    }

    @Test
    fun `echoes in one write keep the sends after them in tap order`() = runTest {
        dao.upsert(send("a1", tapMs = 10))
        dao.upsert(send("b2", tapMs = 11))
        dao.upsert(send("c3", tapMs = 12))

        // The second send's copy listed first, so the order doesn't hang on the write's order.
        dao.upsertRescuingPending(
            CHAT_HEX,
            SENDER_HEX,
            listOf(text(6, "tap 11"), text(5, "tap 10")),
            mapOf(5L to "a1", 6L to "b2"),
        )

        assertEquals(listOf("a1", "b2", "c3"), transcript())
        assertEquals(6_001L, dao.getByClientId(CHAT_HEX, "c3")?.timestampEpochMs)
    }

    @Test
    fun `a later send already past the server's time keeps its own time`() = runTest {
        dao.upsert(send(CLIENT_HEX, tapMs = 10))
        dao.upsert(send(SECOND_CLIENT_HEX, tapMs = 9_000))

        dao.upsertRescuingPending(CHAT_HEX, SENDER_HEX, listOf(text(5, "tap 10")), mapOf(5L to CLIENT_HEX))

        assertEquals(9_000L, dao.getByClientId(CHAT_HEX, SECOND_CLIENT_HEX)?.timestampEpochMs)
    }

    @Test
    fun `only this sender's unsent rows after the settled send move`() = runTest {
        dao.upsert(send("before", tapMs = 5))
        dao.upsert(send(CLIENT_HEX, tapMs = 10))
        dao.upsert(text(7, "peer").copy(senderIdHex = "9999", timestampEpochMs = 20))
        dao.upsert(send("other device", tapMs = 21).copy(senderIdHex = "9999"))
        dao.upsert(send("elsewhere", tapMs = 22).copy(chatIdHex = OTHER_HEX))

        dao.upsertRescuingPending(CHAT_HEX, SENDER_HEX, listOf(text(5, "tap 10")), mapOf(5L to CLIENT_HEX))

        assertEquals(5L, dao.getByClientId(CHAT_HEX, "before")?.timestampEpochMs)
        assertEquals(20L, dao.getMessage(CHAT_HEX, 7)?.timestampEpochMs)
        assertEquals(21L, dao.getByClientId(CHAT_HEX, "other device")?.timestampEpochMs)
        assertEquals(22L, dao.getByClientId(OTHER_HEX, "elsewhere")?.timestampEpochMs)
    }

    /**
     * Pinned on purpose: a failed send tapped after the one a retry just landed stays below it, as
     * it was tapped, rather than above it at its old time.
     */
    @Test
    fun `a failed send tapped after a retried one moves down with it`() = runTest {
        dao.upsert(send(CLIENT_HEX, tapMs = 10))
        dao.upsert(send(SECOND_CLIENT_HEX, tapMs = 11, status = MessageStatus.FAILED))

        dao.upsertRescuingPending(CHAT_HEX, SENDER_HEX, listOf(text(5, "tap 10")), mapOf(5L to CLIENT_HEX))

        assertEquals(listOf(CLIENT_HEX, SECOND_CLIENT_HEX), transcript())
        assertEquals(MessageStatus.FAILED, dao.getByClientId(CHAT_HEX, SECOND_CLIENT_HEX)?.status)
    }

    /** Tapped before the first send's server time, but written after its echo, so no re-anchor saw it. */
    @Test
    fun `sends written after an earlier send settled sort below it in tap order`() = runTest {
        dao.insertPending(send(CLIENT_HEX, tapMs = 10))
        dao.upsertRescuingPending(CHAT_HEX, SENDER_HEX, listOf(text(5, "tap 10")), mapOf(5L to CLIENT_HEX))

        dao.insertPending(send("b2", tapMs = 11))
        dao.insertPending(send("c3", tapMs = 12))

        assertEquals(listOf(CLIENT_HEX, "b2", "c3"), transcript())
        assertEquals(5_001L, dao.getByClientId(CHAT_HEX, "b2")?.timestampEpochMs)
    }

    @Test
    fun `a send tapped after the sender's latest row keeps its tap time`() = runTest {
        dao.upsert(text(5, "sent"))

        assertEquals(9_000L, dao.insertPending(send(CLIENT_HEX, tapMs = 9_000)).timestampEpochMs)
    }

    @Test
    fun `rewriting a send under its client id doesn't place it after itself`() = runTest {
        dao.insertPending(send(CLIENT_HEX, tapMs = 10))

        dao.insertPending(send(CLIENT_HEX, tapMs = 10).copy(contentJson = text(1, "with image").contentJson))

        assertEquals(10L, dao.getByClientId(CHAT_HEX, CLIENT_HEX)?.timestampEpochMs)
    }

    @Test
    fun `only the sender's rows in the same chat place a new send`() = runTest {
        dao.upsert(text(7, "peer").copy(senderIdHex = "9999", timestampEpochMs = 9_000))
        dao.upsert(text(8, "elsewhere").copy(chatIdHex = OTHER_HEX, senderIdHex = SENDER_HEX, timestampEpochMs = 9_000))

        assertEquals(11L, dao.insertPending(send(CLIENT_HEX, tapMs = 11)).timestampEpochMs)
    }

    // endregion

    @Test
    fun `the repair keeps the id on the newer of two sent rows`() = runTest {
        dao.insert(text(1, "misassigned").copy(pendingClientIdHex = CLIENT_HEX))
        dao.insert(text(2, "the real send").copy(pendingClientIdHex = CLIENT_HEX))

        dao.clearDuplicateClientIds()

        assertNull(dao.getMessage(CHAT_HEX, 1)?.pendingClientIdHex)
        assertEquals(CLIENT_HEX, dao.getMessage(CHAT_HEX, 2)?.pendingClientIdHex)
    }

    @Test
    fun `the repair leaves only the highest of three sent holders with the id`() = runTest {
        dao.insert(text(1, "a").copy(pendingClientIdHex = CLIENT_HEX))
        dao.insert(text(2, "b").copy(pendingClientIdHex = CLIENT_HEX))
        dao.insert(text(3, "c").copy(pendingClientIdHex = CLIENT_HEX))

        dao.clearDuplicateClientIds()

        assertNull(dao.getMessage(CHAT_HEX, 1)?.pendingClientIdHex)
        assertNull(dao.getMessage(CHAT_HEX, 2)?.pendingClientIdHex)
        assertEquals(CLIENT_HEX, dao.getMessage(CHAT_HEX, 3)?.pendingClientIdHex)
    }

    /** Retry re-sends under the client id, so a failed row losing it would lose the retry. */
    @Test
    fun `the repair keeps the id on a row still waiting to send`() = runTest {
        dao.insert(text(5, "sent").copy(pendingClientIdHex = CLIENT_HEX))
        dao.insert(pending("failed").copy(status = MessageStatus.FAILED))

        dao.clearDuplicateClientIds()

        assertNull(dao.getMessage(CHAT_HEX, 5)?.pendingClientIdHex)
        assertEquals(CLIENT_HEX, dao.getMessage(CHAT_HEX, -1)?.pendingClientIdHex)
    }

    @Test
    fun `the repair leaves single holders alone, in this chat and others`() = runTest {
        dao.insert(text(1, "here").copy(pendingClientIdHex = CLIENT_HEX))
        dao.insert(text(1, "there").copy(chatIdHex = OTHER_HEX, pendingClientIdHex = CLIENT_HEX))

        dao.clearDuplicateClientIds()

        assertEquals(CLIENT_HEX, dao.getMessage(CHAT_HEX, 1)?.pendingClientIdHex)
        assertEquals(CLIENT_HEX, dao.getMessage(OTHER_HEX, 1)?.pendingClientIdHex)
    }

    /** The check gates the repair at every login, so it has to go quiet once the repair has run. */
    @Test
    fun `the check finds a shared id until the repair runs`() = runTest {
        dao.insert(text(1, "misassigned").copy(pendingClientIdHex = CLIENT_HEX))
        dao.insert(text(2, "the real send").copy(pendingClientIdHex = CLIENT_HEX))
        assertEquals(true, dao.hasDuplicateClientIds())

        dao.clearDuplicateClientIds()

        assertEquals(false, dao.hasDuplicateClientIds())
    }

    @Test
    fun `the check ignores one id held once in each of two chats`() = runTest {
        dao.insert(text(1, "here").copy(pendingClientIdHex = CLIENT_HEX))
        dao.insert(text(1, "there").copy(chatIdHex = OTHER_HEX, pendingClientIdHex = CLIENT_HEX))
        dao.insert(text(2, "no id"))
        dao.insert(text(3, "no id either"))

        assertEquals(false, dao.hasDuplicateClientIds())
    }

    // endregion

    // region Confirming after a mis-tagged rescue

    /**
     * Photo P, then text T. A refresh carries P's server copy but not T's; P's pending row is held
     * back by its upload, T has no content match, so [ChatMessageDao.upsertRescuingPending]'s
     * oldest-first pass gives T's client id to P's copy and drops T's pending row. Built here
     * directly: P's copy at 5, holding T's id ([CLIENT_HEX]), and no row left for T.
     */
    private suspend fun storeMisTaggedPhoto() {
        dao.insert(text(5, "photo").copy(pendingClientIdHex = CLIENT_HEX))
    }

    @Test
    fun `confirming a text not yet stored leaves the photo that took its id`() = runTest {
        storeMisTaggedPhoto()

        dao.confirmPendingMessage(CHAT_HEX, CLIENT_HEX, text(6, "text"))

        val photo = dao.getMessage(CHAT_HEX, 5)!!
        assertEquals(listOf(MessageContentSerialized.Text("photo")), photo.contentJson)
        assertEquals(CLIENT_HEX, photo.pendingClientIdHex)
        assertNull(dao.getMessage(CHAT_HEX, 6))
    }

    @Test
    fun `confirming an encrypted text not yet stored leaves the photo's content alone`() = runTest {
        storeMisTaggedPhoto()

        dao.confirmPendingMessage(
            CHAT_HEX,
            CLIENT_HEX,
            text(6, "text").copy(ciphertextJson = cipherJson, encryptionState = EncryptionState.DECRYPTED),
            replaceContent = true,
        )

        val photo = dao.getMessage(CHAT_HEX, 5)!!
        assertEquals(listOf(MessageContentSerialized.Text("photo")), photo.contentJson)
        assertNull(photo.ciphertextJson)
        assertNull(photo.encryptionState)
        assertNull(dao.getMessage(CHAT_HEX, 6))
    }

    @Test
    fun `confirming a text already stored keeps the photo that took its id`() = runTest {
        storeMisTaggedPhoto()
        dao.insert(text(6, "text"))

        dao.confirmPendingMessage(CHAT_HEX, CLIENT_HEX, text(6, "text"))

        assertEquals(listOf(MessageContentSerialized.Text("photo")), dao.getMessage(CHAT_HEX, 5)?.contentJson)
        assertEquals(listOf(MessageContentSerialized.Text("text")), dao.getMessage(CHAT_HEX, 6)?.contentJson)
    }

    // endregion

    // region Reactions

    private fun reactionsJson(vararg entries: Pair<String, Long>) = reactionJsonCodec.encodeToString(
        ReactionSummarySerialized(
            messageId = 1,
            reactions = entries.map { (emoji, version) ->
                EmojiReactionSerialized(emoji = emoji, count = version, sampleReactors = emptyList(), version = version)
            },
        )
    )

    private fun versionsByEmoji(json: String?) = json
        ?.let { reactionJsonCodec.decodeFromString<ReactionSummarySerialized>(it) }
        ?.reactions
        ?.associate { it.emoji to it.version }
        .orEmpty()

    private fun countsByEmoji(json: String?) = json
        ?.let { reactionJsonCodec.decodeFromString<ReactionSummarySerialized>(it) }
        ?.reactions
        ?.associate { it.emoji to it.count }
        .orEmpty()

    /**
     * A plain content upsert (edit, delivery-status refresh, server echo) carries no reaction data
     * of its own. It must not wipe out a reaction a prior `ReactionUpdate` already confirmed.
     */
    @Test
    fun `upsert without reactions keeps the reactions already stored`() = runTest {
        dao.upsert(text(1, "hi"))
        dao.mergeReactionsJson(CHAT_HEX, 1, reactionsJson("👍" to 1))

        dao.upsert(text(1, "hi edited"))

        assertEquals(mapOf("👍" to 1L), versionsByEmoji(dao.getReactionsJson(CHAT_HEX, 1)))
    }

    /** An upsert carrying a newer reaction summary wins over the older one on disk. */
    @Test
    fun `upsert with a newer reaction summary replaces the stale one`() = runTest {
        dao.upsert(text(1, "hi"))
        dao.mergeReactionsJson(CHAT_HEX, 1, reactionsJson("👍" to 1))

        dao.upsert(text(1, "hi").copy(reactionsJson = reactionsJson("👍" to 2)))

        assertEquals(mapOf("👍" to 2L), versionsByEmoji(dao.getReactionsJson(CHAT_HEX, 1)))
    }

    /** An upsert carrying a stale reaction summary does not regress the newer one on disk. */
    @Test
    fun `upsert with a stale reaction summary is ignored`() = runTest {
        dao.upsert(text(1, "hi"))
        dao.mergeReactionsJson(CHAT_HEX, 1, reactionsJson("👍" to 5))

        dao.upsert(text(1, "hi").copy(reactionsJson = reactionsJson("👍" to 2)))

        assertEquals(mapOf("👍" to 5L), versionsByEmoji(dao.getReactionsJson(CHAT_HEX, 1)))
    }

    @Test
    fun `updateReactionsJson writes reactions without touching other columns`() = runTest {
        dao.upsert(text(1, "hi"))

        dao.updateReactionsJson(CHAT_HEX, 1, reactionsJson("❤️" to 1))

        val stored = dao.getMessage(CHAT_HEX, 1)!!
        assertEquals("hi", (stored.contentJson?.first() as MessageContentSerialized.Text).text)
        assertEquals(mapOf("❤️" to 1L), versionsByEmoji(stored.reactionsJson))
    }

    @Test
    fun `mergeReactionsJson does nothing for a message that isn't stored`() = runTest {
        dao.mergeReactionsJson(CHAT_HEX, 99, reactionsJson("👍" to 1))

        assertNull(dao.getReactionsJson(CHAT_HEX, 99))
    }

    /**
     * A stored emoji the incoming payload omits is treated as emptied on the server (mirrors iOS's
     * `applySummary`), not left stale: it tombstones to count 0 while keeping its version.
     */
    @Test
    fun `batch mergeReactionsJson merges every stored message and skips unstored ones`() = runTest {
        dao.upsert(text(1, "one"))
        dao.upsert(text(2, "two"))
        dao.mergeReactionsJson(CHAT_HEX, 1, reactionsJson("👍" to 1))

        dao.mergeReactionsJson(
            CHAT_HEX,
            mapOf(
                1L to reactionsJson("👍" to 2),
                2L to reactionsJson("❤️" to 1),
                99L to reactionsJson("🔥" to 1),
            ),
        )

        assertEquals(mapOf("👍" to 2L), versionsByEmoji(dao.getReactionsJson(CHAT_HEX, 1)))
        assertEquals(mapOf("❤️" to 1L), versionsByEmoji(dao.getReactionsJson(CHAT_HEX, 2)))
        assertEquals(false, dao.exists(CHAT_HEX, 99))
    }

    @Test
    fun `mergeReactionsJson tombstones a stored emoji the incoming payload omits`() = runTest {
        dao.upsert(text(1, "hi"))
        dao.mergeReactionsJson(CHAT_HEX, 1, reactionsJson("👍" to 1, "❤️" to 1))

        dao.mergeReactionsJson(CHAT_HEX, 1, reactionsJson("👍" to 2))

        assertEquals(
            mapOf("👍" to 2L, "❤️" to 1L),
            versionsByEmoji(dao.getReactionsJson(CHAT_HEX, 1)),
        )
        assertEquals(
            mapOf("👍" to 2L, "❤️" to 0L),
            countsByEmoji(dao.getReactionsJson(CHAT_HEX, 1)),
        )
    }

    // endregion

    @Test
    fun `upsert of an unchanged row writes nothing`() = runTest {
        dao.upsert(text(1, "hi"))
        val before = totalChanges()

        dao.upsert(text(1, "hi"))

        assertEquals(before, totalChanges())
    }

    @Test
    fun `upsert of a changed row still writes it`() = runTest {
        dao.upsert(text(1, "hi"))
        val before = totalChanges()

        dao.upsert(text(1, "edited"))

        assertEquals(true, totalChanges() > before)
        assertEquals(listOf(MessageContentSerialized.Text("edited")), dao.getMessage(CHAT_HEX, 1)?.contentJson)
    }

    /** SQLite's running count of rows written on this connection, triggers included. */
    // region end-to-end encryption

    private val cipherJson = listOf(MessageContentSerialized.Encrypted(scheme = 1, nonce = "AA", ciphertext = "BB"))

    private fun encrypted(messageId: Long, state: EncryptionState) = ChatMessageEntity(
        chatIdHex = CHAT_HEX,
        messageId = messageId,
        senderIdHex = SENDER_HEX,
        contentJson = if (state == EncryptionState.DECRYPTED) listOf(MessageContentSerialized.Text("hi")) else cipherJson,
        timestampEpochMs = messageId * 1_000,
        unreadSeq = messageId,
        ciphertextJson = cipherJson,
        encryptionState = state,
    )

    @Test
    fun `a message waiting on its key is hidden from the preview`() = runTest {
        dao.upsert(listOf(text(1, "plain"), encrypted(2, EncryptionState.KEY_PENDING)))

        assertEquals(1L, dao.getLatestVisible(CHAT_HEX)?.messageId)
        assertEquals(listOf(1L), dao.getLatestVisibleForAllChats().map { it.messageId })
    }

    @Test
    fun `waiting messages are listed for reopening`() = runTest {
        dao.upsert(listOf(text(1, "plain"), encrypted(2, EncryptionState.KEY_PENDING)))

        assertEquals(true, dao.hasKeyPending(CHAT_HEX))
        assertEquals(listOf(2L), dao.getKeyPending(CHAT_HEX).map { it.messageId })
        assertEquals(listOf(CHAT_HEX), dao.chatsWithKeyPending())
    }

    @Test
    fun `the oldest encrypted message skips plaintext and waiting rows`() = runTest {
        dao.upsert(
            listOf(
                text(1, "plain"),
                encrypted(2, EncryptionState.KEY_PENDING),
                encrypted(3, EncryptionState.AUTH_FAILED),
                encrypted(4, EncryptionState.DECRYPTED),
            )
        )

        assertEquals(3L, dao.observeOldestEncrypted(CHAT_HEX).first())
    }

    @Test
    fun `confirming an encrypted send keeps its plaintext and gains the ciphertext`() = runTest {
        dao.upsert(pending("hello"))

        dao.confirmPendingMessage(
            CHAT_HEX,
            CLIENT_HEX,
            text(7, "hello").copy(ciphertextJson = cipherJson, encryptionState = EncryptionState.DECRYPTED),
        )

        val stored = dao.getMessage(CHAT_HEX, 7)!!
        assertEquals(listOf<MessageContentSerialized>(MessageContentSerialized.Text("hello")), stored.contentJson)
        assertEquals(cipherJson, stored.ciphertextJson)
        assertEquals(EncryptionState.DECRYPTED, stored.encryptionState)
    }

    // endregion

    private fun totalChanges(): Long =
        db.openHelper.writableDatabase.query("SELECT total_changes()").use { cursor ->
            cursor.moveToFirst()
            cursor.getLong(0)
        }

    private companion object {
        const val CHAT_HEX = "aabb"
        const val OTHER_HEX = "ccdd"
        const val NO_METADATA_HEX = "eeff"
        const val SENDER_HEX = "1122"
        const val SELF_HEX = "3344"
        /** The viewer as a cash message names its receiver: base58, where the sender column is hex. */
        const val SELF_RECEIVER = "SelfBase58"
        const val CLIENT_HEX = "eeff"
        const val SECOND_CLIENT_HEX = "ef01"
    }

    private fun emptyContent(messageId: Long) = text(messageId, "").copy(contentJson = emptyList(), senderIdHex = null)

    @Test
    fun `an empty content list is stored as a bracket pair`() = runTest {
        dao.upsert(emptyContent(1))

        val stored = db.openHelper.readableDatabase
            .query("SELECT content_json FROM chat_messages WHERE message_id = 1")
            .use { it.moveToFirst(); it.getString(0) }
        assertEquals("[]", stored)
    }

    @Test
    fun `getLatestVisible skips a newest row with empty content and previews the one before`() = runTest {
        dao.upsert(listOf(text(1, "one"), text(2, "two"), emptyContent(3)))

        assertEquals(2L, dao.getLatestVisible(CHAT_HEX)?.messageId)
        // getLatest keeps the read anchor on the empty row, so the pointer can still reach it.
        assertEquals(3L, dao.getLatest(CHAT_HEX)?.messageId)
    }

    @Test
    fun `getLatestVisible skips a row whose content column is null`() = runTest {
        dao.upsert(listOf(text(1, "one"), text(2, "two").copy(contentJson = null)))

        assertEquals(1L, dao.getLatestVisible(CHAT_HEX)?.messageId)
    }

    @Test
    fun `getLatestVisible is null when every message has empty content`() = runTest {
        dao.upsert(listOf(emptyContent(1), emptyContent(2)))

        assertNull(dao.getLatestVisible(CHAT_HEX))
    }

    @Test
    fun `the all-chats latest-visible queries skip empty content too`() = runTest {
        dao.upsert(listOf(text(1, "one"), emptyContent(2)))
        dao.upsert(listOf(emptyContent(3).copy(chatIdHex = OTHER_HEX)))

        assertEquals(listOf(1L), dao.getLatestVisibleForAllChats().map { it.messageId })
        assertEquals(listOf(1L), dao.observeLatestVisibleForAllChats().first().map { it.messageId })
    }

    @Test
    fun `a system notice with text is the latest visible message`() = runTest {
        dao.upsert(listOf(text(1, "one"), text(2, "x").copy(
            senderIdHex = null,
            contentJson = listOf(MessageContentSerialized.System("Alex joined the group")),
        )))

        assertEquals(2L, dao.getLatestVisible(CHAT_HEX)?.messageId)
    }

    @Test
    fun `firstNotSentByAfter skips a senderless row`() = runTest {
        dao.upsert(listOf(from(SENDER_HEX, 1), text(2, "system").copy(senderIdHex = null), from(SENDER_HEX, 3)))

        assertEquals(3L, dao.firstNotSentByAfter(CHAT_HEX, SELF_HEX, SELF_RECEIVER, 1))
    }

    @Test
    fun `only senderless rows past the pointer count nothing and place no divider`() = runTest {
        dao.upsert(listOf(from(SENDER_HEX, 1), text(2, "system").copy(senderIdHex = null)))

        assertEquals(0, unread(pointer = 1))
        assertNull(firstNotOwn(pointer = 1))
    }

    @Test
    fun `firstNotSentByAfter returns a tombstone from another member`() = runTest {
        dao.upsert(listOf(from(SELF_HEX, 1), tombstone(2).copy(senderIdHex = SENDER_HEX), from(SENDER_HEX, 3)))

        assertEquals(2L, firstNotOwn(pointer = 1))
    }

    @Test
    fun `the divider lands below a senderless row that follows the pointer`() = runTest {
        dao.upsert(listOf(from(SELF_HEX, 1), text(2, "system").copy(senderIdHex = null), from(SENDER_HEX, 3)))

        assertEquals(3L, dao.firstNotSentByAfter(CHAT_HEX, SELF_HEX, SELF_RECEIVER, 1))
        assertEquals(1, unread(pointer = 1))
    }

    private fun cash(messageId: Long, paymentRequestId: String?, receiver: String? = null) =
        from(SENDER_HEX, messageId).copy(
            contentJson = listOf(
                MessageContentSerialized.Cash(
                    intentId = "intent",
                    quarks = 5,
                    receiver = receiver,
                    paymentRequestId = paymentRequestId,
                ),
            ),
        )

    private fun requestWidget(messageId: Long) = from(SENDER_HEX, messageId).copy(
        contentJson = listOf(MessageContentSerialized.WidgetPaymentRequest(paymentRequestId = "req")),
    )

    // Spec case 72: the preview for everyone, unread for no one but its receiver.
    @Test
    fun `a share payment someone else received is the preview and is not unread`() = runTest {
        dao.upsert(listOf(text(1, "one"), cash(2, paymentRequestId = "req", receiver = "CreatorBase58")))

        assertEquals(2L, dao.getLatestVisible(CHAT_HEX)?.messageId)
        assertEquals(listOf(2L), dao.getLatestVisibleForAllChats().map { it.messageId })
        assertEquals(listOf(2L), dao.observeLatestVisibleForAllChats().first().map { it.messageId })
        // The unread check reads the message before it.
        assertEquals(1L, dao.getLatestCountable(CHAT_HEX, SELF_RECEIVER)?.messageId)
        assertEquals(0, unread(pointer = 1))
        assertNull(dao.firstNotSentByAfter(CHAT_HEX, SELF_HEX, SELF_RECEIVER, 1))
        assertEquals(1L, dao.newestInboundId(CHAT_HEX, SELF_HEX, SELF_RECEIVER))
        assertEquals(0, dao.observeInboundCountAfter(CHAT_HEX, SELF_HEX, SELF_RECEIVER, 1).first())
        // The anchors that mark read still see it, so the pointer is never rewound.
        assertEquals(2L, dao.getLatest(CHAT_HEX)?.messageId)
    }

    // Spec case 71: the creator received it, so it counts like any message.
    @Test
    fun `a share payment the viewer received is the preview and is unread`() = runTest {
        dao.upsert(listOf(text(1, "one"), cash(2, paymentRequestId = "req", receiver = SELF_RECEIVER)))

        assertEquals(2L, dao.getLatestVisible(CHAT_HEX)?.messageId)
        assertEquals(2L, dao.getLatestCountable(CHAT_HEX, SELF_RECEIVER)?.messageId)
        assertEquals(1, unread(pointer = 1))
        assertEquals(2L, dao.firstNotSentByAfter(CHAT_HEX, SELF_HEX, SELF_RECEIVER, 1))
        assertEquals(2L, dao.newestInboundId(CHAT_HEX, SELF_HEX, SELF_RECEIVER))
        assertEquals(1, dao.observeInboundCountAfter(CHAT_HEX, SELF_HEX, SELF_RECEIVER, 1).first())
    }

    @Test
    fun `a share payment naming no receiver is not unread`() = runTest {
        dao.upsert(listOf(text(1, "one"), cash(2, paymentRequestId = "req")))

        assertEquals(2L, dao.getLatestVisible(CHAT_HEX)?.messageId)
        assertEquals(0, unread(pointer = 1))
    }

    @Test
    fun `a receiver id that only starts with the viewer's does not count`() = runTest {
        dao.upsert(listOf(text(1, "one"), cash(2, paymentRequestId = "req", receiver = SELF_RECEIVER + "x")))

        assertEquals(0, unread(pointer = 1))
    }

    @Test
    fun `a cash message without a request id and a request widget are previewed and unread`() = runTest {
        dao.upsert(listOf(text(1, "one"), cash(2, paymentRequestId = null, receiver = "CreatorBase58")))
        assertEquals(2L, dao.getLatestVisible(CHAT_HEX)?.messageId)
        assertEquals(2L, dao.getLatestCountable(CHAT_HEX, SELF_RECEIVER)?.messageId)
        assertEquals(1, unread(pointer = 1))

        dao.upsert(listOf(requestWidget(3)))
        assertEquals(3L, dao.getLatestVisible(CHAT_HEX)?.messageId)
        assertEquals(2, unread(pointer = 1))
    }

    @Test
    fun `the share payments someone else received are listed between two ids`() = runTest {
        dao.upsert(
            listOf(
                cash(1, paymentRequestId = "req", receiver = "CreatorBase58"),
                cash(2, paymentRequestId = "req", receiver = "CreatorBase58"),
                cash(3, paymentRequestId = "req", receiver = SELF_RECEIVER),
                cash(4, paymentRequestId = null, receiver = "CreatorBase58"),
                cash(5, paymentRequestId = "req", receiver = "CreatorBase58"),
                cash(6, paymentRequestId = "req", receiver = "CreatorBase58"),
            ),
        )

        // Past 1, through 5: the viewer's own receipt and the plain cash message stay counted.
        assertEquals(
            listOf(2L, 5L),
            dao.getUncountedShareIds(CHAT_HEX, SELF_RECEIVER, afterId = 1, throughId = 5).map { it.messageId }.sorted(),
        )
    }

    @Test
    fun `the Groups search reads every stored message of the chats it asks for, past 5000`() = runTest {
        val total = 5_100
        dao.insert((1L..total).map { text(it, "message $it") })
        dao.insert(text(1, "other chat").copy(chatIdHex = OTHER_HEX))

        val found = dao.getSearchableIn(listOf(CHAT_HEX))

        assertEquals(total, found.size)
        // Newest first, so the oldest message is last and is still returned.
        assertEquals(total.toLong(), found.first().messageId)
        assertEquals(1L, found.last().messageId)
    }
}
