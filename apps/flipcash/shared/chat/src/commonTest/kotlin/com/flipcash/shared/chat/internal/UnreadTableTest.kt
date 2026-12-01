package com.flipcash.shared.chat.internal

import com.flipcash.services.models.UserProfile
import com.flipcash.services.models.chat.ChatId
import com.flipcash.services.models.chat.ChatMember
import com.flipcash.services.models.chat.ChatMessage
import com.flipcash.services.models.chat.ChatMetadata
import com.flipcash.services.models.chat.ChatType
import com.flipcash.services.models.chat.MessageContent
import com.flipcash.services.models.chat.MessagePointer
import com.flipcash.services.models.chat.PointerType
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.time.Instant

/**
 * The shared unread table, which iOS encodes too. Unread means the newest visible message is past
 * the viewer's READ pointer and someone else sent it. A group with no self row is not unread, since
 * its roster is paged; a DM with no self row has read nothing. The count is the newest message's
 * unreadSeq less the stamp on the pointer's message. A chat unread by its ids whose count is 0, or
 * whose pointer's stamp can't be known, is null: a dot with no number, as on iOS.
 */
class UnreadTableTest {

    private val selfId = listOf<Byte>(1, 2, 3)
    private val otherId = listOf<Byte>(4, 5, 6)

    private fun member(id: List<Byte>, readPointer: Long? = null) = ChatMember(
        userId = id,
        userProfile = UserProfile.Empty,
        pointers = listOfNotNull(
            readPointer?.let {
                MessagePointer(
                    type = PointerType.READ,
                    userId = id,
                    value = it,
                    timestamp = Instant.fromEpochSeconds(1_000),
                )
            },
        ),
    )

    private fun unread(
        newest: Long?,
        fromSelf: Boolean = false,
        selfPointer: Long?,
        type: ChatType,
    ): Boolean = count(newest, fromSelf, selfPointer, type) != 0

    /** [newestSeq] and [stamps] default to each message's stamp equalling its id. */
    private fun count(
        newest: Long?,
        fromSelf: Boolean = false,
        selfPointer: Long?,
        type: ChatType,
        newestSeq: Long? = newest,
        stamps: (Long) -> Long? = { it },
        basis: ((ChatMessage?) -> UnreadBasis)? = null,
    ): Int? {
        val members = listOfNotNull(member(otherId), selfPointer?.let { member(selfId, it) })
        val lastMessage = newest?.let {
            ChatMessage(
                messageId = it,
                senderId = if (fromSelf) selfId else otherId,
                content = listOf(MessageContent.Text("m$it")),
                timestamp = Instant.fromEpochSeconds(it),
                unreadSeq = newestSeq ?: it,
            )
        }
        val metadata = ChatMetadata(
            chatId = ChatId("aabbccdd"),
            type = type,
            members = members,
            lastMessage = lastMessage,
            lastActivity = Instant.fromEpochSeconds(2_000),
        )
        return unreadCount(metadata, selfId, basis?.invoke(metadata.lastMessage), stamps)
    }

    /** The count when the self READ pointer carries its own stamp; any lookup fails the test. */
    private fun countWithPointerStamp(newest: Long, selfPointer: Long, pointerSeq: Long, newestSeq: Long, type: ChatType): Int? {
        val self = member(selfId, selfPointer).let { m -> m.copy(pointers = m.pointers.map { it.copy(unreadSeq = pointerSeq) }) }
        return unreadCount(metadata(newest, newestSeq, type, listOf(member(otherId), self)), selfId, null) {
            error("looked up message $it")
        }
    }

    /** The count when the self row is held but carries no READ pointer. */
    private fun countWithSelfRowNoPointer(newest: Long, newestSeq: Long, type: ChatType): Int? =
        unreadCount(metadata(newest, newestSeq, type, listOf(member(otherId), member(selfId))), selfId, null) {
            error("looked up message $it")
        }

    private fun metadata(newest: Long, newestSeq: Long, type: ChatType, members: List<ChatMember>) = ChatMetadata(
        chatId = ChatId("aabbccdd"),
        type = type,
        members = members,
        lastMessage = ChatMessage(
            messageId = newest,
            senderId = otherId,
            content = listOf(MessageContent.Text("m$newest")),
            timestamp = Instant.fromEpochSeconds(newest),
            unreadSeq = newestSeq,
        ),
        lastActivity = Instant.fromEpochSeconds(2_000),
    )

    @Test
    fun `newest from someone else past the pointer`() =
        assertEquals(true, unread(newest = 5, selfPointer = 4, type = ChatType.CONTACT_DM))

    @Test
    fun `newest is your own`() =
        assertEquals(false, unread(newest = 5, fromSelf = true, selfPointer = 4, type = ChatType.CONTACT_DM))

    @Test
    fun `pointer at the newest`() =
        assertEquals(false, unread(newest = 5, selfPointer = 5, type = ChatType.GROUP))

    @Test
    fun `group with no self row`() =
        assertEquals(false, unread(newest = 5, selfPointer = null, type = ChatType.GROUP))

