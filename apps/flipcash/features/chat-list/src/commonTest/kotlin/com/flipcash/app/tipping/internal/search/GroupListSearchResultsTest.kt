package com.flipcash.app.tipping.internal.search

import com.flipcash.services.models.UserProfile
import com.flipcash.services.models.chat.ChatId
import com.flipcash.services.models.chat.ChatMember
import com.flipcash.shared.chat.ui.ConversationReference
import com.getcode.opencode.model.core.ID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Instant

class GroupListSearchResultsTest {

    private val viewer: ID = listOf<Byte>(9)
    private val grace: ID = listOf<Byte>(2)

    private val brothers = ConversationReference(chatId = ChatId(byteArrayOf(1)), title = "Brothers", isGroup = true)
    private val trip = ConversationReference(chatId = ChatId(byteArrayOf(3)), title = "Trip", isGroup = true)
    private val archived = ConversationReference(chatId = ChatId(byteArrayOf(4)), title = "Old", isGroup = true)

    private fun member(id: ID, name: String) = ChatMember(
        userId = id,
        userProfile = UserProfile.Empty.copy(displayName = name),
        pointers = emptyList(),
    )

    private val data = GroupSearchData(
        messages = emptyList(),
        members = mapOf(
            trip.chatId to listOf(member(viewer, "Ada Me"), member(grace, "Grace Hopper")),
        ),
        knownName = { null },
    )

    private fun hit(chat: ConversationReference, id: Long, text: String) = MessageHit(
        chatId = chat.chatId,
        messageId = id,
        senderId = grace,
        isFromSelf = false,
        text = text,
        sentAt = Instant.fromEpochSeconds(id),
    )

    private fun state(
        query: String,
        isSearching: Boolean = true,
        data: GroupSearchData? = this.data,
        hits: List<MessageHit> = emptyList(),
        settled: Boolean = true,
        loaded: Boolean = data?.messages != null,
    ) = GroupListSearchModel.State(
        isSearching = isSearching,
        query = query,
        data = data,
        hasLoaded = loaded,
        hits = hits,
        hitsQuery = if (settled) GroupListSearch.normalize(query) else null,
    )

    private val listed = listOf(brothers, trip)

    @Test
    fun `a blank query shows the list as it was`() {
        assertNull(searchResults(state("   "), listed, viewer))
    }

    @Test
    fun `a closed search has no results`() {
        assertNull(searchResults(state("bro", isSearching = false), listed, viewer))
    }

    @Test
    fun `a chat matches by its own name with no person line`() {
        val results = searchResults(state("broth"), listed, viewer)!!
        assertEquals(listOf(brothers), results.chats.map { it.chat })
        assertNull(results.chats.single().person)
    }

    @Test
    fun `a chat matches by a member and names who matched`() {
        val results = searchResults(state("grace"), listed, viewer)!!
        val result = results.chats.single()
        assertEquals(trip, result.chat)
        assertEquals("Grace Hopper", result.person)
        assertNotNull(result.personMatch)
    }

    @Test
    fun `the viewer never matches themselves`() {
        val results = searchResults(state("ada"), listed, viewer)!!
        assertTrue(results.chats.isEmpty())
    }

    @Test
    fun `a chat missing from the listed set is not a result, so archived chats stay out`() {
        val results = searchResults(
            state("old", hits = listOf(hit(archived, 5, "old news"))),
            listed,
            viewer,
        )!!
        assertTrue(results.chats.isEmpty())
        assertTrue(results.messages.isEmpty())
    }

    @Test
    fun `message hits in listed chats are results`() {
        val results = searchResults(
            state("lunch", hits = listOf(hit(trip, 7, "lunch at noon"))),
            listed,
            viewer,
        )!!
        assertEquals(listOf(7L), results.messages.map { it.hit.messageId })
        assertEquals(trip, results.messages.single().chat)
    }

    @Test
    fun `No results shows only once the messages are read and scanned for this query`() {
        val unsettled = searchResults(state("zzz", settled = false), listed, viewer)!!
        assertTrue(unsettled.isEmpty)
        assertFalse(unsettled.showsNoResults)

        val unread = searchResults(state("zzz", data = null, settled = false), listed, viewer)!!
        assertFalse(unread.showsNoResults)

        val settled = searchResults(state("zzz"), listed, viewer)!!
        assertTrue(settled.showsNoResults)
    }

    @Test
    fun `members still match when the messages could not be read, and the search never settles`() {
        val rosterOnly = GroupSearchData(messages = null, members = data.members, knownName = { null })

        val person = searchResults(state("grace", data = rosterOnly, settled = false), listed, viewer)!!
        assertEquals(trip, person.chats.single().chat)
        assertEquals("Grace Hopper", person.chats.single().person)
        assertTrue(person.messages.isEmpty())
        assertFalse(person.isSettled)

        val nothing = searchResults(state("zzz", data = rosterOnly, settled = false), listed, viewer)!!
        assertTrue(nothing.isEmpty)
        assertFalse(nothing.showsNoResults)
    }

    @Test
    fun `a settled search with a chat match is not No results`() {
        val results = searchResults(state("broth"), listed, viewer)!!
        assertFalse(results.showsNoResults)
    }

    @Test
    fun `the query is kept as typed for the No results title`() {
        assertEquals("  Zzz ", searchResults(state("  Zzz "), listed, viewer)!!.query)
    }
}
