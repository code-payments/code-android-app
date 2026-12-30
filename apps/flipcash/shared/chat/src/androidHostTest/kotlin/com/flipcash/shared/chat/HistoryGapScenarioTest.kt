package com.flipcash.shared.chat

import android.content.Context
import androidx.paging.ExperimentalPagingApi
import androidx.paging.LoadType
import androidx.paging.PagingConfig
import androidx.paging.PagingSource
import androidx.paging.PagingState
import androidx.paging.RemoteMediator
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.flipcash.app.persistence.FlipcashDatabase
import com.flipcash.app.persistence.converters.MessageContentSerialized
import com.flipcash.app.persistence.entities.ChatHistoryGapEntity
import com.flipcash.app.persistence.entities.ChatMessageEntity
import com.flipcash.app.persistence.entities.ChatMetadataEntity
import com.flipcash.app.persistence.entities.MessageStatus
import com.flipcash.app.persistence.sources.ChatMessageDataSource
import com.flipcash.app.persistence.sources.ChatMetadataDataSource
import com.flipcash.app.persistence.sources.mapper.chat.ChatEntityMapper
import com.flipcash.app.persistence.sources.mediator.ChatMessageRemoteMediator
import com.flipcash.services.controllers.ChatMessagingController
import com.flipcash.services.controllers.EventStreamingController
import com.flipcash.services.models.GetMessagesError
import com.flipcash.services.models.QueryOptions
import com.flipcash.services.models.chat.ChatId
import com.flipcash.services.models.chat.ChatMessage
import com.flipcash.services.models.chat.MessageContent
import com.flipcash.services.repository.DeltaUpdate
import com.flipcash.services.user.UserManager
import com.flipcash.shared.chat.internal.ChatStateHolder
import com.flipcash.shared.chat.internal.delegates.EventStreamDelegate
import com.flipcash.shared.chat.internal.delegates.MessagingDelegate
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.unmockkObject
import io.mockk.verify
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.nio.ByteBuffer
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Instant

/**
 * A newest page that does not reach stored history leaves a hole under it. Message ids are per
 * chat, start at 1 and skip none, so the hole is known exactly: the newest stored id the held
 * cursor vouches for, up to the page's oldest id. These scenarios run the open, reset and paging
 * paths against the real database and a server holding messages 1 through [serverNewest], where
 * each message's event sequence is its id.
 */
@OptIn(ExperimentalPagingApi::class)
@RunWith(RobolectricTestRunner::class)
class HistoryGapScenarioTest {

    private lateinit var db: FlipcashDatabase
    private val chatId = ChatId(listOf(0xAA.toByte()))
    private val mapper = ChatEntityMapper()
    private val userManager = mockk<UserManager> {
        every { accountId } returns null
        every { entropy } returns "gap-entropy"
        every { accountCluster } returns mockk()
    }
    private val messageDataSource = ChatMessageDataSource(mapper, userManager, mockk(relaxed = true))
    private val metadataDataSource = ChatMetadataDataSource(mapper)

    private var serverNewest = 150L

    /** The `before` id of each GetMessages call, null for a newest page. */
    private val fetchedBelow = mutableListOf<Long?>()

    private val messagingController = mockk<ChatMessagingController>(relaxed = true).also {
        coEvery { it.getMessages(chatId, any(), any()) } answers {
            val options = secondArg<QueryOptions>()
            val before = options.token?.let { token -> ByteBuffer.wrap(token.toByteArray()).long }
            fetchedBelow += before
            val page = (serverNewest downTo 1L)
                .filter { id -> before == null || id < before }
                .take(minOf(options.limit, SERVER_PAGE_SIZE))
            if (page.isEmpty()) Result.failure(GetMessagesError.NotFound()) else Result.success(page.map(::message))
        }
    }

    private val messaging = MessagingDelegate(
        chatController = mockk(relaxed = true),
        messagingController = messagingController,
        metadataDataSource = metadataDataSource,
        messageDataSource = messageDataSource,
        memberDataSource = mockk(relaxed = true),
        notifications = mockk(relaxed = true),
        userManager = userManager,
        stateHolder = mockk(relaxed = true),
        analytics = mockk(relaxed = true),
        senderResolver = mockk(relaxed = true),
    )

