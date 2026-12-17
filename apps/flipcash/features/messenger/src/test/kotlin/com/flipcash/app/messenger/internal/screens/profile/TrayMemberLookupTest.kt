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
            isBlocked = { block },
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
            isBlocked = { block },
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
            isBlocked = { flowOf(false) },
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
            isBlocked = { flowOf(false) },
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
            isBlocked = { emptyFlow() },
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
        trayMemberLookup(
            memberId = other,
            isBlocked = { id -> read += id; flowOf(id == member) },
            generateChatId = { id -> if (id == member) dmId else otherDmId },
            dmExists = { chatId -> flowOf(chatId == dmId) },
        ).test {
            var latest = awaitItem()
            while (latest.blocked == null || latest.dm == TrayDm.Unknown) latest = awaitItem()
            assertEquals(TrayMemberLookup(other, blocked = false, dm = TrayDm.None), latest)
            assertEquals(listOf(other), read)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `a slow lookup for the first member never reaches the second`() = runTest {
        val slowDm = CompletableDeferred<ChatId?>()
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        fun lookup(id: ID) = trayMemberLookup(
            memberId = id,
            isBlocked = { flowOf(false) },
            // The first member's DM id is slow to derive; the second's is immediate.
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
}
