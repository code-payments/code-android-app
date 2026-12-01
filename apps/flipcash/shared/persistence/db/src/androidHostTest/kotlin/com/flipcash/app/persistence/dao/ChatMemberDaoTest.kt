package com.flipcash.app.persistence.dao

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.flipcash.app.persistence.FlipcashDatabase
import com.flipcash.app.persistence.converters.ChatTypeConverters
import com.flipcash.app.persistence.converters.MessagePointerSerialized
import com.flipcash.app.persistence.entities.ChatMemberEntity
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import kotlin.test.assertEquals
import kotlin.test.assertNull

/**
 * Covers what a feed sync is allowed to overwrite on a member row. `pointers_json` holds the
 * READ pointer, which the client advances locally the moment a message is seen and only then
 * reports to the server. A feed payload is server truth as of the fetch, so a whole-row replace
 * rewinds an advance the server has not acknowledged yet and the chat re-reports as unread.
 */
@RunWith(RobolectricTestRunner::class)
class ChatMemberDaoTest {

    private lateinit var db: FlipcashDatabase
    private lateinit var dao: ChatMemberDao

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(context, FlipcashDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        dao = db.chatMemberDao()
    }

    @After
    fun tearDown() {
        db.close()
    }

    private fun readPointer(value: Long, userIdHex: String = SELF_HEX) =
        MessagePointerSerialized(type = "READ", userIdHex = userIdHex, value = value)

    private fun member(vararg pointers: MessagePointerSerialized) = ChatMemberEntity(
        chatIdHex = CHAT_HEX,
        userIdHex = SELF_HEX,
        pointersJson = pointers.toList(),
    )

    @Test
    fun `upsert does not rewind a locally advanced read pointer`() = runTest {
        dao.upsert(member(readPointer(1)))
        dao.advancePointer(CHAT_HEX, SELF_HEX, readPointer(9))

        // A feed sync issued before the advance reached the server carries the old pointer.
        dao.upsert(member(readPointer(1)))

        assertEquals(9L, dao.getMember(CHAT_HEX, SELF_HEX)?.pointersJson?.single()?.value)
    }

    @Test
    fun `upsert applies a server pointer that is ahead of the local one`() = runTest {
        dao.upsert(member(readPointer(1)))

        // Read on another device: the server is ahead and must win.
        dao.upsert(member(readPointer(12)))

        assertEquals(12L, dao.getMember(CHAT_HEX, SELF_HEX)?.pointersJson?.single()?.value)
    }

    @Test
    fun `upsert keeps a local pointer while applying the other member's`() = runTest {
        dao.upsert(member(readPointer(9), readPointer(3, OTHER_HEX)))

        // The server has seen the peer read further, but not yet our own advance to 9.
        dao.upsert(member(readPointer(1), readPointer(7, OTHER_HEX)))

        val pointers = dao.getMember(CHAT_HEX, SELF_HEX)?.pointersJson.orEmpty()
        assertEquals(9L, pointers.single { it.userIdHex == SELF_HEX }.value)
        assertEquals(7L, pointers.single { it.userIdHex == OTHER_HEX }.value)
    }

    @Test
    fun `advancePointer records a read for a member that has not synced yet`() = runTest {
        // The chat is open and a message is on screen before the feed writes the membership.
        dao.advancePointer(CHAT_HEX, SELF_HEX, readPointer(4))

        assertEquals(4L, dao.getMember(CHAT_HEX, SELF_HEX)?.pointersJson?.single()?.value)
    }

    @Test
    fun `advancePointer leaves the member's other pointers alone`() = runTest {
        dao.upsert(member(readPointer(2), MessagePointerSerialized("DELIVERED", SELF_HEX, 5)))

        dao.advancePointer(CHAT_HEX, SELF_HEX, readPointer(6))

        val pointers = dao.getMember(CHAT_HEX, SELF_HEX)?.pointersJson.orEmpty()
        assertEquals(6L, pointers.single { it.type == "READ" }.value)
        assertEquals(5L, pointers.single { it.type == "DELIVERED" }.value)
    }

    @Test
    fun `advancePointer does not lower a pointer that is already ahead`() = runTest {
        dao.advancePointer(CHAT_HEX, SELF_HEX, readPointer(9))

        // The stream echoes our own READ pointer as the server last saw it, behind the local one.
        dao.advancePointer(CHAT_HEX, SELF_HEX, readPointer(4))

        assertEquals(9L, dao.getMember(CHAT_HEX, SELF_HEX)?.pointersJson?.single()?.value)
    }

    @Test
    fun `deleteMembersNotIn drops departed members and leaves the rest intact`() = runTest {
        dao.upsert(member(readPointer(9)))
        dao.upsert(member(readPointer(4, OTHER_HEX)).copy(userIdHex = OTHER_HEX))

        dao.deleteMembersNotIn(CHAT_HEX, listOf(SELF_HEX))

        assertNull(dao.getMember(CHAT_HEX, OTHER_HEX))
        assertEquals(9L, dao.getMember(CHAT_HEX, SELF_HEX)?.pointersJson?.single()?.value)
    }