    private val mediator = ChatMessageRemoteMediator(chatId, messagingController, messageDataSource)

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(context, FlipcashDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        mockkObject(FlipcashDatabase.Companion)
        every { FlipcashDatabase.getInstance() } returns db
        // The in-memory database has no file; this is the account whose it is.
        every { FlipcashDatabase.fileNameFor(any()) } returns db.fileName
    }

    @After
    fun tearDown() {
        unmockkObject(FlipcashDatabase.Companion)
        db.close()
    }

    @Test
    fun `(a) a first open over preview rows records the gap down to the start and paging fills it`() = runTest {
        holdCursor(0)
        store(30L..30L)
        store(80L..80L)
        storePending()

        assertTrue(messaging.loadNewestPage(chatId))

        assertEquals(ChatHistoryGapEntity(HEX, afterId = 0, beforeId = 101), messageDataSource.historyGap(chatId))
        assertEquals(listOf(PENDING_ID) + (101L..150L), visibleIds().sorted())
        assertEquals(150L, metadataDataSource.getLatestEventSequence(chatId))

        assertEndOfPagination(false, append())
        assertEndOfPagination(false, append())

        assertEquals(listOf(null, 101L, 51L), fetchedBelow)
        assertNull(messageDataSource.historyGap(chatId))
        assertEquals(listOf(PENDING_ID) + (1L..150L), visibleIds().sorted())

        // Message 1 is stored, so the chat's start is too: no fetch past it.
        assertEndOfPagination(true, append())
        assertEquals(3, fetchedBelow.size)
    }

    @Test
    fun `(b) a reset over stored history records the gap down to the vouched rows and paging fills it`() = runTest {
        holdCursor(40)
        store(1L..40L)
        // A feed preview the cursor never vouched for.
        store(80L..80L)

        assertTrue(messaging.loadNewestPage(chatId))

        assertEquals(ChatHistoryGapEntity(HEX, afterId = 40, beforeId = 101), messageDataSource.historyGap(chatId))
        assertEquals((101L..150L).toList(), visibleIds().sorted())

        assertEndOfPagination(false, append())
        assertEquals(ChatHistoryGapEntity(HEX, afterId = 40, beforeId = 51), messageDataSource.historyGap(chatId))
        append()

        assertEquals(listOf(null, 101L, 51L), fetchedBelow)
        assertNull(messageDataSource.historyGap(chatId))
        assertEquals((1L..150L).toList(), visibleIds().sorted())
    }

    @Test
    fun `(c) a newest page far above stored history records the gap and paging fills it`() = runTest {
        serverNewest = 200
        holdCursor(60)
        store(1L..60L)

        assertTrue(messaging.loadNewestPage(chatId))

        assertEquals(ChatHistoryGapEntity(HEX, afterId = 60, beforeId = 151), messageDataSource.historyGap(chatId))
        assertEquals((151L..200L).toList(), visibleIds().sorted())

        append()
        append()

        assertEquals(listOf(null, 151L, 101L), fetchedBelow)
        assertNull(messageDataSource.historyGap(chatId))
        assertEquals((1L..200L).toList(), visibleIds().sorted())
        assertEquals(200L, metadataDataSource.getLatestEventSequence(chatId))
    }

    @Test
    fun `(c) a delta from the stored cursor fetches what was missed and records no gap`() = runTest {
        holdCursor(60)
        store(1L..60L)
        every { messagingController.getDelta(chatId, 60L, any()) } returns flowOf(
            Result.success(DeltaUpdate((61L..200L).map(::message), latestSequence = 200, checkpointSequence = 200))
        )

        assertTrue(eventStream().performDeltaSync(chatId))

        verify(exactly = 1) { messagingController.getDelta(chatId, 60L, any()) }
        assertNull(messageDataSource.historyGap(chatId))
        assertEquals((1L..200L).toList(), visibleIds().sorted())
        assertEquals(200L, metadataDataSource.getLatestEventSequence(chatId))
    }

    @Test
    fun `a newest page that reaches stored history records no gap`() = runTest {
        holdCursor(100)
        store(1L..100L)

        assertTrue(messaging.loadNewestPage(chatId))

        assertNull(messageDataSource.historyGap(chatId))
        assertEquals((1L..150L).toList(), visibleIds().sorted())
    }

