package com.flipcash.app.persistence.dao

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.flipcash.app.persistence.FlipcashDatabase
import com.flipcash.app.persistence.converters.MessageContentSerialized
import com.flipcash.app.persistence.entities.ChatMessageEntity
import com.flipcash.app.persistence.entities.MessageStatus
import com.flipcash.app.persistence.entities.PendingMediaEntity
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import kotlin.test.assertEquals
import kotlin.test.assertNull

/**
 * A queued photo is the one pending row that outlives a refresh and a restart, so the cases here
 * are where the generic pending-row rules (a refresh deletes `SENDING`, the launch sweep fails it)
 * have to step aside for an entry in `pending_media`.
 */
@RunWith(RobolectricTestRunner::class)
class PendingMediaDaoTest {

    private lateinit var db: FlipcashDatabase
    private lateinit var media: PendingMediaDao
    private lateinit var messages: ChatMessageDao

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(context, FlipcashDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        media = db.pendingMediaDao()
        messages = db.chatMessageDao()
    }

    @After
    fun tearDown() {
        db.close()
    }

    private fun entry(clientIdHex: String, stored: Boolean = false, createdAt: Long = 1) = PendingMediaEntity(
        clientIdHex = clientIdHex,
        chatIdHex = CHAT_HEX,
        fileName = "$clientIdHex.jpg",
        caption = null,
        replyToMessageId = null,
        storedBlobIdHex = if (stored) "ab".repeat(16) else null,
        sealedForHex = null,
        width = 800,
        height = 600,
        blurhash = null,
        sizeBytes = null,
        createdAt = createdAt,
    )

    private fun pendingRow(clientIdHex: String, messageId: Long) = ChatMessageEntity(
        chatIdHex = CHAT_HEX,
        messageId = messageId,
        senderIdHex = SENDER_HEX,
        contentJson = listOf(MessageContentSerialized.Text("photo")),
        timestampEpochMs = -messageId,
        unreadSeq = 0,
        status = MessageStatus.SENDING,
        pendingClientIdHex = clientIdHex,
    )

    private fun server(messageId: Long) = ChatMessageEntity(
        chatIdHex = CHAT_HEX,
        messageId = messageId,
        senderIdHex = SENDER_HEX,
        contentJson = listOf(MessageContentSerialized.Text("from the server")),
        timestampEpochMs = messageId * 1_000,
        unreadSeq = messageId,
    )

    @Test
    fun `entries come back oldest first`() = runTest {
        media.upsert(listOf(entry("b", createdAt = 2), entry("a", createdAt = 1)))

        assertEquals(listOf("a", "b"), media.getAll().map { it.clientIdHex })
    }

    @Test
    fun `marking an entry stored keeps the rest of it`() = runTest {
        media.upsert(entry("a"))

        media.markStored("a", blobIdHex = "cd".repeat(16), sealedForHex = "ef", sizeBytes = 9, blurhash = "LEHV")

        val stored = media.get("a")!!
        assertEquals("cd".repeat(16), stored.storedBlobIdHex)
        assertEquals("ef", stored.sealedForHex)
        assertEquals(9L, stored.sizeBytes)
        assertEquals("a.jpg", stored.fileName)
    }

    @Test
    fun `marking a first-DM photo stored keeps its binding`() = runTest {
        media.upsert(
            entry("a").copy(dmOwnerHex = "01".repeat(16), dmRecipientHex = "02".repeat(16), dmRosterProofHex = "03".repeat(32)),
        )

        media.markStored("a", blobIdHex = "cd".repeat(16), sealedForHex = "ef", sizeBytes = 9, blurhash = "LEHV")

        val stored = media.get("a")!!
        assertEquals("01".repeat(16), stored.dmOwnerHex)
        assertEquals("02".repeat(16), stored.dmRecipientHex)
        assertEquals("03".repeat(32), stored.dmRosterProofHex)
    }

    @Test
    fun `a refresh does not delete a queued photo`() = runTest {
        messages.upsert(pendingRow("a", -10))
        messages.upsert(pendingRow("text", -20))
        media.upsert(entry("a"))

        messages.upsertRescuingPending(CHAT_HEX, SENDER_HEX, listOf(server(1)))

        assertEquals(MessageStatus.SENDING, messages.getByClientId(CHAT_HEX, "a")?.status)
        // The text row is still replaced: the server copy takes its id.
        assertEquals(1L, messages.getByClientId(CHAT_HEX, "text")?.messageId)
    }

    /**
     * Without the id, the content pass skips the queued photo and hands its copy to the text send
     * instead, leaving the photo spinning beside its own server copy.
     */
    @Test
    fun `an echo carrying a queued photo's client id replaces that photo`() = runTest {
        messages.upsert(pendingRow("photo", -10))
        messages.upsert(pendingRow("text", -20))
        media.upsert(entry("photo", stored = false))

        messages.upsertRescuingPending(CHAT_HEX, SENDER_HEX, listOf(server(1)), mapOf(1L to "photo"))

        assertNull(messages.getMessage(CHAT_HEX, -10), "no second bubble for the photo")
        val photo = messages.getByClientId(CHAT_HEX, "photo")
        assertEquals(1L, photo?.messageId)
        assertEquals(MessageStatus.SENT, photo?.status)
        assertEquals(MessageStatus.SENDING, messages.getByClientId(CHAT_HEX, "text")?.status)
    }

