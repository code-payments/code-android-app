package com.flipcash.app.messenger.internal.invites

import com.flipcash.analytics.State as AnalyticsState
import com.flipcash.analytics.events.GroupEvents
import com.flipcash.app.analytics.RecordingAnalytics
import com.flipcash.app.analytics.analyticsId
import com.flipcash.services.models.GetChatInvitesError
import com.flipcash.services.models.chat.ChatId
import com.flipcash.services.models.chat.Invite
import com.flipcash.services.models.chat.InviteId
import com.flipcash.shared.chat.ApproveNewMembersStore
import com.flipcash.shared.chat.HostInvite
import com.flipcash.shared.chat.HostInvites
import com.flipcash.shared.chat.InviteAccess
import com.flipcash.shared.chat.InviteCreation
import com.getcode.manager.BottomBarManager
import com.getcode.util.resources.ResourceHelper
import com.getcode.util.vibration.Vibrator
import com.getcode.view.PaymentSuccessHoldDuration
import io.mockk.verify
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.launch
import kotlin.time.Duration.Companion.milliseconds
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** The host sheet's Approve New Members switch: only the host's tap turns it on. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class InviteHostSheetViewModelTest {

    private val chatId = ChatId(ByteArray(32) { 5 })
    private val hostInvites = mockk<HostInvites>(relaxed = true)
    private val resources = mockk<ResourceHelper>(relaxed = true) {
        every { getString(any<Int>()) } returns "text"
    }

    private val vibrator = mockk<Vibrator>(relaxed = true)
    private val analytics = RecordingAnalytics()

    /** Every value written, in order, behind a switch that starts off. */
    private val writes = mutableListOf<Boolean>()
    private val stored = MutableStateFlow(false)
    private val approveStore = object : ApproveNewMembersStore {
        override fun observe(chatId: ChatId): Flow<Boolean> = stored
        override suspend fun set(chatId: ChatId, on: Boolean) {
            writes += on
            stored.value = on
        }
    }

    @Before
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        BottomBarManager.clear()
        analytics.events.clear()
        every { hostInvites.state } returns MutableStateFlow<Map<ChatId, List<HostInvite>>>(emptyMap())
        coEvery { hostInvites.load(chatId) } returns Result.success(emptyList())
        every { hostInvites.current(chatId) } returns null
        every { hostInvites.access } returns access
        coEvery { hostInvites.refreshAccess(chatId) } returns Result.success(true)
    }

    @After
    fun tearDown() {
        BottomBarManager.clear()
        Dispatchers.resetMain()
    }

    private fun viewModel() =
        InviteHostSheetViewModel(hostInvites, approveStore, resources, analytics, vibrator)

    @Test
    fun `1e shares the plain link and leaves Approve New Members off`() = runTest {
        coEvery { hostInvites.currentOrCreate(chatId) } returns InviteCreation.NotAvailable
        val model = viewModel()
        model.open(chatId)

        model.onShare()
        BottomBarManager.messages.value.single().actions.first().onClick()

        assertEquals(InviteHostSheetViewModel.Effect.ShareJoin, model.effects.first())
        assertFalse(model.state.value.approve)
        assertTrue("nothing turned the switch on: $writes", writes.none { it })
    }

    @Test
    fun `the host's tap on the switch turns it on`() = runTest {
        val model = viewModel()
        model.open(chatId)

        model.onApproveChanged(true)

        assertTrue(model.state.value.approve)
        assertEquals(listOf(true), writes)
    }

    /** The server's `can_invite` answers, as [HostInvites] holds them. */
    private val access = MutableStateFlow<Map<ChatId, InviteAccess>>(emptyMap())

    /** A manager at viewer state 5, and the same viewer once the grant is taken away at 6. */
    private val manager = InviteAccessKey(chatId, localGrant = true, revision = 5)
    private val demoted = InviteAccessKey(chatId, localGrant = false, revision = 6)

    private fun serverGranted() {
        access.value = mapOf(chatId to InviteAccess(allowed = true, version = 5))
    }

    private fun TestScope.effectsOf(model: InviteHostSheetViewModel): Channel<InviteHostSheetViewModel.Effect> {
        val effects = Channel<InviteHostSheetViewModel.Effect>(Channel.UNLIMITED)
        backgroundScope.launch { model.effects.collect { effects.send(it) } }
        runCurrent()
        return effects
    }

    private fun Channel<InviteHostSheetViewModel.Effect>.drain(): List<InviteHostSheetViewModel.Effect> =
        generateSequence { tryReceive().getOrNull() }.toList()

    @Test
    fun `a permission taken away under the open sheet closes it once and ends its actions`() = runTest {
        serverGranted()
        every { hostInvites.current(chatId) } returns readyInvite("https://x/chat/invite#s=old")
        val model = viewModel()
        model.open(chatId)
        model.onViewer(manager)
        val effects = effectsOf(model)
        assertEquals(emptyList<InviteHostSheetViewModel.Effect>(), effects.drain())

        // The chat's viewer state moves to 6 without the grant; the held answer is still the yes at 5.
        model.onViewer(demoted)
        runCurrent()
        assertEquals(listOf(InviteHostSheetViewModel.Effect.Close), effects.drain())

        model.onManageInvites()
        model.onShare()
        runCurrent()
        assertEquals("no invite link, no Manage Invites, no second Close", emptyList<InviteHostSheetViewModel.Effect>(), effects.drain())
    }

    @Test
    fun `a refusal anywhere closes the open sheet`() = runTest {
        serverGranted()
        val model = viewModel()
        model.open(chatId)
        model.onViewer(manager)
        val effects = effectsOf(model)

        // Another screen's call came back `DENIED` at this state.
        access.value = mapOf(chatId to InviteAccess(allowed = false, version = 5))
        runCurrent()
        model.onManageInvites()

        assertEquals(listOf(InviteHostSheetViewModel.Effect.Close), effects.drain())
    }

    @Test
    fun `the plain link is still shared once the permission is gone`() = runTest {
        serverGranted()
        stored.value = true
        val model = viewModel()
        model.open(chatId)
        model.onViewer(demoted)
        val effects = effectsOf(model)

        model.onShare()
        runCurrent()

        assertTrue(InviteHostSheetViewModel.Effect.ShareJoin in effects.drain())
    }

    @Test
    fun `the plain link is still shared once the grant goes with no answer held`() = runTest {
        // Nothing is held for the chat, and GetChat never answers.
        coEvery { hostInvites.refreshAccess(chatId) } coAnswers { kotlinx.coroutines.awaitCancellation() }
        stored.value = true
        val model = viewModel()
        model.open(chatId)
        model.onViewer(manager)
        val effects = effectsOf(model)

        model.onViewer(demoted)
        runCurrent()
        model.onShare()
        runCurrent()

        assertEquals(
            listOf(InviteHostSheetViewModel.Effect.Close, InviteHostSheetViewModel.Effect.ShareJoin),
            effects.drain(),
        )
    }

    @Test
    fun `a manager's picks go through as their state moves on`() = runTest {
        serverGranted()
        every { hostInvites.current(chatId) } returns readyInvite("https://x/chat/invite#s=old")
        val model = viewModel()
        model.open(chatId)
        model.onViewer(manager)
        // A mute moves the version and nothing about inviting.
        model.onViewer(InviteAccessKey(chatId, localGrant = true, revision = 7))
        val effects = effectsOf(model)

        model.onManageInvites()
        model.onShare()
        runCurrent()

        assertEquals(
            listOf(InviteHostSheetViewModel.Effect.OpenManageInvites, InviteHostSheetViewModel.Effect.ShareInvite),
            effects.drain(),
        )
        coVerify(exactly = 0) { hostInvites.refreshAccess(any()) }
    }

    @Test
    fun `a viewer nothing is known about keeps the sheet and is asked about once`() = runTest {
        val model = viewModel()
        model.open(chatId)
        model.onViewer(manager)
        val effects = effectsOf(model)

        model.onManageInvites()
        runCurrent()

        assertEquals(listOf(InviteHostSheetViewModel.Effect.OpenManageInvites), effects.drain())
        coVerify(exactly = 1) { hostInvites.refreshAccess(chatId) }
    }

    @Test
    fun `a refused load and the state it leaves close the sheet once between them`() = runTest {
        serverGranted()
        coEvery { hostInvites.load(chatId) } returns Result.failure(GetChatInvitesError.Denied())
        every { hostInvites.revokeAccess(chatId, 5) } answers {
            access.value = mapOf(chatId to InviteAccess(allowed = false, version = 5))
        }
        val model = viewModel()
        model.onViewer(manager)

        model.open(chatId)
        val effects = effectsOf(model)

        assertEquals(listOf(InviteHostSheetViewModel.Effect.Close), effects.drain())
    }

    @Test
    fun `a refused load ends the sheet's invite actions when no answer is held`() = runTest {
        // The refusal is the first thing heard: the mock's held answers never change.
        coEvery { hostInvites.load(chatId) } returns Result.failure(GetChatInvitesError.Denied())
        val model = viewModel()
        model.onViewer(manager)
        model.open(chatId)
        val effects = effectsOf(model)
        assertEquals(listOf(InviteHostSheetViewModel.Effect.Close), effects.drain())
        verify { hostInvites.revokeAccess(chatId, 5) }

        model.onManageInvites()
        model.onShare()
        runCurrent()

        assertEquals(emptyList<InviteHostSheetViewModel.Effect>(), effects.drain())
        coVerify(exactly = 0) { hostInvites.currentOrCreate(any()) }
    }

    @Test
    fun `a grant with no version closes the open sheet when a newer state takes it away`() = runTest {
        access.value = mapOf(chatId to InviteAccess(allowed = true))
        every { hostInvites.current(chatId) } returns readyInvite("https://x/chat/invite#s=old")
        val model = viewModel()
        model.open(chatId)
        model.onViewer(InviteAccessKey(chatId, localGrant = true, revision = 0))
        val effects = effectsOf(model)
        assertEquals(emptyList<InviteHostSheetViewModel.Effect>(), effects.drain())

        // The stored state moves to 1 without the grant; the held yes has no version.
        model.onViewer(InviteAccessKey(chatId, localGrant = false, revision = 1))
        runCurrent()
        assertEquals(listOf(InviteHostSheetViewModel.Effect.Close), effects.drain())

        model.onManageInvites()
        model.onShare()
        runCurrent()
        assertEquals(emptyList<InviteHostSheetViewModel.Effect>(), effects.drain())
    }

    private fun readyInvite(url: String): HostInvite =
        HostInvite(
            mockk<Invite>(relaxed = true) {
                every { id } returns InviteId(ByteArray(32) { 9 })
                every { expiresAt } returns null
                every { useCount } returns 0
                every { maxUses } returns 0
            },
            url,
        )

    @Test
    fun `a tap that creates the link shows loading then success, holds, then opens the sheet`() = runTest {
        val created = readyInvite("https://x/chat/invite#s=new")
        coEvery { hostInvites.currentOrCreate(chatId) } returns InviteCreation.Created(created)
        val model = viewModel()
        model.open(chatId)
        val effects = Channel<InviteHostSheetViewModel.Effect>(Channel.UNLIMITED)
        backgroundScope.launch { model.effects.collect { effects.send(it) } }

        model.onShare()
        runCurrent()

        assertTrue(model.state.value.success)
        assertFalse(model.state.value.creating)
        assertTrue(model.state.value.invite is InviteLinkState.Ready)
        verify(exactly = 1) { vibrator.tick() }
        verify(exactly = 1) { vibrator.vibrate(any()) }
        assertTrue("held: nothing opened yet", effects.tryReceive().isFailure)

        advanceTimeBy(PaymentSuccessHoldDuration - 1.milliseconds)
        runCurrent()
        assertTrue("still held", effects.tryReceive().isFailure)

        advanceTimeBy(2.milliseconds)
        runCurrent()
        assertEquals(InviteHostSheetViewModel.Effect.ShareInvite, effects.tryReceive().getOrNull())
        assertEquals(
            listOf(GroupEvents.inviteLinkCreated(state = AnalyticsState.SUCCESS, error = null, chatId = chatId.analyticsId)),
            analytics.events,
        )
    }

    @Test
    fun `an existing link opens the sheet at once with no success state or haptic`() = runTest {
        val existing = readyInvite("https://x/chat/invite#s=old")
        every { hostInvites.current(chatId) } returns existing
        val model = viewModel()
        model.open(chatId)
        val effects = Channel<InviteHostSheetViewModel.Effect>(Channel.UNLIMITED)
        backgroundScope.launch { model.effects.collect { effects.send(it) } }

        model.onShare()
        runCurrent()

        assertEquals(InviteHostSheetViewModel.Effect.ShareInvite, effects.tryReceive().getOrNull())
        assertFalse(model.state.value.success)
        verify(exactly = 0) { vibrator.tick() }
        verify(exactly = 0) { vibrator.vibrate(any()) }
        assertTrue(analytics.events.isEmpty())
    }
}
