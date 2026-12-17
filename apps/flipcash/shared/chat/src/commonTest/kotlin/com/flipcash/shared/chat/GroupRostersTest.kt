package com.flipcash.shared.chat

import com.flipcash.services.controllers.ChatController
import com.flipcash.services.models.PagingToken
import com.flipcash.services.models.UserProfile
import com.flipcash.services.models.chat.ChatId
import com.flipcash.services.models.chat.ChatMember
import com.flipcash.services.models.chat.RosterChange
import com.flipcash.services.models.chat.RosterPage
import com.flipcash.services.models.chat.RosterSummary
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Instant

@OptIn(ExperimentalCoroutinesApi::class)
class GroupRostersTest {

    private val chatController = mockk<ChatController>()
    private val rosters = GroupRosters(chatController)

    private val chat = ChatId("aa")
    private val summary = RosterSummary(memberCount = 2, version = 5)

    private fun member(id: Byte, joinedAt: Long, version: Long = joinedAt, name: String = "user $id") =
        ChatMember(
            userId = listOf(id),
            userProfile = UserProfile(
                displayName = name,
                socialAccounts = emptyList(),
                phoneNumber = null,
                email = null,
                userId = listOf(id),
            ),
            pointers = emptyList(),
            joinedAt = Instant.fromEpochSeconds(joinedAt),
            version = version,
        )

    private val host = member(1, 100)
    private val joiner = member(2, 200)

    private fun ids() = rosters.state.value[chat]?.map { it.userId }

    private suspend fun loaded(vararg members: ChatMember) {
        coEvery { chatController.getRoster(chat, any()) } returns
            Result.success(RosterPage(members.toList(), summary, null, hasMore = false))
        rosters.load(chat).getOrThrow()
    }

    @Test
    fun `load reads every page and orders most recently joined first`() = runTest {
        val token: PagingToken = listOf(7)
        coEvery { chatController.getRoster(chat, match { it.token == null }) } returns
            Result.success(RosterPage(listOf(host), summary, token, hasMore = true))
        coEvery { chatController.getRoster(chat, match { it.token == token }) } returns
            Result.success(RosterPage(listOf(joiner), summary, null, hasMore = false))

        rosters.load(chat).getOrThrow()

        assertEquals(listOf(listOf<Byte>(2), listOf<Byte>(1)), ids())
    }

    @Test
    fun `a member on two pages keeps the greater version`() = runTest {
        val renamed = member(2, 200, version = 300, name = "renamed")
        coEvery { chatController.getRoster(chat, any()) } returns
            Result.success(RosterPage(listOf(renamed, joiner), summary, null, hasMore = false))

        rosters.load(chat).getOrThrow()

        assertEquals("renamed", rosters.state.value[chat]?.single()?.userProfile?.displayName)
    }

    @Test
    fun `changes before a load are ignored`() = runTest {
        rosters.apply(chat, listOf(RosterChange.MemberJoined(joiner, null, summary)))

        assertNull(ids())
    }

    @Test
    fun `joins and leaves apply to a loaded roster`() = runTest {
        loaded(host)

        rosters.apply(chat, listOf(RosterChange.MemberJoined(joiner, null, summary)))
        assertEquals(listOf(listOf<Byte>(2), listOf<Byte>(1)), ids())

        rosters.apply(chat, listOf(RosterChange.MemberLeft(listOf(2), summary)))
        assertEquals(listOf(listOf<Byte>(1)), ids())
    }

    @Test
    fun `an older join does not replace a newer one`() = runTest {
        loaded(member(2, 200, version = 9, name = "current"))

        rosters.apply(chat, listOf(RosterChange.MemberJoined(member(2, 200, version = 3, name = "stale"), null, summary)))

        assertEquals("current", rosters.state.value[chat]?.single()?.userProfile?.displayName)
    }

    @Test
    fun `clear drops every roster`() = runTest {
        loaded(host)

        rosters.clear()

        assertNull(ids())
    }

