package com.flipcash.app.persistence.sources

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.flipcash.app.persistence.FlipcashDatabase
import com.flipcash.app.persistence.converters.MessagePointerSerialized
import com.flipcash.app.persistence.entities.ChatMemberEntity
import com.flipcash.app.persistence.init
import com.flipcash.app.persistence.sources.mapper.chat.ChatEntityMapper
import com.flipcash.services.models.chat.ChatId
import com.flipcash.services.models.chat.MessagePointer
import com.flipcash.services.models.chat.PointerType
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import kotlin.test.assertEquals
import kotlin.time.Instant

/**
 * The READ pointer the feed write will leave on the signed-in user's row, which decides whether
 * the write holds to fetch the pointed-at message. An install upgraded from a build that stored
 * no `unread_seq` holds pointers without one; the server's copy at the same message fills it, so
 * the first sync after the upgrade counts those chats without a lookup.
 */
@RunWith(RobolectricTestRunner::class)
class ReadPointerAfterWriteTest {

    private val mapper = ChatEntityMapper()
    private val members = ChatMemberDataSource(mapper)

    private val chatId = ChatId(listOf(0xAB.toByte()))
    private val selfId = listOf<Byte>(1, 2, 3)

    @Before
    fun setUp() {
        FlipcashDatabase.init(ApplicationProvider.getApplicationContext<Context>(), "entropy-a")
    }

    @After
    fun tearDown() {
        FlipcashDatabase.closeDb()
    }

    private suspend fun hold(value: Long, unreadSeq: Long?) {
        FlipcashDatabase.requireInstance().chatMemberDao().upsert(
            ChatMemberEntity(
                chatIdHex = mapper.chatIdHex(chatId),
                userIdHex = mapper.userIdHex(selfId),
                pointersJson = listOf(
                    MessagePointerSerialized(
                        type = PointerType.READ.name,
                        userIdHex = mapper.userIdHex(selfId),
                        value = value,
                        unreadSeq = unreadSeq,
                    ),
                ),
            ),
        )
    }

    private fun serverCopy(value: Long, unreadSeq: Long?) = MessagePointer(
        type = PointerType.READ,
        userId = selfId,
        value = value,
        timestamp = Instant.fromEpochSeconds(1_000),
        unreadSeq = unreadSeq,
    )

    private suspend fun afterWrite(copy: MessagePointer): MessagePointer? =
        members.selfReadPointersAfterWrite(selfId, mapOf(chatId to copy))[chatId]

    @Test
    fun `a server copy at the held message fills the unread_seq the row lacks`() = runTest {
        hold(value = 5, unreadSeq = null)

        val after = afterWrite(serverCopy(value = 5, unreadSeq = 3))

        assertEquals(5L, after?.value)
        assertEquals(3L, after?.unreadSeq)
    }

    @Test
    fun `a server copy at the held message never replaces a held unread_seq`() = runTest {
        hold(value = 5, unreadSeq = 3)

        val after = afterWrite(serverCopy(value = 5, unreadSeq = 4))

        assertEquals(5L, after?.value)
        assertEquals(3L, after?.unreadSeq)
    }

    @Test
    fun `a server copy behind the held message leaves the row without a stamp`() = runTest {
        hold(value = 7, unreadSeq = null)

        val after = afterWrite(serverCopy(value = 5, unreadSeq = 3))

        assertEquals(7L, after?.value)
        assertEquals(null, after?.unreadSeq)
    }
}
