package com.flipcash.app.messenger.internal

import com.flipcash.app.analytics.RecordingAnalytics
import com.flipcash.services.models.UserProfile
import com.flipcash.services.models.chat.ChatId
import com.flipcash.services.models.chat.ChatMember
import com.flipcash.shared.chat.GroupRosters
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** The member tray's membership answer: the held roster, one read when none is held, or none. */
class MemberRosterCheckTest {

    private val chatId = ChatId(ByteArray(32) { 3 }.toList())
    private val held = listOf(ChatMember(listOf(5), UserProfile.Empty, emptyList()))
    private val displayed = MutableStateFlow<Map<ChatId, List<ChatMember>>>(emptyMap())
    private val confirmed = MutableStateFlow<Map<ChatId, List<ChatMember>>>(emptyMap())
    private val groupRosters = mockk<GroupRosters>(relaxed = true) {
        every { state } returns displayed
        every { this@mockk.confirmed } returns this@MemberRosterCheckTest.confirmed
        every { confirmedRoster(any()) } answers { this@MemberRosterCheckTest.confirmed.value[firstArg()] }
    }

    private fun viewModel() = MemberModerationViewModel(
        mockk(relaxed = true), mockk(relaxed = true), groupRosters, RecordingAnalytics(), mockk(relaxed = true),
        GroupRestrictionWrites(),
    )

    @Test
    fun `a held roster is used without a read`() = runTest {
        displayed.value = mapOf(chatId to held)
        confirmed.value = mapOf(chatId to held)
        assertEquals(held, viewModel().ensureRoster(chatId))
        coVerify(exactly = 0) { groupRosters.load(any()) }
    }

    @Test
    fun `a roster held for display but not confirmed is read again, not trusted`() = runTest {
        // A removal's count-only event took the chat out of the confirmed view; the list still draws.
        displayed.value = mapOf(chatId to held)
        coEvery { groupRosters.load(chatId) } returns Result.success(emptyList())
        val vm = viewModel()
        assertNull(vm.cachedRoster(chatId))
        assertNull(vm.confirmedRoster(chatId))
        assertEquals(emptyList(), vm.ensureRoster(chatId))
        coVerify(exactly = 1) { groupRosters.load(chatId) }
    }

    @Test
    fun `no roster held is read once`() = runTest {
        coEvery { groupRosters.load(chatId) } returns Result.success(held)
        assertNull(viewModel().cachedRoster(chatId))
        assertEquals(held, viewModel().ensureRoster(chatId))
        coVerify(exactly = 1) { groupRosters.load(chatId) }
    }

    @Test
    fun `a failed read returns null and is recorded`() = runTest {
        coEvery { groupRosters.load(chatId) } returns Result.failure(IllegalStateException("denied"))
        val vm = viewModel()
        assertNull(vm.ensureRoster(chatId))
        assertEquals(setOf(chatId), vm.rosterFailed.value)
    }
}
