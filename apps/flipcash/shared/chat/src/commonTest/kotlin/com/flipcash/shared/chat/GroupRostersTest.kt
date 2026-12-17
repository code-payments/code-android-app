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
    private fun at(version: Long, count: Long = 2) = RosterSummary(memberCount = count, version = version)

    /** What the coordinator does: the change lands in [GroupRosters.apply], the read it asks for runs after. */
    private suspend fun GroupRosters.applyAndRefresh(chatId: ChatId, changes: List<RosterChange>) {
        if (apply(chatId, changes)) refresh(chatId)
    }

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
        assertEquals(false, rosters.apply(chat, listOf(RosterChange.MemberJoined(joiner, null, at(6)))))

        assertNull(ids())
    }

    @Test
    fun `joins and leaves apply to a loaded roster`() = runTest {
        loaded(host)

        rosters.apply(chat, listOf(RosterChange.MemberJoined(joiner, null, at(6))))
        assertEquals(listOf(listOf<Byte>(2), listOf<Byte>(1)), ids())

        rosters.apply(chat, listOf(RosterChange.MemberLeft(listOf(2), at(7, 1))))
        assertEquals(listOf(listOf<Byte>(1)), ids())
    }

    @Test
    fun `an older join does not replace a newer one`() = runTest {
        loaded(member(2, 200, version = 9, name = "current"))

        rosters.apply(chat, listOf(RosterChange.MemberJoined(member(2, 200, version = 3, name = "stale"), null, at(6))))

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

        rosters.applyAndRefresh(chat, listOf(RosterChange.MembershipChanged(RosterSummary(memberCount = 1, version = 6))))

        assertEquals(listOf(listOf<Byte>(1)), ids())
    }

    @Test
    fun `a count-only change for a roster never loaded reads nothing`() = runTest {
        rosters.applyAndRefresh(chat, listOf(RosterChange.MembershipChanged(at(6))))

        assertNull(ids())
        coVerify(exactly = 0) { chatController.getRoster(any(), any()) }
    }

    @Test
    fun `remove drops the member at once and leaves the rest`() = runTest {
        loaded(host, joiner)

        rosters.remove(chat, listOf(2))

        assertEquals(listOf(listOf<Byte>(1)), ids())
    }

    /** A read taken after the version-6 change unless a test says otherwise. */
    private fun page(vararg members: ChatMember, version: Long = 6) =
        Result.success(RosterPage(members.toList(), at(version, members.size.toLong()), null, hasMore = false))

    private val countChanged = listOf(RosterChange.MembershipChanged(RosterSummary(memberCount = 1, version = 6)))

    private fun confirmedIds() = rosters.confirmedRoster(chat)?.map { it.userId }

    @Test
    fun `a count-only change takes the chat out of confirmed at once and keeps the list for display`() = runTest {
        loaded(host, joiner)
        assertEquals(listOf(listOf<Byte>(2), listOf<Byte>(1)), confirmedIds())
        val gate = CompletableDeferred<Unit>()
        coEvery { chatController.getRoster(chat, any()) } coAnswers { gate.await(); page(host) }

        val change = async { rosters.applyAndRefresh(chat, countChanged) }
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

        rosters.applyAndRefresh(chat, countChanged)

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
            if (calls++ == 0) { stale.await(); page(host, joiner, version = 5) } else { reread.await(); page(host) }
        }

        val inFlight = async { rosters.load(chat) }
        runCurrent()
        // The change's own reread is held too, so nothing can confirm the list yet.
        val change = async { rosters.applyAndRefresh(chat, countChanged) }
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
            if (calls++ == 0) { stale.await(); page(host, joiner, version = 5) } else page(host)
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
        rosters.apply(chat, listOf(RosterChange.MemberLeft(joiner.userId, at(6, 1))))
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
        var version = 5L
        coEvery { chatController.getRoster(chat, any()) } coAnswers {
            // A change lands during every read.
            rosters.apply(chat, listOf(RosterChange.MembershipChanged(at(++version, 1))))
            page(host, joiner, version = 5)
        }

        assertFailsWith<RosterChangedWhileLoading> { rosters.load(chat).getOrThrow() }

        assertNull(confirmedIds())
        assertNull(ids())
    }

    @Test
    fun `a change for a chat nobody asked for makes no entry and reads nothing`() = runTest {
        assertEquals(false, rosters.apply(chat, countChanged))
        rosters.apply(chat, listOf(RosterChange.MemberLeft(joiner.userId, at(7, 1))))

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

    private val chatB = ChatId("bb")

    private suspend fun loadedAt(chatId: ChatId, version: Long, vararg members: ChatMember) {
        coEvery { chatController.getRoster(chatId, any()) } returns page(*members, version = version)
        rosters.load(chatId).getOrThrow()
    }

    @Test
    fun `a delayed older join cannot put a removed member back after the removal's read`() = runTest {
        loaded(host, joiner)
        // Version 6 is an unnamed removal; the read behind it no longer holds the joiner.
        coEvery { chatController.getRoster(chat, any()) } returns page(host)
        rosters.applyAndRefresh(chat, countChanged)
        assertEquals(listOf(listOf<Byte>(1)), confirmedIds())

        // The join that preceded it arrives late, at version 5.
        val reread = rosters.apply(chat, listOf(RosterChange.MemberJoined(joiner, null, at(5))))

        assertEquals(false, reread)
        assertEquals(listOf(listOf<Byte>(1)), ids())
        assertEquals(listOf(listOf<Byte>(1)), confirmedIds())
        assertEquals(listOf(listOf<Byte>(1)), rosters.confirmed.value[chat]?.map { it.userId })
    }

    @Test
    fun `a change at the held version is rejected as well`() = runTest {
        loaded(host)
        rosters.apply(chat, listOf(RosterChange.MemberLeft(listOf(9), at(6, 1))))

        rosters.apply(chat, listOf(RosterChange.MemberJoined(joiner, null, at(6))))

        assertEquals(listOf(listOf<Byte>(1)), ids())
    }

    @Test
    fun `a stale change neither unconfirms the chat nor overtakes a read in flight`() = runTest {
        loaded(host, joiner)
        coEvery { chatController.getRoster(chat, any()) } returns page(host)
        rosters.applyAndRefresh(chat, countChanged)
        val gate = CompletableDeferred<Unit>()
        var reads = 0
        coEvery { chatController.getRoster(chat, any()) } coAnswers { reads++; gate.await(); page(host) }

        val inFlight = async { rosters.load(chat) }
        runCurrent()
        rosters.apply(chat, listOf(RosterChange.MemberJoined(joiner, null, at(5))))
        rosters.apply(chat, listOf(RosterChange.MembershipChanged(at(6, 1))))
        assertEquals(listOf(listOf<Byte>(1)), confirmedIds())
        gate.complete(Unit)

        inFlight.await().getOrThrow()
        assertEquals(1, reads)
    }

    @Test
    fun `a newer join after the removal applies and keeps the chat confirmed`() = runTest {
        loaded(host, joiner)
        coEvery { chatController.getRoster(chat, any()) } returns page(host)
        rosters.applyAndRefresh(chat, countChanged)

        val reread = rosters.apply(chat, listOf(RosterChange.MemberJoined(joiner, null, at(7))))

        assertEquals(false, reread)
        assertEquals(listOf(listOf<Byte>(2), listOf<Byte>(1)), ids())
        assertEquals(listOf(listOf<Byte>(2), listOf<Byte>(1)), confirmedIds())
    }

    @Test
    fun `a first read at version 6 is not undone by that member's join at 5 or 6 arriving after it`() = runTest {
        // The page names the watermark it was read at; the first stream events land behind it.
        loadedAt(chat, 6, host)

        assertEquals(false, rosters.apply(chat, listOf(RosterChange.MemberJoined(joiner, null, at(5)))))
        assertEquals(false, rosters.apply(chat, listOf(RosterChange.MemberJoined(joiner, null, at(6)))))

        assertEquals(listOf(listOf<Byte>(1)), ids())
        assertEquals(listOf(listOf<Byte>(1)), confirmedIds())
        assertEquals(listOf(listOf<Byte>(1)), rosters.confirmed.value[chat]?.map { it.userId })
    }

    @Test
    fun `a join at 5 that lands mid-read cannot put a member back that the newer page at 6 excludes`() = runTest {
        val gate = CompletableDeferred<Unit>()
        coEvery { chatController.getRoster(chat, any()) } coAnswers { gate.await(); page(host, version = 6) }

        val first = async { rosters.load(chat) }
        runCurrent()
        rosters.apply(chat, listOf(RosterChange.MemberJoined(joiner, null, at(5))))
        assertNull(confirmedIds())
        gate.complete(Unit)

        assertEquals(listOf(listOf<Byte>(1)), first.await().getOrThrow().map { it.userId })
        assertEquals(listOf(listOf<Byte>(1)), confirmedIds())
        assertEquals(listOf(listOf<Byte>(1)), ids())
    }

    @Test
    fun `a refresh read below the invalidating watermark does not restore proof`() = runTest {
        loaded(host, joiner)
        assertEquals(true, rosters.apply(chat, countChanged))
        // The read behind the version-6 removal is served from before it, and still lists the joiner.
        coEvery { chatController.getRoster(chat, any()) } returns page(host, joiner, version = 5)

        rosters.refresh(chat)

        assertNull(confirmedIds())
        assertNull(rosters.confirmed.value[chat])
        assertEquals(listOf(listOf<Byte>(2), listOf<Byte>(1)), ids())

        coEvery { chatController.getRoster(chat, any()) } returns page(host, version = 6)
        rosters.refresh(chat)
        assertEquals(listOf(listOf<Byte>(1)), confirmedIds())
    }

    @Test
    fun `pages read at different versions store nothing, and a consistent read then confirms`() = runTest {
        val token: PagingToken = listOf(7)
        // The roster moved between the first page and the second: 5 then 6.
        coEvery { chatController.getRoster(chat, match { it.token == null }) } returns
            Result.success(RosterPage(listOf(host), at(5), token, hasMore = true))
        coEvery { chatController.getRoster(chat, match { it.token == token }) } returns
            Result.success(RosterPage(listOf(joiner), at(6), null, hasMore = false))

        assertFailsWith<RosterChangedWhileLoading> { rosters.load(chat).getOrThrow() }

        assertNull(ids())
        assertNull(confirmedIds())

        coEvery { chatController.getRoster(chat, match { it.token == token }) } returns
            Result.success(RosterPage(listOf(joiner), at(5), null, hasMore = false))
        rosters.load(chat).getOrThrow()

        assertEquals(listOf(listOf<Byte>(2), listOf<Byte>(1)), confirmedIds())
    }

    @Test
    fun `a removal seen before any read keeps a trailing older page and a delayed join from granting proof`() = runTest {
        // Version 6 removal of the joiner arrives before this chat was ever read.
        assertEquals(false, rosters.apply(chat, countChanged))
        // The first read is then served from before it: version 4, listing the viewer.
        coEvery { chatController.getRoster(chat, any()) } returns page(host, version = 4)

        assertFailsWith<RosterChangedWhileLoading> { rosters.load(chat).getOrThrow() }
        assertNull(ids())
        assertNull(confirmedIds())

        // The delayed join at 5 is behind the removal too: it makes no roster and grants no proof.
        assertEquals(false, rosters.apply(chat, listOf(RosterChange.MemberJoined(joiner, null, at(5)))))
        assertNull(ids())
        assertNull(confirmedIds())

        // A page that lists the joiner at 5 is refused as well.
        coEvery { chatController.getRoster(chat, any()) } returns page(host, joiner, version = 5)
        assertFailsWith<RosterChangedWhileLoading> { rosters.load(chat).getOrThrow() }
        assertNull(confirmedIds())

        // A read at the removal's version recovers, without the removed member.
        coEvery { chatController.getRoster(chat, any()) } returns page(host, version = 6)
        rosters.load(chat).getOrThrow()
        assertEquals(listOf(listOf<Byte>(1)), confirmedIds())
    }

    @Test
    fun `a version seen before any read does not touch another chat and clear forgets it`() = runTest {
        val other = ChatId("bb")
        rosters.apply(chat, countChanged)
        coEvery { chatController.getRoster(other, any()) } returns page(host, version = 4)
        coEvery { chatController.getRoster(chat, any()) } returns page(host, version = 4)

        rosters.load(other).getOrThrow()
        assertEquals(listOf(listOf<Byte>(1)), rosters.confirmedRoster(other)?.map { it.userId })
        assertFailsWith<RosterChangedWhileLoading> { rosters.load(chat).getOrThrow() }

        // Nothing carries into the next account.
        rosters.clear()
        rosters.load(chat).getOrThrow()
        assertEquals(listOf(listOf<Byte>(1)), confirmedIds())
    }

    @Test
    fun `a change seen before any read does not ask for a read or build a partial roster`() = runTest {
        assertEquals(false, rosters.apply(chat, listOf(RosterChange.MemberJoined(joiner, null, at(7)))))
        assertEquals(false, rosters.apply(chat, listOf(RosterChange.MemberLeft(joiner.userId, at(9, 1)))))

        assertNull(ids())
        assertNull(confirmedIds())
        coVerify(exactly = 0) { chatController.getRoster(any(), any()) }
    }

    @Test
    fun `each chat keeps its own version`() = runTest {
        loadedAt(chat, 5, host)
        loadedAt(chatB, 9, host)

        // Version 6 is stale for chat B and new for chat A.
        assertEquals(false, rosters.apply(chatB, listOf(RosterChange.MemberJoined(joiner, null, at(6)))))
        rosters.apply(chat, listOf(RosterChange.MemberJoined(joiner, null, at(6))))

        assertEquals(listOf(listOf<Byte>(1)), rosters.state.value[chatB]?.map { it.userId })
        assertEquals(listOf(listOf<Byte>(2), listOf<Byte>(1)), ids())
        rosters.apply(chatB, listOf(RosterChange.MemberJoined(joiner, null, at(10))))
        assertEquals(listOf(listOf<Byte>(2), listOf<Byte>(1)), rosters.state.value[chatB]?.map { it.userId })
    }

    @Test
    fun `a batch is taken oldest version first`() = runTest {
        loaded(host)
        val third = member(3, 300)

        // Newest first, as a stream may deliver it: version 7 must not read as a gap after 5.
        val reread = rosters.apply(
            chat,
            listOf(
                RosterChange.MemberJoined(third, null, at(7)),
                RosterChange.MemberJoined(joiner, null, at(6)),
            ),
        )

        assertEquals(false, reread)
        assertEquals(listOf(listOf<Byte>(3), listOf<Byte>(2), listOf<Byte>(1)), confirmedIds())
    }

    @Test
    fun `a join that skips a version unconfirms the chat and asks for a read`() = runTest {
        loaded(host)

        val reread = rosters.apply(chat, listOf(RosterChange.MemberJoined(joiner, null, at(7))))

        assertEquals(true, reread)
        assertNull(confirmedIds())
        assertEquals(listOf(listOf<Byte>(2), listOf<Byte>(1)), ids())
        coEvery { chatController.getRoster(chat, any()) } returns page(host, joiner, version = 7)
        rosters.refresh(chat)
        assertEquals(listOf(listOf<Byte>(2), listOf<Byte>(1)), confirmedIds())
    }

    @Test
    fun `a change takes effect before its read finishes and another chat is not held behind it`() = runTest {
        loadedAt(chat, 5, host, joiner)
        loadedAt(chatB, 5, host, joiner)
        val gate = CompletableDeferred<Unit>()
        coEvery { chatController.getRoster(chat, any()) } coAnswers { gate.await(); page(host) }

        val refresh = async { rosters.applyAndRefresh(chat, countChanged) }
        runCurrent()
        // Chat A's read is out; chat B's change still lands at once.
        assertEquals(true, rosters.apply(chatB, countChanged))

        assertNull(rosters.confirmedRoster(chatB))
        gate.complete(Unit)
        refresh.await()
    }

    @Test
    fun `a refresh that clear overtakes stores nothing and reads no more`() = runTest {
        loaded(host, joiner)
        val gate = CompletableDeferred<Unit>()
        var reads = 0
        coEvery { chatController.getRoster(chat, any()) } coAnswers { reads++; gate.await(); page(host) }
        assertEquals(true, rosters.apply(chat, countChanged))

        val refresh = async { rosters.refresh(chat) }
        runCurrent()
        rosters.clear()
        gate.complete(Unit)
        refresh.await()

        assertNull(ids())
        assertNull(confirmedIds())
        assertEquals(1, reads)
    }
}
