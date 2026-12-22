package com.flipcash.app.messenger.internal.request

import com.flipcash.services.models.chat.ChatMember
import com.flipcash.services.models.UserProfile
import kotlin.test.Test
import kotlin.test.assertEquals

/** A request's names and avatars come from the roster, or from the chat's held members in a tip DM. */
class RequestPayMembersTest {

    private fun member(id: Byte) = ChatMember(listOf(id), UserProfile.Empty, emptyList())

    @Test
    fun `a group's roster names the people`() {
        val roster = listOf(member(1), member(2))
        assertEquals(setOf(listOf<Byte>(1), listOf<Byte>(2)), chatMembersById(roster, listOf(member(9))).keys)
    }

    @Test
    fun `a tip DM with no roster falls back to the chat's own members`() {
        val counterpart = member(7)
        assertEquals(mapOf(counterpart.userId to counterpart), chatMembersById(null, listOf(counterpart)))
        assertEquals(mapOf(counterpart.userId to counterpart), chatMembersById(emptyList(), listOf(counterpart)))
    }
}
