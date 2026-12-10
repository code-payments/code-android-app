package com.flipcash.app.tipping.internal.search

import com.flipcash.services.models.chat.ChatId
import com.flipcash.services.models.chat.ChatMember
import com.flipcash.services.models.chat.ChatMessage
import com.flipcash.services.models.chat.MessageContent
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.currentCoroutineContext
import kotlin.test.assertFailsWith
import kotlin.test.assertSame
import kotlin.coroutines.ContinuationInterceptor
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Instant

@OptIn(ExperimentalCoroutinesApi::class)
class GroupListSearchModelTest {

    private val chat = ChatId(byteArrayOf(1))
    private val newcomer = ChatId(byteArrayOf(9))

    private fun message(id: Long, text: String, chat: ChatId = this.chat) = StoredMessage(
        chat,
        ChatMessage(
            messageId = id,
            senderId = listOf(2),
            content = listOf(MessageContent.Text(text)),
            timestamp = Instant.fromEpochSeconds(id),
            unreadSeq = 0,
        ),
    )

    private fun data(vararg texts: String) = GroupSearchData(
        messages = texts.mapIndexed { i, t -> message(i + 1L, t) },
        members = emptyMap(),
        knownName = { null },
    )

    private fun TestScope.model(source: GroupSearchSource) = GroupListSearchModel(source).also {
        it.bind(this, StandardTestDispatcher(testScheduler))
        it.start()
    }

    @Test
    fun `hits settle once the messages are read and the debounce has run`() = runTest {
        val model = model { data("trailhead at nine", "lunch") }
        model.focused(listOf(chat), "Invite link")
        advanceUntilIdle()
        model.updateQuery("trail")
        runCurrent()
        assertFalse(model.state.value.isSettled)

        advanceTimeBy(GroupListSearchModel.QUERY_DEBOUNCE_MS)
        runCurrent()
        assertTrue(model.state.value.isSettled)
        assertEquals(listOf(1L), model.state.value.visibleHits.map { it.messageId })
    }

    @Test
    fun `earlier hits that still match stay while the next scan is pending`() = runTest {
        val model = model { data("trailhead at nine", "trailer park") }
        model.focused(listOf(chat), "Invite link")
        model.updateQuery("trail")
        advanceUntilIdle()
        assertEquals(2, model.state.value.visibleHits.size)

        model.updateQuery("trailh")
        runCurrent()
        assertFalse(model.state.value.isSettled)
        assertEquals(listOf(1L), model.state.value.visibleHits.map { it.messageId })
    }

    @Test
    fun `a first read that fails never settles, so there is no No results`() = runTest {
        val model = model { throw IllegalStateException("db down") }
        model.focused(listOf(chat), "Invite link")
        model.updateQuery("trail")
        advanceUntilIdle()
        assertFalse(model.state.value.hasLoaded)
        assertFalse(model.state.value.isSettled)
    }

    @Test
    fun `a first read that gets the members but not the messages keeps them and stays unsettled`() = runTest {
        val roster = mapOf(chat to emptyList<ChatMember>())
        val model = model { GroupSearchData(messages = null, members = roster, knownName = { null }) }
        model.focused(listOf(chat), "Invite link")
        model.updateQuery("trail")
        advanceUntilIdle()

        val state = model.state.value
        assertEquals(roster, state.data?.members)
        assertNull(state.data?.messages)
        assertFalse(state.hasLoaded)
        assertFalse(state.isSettled)
        assertTrue(state.visibleHits.isEmpty())
    }

    @Test
    fun `a later read that fails to get the messages keeps the ones held and takes the new members`() = runTest {
        var calls = 0
        val roster = mapOf(chat to emptyList<ChatMember>())
        val model = model {
            if (calls++ == 0) data("trailhead")
            else GroupSearchData(messages = null, members = roster, knownName = { null })
        }
        model.focused(listOf(chat), "Invite link")
        model.updateQuery("trail")
        advanceUntilIdle()

        model.focused(listOf(chat), "Invite link")
        advanceUntilIdle()
        assertTrue(model.state.value.isSettled)
        assertEquals(1, model.state.value.visibleHits.size)
        assertEquals(roster, model.state.value.data?.members)
    }