    @Test
    fun `DM with no self row reads the pointer as zero`() =
        assertEquals(true, unread(newest = 5, selfPointer = null, type = ChatType.CONTACT_DM))

    @Test
    fun `no messages`() =
        assertEquals(false, unread(newest = null, selfPointer = 4, type = ChatType.CONTACT_DM))

    @Test
    fun `counts the messages between the pointer and the newest`() =
        assertEquals(3, count(newest = 9, selfPointer = 4, newestSeq = 7, stamps = { 4 }, type = ChatType.GROUP))

    @Test
    fun `no pointer counts every eligible message`() =
        assertEquals(5, count(newest = 8, selfPointer = null, newestSeq = 5, type = ChatType.CONTACT_DM))

    @Test
    fun `pointer's message not stored is unread by an unknown count`() =
        assertEquals(null, count(newest = 9, selfPointer = 4, stamps = { null }, type = ChatType.CONTACT_DM))

    // unread_count.json "pointer behind, latest does not count (own send)": the vector's count is 0,
    // but the newest message is past the pointer, so the chat shows a dot with no number, as on iOS.
    @Test
    fun `newest not unread-eligible shows a dot`() =
        assertEquals(null, count(newest = 9, selfPointer = 4, newestSeq = 4, stamps = { 4 }, type = ChatType.CONTACT_DM))

    // unread_count.json "stale latest never goes below 0": the count clamps to 0 and the dot stays.
    @Test
    fun `newest stamped behind the pointer's message shows a dot`() =
        assertEquals(null, count(newest = 9, selfPointer = 4, newestSeq = 3, stamps = { 4 }, type = ChatType.CONTACT_DM))

    // unread_count.json "no pointer, nothing counting yet": a DM with no pointer has read nothing.
    @Test
    fun `DM with no pointer and nothing counting shows a dot`() =
        assertEquals(null, count(newest = 9, selfPointer = null, newestSeq = 0, type = ChatType.CONTACT_DM))

    @Test
    fun `newest carried by the pointer's own stamp shows a dot without a lookup`() =
        assertEquals(
            null,
            countWithPointerStamp(newest = 9, selfPointer = 4, pointerSeq = 4, newestSeq = 4, type = ChatType.CONTACT_DM),
        )

    @Test
    fun `a pointer at message 0 counts as no pointer`() =
        assertEquals(
            5,
            count(newest = 8, selfPointer = 0, newestSeq = 5, stamps = { error("looked up message $it") }, type = ChatType.CONTACT_DM),
        )

    // The Android-only layers, each with a newest message that would otherwise show the dot.
    @Test
    fun `group with no self row shows no dot`() =
        assertEquals(0, count(newest = 9, selfPointer = null, newestSeq = 0, type = ChatType.GROUP))

    @Test
    fun `group with a self row but no pointer shows a dot`() =
        assertEquals(null, countWithSelfRowNoPointer(newest = 9, newestSeq = 0, type = ChatType.GROUP))

    @Test
    fun `own newest message shows no dot`() =
        assertEquals(0, count(newest = 9, fromSelf = true, selfPointer = 4, newestSeq = 4, stamps = { 4 }, type = ChatType.GROUP))

    @Test
    fun `newest that counts past a share payment shows a dot when its stamp isn't past the pointer`() =
        assertEquals(
            null,
            count(newest = 6, selfPointer = 3, stamps = { 3 }, type = ChatType.GROUP) { preview ->
                UnreadBasis(latest = preview?.copy(messageId = 5, unreadSeq = 3), uncounted = 0)
            },
        )

    @Test
    fun `read chats count zero whatever the stamps say`() =
        assertEquals(0, count(newest = 5, selfPointer = 5, stamps = { null }, type = ChatType.CONTACT_DM))

    // Spec case 72: the preview is a share payment someone else received, so the unread check reads
    // the message before it.
    @Test
    fun `a preview that can't count leaves a chat read through the message before it read`() =
        assertEquals(
            0,
            count(newest = 6, selfPointer = 5, type = ChatType.GROUP) { preview ->
                UnreadBasis(latest = preview?.copy(messageId = 5, unreadSeq = 5), uncounted = 0)
            },
        )

    @Test
    fun `a preview that can't count leaves the count at the messages before it`() =
        assertEquals(
            2,
            count(newest = 6, selfPointer = 3, type = ChatType.GROUP) { preview ->
                UnreadBasis(latest = preview?.copy(messageId = 5, unreadSeq = 5), uncounted = 0)
            },
        )

    @Test
    fun `share payments someone else received come off the stamp difference`() =
        // Stamps 4, 5, 6 past the pointer; 4 and 5 are uncounted share payments.
        assertEquals(
            1,
            count(newest = 6, selfPointer = 3, type = ChatType.GROUP) { preview ->
                UnreadBasis(latest = preview, uncounted = 2)
            },
        )

    @Test
    fun `a chat with nothing that can count is read`() =
        assertEquals(
            0,
            count(newest = 6, selfPointer = 3, type = ChatType.GROUP) { UnreadBasis(latest = null, uncounted = 0) },
        )
}
