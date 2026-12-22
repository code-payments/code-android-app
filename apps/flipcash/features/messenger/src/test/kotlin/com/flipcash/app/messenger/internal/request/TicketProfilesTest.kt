package com.flipcash.app.messenger.internal.request

import com.flipcash.app.core.chat.ChatParticipant
import com.flipcash.app.messenger.internal.ChatSubject
import com.flipcash.app.messenger.internal.ChatViewModel
import com.flipcash.services.models.UserProfile
import com.flipcash.services.models.chat.ChatId
import com.flipcash.services.models.chat.ChatMember
import com.flipcash.services.models.chat.ChatType
import com.getcode.utils.hexEncodedString
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertSame

class TicketProfilesTest {
    private val chat = ChatId(ByteArray(16) { 1 })
    private val sam = ChatMember(listOf(2), UserProfile.Empty.copy(displayName = "Sam Carter"), emptyList())
    private val jules = ChatMember(listOf(3), UserProfile.Empty.copy(displayName = "Jules"), emptyList())
    private val stored = mapOf(sam.userId.hexEncodedString() to sam.userProfile)

    private fun group(isPrivate: Boolean) = ChatViewModel.State(
        chatId = chat,
        chatType = ChatType.GROUP,
        subject = ChatSubject.Group(
            chatId = chat, groupTitle = "Mountain crew", picture = null, memberCount = 20,
            rules = null, isMember = true, isPrivate = isPrivate,
        ),
    )

    @Test
    fun `the first private group frame names the sender before either member list arrives`() {
        val opening = group(isPrivate = true)
        val first = ticketProfiles(opening, stored)
        assertEquals("Sam", ticketFirstName(first(sam.userId)))
        val settled = ticketProfiles(opening.copy(members = listOf(sam)), stored)
        assertEquals(first(sam.userId), settled(sam.userId))
    }

    @Test
    fun `a partial roster does not hide a known requester`() {
        val state = group(isPrivate = true).copy(members = listOf(jules), knownMembers = listOf(sam))
        assertEquals("Sam", ticketFirstName(ticketProfiles(state, emptyMap())(sam.userId)))
    }

    @Test
    fun `a blank roster entry does not hide the stored sender name`() {
        val state = group(isPrivate = true).copy(members = listOf(sam.copy(userProfile = UserProfile.Empty)))
        assertEquals("Sam", ticketFirstName(ticketProfiles(state, stored)(sam.userId)))
    }

    @Test
    fun `a tip DM still uses only its counterpart`() {
        val dm = ChatViewModel.State(
            chatType = ChatType.TIP_DM,
            subject = ChatSubject.TipUser(ChatParticipant.TipUser(sam.userId, sam.userProfile)),
        )
        val profiles = ticketProfiles(dm, mapOf(jules.userId.hexEncodedString() to jules.userProfile))
        assertSame(sam.userProfile, profiles(sam.userId))
        assertNull(profiles(jules.userId))
    }

    @Test
    fun `a public group names its requester without private member lists`() {
        val profiles = ticketProfiles(group(isPrivate = false), stored)
        assertEquals("Sam", ticketFirstName(profiles(sam.userId)))
    }

    @Test
    fun `a public group shows the stored profile of a payer who has never posted`() {
        val members = stored + (jules.userId.hexEncodedString() to jules.userProfile)
        val profiles = ticketProfiles(group(isPrivate = false), members)
        assertSame(jules.userProfile, profiles(jules.userId))
    }
}