    @Test
    fun `a later read that fails keeps the messages already held`() = runTest {
        var calls = 0
        val model = model { if (calls++ == 0) data("trailhead") else error("db down") }
        model.focused(listOf(chat), "Invite link")
        model.updateQuery("trail")
        advanceUntilIdle()
        assertTrue(model.state.value.isSettled)

        model.focused(listOf(chat), "Invite link")
        advanceUntilIdle()
        assertTrue(model.state.value.isSettled)
        assertEquals(1, model.state.value.visibleHits.size)
    }

    @Test
    fun `a read that never answers leaves the search unsettled and does not start a second read`() = runTest {
        var reads = 0
        val never = CompletableDeferred<GroupSearchData>()
        val model = model { reads++; never.await() }
        model.focused(listOf(chat), "Invite link")
        model.updateQuery("trail")
        advanceUntilIdle()
        model.focused(listOf(chat), "Invite link")
        advanceUntilIdle()
        assertEquals(1, reads)
        assertFalse(model.state.value.isSettled)
        model.end()
    }

    @Test
    fun `every focus reads again once the last read is done`() = runTest {
        var reads = 0
        val model = model { reads++; data("trailhead") }
        model.focused(listOf(chat), "Invite link")
        advanceUntilIdle()
        model.focused(listOf(chat), "Invite link")
        advanceUntilIdle()
        assertEquals(2, reads)
    }

    @Test
    fun `ending the search forgets the query, messages and hits and drops a read in flight`() = runTest {
        val never = CompletableDeferred<GroupSearchData>()
        val model = model { never.await() }
        model.focused(listOf(chat), "Invite link")
        model.updateQuery("trail")
        runCurrent()
        model.end()
        never.complete(data("trailhead"))
        advanceUntilIdle()
        val state = model.state.value
        assertFalse(state.isSearching)
        assertEquals("", state.query)
        assertFalse(state.hasLoaded)
        assertTrue(state.visibleHits.isEmpty())
    }

    @Test
    fun `the read runs on the bound worker, not the caller's dispatcher`() = runTest {
        val worker = StandardTestDispatcher(testScheduler)
        var ranOn: ContinuationInterceptor? = null
        val model = GroupListSearchModel { ranOn = currentCoroutineContext()[ContinuationInterceptor]; data("trailhead") }
        model.bind(this, worker)
        model.start()
        model.focused(listOf(chat), "Invite link")
        advanceUntilIdle()
        assertSame(worker, ranOn)
    }

    @Test
    fun `a chat that joins the list while searching is read, and its messages hit`() = runTest {
        val asked = mutableListOf<Set<ChatId>>()
        val model = model { listed ->
            asked += listed.toSet()
            val messages = listOf(message(1, "trailhead")) +
                if (newcomer in listed) listOf(message(2, "trail mix", newcomer)) else emptyList()
            GroupSearchData(messages, emptyMap()) { null }
        }
        model.focused(listOf(chat), "Invite link")
        model.updateQuery("trail")
        advanceUntilIdle()
        assertEquals(listOf(1L), model.state.value.visibleHits.map { it.messageId })

        model.listedChanged(listOf(chat, newcomer))
        advanceUntilIdle()
        assertEquals(listOf(setOf(chat), setOf(chat, newcomer)), asked)
        assertEquals(listOf(2L, 1L), model.state.value.visibleHits.map { it.messageId })
    }

    /** A source whose reads that ask for [newcomer] fail with [failure] the first [failures] times. */
    private fun joiningSource(failures: Int, failure: () -> GroupSearchData): GroupSearchSource {
        var failed = 0
        return GroupSearchSource { listed ->
            if (newcomer in listed && failed++ < failures) return@GroupSearchSource failure()
            val messages = listOf(message(1, "trailhead")) +
                if (newcomer in listed) listOf(message(2, "trail mix", newcomer)) else emptyList()
            GroupSearchData(messages, emptyMap()) { null }
        }
    }

