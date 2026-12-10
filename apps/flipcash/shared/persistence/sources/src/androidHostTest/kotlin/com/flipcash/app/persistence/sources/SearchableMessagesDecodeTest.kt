package com.flipcash.app.persistence.sources

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.flipcash.app.persistence.FlipcashDatabase
import com.flipcash.app.persistence.sources.mapper.chat.ChatEntityMapper
import com.flipcash.services.models.chat.ChatId
import com.flipcash.services.models.chat.ChatMessage
import com.flipcash.services.models.chat.MessageContent
import com.flipcash.services.user.UserManager
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.spyk
import io.mockk.unmockkObject
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Instant

/**
 * Search reads every stored message of the listed chats, so [ChatMessageDataSource.getSearchableIn]
 * decodes them off the caller's thread and stops decoding once the caller is cancelled.
 */
@RunWith(RobolectricTestRunner::class)
class SearchableMessagesDecodeTest {

    private lateinit var db: FlipcashDatabase
    private val userManager = mockk<UserManager> { every { accountId } returns null }
    private val mapper = spyk(ChatEntityMapper())
    private val dataSource = ChatMessageDataSource(mapper, userManager, mockk(relaxed = true))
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

    private suspend fun store(count: Long) = dataSource.upsert(
        chatId,
        (1L..count).map { id ->
            ChatMessage(
                messageId = id,
                senderId = listOf<Byte>(4, 5, 6),
                content = listOf(MessageContent.Text("msg-$id")),
                timestamp = Instant.fromEpochSeconds(id),
                unreadSeq = id,
                eventSequence = id,
            )
        },
    )

    @Test
    fun `searchable messages are decoded off the caller's thread`() = runTest {
        store(3)
        val caller = Thread.currentThread()
        val decodedOn = mutableListOf<Thread>()
        every { mapper.toMessage(any()) } answers {
            synchronized(decodedOn) { decodedOn += Thread.currentThread() }
            callOriginal()
        }

        val found = dataSource.getSearchableIn(listOf(chatId))

        assertEquals(3, found.size)
        assertEquals(3, decodedOn.size)
        assertTrue(decodedOn.none { it == caller }, "decoded on the caller's thread $caller")
    }

    @Test
    fun `a cancelled read stops decoding`() = runTest {
        store(5)
        val reader = CoroutineScope(Job() + Dispatchers.Default)
        var decoded = 0
        every { mapper.toMessage(any()) } answers {
            // The search ends while the first row decodes.
            if (++decoded == 1) reader.cancel()
            callOriginal()
        }

        reader.async { dataSource.getSearchableIn(listOf(chatId)) }.join()

        assertEquals(1, decoded)
    }
}