    @Test
    fun `a removal announced as a count-only change reads the roster again and drops the member`() = runTest {
        loaded(host, joiner)
        // The server's roster after the ban no longer holds the joiner.
        coEvery { chatController.getRoster(chat, any()) } returns
            Result.success(RosterPage(listOf(host), RosterSummary(memberCount = 1, version = 6), null, hasMore = false))

        rosters.apply(chat, listOf(RosterChange.MembershipChanged(RosterSummary(memberCount = 1, version = 6))))

        assertEquals(listOf(listOf<Byte>(1)), ids())
    }

    @Test
    fun `a count-only change for a roster never loaded reads nothing`() = runTest {
        rosters.apply(chat, listOf(RosterChange.MembershipChanged(summary)))

        assertNull(ids())
        coVerify(exactly = 0) { chatController.getRoster(any(), any()) }
    }

    @Test
    fun `remove drops the member at once and leaves the rest`() = runTest {
        loaded(host, joiner)

        rosters.remove(chat, listOf(2))

        assertEquals(listOf(listOf<Byte>(1)), ids())
    }

    private fun page(vararg members: ChatMember) =
        Result.success(RosterPage(members.toList(), summary, null, hasMore = false))

    private val countChanged = listOf(RosterChange.MembershipChanged(RosterSummary(memberCount = 1, version = 6)))

    private fun confirmedIds() = rosters.confirmedRoster(chat)?.map { it.userId }

    @Test
    fun `a count-only change takes the chat out of confirmed at once and keeps the list for display`() = runTest {
        loaded(host, joiner)
        assertEquals(listOf(listOf<Byte>(2), listOf<Byte>(1)), confirmedIds())
        val gate = CompletableDeferred<Unit>()
        coEvery { chatController.getRoster(chat, any()) } coAnswers { gate.await(); page(host) }

        val change = async { rosters.apply(chat, countChanged) }
        runCurrent()

        // The reread is still out: nothing proves the list, but the screen keeps drawing it.
        assertNull(confirmedIds())
        assertNull(rosters.confirmed.value[chat])
        assertEquals(listOf(listOf<Byte>(2), listOf<Byte>(1)), ids())

        gate.complete(Unit)
        change.await()
        assertEquals(listOf(listOf<Byte>(1)), confirmedIds())
        assertEquals(listOf(listOf<Byte>(1)), rosters.confirmed.value[chat]?.map { it.userId })
    }

    @Test
    fun `a failed refresh leaves the chat unconfirmed with the list still drawn, and a later read recovers`() = runTest {
        loaded(host, joiner)
        coEvery { chatController.getRoster(chat, any()) } returns Result.failure(IllegalStateException("offline"))

        rosters.apply(chat, countChanged)

        assertNull(confirmedIds())
        assertEquals(listOf(listOf<Byte>(2), listOf<Byte>(1)), ids())

        coEvery { chatController.getRoster(chat, any()) } returns page(host)
        rosters.load(chat).getOrThrow()

        assertEquals(listOf(listOf<Byte>(1)), confirmedIds())
    }

    @Test
    fun `a read begun before a count-only change cannot restore confirmation when it lands late`() = runTest {
        loaded(host, joiner)
        val stale = CompletableDeferred<Unit>()
        val reread = CompletableDeferred<Unit>()
        var calls = 0
        coEvery { chatController.getRoster(chat, any()) } coAnswers {
            if (calls++ == 0) { stale.await(); page(host, joiner) } else { reread.await(); page(host) }
        }

        val inFlight = async { rosters.load(chat) }
        runCurrent()
        // The change's own reread is held too, so nothing can confirm the list yet.
        val change = async { rosters.apply(chat, countChanged) }
        runCurrent()
        assertNull(confirmedIds())
        stale.complete(Unit)
        runCurrent()
        // The late read is dropped: it began before the change, so it cannot confirm the list.
        assertNull(confirmedIds())
        reread.complete(Unit)

        // What lands is a read that began after the change.
        assertEquals(listOf(listOf<Byte>(1)), inFlight.await().getOrThrow().map { it.userId })
        change.await()
        assertEquals(listOf(listOf<Byte>(1)), confirmedIds())
    }