    /**
     * What a `MemberLeft` roster change applies. `deleteMembersNotIn` cannot express it: a roster
     * change names who left, not who remains, and the stored member list for a large group is only
     * a subset — passing it as the keep-list would delete everyone the subset omits.
     */
    @Test
    fun `deleteMember drops one member and leaves the rest intact`() = runTest {
        dao.upsert(member(readPointer(9)))
        dao.upsert(member(readPointer(4, OTHER_HEX)).copy(userIdHex = OTHER_HEX))

        dao.deleteMember(CHAT_HEX, OTHER_HEX)

        assertNull(dao.getMember(CHAT_HEX, OTHER_HEX))
        assertEquals(9L, dao.getMember(CHAT_HEX, SELF_HEX)?.pointersJson?.single()?.value)
    }

    // A READ pointer carries the unread_seq of the message it names, and the row keeps the two as
    // one state (test-vectors/unread_count.json `merge`).

    private fun stampedPointer(value: Long, unreadSeq: Long?) =
        readPointer(value).copy(unreadSeq = unreadSeq)

    private suspend fun storedRead() =
        dao.getMember(CHAT_HEX, SELF_HEX)?.pointersJson?.single { it.type == "READ" }

    @Test
    fun `upsert stores the pointer's unread_seq, a real 0 included`() = runTest {
        dao.upsert(member(stampedPointer(5, unreadSeq = 0)))

        assertEquals(stampedPointer(5, unreadSeq = 0), storedRead())
    }

    @Test
    fun `upsert of a further copy without unread_seq clears the held one`() = runTest {
        dao.upsert(member(stampedPointer(5, unreadSeq = 3)))

        dao.upsert(member(stampedPointer(8, unreadSeq = null)))

        assertEquals(stampedPointer(8, unreadSeq = null), storedRead())
    }

    // A pointer stored before the server recorded unread_seq picks it up from the next copy at the
    // same message, so an upgraded install stops fetching the pointed-at message without waiting
    // for the pointer to move.
    @Test
    fun `upsert of an equal copy fills a missing unread_seq`() = runTest {
        dao.upsert(member(stampedPointer(5, unreadSeq = null)))

        dao.upsert(member(stampedPointer(5, unreadSeq = 3)))

        assertEquals(stampedPointer(5, unreadSeq = 3), storedRead())
    }

    @Test
    fun `upsert of an equal copy never replaces a held unread_seq`() = runTest {
        dao.upsert(member(stampedPointer(5, unreadSeq = 3)))

        dao.upsert(member(stampedPointer(5, unreadSeq = 4)))
        dao.upsert(member(stampedPointer(5, unreadSeq = null)))

        assertEquals(stampedPointer(5, unreadSeq = 3), storedRead())
    }

    @Test
    fun `upsert of an older copy keeps the held pointer whole`() = runTest {
        dao.upsert(member(stampedPointer(8, unreadSeq = 6)))

        dao.upsert(member(stampedPointer(5, unreadSeq = 3)))

        assertEquals(stampedPointer(8, unreadSeq = 6), storedRead())
    }

    @Test
    fun `advancePointer sets the value and unread_seq together`() = runTest {
        dao.upsert(member(stampedPointer(5, unreadSeq = 3)))

        dao.advancePointer(CHAT_HEX, SELF_HEX, stampedPointer(9, unreadSeq = 7))

        assertEquals(stampedPointer(9, unreadSeq = 7), storedRead())
    }

    @Test
    fun `advancePointer to the held value fills a missing unread_seq`() = runTest {
        dao.upsert(member(stampedPointer(9, unreadSeq = null)))

        dao.advancePointer(CHAT_HEX, SELF_HEX, stampedPointer(9, unreadSeq = 7))

        assertEquals(stampedPointer(9, unreadSeq = 7), storedRead())
    }

    @Test
    fun `advancePointer to the held value leaves its unread_seq`() = runTest {
        dao.advancePointer(CHAT_HEX, SELF_HEX, stampedPointer(9, unreadSeq = 7))

        dao.advancePointer(CHAT_HEX, SELF_HEX, stampedPointer(9, unreadSeq = null))

        assertEquals(stampedPointer(9, unreadSeq = 7), storedRead())
    }

    @Test
    fun `a pointer stored before unread_seq existed decodes without one`() {
        val converters = ChatTypeConverters()

        val old = converters.fromMessagePointerList(
            """[{"type":"READ","userIdHex":"$SELF_HEX","value":5,"timestampEpochSeconds":0}]""",
        )

        assertEquals(listOf(stampedPointer(5, unreadSeq = null)), old)
        assertEquals(
            listOf(stampedPointer(5, unreadSeq = 0)),
            converters.fromMessagePointerList(converters.toMessagePointerList(listOf(stampedPointer(5, unreadSeq = 0)))),
        )
    }

    private companion object {
        const val CHAT_HEX = "aabb"
        const val SELF_HEX = "ccdd"
        const val OTHER_HEX = "eeff"
    }
}