    @Test
    fun `the sweep spares a stored photo and fails an unstored one`() = runTest {
        messages.upsert(pendingRow("stored", -10))
        messages.upsert(pendingRow("unstored", -20))
        messages.upsert(pendingRow("text", -30))
        media.upsert(listOf(entry("stored", stored = true), entry("unstored")))

        messages.failInterruptedSends()

        assertEquals(MessageStatus.SENDING, messages.getByClientId(CHAT_HEX, "stored")?.status)
        assertEquals(MessageStatus.FAILED, messages.getByClientId(CHAT_HEX, "unstored")?.status)
        assertEquals(MessageStatus.FAILED, messages.getByClientId(CHAT_HEX, "text")?.status)
    }

    @Test
    fun `confirming a photo takes the server's content`() = runTest {
        messages.upsert(pendingRow("a", -10))

        messages.confirmPendingMessage(CHAT_HEX, "a", server(7), replaceContent = true)

        val confirmed = messages.getByClientId(CHAT_HEX, "a")!!
        assertEquals(7L, confirmed.messageId)
        assertEquals(listOf(MessageContentSerialized.Text("from the server")), confirmed.contentJson)
    }

    @Test
    fun `confirming keeps the local content unless asked`() = runTest {
        messages.upsert(pendingRow("a", -10))

        messages.confirmPendingMessage(CHAT_HEX, "a", server(7))

        assertEquals(listOf(MessageContentSerialized.Text("photo")), messages.getByClientId(CHAT_HEX, "a")!!.contentJson)
    }

    @Test
    fun `confirming after the stream delivered the message drops the pending row`() = runTest {
        messages.upsert(server(7))
        messages.upsert(pendingRow("a", -10))

        messages.confirmPendingMessage(CHAT_HEX, "a", server(7), replaceContent = true)

        assertNull(messages.getByClientId(CHAT_HEX, "a"))
        assertEquals(7L, messages.getMessage(CHAT_HEX, 7)?.messageId)
    }

    @Test
    fun `confirming keeps the stream's copy when it carries the same client id`() = runTest {
        // A group send whose stream event lands first: the refresh clears the pending row and
        // stores the server's copy under the same client id.
        messages.upsert(server(7).copy(pendingClientIdHex = "a"))

        messages.confirmPendingMessage(CHAT_HEX, "a", server(7))

        assertEquals(7L, messages.getMessage(CHAT_HEX, 7)?.messageId)
    }

    @Test
    fun `confirming a photo moves the rest of its send to just after it`() = runTest {
        // Tapped at 10-12ms; the server's time for the first photo comes after the uploads.
        messages.upsert(pendingRow("a", -10))
        messages.upsert(pendingRow("b", -11))
        messages.upsert(pendingRow("c", -12).copy(status = MessageStatus.FAILED))

        messages.confirmPendingMessage(CHAT_HEX, "a", server(7), replaceContent = true, followingClientIdHexes = listOf("b", "c"))

        assertEquals(7_000L, messages.getByClientId(CHAT_HEX, "a")?.timestampEpochMs)
        assertEquals(7_001L, messages.getByClientId(CHAT_HEX, "b")?.timestampEpochMs)
        assertEquals(7_002L, messages.getByClientId(CHAT_HEX, "c")?.timestampEpochMs)
    }

    @Test
    fun `confirming a photo leaves a confirmed sibling at the server's time`() = runTest {
        messages.upsert(pendingRow("a", -10))
        // The stream confirmed b first; it keeps its client id and its own server time.
        messages.upsert(server(8).copy(pendingClientIdHex = "b", status = MessageStatus.SENT))

        messages.confirmPendingMessage(CHAT_HEX, "a", server(7), followingClientIdHexes = listOf("b"))

        assertEquals(8_000L, messages.getMessage(CHAT_HEX, 8)?.timestampEpochMs)
    }

    @Test
    fun `the rest of the send moves even when the stream delivered the photo first`() = runTest {
        messages.upsert(server(7))
        messages.upsert(pendingRow("a", -10))
        messages.upsert(pendingRow("b", -11))

        messages.confirmPendingMessage(CHAT_HEX, "a", server(7), followingClientIdHexes = listOf("b"))

        assertEquals(7_001L, messages.getByClientId(CHAT_HEX, "b")?.timestampEpochMs)
    }

    /**
     * The echo of the first photo usually beats its own confirm, so the rest of the send has to
     * move then, not only when the confirm runs.
     */
    @Test
    fun `a batch keeps its order when the first photo's echo beats its confirm`() = runTest {
        messages.upsert(pendingRow("a", -10))
        messages.upsert(pendingRow("b", -11))
        messages.upsert(pendingRow("c", -12))
        media.upsert(listOf(entry("a", stored = true), entry("b"), entry("c")))

        messages.upsertRescuingPending(CHAT_HEX, SENDER_HEX, listOf(server(7)), mapOf(7L to "a"))

        assertEquals(listOf("a", "b", "c"), messages.observeMessages(CHAT_HEX).first().map { it.pendingClientIdHex })

        // The confirm that follows finds the row settled and moves nothing back.
        messages.confirmPendingMessage(CHAT_HEX, "a", server(7), replaceContent = true, followingClientIdHexes = listOf("b", "c"))

        assertEquals(listOf("a", "b", "c"), messages.observeMessages(CHAT_HEX).first().map { it.pendingClientIdHex })
    }

    private companion object {
        const val CHAT_HEX = "c0ffee"
        const val SENDER_HEX = "5e1f"
    }
}
