package com.flipcash.app.messenger.internal.screens.profile

import app.cash.turbine.test
import com.flipcash.services.models.chat.ChatId
import com.getcode.opencode.model.core.ID
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.flow.Flow

/**
 * The tray's block and DM reads over time. Each answer is for one member, unknown until its source
 * has emitted, and a slow answer for one member never lands on another.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class TrayMemberLookupTest {

    private val member: ID = listOf(3)
    private val other: ID = listOf(4)
    private val dmId = ChatId(ByteArray(32) { 6 })
    private val otherDmId = ChatId(ByteArray(32) { 7 })

    @Test
    fun `nothing is known until the block and DM sources answer`() = runTest {
        val block = MutableSharedFlow<Boolean>()
        val dmId0 = CompletableDeferred<ChatId?>()
        trayMemberLookup(
            memberId = member,
            isBlockedLocally = { block },
            isBlockedRemotely = { false },
            generateChatId = { dmId0.await() },
            dmExists = { flowOf(false) },
        ).test {
            assertEquals(TrayMemberLookup.unknown(member), awaitItem())
            block.emit(false)
            // Block answered, DM id still being derived.
            assertEquals(TrayMemberLookup(member, blocked = false, dm = TrayDm.Unknown), awaitItem())
            dmId0.complete(dmId)
            assertEquals(TrayMemberLookup(member, blocked = false, dm = TrayDm.None), awaitItem())
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `a block that lands after the first answers replaces not blocked`() = runTest {
        val block = MutableStateFlow(false)
        trayMemberLookup(
            memberId = member,
            isBlockedLocally = { block },
            isBlockedRemotely = { false },
            generateChatId = { dmId },
            dmExists = { flowOf(false) },
        ).test {
            var latest = awaitItem()
            while (latest.blocked == null || latest.dm == TrayDm.Unknown) latest = awaitItem()
            assertEquals(TrayMemberLookup(member, blocked = false, dm = TrayDm.None), latest)
            block.value = true
            assertEquals(TrayMemberLookup(member, blocked = true, dm = TrayDm.None), awaitItem())
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `a DM that appears later is read as the existing DM`() = runTest {
        val members = MutableStateFlow(false)
        trayMemberLookup(
            memberId = member,
            isBlockedLocally = { flowOf(false) },
            isBlockedRemotely = { false },
            generateChatId = { dmId },
            dmExists = { members },
        ).test {
            var latest = awaitItem()
            while (latest.dm != TrayDm.None) latest = awaitItem()
            members.value = true
            assertEquals(TrayMemberLookup(member, blocked = false, dm = TrayDm.Exists(dmId)), awaitItem())
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `a DM id that cannot be derived stays unknown, never no DM`() = runTest {
        trayMemberLookup(
            memberId = member,
            isBlockedLocally = { flowOf(false) },
            isBlockedRemotely = { false },
            generateChatId = { null },
            dmExists = { error("no id to look a DM up by") },
        ).test {
            var latest = awaitItem()
            while (latest.blocked == null) latest = awaitItem()
            assertEquals(TrayMemberLookup(member, blocked = false, dm = TrayDm.Unknown), latest)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `a source that never answers leaves the lookup unknown`() = runTest {
        trayMemberLookup(
            memberId = member,
            isBlockedLocally = { emptyFlow() },
            isBlockedRemotely = { false },
            generateChatId = { dmId },
            dmExists = { emptyFlow() },
        ).test {
            assertEquals(TrayMemberLookup.unknown(member), awaitItem())
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `every answer is keyed to the member it was read for`() = runTest {
        val read = mutableListOf<ID>()
        val readRemotely = mutableListOf<ID>()
        trayMemberLookup(
            memberId = other,
            isBlockedLocally = { id -> read += id; flowOf(id == member) },
            isBlockedRemotely = { id -> readRemotely += id; id == member },
            generateChatId = { id -> if (id == member) dmId else otherDmId },
            dmExists = { chatId -> flowOf(chatId == dmId) },
        ).test {
            var latest = awaitItem()
            while (latest.blocked == null || latest.dm == TrayDm.Unknown) latest = awaitItem()
            assertEquals(TrayMemberLookup(other, blocked = false, dm = TrayDm.None), latest)
            assertEquals(listOf(other), read)
            assertEquals(listOf(other), readRemotely)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `a slow lookup for the first member never reaches the second`() = runTest {
        val slowDm = CompletableDeferred<ChatId?>()
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        fun lookup(id: ID) = trayMemberLookup(
            memberId = id,
            isBlockedLocally = { flowOf(false) },
            // The first member's DM id is slow to derive; the second's is immediate.
            isBlockedRemotely = { false },
            generateChatId = { if (it == member) slowDm.await() else otherDmId },
            dmExists = { chatId -> flowOf(chatId == dmId) },
        )
        val holder = MutableStateFlow(TrayMemberLookup.unknown(member))
        val first = backgroundScope.launch(dispatcher) { lookup(member).collect { holder.value = it } }
        assertEquals(TrayMemberLookup(member, blocked = false, dm = TrayDm.Unknown), holder.value)

        // The tray moves on to another member before the first answer lands.
        first.cancel()
        holder.value = TrayMemberLookup.unknown(other)
        backgroundScope.launch(dispatcher) { lookup(other).collect { holder.value = it } }
        assertEquals(TrayMemberLookup(other, blocked = false, dm = TrayDm.None), holder.value)

        // The late answer for the first member changes nothing.
        slowDm.complete(dmId)
        advanceUntilIdle()
        assertEquals(TrayMemberLookup(other, blocked = false, dm = TrayDm.None), holder.value)
    }

    // The cached blocklist holds only the pages the blocklist screen has loaded, and answers false
    // before it has loaded any. Message needs the server's answer too.

    private fun settled(
        local: Flow<Boolean>,
        remote: suspend (ID) -> Boolean?,
        target: ID = member,
    ) = trayMemberLookup(
        memberId = target,
        isBlockedLocally = { local },
        isBlockedRemotely = remote,
        generateChatId = { dmId },
        dmExists = { flowOf(false) },
    )

    @Test
    fun `a cached not-blocked with a remote blocked is blocked`() = runTest {
        // The member is blocked on the server but not on the loaded page, so the cache says false.
        settled(local = flowOf(false), remote = { true }).test {
            var latest = awaitItem()
            while (latest.blocked == null || latest.dm == TrayDm.Unknown) latest = awaitItem()
            assertEquals(TrayMemberLookup(member, blocked = true, dm = TrayDm.None), latest)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `a cached not-blocked alone never reads as not blocked while the remote read is pending`() = runTest {
        val remote = CompletableDeferred<Boolean?>()
        settled(local = flowOf(false), remote = { remote.await() }).test {
            var latest = awaitItem()
            while (latest.dm == TrayDm.Unknown) latest = awaitItem()
            assertEquals(null, latest.blocked)
            remote.complete(false)
            assertEquals(TrayMemberLookup(member, blocked = false, dm = TrayDm.None), awaitItem())
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `a failed remote read leaves the member unknown, however the cache answers`() = runTest {
        for (failure in listOf<suspend (ID) -> Boolean?>({ null }, { error("offline") })) {
            settled(local = flowOf(false), remote = failure).test {
                var latest = awaitItem()
                while (latest.dm == TrayDm.Unknown) latest = awaitItem()
                assertEquals(TrayMemberLookup(member, blocked = null, dm = TrayDm.None), latest)
                // Nothing after it ever answers blocked; the flow just ends.
                assertEquals(emptyList(), cancelAndConsumeRemainingEvents().filterIsInstance<app.cash.turbine.Event.Item<TrayMemberLookup>>())
            }
        }
    }

    @Test
    fun `a remote not-blocked is not enough while the cache has not answered`() = runTest {
        val cache = MutableSharedFlow<Boolean>()
        settled(local = cache, remote = { false }).test {
            var latest = awaitItem()
            while (latest.dm == TrayDm.Unknown) latest = awaitItem()
            assertEquals(null, latest.blocked)
            cache.emit(false)
            assertEquals(TrayMemberLookup(member, blocked = false, dm = TrayDm.None), awaitItem())
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `a local block that lands after a remote not-blocked wins`() = runTest {
        val cache = MutableStateFlow(false)
        settled(local = cache, remote = { false }).test {
            var latest = awaitItem()
            while (latest.blocked != false || latest.dm == TrayDm.Unknown) latest = awaitItem()
            cache.value = true
            assertEquals(TrayMemberLookup(member, blocked = true, dm = TrayDm.None), awaitItem())
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `the remote answer for one member is never read for another`() = runTest {
        val slow = CompletableDeferred<Boolean?>()
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val holder = MutableStateFlow(TrayMemberLookup.unknown(member))
        val first = backgroundScope.launch(dispatcher) {
            settled(local = flowOf(false), remote = { slow.await() }, target = member).collect { holder.value = it }
        }
        // The tray moves to another member while the first read is in flight.
        first.cancel()
        holder.value = TrayMemberLookup.unknown(other)
        backgroundScope.launch(dispatcher) {
            settled(local = flowOf(false), remote = { id -> id == member }, target = other).collect { holder.value = it }
        }
        assertEquals(TrayMemberLookup(other, blocked = false, dm = TrayDm.None), holder.value)

        // The first member's answer arrives late and changes nothing.
        slow.complete(true)
        advanceUntilIdle()
        assertEquals(TrayMemberLookup(other, blocked = false, dm = TrayDm.None), holder.value)
    }

    // The account the answers were read for.

    private val accountA: ID = listOf(10)
    private val accountB: ID = listOf(11)

    private fun forAccount(
        accounts: Flow<ID?>,
        current: () -> ID?,
        read: suspend (ID) -> Result<Boolean>,
    ) = trayMemberLookupForAccount(
        accountId = accounts,
        currentAccount = current,
        memberId = member,
        isBlockedLocally = { flowOf(false) },
        readBlocked = read,
        generateChatId = { dmId },
        dmExists = { flowOf(false) },
    )

    @Test
    fun `an account switch restarts the lookup unknown and reads the server again`() = runTest {
        val accounts = MutableStateFlow<ID?>(accountA)
        var current: ID? = accountA
        val reads = mutableListOf<ID?>()
        forAccount(accounts, { current }) { _ ->
            reads += current
            Result.success(current == accountA)
        }.test {
            var latest = awaitItem()
            while (latest.blocked == null || latest.dm == TrayDm.Unknown) latest = awaitItem()
            // Account A's server says the member is blocked.
            assertEquals(TrayMemberLookup(member, blocked = true, dm = TrayDm.None, viewerId = accountA), latest)

            current = accountB
            accounts.value = accountB
            // Nothing read for account A survives: the next answer is not "blocked", and account
            // B's own read then answers.
            var next = awaitItem()
            assertEquals(null, next.blocked)
            while (next.blocked == null || next.dm == TrayDm.Unknown) next = awaitItem()
            // Each answer says which account read it.
            assertEquals(TrayMemberLookup(member, blocked = false, dm = TrayDm.None, viewerId = accountB), next)
            assertEquals(listOf<ID?>(accountA, accountB), reads)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `a read that straddles an account switch is dropped`() = runTest {
        val accounts = MutableStateFlow<ID?>(accountA)
        var current: ID? = accountA
        val gate = CompletableDeferred<Unit>()
        forAccount(accounts, { current }) { _ ->
            gate.await()
            Result.success(false)
        }.test {
            var latest = awaitItem()
            while (latest.dm == TrayDm.Unknown) latest = awaitItem()
            // The signed-in account changes under the read, before the lookup is restarted.
            current = accountB
            gate.complete(Unit)
            expectNoEvents()
            assertEquals(null, latest.blocked)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `signed out is unknown and reads nothing`() = runTest {
        var reads = 0
        forAccount(MutableStateFlow<ID?>(null), { null }) { _ -> reads++; Result.success(false) }.test {
            assertEquals(TrayMemberLookup.unknown(member), awaitItem())
            expectNoEvents()
            assertEquals(0, reads)
            cancelAndIgnoreRemainingEvents()
        }
    }
}