    @Test
    fun `a second miss above an open gap keeps its lower bound and drops the rows it strands`() = runTest {
        holdCursor(150)
        store(1L..40L)
        store(101L..150L)
        db.chatHistoryGapDao().upsert(ChatHistoryGapEntity(HEX, afterId = 40, beforeId = 101))
        serverNewest = 250

        assertTrue(messaging.loadNewestPage(chatId))

        assertEquals(ChatHistoryGapEntity(HEX, afterId = 40, beforeId = 201), messageDataSource.historyGap(chatId))
        assertEquals((1L..40L).toList() + (201L..250L), storedIds())
        assertEquals(250L, metadataDataSource.getLatestEventSequence(chatId))
    }

    @Test
    fun `a jump to a message under the gap pages through the gap to it`() = runTest {
        holdCursor(150)
        store(30L..30L)
        store(101L..150L)
        db.chatHistoryGapDao().upsert(ChatHistoryGapEntity(HEX, afterId = 0, beforeId = 101))

        assertTrue(messaging.loadHistoryThrough(chatId, 30))

        assertEquals(listOf<Long?>(101L, 51L), fetchedBelow)
        assertNull(messageDataSource.historyGap(chatId))
        assertTrue(30L in visibleIds())
    }

    private fun message(id: Long) = ChatMessage(
        messageId = id,
        senderId = listOf<Byte>(4, 5, 6),
        content = listOf(MessageContent.Text("msg-$id")),
        timestamp = Instant.fromEpochSeconds(id),
        unreadSeq = id,
        eventSequence = id,
    )

    private suspend fun store(ids: LongRange) = messageDataSource.upsert(chatId, ids.map(::message))

    /** A send the server has not acked: a negative id and the device clock as its timestamp. */
    private suspend fun storePending() = db.chatMessageDao().upsert(
        ChatMessageEntity(
            chatIdHex = HEX,
            messageId = PENDING_ID,
            senderIdHex = "040506",
            contentJson = listOf(MessageContentSerialized.Text("pending")),
            timestampEpochMs = 1_000_000_000,
            unreadSeq = 0,
            status = MessageStatus.SENDING,
            pendingClientIdHex = "abcd",
        )
    )

    private suspend fun holdCursor(sequence: Long) {
        db.chatMetadataDao().insertIfAbsent(
            ChatMetadataEntity(
                chatIdHex = HEX,
                chatType = "TWO_WAY",
                lastActivityEpochMs = 0,
                lastMessageId = null,
                latestEventSequence = sequence,
            )
        )
    }

    private suspend fun storedIds(): List<Long> =
        db.chatMessageDao().getNewestMessageIds(HEX, 1_000).sorted()

    private suspend fun transcript(): PagingSource.LoadResult.Page<Int, ChatMessageEntity> =
        db.chatMessageDao().observeMessagesPaged(HEX)
            .load(PagingSource.LoadParams.Refresh(null, 1_000, false)) as PagingSource.LoadResult.Page

    /** What the transcript shows. */
    private suspend fun visibleIds(): List<Long> = transcript().data.map { it.messageId }

    /** The append the transcript asks for when it scrolls to its oldest row. */
    private suspend fun append(): RemoteMediator.MediatorResult =
        mediator.load(LoadType.APPEND, PagingState(listOf(transcript()), null, PagingConfig(SERVER_PAGE_SIZE), 0))

    private fun assertEndOfPagination(expected: Boolean, result: RemoteMediator.MediatorResult) {
        val success = assertIs<RemoteMediator.MediatorResult.Success>(result)
        assertEquals(expected, success.endOfPaginationReached)
    }

    private fun eventStream() = EventStreamDelegate(
        eventStreamingController = mockk<EventStreamingController>(relaxed = true).also {
            every { it.streamFailures } returns emptyFlow()
        },
        messagingController = messagingController,
        metadataDataSource = metadataDataSource,
        messageDataSource = messageDataSource,
        memberDataSource = mockk(relaxed = true),
        tokenCoordinator = mockk(relaxed = true),
        userManager = userManager,
        stateHolder = ChatStateHolder(),
        analytics = mockk(relaxed = true),
        exchange = mockk(relaxed = true),
    )

    private companion object {
        const val HEX = "aa"
        const val PENDING_ID = -1_000_000L

        /** The most messages the fake server answers a GetMessages with. */
        const val SERVER_PAGE_SIZE = 50
    }
}