    private fun TestScope.retriesAfter(failure: () -> GroupSearchData) {
        val model = model(joiningSource(failures = 1, failure))
        model.focused(listOf(chat), "Invite link")
        model.updateQuery("trail")
        advanceUntilIdle()
        assertTrue(model.state.value.isSettled)

        model.listedChanged(listOf(chat, newcomer))
        advanceUntilIdle()
        assertFalse(model.state.value.isSettled)
        assertEquals(listOf(1L), model.state.value.visibleHits.map { it.messageId })

        // The newcomer's message moves it to the top.
        model.listedChanged(listOf(newcomer, chat))
        advanceUntilIdle()
        assertTrue(model.state.value.isSettled)
        assertEquals(listOf(2L, 1L), model.state.value.visibleHits.map { it.messageId })
    }

    @Test
    fun `a joined chat whose read lost the messages is read again on the next change`() = runTest {
        retriesAfter { GroupSearchData(null, emptyMap()) { null } }
    }

    @Test
    fun `a joined chat whose read threw is read again on the next change`() = runTest {
        retriesAfter { throw IllegalStateException("db down") }
    }

    @Test
    fun `the search is unsettled while a joined chat's read runs`() = runTest {
        val joined = CompletableDeferred<Unit>()
        val source = joiningSource(failures = 0) { error("unused") }
        val model = model { listed -> if (newcomer in listed) joined.await(); source.read(listed) }
        model.focused(listOf(chat), "Invite link")
        model.updateQuery("trail")
        advanceUntilIdle()

        model.listedChanged(listOf(chat, newcomer))
        advanceUntilIdle()
        assertFalse(model.state.value.isSettled)
        assertEquals(listOf(1L), model.state.value.visibleHits.map { it.messageId })

        joined.complete(Unit)
        advanceUntilIdle()
        assertTrue(model.state.value.isSettled)
        assertEquals(listOf(2L, 1L), model.state.value.visibleHits.map { it.messageId })
    }

    @Test
    fun `a read replaced by a newer one never lands`() = runTest {
        val first = CompletableDeferred<GroupSearchData>()
        val model = model { listed -> if (newcomer in listed) data("trail mix") else first.await() }
        model.focused(listOf(chat), "Invite link")
        model.updateQuery("trail")
        runCurrent()
        model.listedChanged(listOf(chat, newcomer))
        advanceUntilIdle()
        first.complete(data("trailhead", "trailer"))
        advanceUntilIdle()
        assertEquals(listOf("trail mix"), model.state.value.visibleHits.map { it.text })
    }

    @Test
    fun `the list changing reads nothing before focus, after the end, or with no new chat`() = runTest {
        var reads = 0
        val model = model { reads++; data("trailhead") }
        model.listedChanged(listOf(chat))
        advanceUntilIdle()
        assertEquals(0, reads)

        model.focused(listOf(chat, newcomer), "Invite link")
        advanceUntilIdle()
        model.listedChanged(listOf(newcomer))
        advanceUntilIdle()
        assertEquals(1, reads)

        model.end()
        model.start()
        model.listedChanged(listOf(chat, ChatId(byteArrayOf(7))))
        advanceUntilIdle()
        assertEquals(1, reads)
    }

    @Test
    fun `a scan stops at the checkpoint that throws`() {
        val messages = (1L..5L).map { message(it, "trailhead $it") }
        var visited = 0
        assertFailsWith<CancellationException> {
            GroupListSearch.hits(messages, "trail", "Invite link") {
                if (++visited == 2) throw CancellationException("search ended")
            }
        }
        assertEquals(2, visited)
    }

    @Test
    fun `a blank query has no hits and is never settled`() = runTest {
        val model = model { data("trailhead") }
        model.focused(listOf(chat), "Invite link")
        model.updateQuery("   ")
        advanceUntilIdle()
        assertFalse(model.state.value.isSettled)
        assertTrue(model.state.value.visibleHits.isEmpty())
    }
}
