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

    private fun message(id: Long, text: String) = StoredMessage(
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