    @Test
    fun `a held first read cannot publish confirmed membership after a count-only change`() = runTest {
        val stale = CompletableDeferred<Unit>()
        var calls = 0
        coEvery { chatController.getRoster(chat, any()) } coAnswers {
            if (calls++ == 0) { stale.await(); page(host, joiner) } else page(host)
        }

        val first = async { rosters.load(chat) }
        runCurrent()
        // The first read is out; the removal's count-only event arrives before it lands.
        rosters.apply(chat, countChanged)
        assertNull(confirmedIds())
        assertNull(rosters.confirmed.value[chat])
        stale.complete(Unit)

        assertEquals(listOf(listOf<Byte>(1)), first.await().getOrThrow().map { it.userId })
        assertEquals(listOf(listOf<Byte>(1)), confirmedIds())
        assertTrue(listOf<Byte>(2) !in rosters.confirmed.value[chat].orEmpty().map { it.userId })
    }

    @Test
    fun `a named departure during the first read is not lost either`() = runTest {
        val stale = CompletableDeferred<Unit>()
        var calls = 0
        coEvery { chatController.getRoster(chat, any()) } coAnswers {
            if (calls++ == 0) { stale.await(); page(host, joiner) } else page(host)
        }

        val first = async { rosters.load(chat) }
        runCurrent()
        rosters.apply(chat, listOf(RosterChange.MemberLeft(joiner.userId, summary)))
        stale.complete(Unit)

        first.await().getOrThrow()
        assertEquals(listOf(listOf<Byte>(1)), confirmedIds())
    }

    @Test
    fun `a host removal during the first read overtakes it`() = runTest {
        val stale = CompletableDeferred<Unit>()
        var calls = 0
        coEvery { chatController.getRoster(chat, any()) } coAnswers {
            if (calls++ == 0) { stale.await(); page(host, joiner) } else page(host)
        }

        val first = async { rosters.load(chat) }
        runCurrent()
        rosters.remove(chat, joiner.userId)
        stale.complete(Unit)

        first.await().getOrThrow()
        assertEquals(listOf(listOf<Byte>(1)), confirmedIds())
    }

    @Test
    fun `a first read overtaken every time stores nothing and fails`() = runTest {
        coEvery { chatController.getRoster(chat, any()) } coAnswers {
            // A change lands during every read.
            rosters.apply(chat, countChanged)
            page(host, joiner)
        }

        assertFailsWith<RosterChangedWhileLoading> { rosters.load(chat).getOrThrow() }

        assertNull(confirmedIds())
        assertNull(ids())
    }

    @Test
    fun `a change for a chat nobody asked for makes no entry and reads nothing`() = runTest {
        rosters.apply(chat, countChanged)
        rosters.apply(chat, listOf(RosterChange.MemberLeft(joiner.userId, summary)))

        assertNull(ids())
        assertNull(confirmedIds())
        coVerify(exactly = 0) { chatController.getRoster(any(), any()) }
    }

    @Test
    fun `an older read that finishes after a newer one does not replace it`() = runTest {
        loaded(host, joiner)
        val older = CompletableDeferred<Unit>()
        var calls = 0
        coEvery { chatController.getRoster(chat, any()) } coAnswers {
            if (calls++ == 0) { older.await(); page(host, joiner) } else page(host)
        }

        val slow = async { rosters.load(chat) }
        runCurrent()
        rosters.load(chat).getOrThrow()
        older.complete(Unit)
        slow.await()

        assertEquals(listOf(listOf<Byte>(1)), confirmedIds())
    }

    @Test
    fun `clear overtakes a read in flight`() = runTest {
        val stale = CompletableDeferred<Unit>()
        var calls = 0
        coEvery { chatController.getRoster(chat, any()) } coAnswers {
            if (calls++ == 0) { stale.await(); page(host, joiner) } else Result.failure(IllegalStateException("signed out"))
        }

        val inFlight = async { rosters.load(chat) }
        runCurrent()
        rosters.clear()
        stale.complete(Unit)

        assertTrue(inFlight.await().isFailure)
        assertNull(confirmedIds())
        assertNull(ids())
    }
}
